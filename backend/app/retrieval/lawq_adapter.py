"""LawQ (MIT, Copyright (c) 2026 thu-lawyer) adapted helpers.
LexRAG quote normalization (Apache-2.0), modified to retain offsets.
See licenses/R01.txt, R09.txt and docs/UPSTREAM_USAGE.md.
"""

from dataclasses import dataclass
from datetime import date
from pathlib import Path
from typing import Literal
from urllib.parse import urlparse
import re
import sqlite3
import unicodedata
import jieba
from rank_bm25 import BM25Okapi
from pydantic import BaseModel, ConfigDict, model_validator

CN_DIGITS = {
    "零": 0,
    "〇": 0,
    "一": 1,
    "二": 2,
    "两": 2,
    "三": 3,
    "四": 4,
    "五": 5,
    "六": 6,
    "七": 7,
    "八": 8,
    "九": 9,
}
CN_UNITS = {"十": 10, "百": 100, "千": 1000, "万": 10000}


def cn2num(s: str) -> int | None:
    s = s.strip()
    if s.isdigit():
        return int(s)
    total, num = 0, 0
    for ch in s:
        if ch in CN_DIGITS:
            num = CN_DIGITS[ch]
        elif ch in CN_UNITS:
            if num == 0:
                num = 1
            if CN_UNITS[ch] == 10000:
                total = (total + num) * 10000
            else:
                total += num * CN_UNITS[ch]
            num = 0
        else:
            return None
    return total + num


SYNONYMS = {
    "健身卡": ["健身", "预付", "预付款", "预付式消费"],
    "退卡": ["预付款", "返还"],
    "退费": ["退款", "返还"],
    "工资": ["劳动报酬"],
    "租房": ["租赁", "押金"],
    "法援": ["法律援助"],
    "民诉法": ["民事诉讼法"],
}
STOPWORDS = set("的了是在和与请问我你")


def _expand(tokens: list[str], question: str) -> list[str]:
    out = list(tokens)
    for key, extra in SYNONYMS.items():
        if key in question:
            out.extend(extra)
    return out


def _tokenize(q: str) -> list[str]:
    return [t for t in jieba.lcut(q) if t.strip() and t not in STOPWORDS]


def _phrase_bonus(question_core: str, text: str) -> float:
    """查询去标点后，与条文连续共现的最长子串（≥4字）占比 → 短语级相关性。"""
    best = 0
    n = len(question_core)
    for i in range(n):
        for j in range(n, i + 3, -1):  # 子串长度 ≥4
            if j - i > best and question_core[i:j] in text:
                best = j - i
    return min(best, 12) / 12


_CJK_PUNCT = str.maketrans(
    {
        "，": ",",
        "。": ".",
        "；": ";",
        "：": ":",
        "！": "!",
        "？": "?",
        "（": "(",
        "）": ")",
        "【": "[",
        "】": "]",
        "《": "<",
        "》": ">",
        "、": ",",
        "“": '"',
        "”": '"',
        "‘": "'",
        "’": "'",
        "—": "-",
        "－": "-",
        "～": "~",
        "﹏": "_",
        "　": " ",
    }
)


def normalized(s):
    chars, positions = [], []
    for i, c in enumerate(s):
        for value in unicodedata.normalize("NFKC", c).translate(_CJK_PUNCT):
            if not value.isspace():
                chars.append(value)
                positions.append(i)
    return "".join(chars), positions


def locate(quote, body):
    q, _ = normalized(quote)
    text, indices = normalized(body)
    pos = text.find(q)
    if not q or pos < 0:
        return None
    return indices[pos], indices[pos + len(q) - 1] + 1


def validate(source, article, quote):
    # Only display the entire reviewed unit, including exceptions.
    return (
        source.article == article
        and locate(quote, source.quote) is not None
        and normalized(quote)[0] == normalized(source.quote)[0]
    )


class Source(BaseModel):
    model_config = ConfigDict(
        extra="forbid", str_strip_whitespace=True, str_min_length=1
    )
    source_id: str
    title: str
    issuer: str
    document_no: str
    kind: Literal["法律", "司法解释", "行政法规", "地区规则", "办事指南"]
    article: str
    clause: str
    quote: str
    official_url: str
    scope: str
    published: date
    valid_from: date
    valid_to: date | None
    checked_at: date
    version: str
    review: Literal["draft", "reviewed", "retired", "demo"]
    review_record: str

    @model_validator(mode="after")
    def check_metadata(self):
        u = urlparse(self.official_url)
        if (
            u.scheme != "https"
            or not (u.hostname or "").endswith((".gov.cn", ".court.gov.cn"))
            or u.username
        ):
            raise ValueError("official URL required")
        if (
            self.valid_from < self.published
            or self.valid_to
            and self.valid_to < self.valid_from
            or self.checked_at < self.published
        ):
            raise ValueError("invalid date interval")
        if not re.fullmatch("CN(?:-[A-Z0-9]+)?", self.scope):
            raise ValueError("invalid region")
        return self


@dataclass
class Scope:
    region: str
    as_of: date


def store(path, rows):
    with sqlite3.connect(path) as conn:
        conn.execute(
            "CREATE TABLE IF NOT EXISTS sources (id TEXT, version TEXT, scope TEXT, kind TEXT, body TEXT, PRIMARY KEY(id,version,scope))"
        )
        conn.executemany(
            "INSERT OR REPLACE INTO sources VALUES(?,?,?,?,?)",
            [
                (r.source_id, r.version, r.scope, r.kind, r.model_dump_json())
                for r in rows
            ],
        )
        conn.execute("PRAGMA user_version=1")
    conn.close()


def load(path):
    if not Path(path).is_file():
        return []
    with sqlite3.connect(path) as db:
        rows = [
            Source.model_validate_json(row[0])
            for row in db.execute("SELECT body FROM sources")
        ]
    db.close()
    return rows


def eligible(s, scope):
    return (
        s.review == "reviewed"
        and scope.region.startswith("CN")
        and s.scope in ("CN", scope.region)
        and s.valid_from <= scope.as_of
        and (not s.valid_to or scope.as_of <= s.valid_to)
    )


def key(s):
    s = re.sub(r"\s", "", s)
    return re.sub("[〇零一二三四五六七八九十百千万两]+", lambda m: str(cn2num(m[0])), s)


def search(query, scope, rows):
    allowed = [r for r in rows if eligible(r, scope)]
    if not allowed:
        return []
    direct = re.search(
        r"第\d+条(?:之\d+)?(?:第\d+款)?(?:第[（(]?\d+[）)]?项)?", key(query)
    )
    if direct:
        name = key(query)[: direct.start()].strip("《》")
        name = {"民诉法": "民事诉讼法", "民法典": "民法典"}.get(name, name)
        return [
            s
            for s in allowed
            if (not name or name in key(s.title))
            and direct[0] in (key(s.article), key(s.article + s.clause))
        ]
    texts = [r.title + " " + r.quote for r in allowed]
    terms = [t for t in _expand(_tokenize(query), query) if len(t) > 1]
    if not terms:
        return []
    scores = BM25Okapi([_tokenize(t) for t in texts]).get_scores(terms)
    hits = []
    for row, txt, score in zip(allowed, texts, scores):
        overlap = {t for t in terms if t in txt}
        if overlap:
            hits.append((score + len(overlap) + _phrase_bonus(query[:80], txt), row))
    return [r for _, r in sorted(hits, key=lambda x: -x[0])]
