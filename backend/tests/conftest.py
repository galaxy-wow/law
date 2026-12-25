"""Unit tests never use the developer's project secrets or paid network."""
import httpx
import pytest

from app import config


@pytest.fixture(autouse=True)
def sandbox(tmp_path, monkeypatch):
    for key in ("MINGLU_API_KEY", "MINGLU_CHAT_URL", "MINGLU_MODEL","MINGLU_AUTH_SECRET",
                "MINGLU_TOKEN","MINGLU_TEST_BATCH","MINGLU_ACCOUNTS_ONLY"):
        monkeypatch.delenv(key, raising=False)
    monkeypatch.setattr(config, "ENV_FILE", tmp_path/".env")
    monkeypatch.setenv("MINGLU_AUTH_DB",str(tmp_path/"auth-test.db"))
    monkeypatch.setenv("MINGLU_DB",str(tmp_path/"laws-test.db"))

    async def no_network(*args, **kwargs):
        raise AssertionError("network disabled in unit tests")
    monkeypatch.setattr(httpx.AsyncHTTPTransport, "handle_async_request", no_network)

