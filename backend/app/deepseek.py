"""DeepSeek Chat Completions. No redirects, automatic retries or reasoning output."""
import asyncio
import json

import httpx
from fastapi import HTTPException

from .config import ENDPOINT, MODELS

ERRORS = {
    400: (502,"DEEPSEEK_PARAMETERS"), 422: (502,"DEEPSEEK_PARAMETERS"),
    413: (502,"DEEPSEEK_PARAMETERS"),
    401: (502,"DEEPSEEK_AUTH"), 403: (502,"DEEPSEEK_AUTH"),
    402: (502,"DEEPSEEK_BALANCE"), 429: (429,"DEEPSEEK_RATE_LIMIT"),
    408: (504,"MODEL_TIMEOUT"), 504: (504,"MODEL_TIMEOUT"),
}


def verify_status(status):
    if status != 200:
        raise HTTPException(*ERRORS.get(status, (503, "DEEPSEEK_UNAVAILABLE")))


def request_parts(cfg, messages, stream, structured):
    url, model, key, _ = cfg
    if url != ENDPOINT or model not in MODELS:
        raise HTTPException(503, "MODEL_CONFIG_INVALID")
    headers = {"Authorization": "Bearer " + key, "Content-Type": "application/json"}
    body = dict(model=model, messages=messages, stream=stream, max_tokens=2048,
                thinking={"type":"disabled"}, temperature=0.2)
    if structured:
        body["response_format"] = {"type":"json_object"}
    if stream:
        body["stream_options"] = {"include_usage":True}
    return headers, body


def metrics(result):
    usage = result.get("usage") or {}
    return {k:v for k,v in usage.items()
            if k in ("prompt_tokens","completion_tokens","total_tokens") and type(v) is int and v >= 0}


def client():
    return httpx.AsyncClient(timeout=httpx.Timeout(80,connect=8), trust_env=False, follow_redirects=False)


async def complete(cfg, messages, structured=False):
    headers, body = request_parts(cfg, messages, False, structured)
    try:
        async with client() as http:
            response = await asyncio.wait_for(http.post(ENDPOINT, headers=headers, json=body), 85)
            verify_status(response.status_code)
            result = response.json()
            choice = result["choices"][0]
            text = choice["message"]["content"]
            if choice["finish_reason"] != "stop" or not isinstance(text,str) or not text.strip() or len(text)>4800:
                raise ValueError
            return text.strip(), metrics(result)
    except (asyncio.TimeoutError, httpx.TimeoutException):
        raise HTTPException(504,"MODEL_TIMEOUT") from None
    except httpx.HTTPError:
        raise HTTPException(502,"DEEPSEEK_NETWORK") from None
    except (ValueError, KeyError, IndexError, TypeError, AttributeError):
        raise HTTPException(502,"MODEL_RESPONSE_UNAVAILABLE") from None


async def parse_sse(lines):
    text, usage = "", {}
    finished = False
    async for line in lines:
        if not line or line.startswith(":"):
            continue
        if not line.startswith("data:"):
            continue
        raw = line[5:].strip()
        if raw == "[DONE]":
            if finished and text.strip():
                yield text.strip(), usage
                return
            break
        part = json.loads(raw)
        if "error" in part:
            raise ValueError
        if part.get("usage"):
            usage = metrics(part)
        if not part["choices"]:
            continue
        choice = part["choices"][0]
        delta = choice["delta"].get("content") or ""
        if finished or not isinstance(delta,str) or len(text) + len(delta)>4800:
            raise ValueError
        text += delta
        if choice.get("finish_reason") is not None:
            if choice["finish_reason"] != "stop":
                raise ValueError
            finished = True
        if delta and text.strip():
            yield text, None
    raise HTTPException(502,"DEEPSEEK_INTERRUPTED")


async def stream(cfg, messages):
    headers, body = request_parts(cfg, messages, True, False)
    try:
        async with client() as http:
            async with http.stream("POST", ENDPOINT, headers=headers, json=body) as response:
                verify_status(response.status_code)
                async for event in parse_sse(response.aiter_lines()):
                    yield event
    except (asyncio.TimeoutError, httpx.TimeoutException):
        raise HTTPException(504,"MODEL_TIMEOUT") from None
    except httpx.HTTPError:
        raise HTTPException(502,"DEEPSEEK_NETWORK") from None
    except (ValueError,KeyError,IndexError,TypeError,AttributeError):
        raise HTTPException(502,"MODEL_RESPONSE_UNAVAILABLE") from None

