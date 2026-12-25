from fastapi.testclient import TestClient
import json
from pathlib import Path
import pytest
from app.main import app, public, provider, Selection
from .test_retrieval import fixture

root = Path(__file__).resolve().parents[2]
client = TestClient(app)
sample = json.loads((root / "contracts/ask.json").read_text(encoding="utf8"))


@pytest.fixture(autouse=True)
def isolated(tmp_path, monkeypatch):
    monkeypatch.setenv("MINGLU_DB", str(tmp_path / "empty.db"))
    monkeypatch.delenv("MINGLU_TOKEN", raising=False)
    monkeypatch.delenv("MODEL_BASE_URL", raising=False)
    yield
    app.dependency_overrides.clear()


def ask(**fields):
    return client.post("/v1/ask", json=sample | fields)


def test_contract():
    assert (
        json.loads((root / "contracts/openapi.json").read_text(encoding="utf8"))
        == app.openapi()
    )
    assert client.get("/health").json()["sources"] is False
    r = ask().json()
    assert (
        r["status"] == "NO_VERIFIED_SOURCE"
        and not r["citations"]
        and not r["rule_version"]
    )
    assert ask(question="   ").status_code == 422
    assert "DEMO_PRIVATE_7F2" not in ask(extra="DEMO_PRIVATE_7F2").text
    for q in json.loads((root / "spec/questions.json").read_text(encoding="utf8")):
        r = ask(question=q["input"]).json()
        assert not r["claims"] and (r["follow_up"] or "").count("？") <= 1


def test_filter():
    app.dependency_overrides[public] = lambda: [fixture()]
    assert ask(question="健身卡能七日退吗").json()["status"] == "NO_VERIFIED_SOURCE"
    r = ask(question="退健身卡").json()
    assert r["status"] == "OK" and r["citations"][0]["quote"] == fixture().quote
    app.dependency_overrides[public] = lambda: [fixture(), fixture(version="new")]
    assert ask(question="退健身卡").json()["status"] == "RULE_CONFLICT"
    assert ask(question="第496条").json()["status"] == "RULE_CONFLICT"


def test_extract():
    s = "已收📄，请补记录 3,600.00 元 ，2025-01-01"
    x = client.post(
        "/v1/extract",
        json=dict(request_id="unit", task="all", excerpts=[dict(id="e1", text=s)]),
    ).json()
    assert len(x["candidates"]) == 2
    for c in x["candidates"]:
        assert s[c["start"] : c["end"]] == c["quote"]
    assert not x["missing"]


def test_optional(monkeypatch):
    app.dependency_overrides[public] = lambda: [fixture()]

    assert ask(question="退健身卡",mode="model").status_code==401
    async def owner(request):
        return "test-id"
    monkeypatch.setattr("app.main.model_owner",owner)
    assert ask(question="退健身卡",mode="model").status_code==403
    monkeypatch.setattr("app.main.reserve",lambda *args:None)
    def run():
        return client.post("/v1/ask",json=sample | dict(question="退健身卡", mode="model"),headers={"X-Minglu-Approved":"DeepSeek"})

    assert run().status_code == 503

    class Fake:
        async def choose(self, q, rows):
            if isinstance(self.result, Exception):
                raise self.result
            return self.result

    fake = Fake()
    app.dependency_overrides[provider] = lambda: fake
    fake.result = TimeoutError()
    assert run().status_code == 504
    fake.result = ValueError("bad json")
    assert run().status_code == 503
    for sid, article, text in [
        ("unknown", fixture().article, fixture().quote),
        ("sample", "第八条", fixture().quote),
        ("sample", fixture().article, "健身卡预付服务可以退费"),
    ]:
        fake.result = Selection(source_id=sid, article=article, quote=text)
        assert run().json()["status"] == "NO_VERIFIED_SOURCE"
    fake.result = Selection(
        source_id="sample", article=fixture().article, quote=fixture().quote
    )
    assert run().json()["status"] == "OK"


def test_auth_manifest(monkeypatch):
    tag = client.get("/v1/rules/manifest").headers["etag"]
    assert (
        client.get("/v1/rules/manifest", headers={"If-None-Match": tag}).status_code
        == 304
    )
    monkeypatch.setenv("MINGLU_TOKEN", "test-only")
    assert ask().status_code == 401
    assert "test-only" not in client.get("/health").text


def test_legacy_token_does_not_replace_model_login(monkeypatch):
    monkeypatch.setenv("MINGLU_TOKEN", "test-only")
    data = sample | dict(question="退健身卡", mode="model")
    headers = {"X-Minglu-Token":"test-only", "X-Minglu-Approved":"DeepSeek"}
    assert client.post("/v1/ask",json=data,headers=headers).status_code == 401
    async def owner(request):
        return "test-id" if request.headers.get("authorization") == "Bearer test-session" else None
    monkeypatch.setattr("app.main.model_owner",owner)
    app.dependency_overrides[public] = lambda: []
    headers["Authorization"] = "Bearer test-session"
    assert client.post("/v1/ask",json=data,headers=headers).status_code == 200
    del headers["X-Minglu-Token"]
    assert client.post("/v1/ask",json=data,headers=headers).status_code == 401
