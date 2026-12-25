"""Atomic reservations, shared across workers. No question, answer or bearer token is stored."""
import os
import sqlite3
import time
from contextlib import closing

from fastapi import HTTPException
from .config import path


def reserve(owner, request_id):
    now = int(time.time())
    batch = os.getenv("MINGLU_TEST_BATCH", "")
    with closing(sqlite3.connect(path("MINGLU_AUTH_DB", "minglu-auth.sqlite3"), timeout=4)) as db:
        with db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("""CREATE TABLE IF NOT EXISTS ai_usage (
                owner TEXT NOT NULL, request_id TEXT NOT NULL, created INTEGER NOT NULL,
                batch TEXT NOT NULL, PRIMARY KEY(owner, request_id))""")
            db.execute("DELETE FROM ai_usage WHERE created < ? AND batch=''", (now-86400,))
            if db.execute("SELECT 1 FROM ai_usage WHERE owner=? AND request_id=?",
                          (str(owner), str(request_id))).fetchone():
                raise HTTPException(409, "DUPLICATE_REQUEST")
            count, personal = db.execute("SELECT COUNT(*), COALESCE(SUM(owner=?),0) FROM ai_usage WHERE created>?",
                                         (str(owner), now-60)).fetchone()
            if count >= 30 or personal >= 8:
                raise HTTPException(429, "MINGLU_RATE_LIMIT")
            if batch and db.execute("SELECT COUNT(*) FROM ai_usage WHERE batch=?", (batch,)).fetchone()[0] >= 10:
                raise HTTPException(429, "TEST_BUDGET_EXHAUSTED")
            db.execute("INSERT INTO ai_usage VALUES (?,?,?,?)",(str(owner), str(request_id), now, batch))

