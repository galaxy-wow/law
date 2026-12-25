import re

# Keep money and case facts, mask high-risk identifiers including common separators.
PATTERNS = (
    (r"(?<!\d)\d{6}[ -]?\d{8}[ -]?\d{3}[0-9Xx](?!\d)", "[证件号码]"),
    (r"(?<!\d)(?:\+?86[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?!\d)", "[手机号]"),
    (r"(?<!\d)(?:\d[ -]?){14,18}\d(?!\d)", "[长号码]"),
    (r"(?:详细地址|住址|居住地|家庭地址|收货地址|现住址|住在|地址)\s*[：:]?\s*[^，。；\n]{4,100}", "[地址]"),
    (r"[\u4e00-\u9fff]{2,12}(?:路|街|巷|小区)\s*[0-9一二三四五六七八九十百零-]+(?:号|栋|幢)[^，。；\n]{0,36}", "[地址]"),
)


def redact(value):
    for pattern, label in PATTERNS:
        value = re.sub(pattern, label, value)
    return value

