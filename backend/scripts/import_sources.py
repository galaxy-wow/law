"""Load a local JSON array. Never fetch documents or promote drafts automatically."""

import argparse, json
from pathlib import Path
from app.retrieval.lawq_adapter import Source, store

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("--db", type=Path, required=True)
    args = parser.parse_args()
    rows = [
        Source.model_validate(x)
        for x in json.loads(args.source.read_text(encoding="utf8"))
    ]
    store(args.db, rows)
    print("imported", len(rows), "reviewed", sum(s.review == "reviewed" for s in rows))
