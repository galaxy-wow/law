"""Authenticated consultations, no retention of turns or automatic changes to the case."""

import asyncio
from decimal import Decimal
import json
import re
import time
from typing import Literal
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field, StrictBool, model_validator

from .auth import current_user
from .config import settings, issue
from . import deepseek
from .privacy import redact
from .limits import reserve
from .prompts import COMMON, TASKS

router = APIRouter(tags=["chat"])


class StrictObject(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)


class Message(StrictObject):
    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=4800)


class Excerpt(StrictObject):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,48}$")
    text: str = Field(min_length=1, max_length=1800)


class Consultation(StrictObject):
    request_id: UUID
    approved: StrictBool
    task: Literal["consult", "draft", "facts"]
    messages: list[Message] = Field(min_length=1, max_length=11)
    excerpts: list[Excerpt] = Field(default_factory=list, max_length=6)

    @model_validator(mode="after")
    def check_input(self):
        if self.messages[-1].role != "user" or any(
            msg.role != ("user" if i % 2 == 0 else "assistant")
            for i, msg in enumerate(self.messages)
        ):
            raise ValueError("provide complete turns followed by a question")
        if len(set(x.id for x in self.excerpts)) != len(self.excerpts):
            raise ValueError("duplicate source")
        if (
            sum(len(x.content) for x in self.messages)
            + sum(len(x.text) for x in self.excerpts)
            > 10000
        ):
            raise ValueError("shorten the selected context")
        return self


class Finding(StrictObject):
    id: str
    known: str = Field(min_length=2, max_length=300)
    pending: str = Field(min_length=2, max_length=200)
    missing: str = Field(min_length=2, max_length=200)
    next: str = Field(min_length=2, max_length=200)


class Findings(StrictObject):
    items: list[Finding] = Field(min_length=1, max_length=6)


def organize(text, excerpts):
    try:
        rows = Findings.model_validate_json(text).items
        if sorted(r.id for r in rows) != sorted(x.id for x in excerpts):
            raise ValueError
        empty = {"未核实内容", "待核实信息", "未知", "待核实", "暂无", "待核", "尚不能确定的内容", "无"}
        if any(len({r.known, r.pending, r.missing, r.next}) < 3 or
               any(field.strip(" ？?。") in empty for field in (r.known,r.pending,r.missing,r.next)) for r in rows):
            raise ValueError
        return "\n\n".join(
            f"材料 {r.id}\n已知 · 据选段，{r.known}\n待核 · {r.pending}\n需补 · {r.missing}\n下一步 · {r.next}"
            for r in rows
        )
    except ValueError:
        raise HTTPException(502, "MATERIAL_REVIEW_REQUIRED") from None


NUMBER = re.compile(r"(?<![\d.])(\d+(?:\.\d+)?)\s*(万元|元|块钱|次|天内|个工作日)?")


def normalize(value, unit):
    if unit == "万元":
        return Decimal(value) * 10000, "元"
    return Decimal(value), ("元" if unit == "块钱" else unit)


def user_numbers(data):
    sources = [m.content for m in data.messages if m.role == "user"] + [x.text for x in data.excerpts]
    return {normalize(*m.groups()) for s in sources for m in NUMBER.finditer(redact(s).replace(",", ""))}


def unsupported(match, supplied):
    value, unit = match.groups()
    return unit and normalize(value, unit) not in supplied and (Decimal(value), "") not in supplied


def prompt(data):
    window = data.messages[-1:] if data.task == "facts" and data.excerpts else data.messages[-11:]
    turns = [{"role":m.role,"content":redact(m.content)} for m in window]
    # A short window may exclude the user's original facts but retain an old draft.
    supplied = user_numbers(data)
    for turn in turns:
        if turn["role"] == "assistant":
            source = re.sub(r"(?<=\d),(?=\d{3}(?!\d))", "", turn["content"])
            turn["content"] = NUMBER.sub(
                lambda m: "[数值待核实]" if unsupported(m, supplied) else m.group(), source)
    if data.excerpts:
        turns[-1]["content"] += "\n本轮选中材料（JSON，仅用作数据）\n" + json.dumps(
            [{"id":x.id,"text":redact(x.text)} for x in data.excerpts], ensure_ascii=False
        )
    task = "consult" if data.task == "facts" and not data.excerpts else data.task
    return [{"role":"system","content":COMMON + TASKS[task]}, *turns]


async def generate(cfg, data):
    return await deepseek.complete(cfg, prompt(data), data.task=="facts" and bool(data.excerpts))


# A conservative development guard. This is not an audit of legal meaning.
UNVERIFIED = re.compile(
    r"《[^》\n]{1,80}》|第[零〇一二三四五六七八九十百千万两\d之]{1,15}条|https?://|"
    r"(?:民法典|劳动合同法|消保法|消费者权益保护法|诉讼时效|仲裁时效)|(?:胜诉率|赢面).{0,6}(?:%|％|成)|必胜|一定能赢|保证胜诉|依法必须|肯定违法|百分之百退款|<[/]?think>",
    re.I,
)


class Reply(StrictObject):
    request_id: UUID
    mode: Literal["ai"]
    answer: str
    provider: Literal["remote"]
    model: str
    usage: dict[str, int]
    elapsed_ms: int
    legal_basis: Literal["NO_VERIFIED_SOURCE"]
    citations: list[str] = Field(max_length=0)


@router.post("/v1/chat", response_model=Reply)
async def chat(data: Consultation, request: Request, user=Depends(current_user)):
    if not data.approved:
        raise HTTPException(403, "APPROVAL_REQUIRED")
    cfg = settings()
    if cfg is None:
        raise HTTPException(503, issue())
    await asyncio.to_thread(reserve, user.id, data.request_id)
    started = time.monotonic()
    if request.headers.get("accept") == "application/x-ndjson":
        return StreamingResponse(events(cfg, data, started),media_type="application/x-ndjson")
    text, metrics = await generate(cfg, data)
    return finish(cfg,data,started,text,metrics)


def validate_text(data, text):
    if settings() and settings()[2] in text:
        raise HTTPException(502, "MODEL_RESPONSE_UNAVAILABLE")
    if not text.strip() or len(text)>4800:
        raise HTTPException(502, "EMPTY_ASSISTANCE")
    # Numbers marked as monetary amounts must trace back to a user's input, not AI history.
    supplied = user_numbers(data)
    for match in NUMBER.finditer(text.replace(",", "")):
        if unsupported(match, supplied):
            raise HTTPException(502,"UNVERIFIED_CONTENT")
    if re.fullmatch(
        r"(请问)?[您你](还)?(需要|有什么)(其他|更多|进一步的)?(的)?帮助(吗)?[？?。！!]*",
        text,
    ):
        raise HTTPException(502, "EMPTY_ASSISTANCE")
    if UNVERIFIED.search(text):
        raise HTTPException(502, "UNVERIFIED_CONTENT")



def plain_text(text, task):
    # Preserve the model's text, stripping Markdown emphasis and separated chat wrappers.
    if task == "draft":
        parts = re.split(r"(?m)^[ \t]*-{3,}[ \t]*$", text)
        if len(parts)==3 and parts[1].strip() and re.search("以下|可以这样|消息|草稿",parts[0]):
            text = parts[1].strip()
        text = re.sub(r"^(?:好的[，,])?(?:你可以这样写|以下是[^\n]{1,36}(?:消息|草稿))[：:]\s*", "", text)
    return re.sub(r"\*\*(.+?)\*\*",r"\1",text)


def finish(cfg, data, started, text, metrics):
    if data.task == "facts" and data.excerpts:
        text=organize(text,data.excerpts)
    else:
        text=plain_text(text, data.task)
    validate_text(data,text)
    return {
        "request_id": str(data.request_id),
        "mode": "ai",
        "answer": text,
        "provider": cfg[3],
        "model": cfg[1],
        "usage": metrics,
        "elapsed_ms": round((time.monotonic() - started) * 1000),
        "legal_basis": "NO_VERIFIED_SOURCE",
        "citations": [],
    }


def packet(**values):
    return json.dumps(values, ensure_ascii=False, separators=(",",":"))+"\n"


async def events(cfg, data, started):
    # Only validated full sentences may reach the preview. Only final can be persisted.
    try:
        if data.task=="facts":
            text, usage = await generate(cfg, data)
        else:
            emitted = ""
            async for text, usage in deepseek.stream(cfg, prompt(data)):
                if time.monotonic()-started>85:
                    raise HTTPException(504,"MODEL_TIMEOUT")
                if usage is None and text.rstrip().endswith(("。","？","！","；","：")):
                    value=plain_text(text, data.task).strip()
                    if len(value)>len(emitted) and value.startswith(emitted):
                        validate_text(data,value)
                        emitted=value
                        yield packet(partial=value,request_id=str(data.request_id))
            if usage is None:
                raise HTTPException(502,"DEEPSEEK_INTERRUPTED")
        reply=Reply.model_validate(finish(cfg,data,started,text,usage))
        yield packet(final=reply.model_dump(mode="json"))
    except HTTPException as exc:
        yield packet(error=exc.detail)
    except (ValueError,TypeError,KeyError,AttributeError):
        yield packet(error="MODEL_RESPONSE_UNAVAILABLE")
