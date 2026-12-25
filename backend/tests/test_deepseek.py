import asyncio
import json
from uuid import uuid4
import pytest
from fastapi import HTTPException

from app import config, deepseek, limits
from app.chat import Consultation, prompt
from app.privacy import redact


def test_dotenv_location_precedence(tmp_path, monkeypatch):
    folder = tmp_path/"example"
    folder.mkdir()
    monkeypatch.chdir(folder)
    config.initialize()
    assert config.ENV_FILE.exists() and not (folder/".env").exists()
    assert config.issue()=="MODEL_NOT_CONFIGURED"
    config.ENV_FILE.write_text("MINGLU_MODEL=deepseek-v4-pro\nMINGLU_API_KEY=synthetic-test\n",encoding="utf8")
    monkeypatch.delenv("MINGLU_MODEL",raising=False)
    monkeypatch.delenv("MINGLU_API_KEY",raising=False)
    config.initialize()
    assert config.model()=="deepseek-v4-pro" and config.settings() is not None
    monkeypatch.setenv("MINGLU_MODEL","deepseek-flash")
    monkeypatch.setenv("MINGLU_API_KEY","")
    config.initialize()
    assert config.model()=="deepseek-flash" and config.settings() is None
    assert "synthetic-test" in config.ENV_FILE.read_text()


@pytest.mark.parametrize("value",["138 0000 0000","12345619900101001X","6210 0000 0000 0000","住址：测试市虚构路55号102室"])
def test_redaction(value):
    assert value not in redact(value)
    assert redact("健身卡3000元，还剩17次")=="健身卡3000元，还剩17次"


@pytest.mark.parametrize("code,detail",[(400,"DEEPSEEK_PARAMETERS"),(401,"DEEPSEEK_AUTH"),
    (402,"DEEPSEEK_BALANCE"),(429,"DEEPSEEK_RATE_LIMIT"),(503,"DEEPSEEK_UNAVAILABLE"),(504,"MODEL_TIMEOUT")])
def test_upstream_errors_do_not_invalidate_login(code,detail):
    with pytest.raises(HTTPException) as exc:
        deepseek.verify_status(code)
    assert exc.value.detail==detail and exc.value.status_code!=401


def test_local_provider_rejected(monkeypatch):
    monkeypatch.setenv("MINGLU_API_KEY","test-only")
    for url in ("http://127.0.0.1:11434/v1/chat/completions","https://api.deepseek.com.e.invalid/chat/completions",
                "https://api.deepseek.com/chat/completions?other=true"):
        monkeypatch.setenv("MINGLU_CHAT_URL",url)
        assert config.settings() is None


def test_limit_replay_and_cost_ceiling(monkeypatch):
    monkeypatch.setenv("MINGLU_TEST_BATCH","unit")
    limits.reserve("A","1")
    with pytest.raises(HTTPException) as exc:
        limits.reserve("A","1")
    assert exc.value.status_code==409
    for n in range(2,9):
        limits.reserve("A",n)
    with pytest.raises(HTTPException) as exc:
        limits.reserve("A","9")
    assert exc.value.status_code==429
    limits.reserve("B","1")
    limits.reserve("B","2")
    with pytest.raises(HTTPException) as exc:
        limits.reserve("C","1")
    assert exc.value.detail=="TEST_BUDGET_EXHAUSTED"


def test_private_fields_and_unrelated_history_excluded():
    obj=Consultation(request_id=uuid4(),approved=True,task="facts",
        messages=[dict(role="user",content="上一轮"),dict(role="assistant",content="历史"),
                  dict(role="user",content="分析材料")],
        excerpts=[dict(id="M1",text="联系13800000000")])
    data=str(prompt(obj)[1:])
    assert "上一轮" not in data and "13800000000" not in data and "[手机号]" in data


def test_stream_filters_reasoning_and_rejects_truncation():
    async def lines(done):
        yield ": keep-alive"
        for delta in [{"reasoning_content":"never expose"}, {"content":"请核实。"}]:
            yield "data: "+json.dumps({"choices":[{"delta":delta}]})
        yield 'data: {"choices":[{"delta":{},"finish_reason":"stop"}]}'
        yield 'data: {"choices":[],"usage":{"completion_tokens":4}}'
        if done:
            yield "data: [DONE]"
    async def read(done):
        return [p async for p in deepseek.parse_sse(lines(done))]
    assert asyncio.run(read(True))==[("请核实。",None),("请核实。",{"completion_tokens":4})]
    with pytest.raises(HTTPException):
        asyncio.run(read(False))

