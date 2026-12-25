"""Read only the synthetic instrumented-test PDF/TXT pair."""

import re
import unicodedata
from pathlib import Path
from pypdf import PdfReader

root = Path(__file__).resolve().parents[2] / "docs" / "results"
pdf = root / "consultation.pdf"
txt = root / "consultation.txt"
reader = PdfReader(pdf)
assert len(reader.pages) == 1
assert not list(reader.attachments)
page = reader.pages[0]
assert not page.images
assert not reader.get_fields()


def flat(s):
    # Skia maps the glyph for 见 to its CJK radical U+2EC5 in this system font.
    return re.sub(r"\s", "", unicodedata.normalize("NFKC", s).replace("⻅", "见"))


body = page.extract_text()
raw = txt.read_text(encoding="utf8")
assert flat(body) == flat(raw) and "核实退费条件" in flat(body)
for s in [pdf.name, txt.name, body, raw, str(reader.metadata)]:
    assert not any(
        word in flat(s) for word in ("DEMO_PRIVATE_7F2", "3600", "3,600", "M04")
    )
print(
    "PASS - 1 page, normalized Chinese PDF and UTF-8 text match, no excluded fields, images, forms or attachments."
)
print(reader.metadata)
