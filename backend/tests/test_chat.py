"""No model endpoints are contacted by these tests. Use scripts.smoke_live separately."""

from uuid import uuid4

import pytest
from fastapi.testclient import TestClient

from app import chat as server
from app.main import app


@pytest.fixture
def client(tmp_path, monkeypatch):
    for key in (
        "MINGLU_API_KEY",
        "MINGLU_CHAT_URL",
        "MINGLU_MODEL",
        "MINGLU_AUTH_SECRET",
    ):
        monkeypatch.delenv(key, raising=False)
    monkeypatch.setenv("MINGLU_AUTH_DB", str(tmp_path / "sandbox.db"))
    monkeypatch.setenv("MINGLU_DB", str(tmp_path / "laws.db"))
    monkeypatch.delenv("MINGLU_TOKEN", raising=False)
    with TestClient(app) as c:
        yield c


def login(client):
    email = f"dev{uuid4().hex}@example.com"
    pw = uuid4().hex
    r = client.post("/auth/register", json={"email": email, "password": pw})
    assert r.status_code == 201
    s = client.post("/auth/login", data={"username": email, "password": pw})
    return {"Authorization": "Bearer " + s.json()["access_token"]}


def question():
    return {
        "request_id": str(uuid4()),
        "approved": True,
        "task": "draft",
        "messages": [{"role": "user", "content": "帮我写一句话"}],
        "excerpts": [{"id": "A1", "text": "虚构片段"}],
    }


def test_login_and_approval_are_required(client):
    q = question()
    assert client.post("/v1/chat", json=q).status_code == 401
    h = login(client)
    assert (
        client.post("/v1/chat", headers=h, json=dict(q, approved=False)).status_code
        == 403
    )
    assert client.get("/health").json()["configured"] is False
    assert client.post("/v1/chat", headers=h, json=q).status_code == 503
    assert client.post("/auth/logout", headers=h).status_code == 204
    assert client.post("/v1/chat", headers=h, json=q).status_code == 401


def test_validation_does_not_echo_private_text(client):
    h = login(client)
    for extra in [
        {"user_id": "guest"},
        {"messages": [{"role": "system", "content": "秘密"}]},
        {"excerpts": [{"id": "x", "text": "秘密"}] * 2},
        {"approved": "true"},
        {"model": "self-supplied"},
        {"messages": [{"role": "user", "content": "秘密" * 3000}]},
    ]:
        res = client.post("/v1/chat", headers=h, json={**question(), **extra})
        assert res.status_code == 422 and res.json() == {"detail": "INVALID_REQUEST"}
        assert res.headers["cache-control"] == "no-store"


def test_selected_context_and_no_fabricated_source(client, monkeypatch):
    monkeypatch.setenv("MINGLU_API_KEY",uuid4().hex)
    h = login(client)
    q = question()
    q["messages"] = [
        {"role": "user", "content": "退卡"},
        {"role": "assistant", "content": "几次？"},
        {"role": "user", "content": "还有17次"},
    ]

    async def generate(cfg, data):
        turns = server.prompt(data)
        assert "虚构片段" in turns[-1]["content"] and len(turns) == 4
        assert turns[2]["role"] == "assistant" and "17次" in turns[-1]["content"]
        assert "Bearer" not in str(turns) and "@example.com" not in str(turns)
        return "请核对剩余17次。", {}

    monkeypatch.setattr(server, "generate", generate)
    res = client.post("/v1/chat", headers=h, json=q)
    assert res.status_code == 200
    assert res.json()["request_id"] == q["request_id"]
    assert (
        not res.json()["citations"]
        and res.json()["legal_basis"] == "NO_VERIFIED_SOURCE"
    )

    async def bad_answer(cfg, data):
        return "规定见第九十九条。", {}

    monkeypatch.setattr(server, "generate", bad_answer)
    assert client.post("/v1/chat", headers=h, json=q).status_code == 409
    assert client.post("/v1/chat", headers=h, json=dict(q, request_id=str(uuid4()))).status_code == 502


def test_operator_config(client, monkeypatch):
    monkeypatch.setenv("MINGLU_MODEL", "demo")
    for url in (
        "http://example.org/v1/chat/completions",
        "https://example.org/v1/chat/completions",
        "https://example.org/v1/chat/completions?unsafe=1",
        "bad-url",
    ):
        monkeypatch.setenv("MINGLU_CHAT_URL", url)
        assert server.settings() is None
    monkeypatch.setenv("MINGLU_CHAT_URL", "https://example.org/v1/chat/completions")
    monkeypatch.setenv("MINGLU_API_KEY", uuid4().hex)
    assert server.settings() is None
    monkeypatch.setenv("MINGLU_CHAT_URL", "https://api.deepseek.com/chat/completions")
    assert server.settings() is None
    monkeypatch.setenv("MINGLU_MODEL","deepseek-v4-pro")
    assert server.settings()[3] == "remote"
    assert "example.org" not in client.get("/health").text


def test_legacy_rule_token_is_not_a_login(client, monkeypatch):
    monkeypatch.setenv("MINGLU_TOKEN", "offline-rule-test")
    h = login(client)
    assert client.post("/v1/chat", headers=h, json=question()).status_code == 503
    assert client.get("/v1/rules/manifest", headers=h).status_code == 401
    legacy = {"Authorization": "Bearer offline-rule-test"}
    assert client.get("/v1/rules/manifest", headers=legacy).status_code == 200
    assert client.post("/v1/chat", headers=legacy, json=question()).status_code == 401
    assert client.post("/auth/logout", headers=h).status_code == 204


def test_generation_protocol_and_errors(client, monkeypatch):
    """Test the exact transport contract, never contacting the provider."""
    import httpx
    import json
    from app import deepseek
    calls=[]
    key=uuid4().hex
    monkeypatch.setenv("MINGLU_API_KEY",key)

    def transport(request):
        calls.append((str(request.url),request.headers.get("authorization")==f"Bearer {key}",json.loads(request.content)))
        if len(calls)==4:
            return httpx.Response(503)
        if len(calls)==3:
            return httpx.Response(200,content=b"invalid")
        return httpx.Response(200,json={"choices":[{"message":{"content":"请出具付款明细。","reasoning_content":"不可显示"},
            "finish_reason":"length" if len(calls)==2 else "stop"}],
            "usage":{"completion_tokens":12,"private_field":"DO_NOT_RETURN"}})
    monkeypatch.setattr(deepseek,"client",lambda: httpx.AsyncClient(transport=httpx.MockTransport(transport)))
    h=login(client)
    status=client.get("/health").json()
    assert status["configured"] and status["provider"]=="remote" and status["vendor"]=="DeepSeek"
    assert status["model"]=="deepseek-flash" and status["sources"] is False
    assert status["database"] and status["accounts"] and key not in str(status)
    assert client.post("/v1/chat",headers=h,json=dict(question(),approved=False)).status_code==403
    assert not calls
    value=client.post("/v1/chat",headers=h,json=question())
    assert value.status_code==200
    assert value.json()["usage"]=={"completion_tokens":12}
    assert value.json()["provider"]=="remote" and value.json()["answer"]=="请出具付款明细。"
    assert key not in value.text and "不可显示" not in value.text
    path,authorized,payload=calls[0]
    assert path=="https://api.deepseek.com/chat/completions" and authorized
    assert payload["model"]=="deepseek-flash" and payload["stream"] is False
    assert payload["max_tokens"]==2048 and payload["thinking"]=={"type":"disabled"}
    assert "虚构片段" in payload["messages"][-1]["content"]
    for expected in (502,502,503):
        assert client.post("/v1/chat",headers=h,json=question()).status_code==expected
    assert len(calls)==4



def test_wrong_database_is_not_initialized(tmp_path, monkeypatch):
    one_path = tmp_path / "same.db"
    monkeypatch.setenv("MINGLU_AUTH_DB", str(one_path))
    monkeypatch.setenv("MINGLU_DB", str(one_path))
    with pytest.raises(ValueError, match="separate"):
        with TestClient(app):
            pass
    assert not one_path.exists()


@pytest.mark.parametrize("answer", [
    "原话，未分类",
    '{"items":[{"id":"A2","known":"收到","pending":"去向","next":"联系"}]}',
    '{"items":[{"id":"A1","known":"收到","pending":"收到","next":"收到"}]}',
])
def test_incomplete_classification_is_not_saved(answer):
    with pytest.raises(server.HTTPException) as error:
        server.organize(answer, [server.Excerpt(id="A1", text="收到")])
    assert error.value.detail == "MATERIAL_REVIEW_REQUIRED"


def test_facts_stream_only_returns_validated_final(client, monkeypatch):
    monkeypatch.setenv("MINGLU_API_KEY",uuid4().hex)
    h = {**login(client), "Accept": "application/x-ndjson"}
    async def classified(cfg, data):
        return '{"items":[{"id":"A1","known":"已收件","pending":"能否退款","missing":"交易流水","next":"书面确认"}]}', {}
    monkeypatch.setattr(server, "generate", classified)
    result = client.post("/v1/chat", headers=h, json=dict(question(), task="facts")).json()
    assert list(result) == ["final"]
    assert "待核 · 能否退款" in result["final"]["answer"]


def test_model_not_listening(client, monkeypatch):
    import httpx
    from app import deepseek
    monkeypatch.setenv("MINGLU_API_KEY",uuid4().hex)
    def disconnected(request):
        raise httpx.ConnectError("not listening")
    monkeypatch.setattr(deepseek,"client",lambda: httpx.AsyncClient(transport=httpx.MockTransport(disconnected)))
    h = {**login(client), "Accept":"application/x-ndjson"}
    res = client.post("/v1/chat", headers=h, json=question())
    assert res.json() == {"error":"DEEPSEEK_NETWORK"}


@pytest.mark.parametrize("answer", ["应赔偿1500元。","保证胜诉。","本案胜诉率达80%。","限7天内起诉。"])
def test_block_unverified_numbers(answer):
    with pytest.raises(server.HTTPException):
        server.validate_text(server.Consultation.model_validate(question()), answer)




def test_placeholder_in_material_response_requires_review():
    with pytest.raises(server.HTTPException):
        server.organize('{"items":[{"id":"A1","known":"已收件","pending":"未核实内容","missing":"订单","next":"联系核实"}]}',
                        [server.Excerpt(id="A1", text="已收到")])

def test_remove_draft_outer_wrapper_only():
    raw="以下是消息：\n---\n你好，**17次**未使用。\n---\n说明"
    assert server.plain_text(raw,"draft")=="你好，17次未使用。"
    assert server.plain_text("你好，17次未使用。","draft")=="你好，17次未使用。"

def test_amount_format_and_units():
    data=server.Consultation.model_validate(dict(question(), excerpts=[dict(id="M1",text="健身次卡 3000.00 元")]))
    server.validate_text(data, "凭证上的金额是3,000元。")
    for answer in ("支付3000万元。","有3000次。","支付3001元。"):
        with pytest.raises(server.HTTPException):
            server.validate_text(data, answer)


def test_old_draft_cannot_supply_missing_or_corrected_amounts():
    data = server.Consultation(**dict(question(), messages=[
        {"role":"user","content":"帮我起草协商消息"},
        {"role":"assistant","content":"我付了3,000元，还剩17次。"},
        {"role":"user","content":"金额更正为2500元，仍剩17次，请改写"},
    ]))
    history = server.prompt(data)[2]["content"]
    assert "000" not in history and "17次" in history and "待核实" in history
    with pytest.raises(server.HTTPException):
        server.validate_text(data, "我支付了3000元。")
    server.validate_text(data, "我支付了2500元，还剩17次。")
