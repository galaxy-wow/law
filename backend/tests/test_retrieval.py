from datetime import date
import pytest
from app.retrieval.lawq_adapter import (
    cn2num,
    _tokenize,
    _expand,
    _phrase_bonus,
    search,
    Scope,
    locate,
    validate,
    Source,
    store,
    load,
)


def test_terms():
    assert cn2num("四百九十六") == cn2num("496") == 496
    assert cn2num("零") == 0 and cn2num("第七") is None
    assert "预付" in _expand(_tokenize("退健身卡"), "退健身卡")
    assert _phrase_bonus("预付式消费", "发生预付式消费") > 0
    assert _phrase_bonus("预付", "预付") == 0


def test_quote():
    assert locate("ＡＢ， １２", "xxAB,12yy") == (2, 7)
    assert locate("付款退款", "付款不等于退款") is None
    assert locate("   ", "任意") is None
    assert locate("请补记录", "已收📄，请补记录") == (4, 8)


def fixture(**changes):
    data = dict(
        source_id="sample",
        title="模拟预付条例",
        issuer="测试",
        document_no="试字1",
        kind="司法解释",
        article="第四百九十六条",
        clause="全文",
        quote="健身卡预付服务可以退费，但有例外。",
        scope="CN",
        published="2024-12-01",
        valid_from="2025-01-01",
        valid_to=None,
        checked_at="2026-01-01",
        review="reviewed",
        review_record="pytest 合成，仅在隔离库测试",
        version="v1",
        official_url="https://www.court.gov.cn/zixun/xiangqing/459321.html",
    )
    return Source(**(data | changes))


def test_filters(tmp_path):
    path = tmp_path / "test.db"
    good = fixture()
    rows = [
        good,
        fixture(version="old", valid_to="2025-01-02"),
        fixture(version="new", valid_from="2028-01-01"),
        fixture(version="sh", scope="CN-SH"),
        fixture(version="demo", review="demo"),
    ]
    store(path, rows)
    scope = Scope("CN-BJ", date(2026, 1, 1))
    for q in ["模拟预付条例第四百九十六条", "第 496 条", "退健身卡"]:
        assert search(q, scope, load(path)) == [good]
    assert search("第497条", scope, rows) == []
    assert search(
        "第496条之一第二款", scope, [fixture(article="第496条之一", clause="第二款")]
    )
    assert not search("第496条之一第二款", scope, rows)
    assert not search("退健身卡", Scope("", date.today()), rows)
    assert validate(good, good.article, good.quote)
    assert not validate(good, "第四百九十五条", good.quote)
    assert not validate(good, good.article, "健身卡预付服务可以退费")
    with pytest.raises(ValueError):
        fixture(official_url="https://example.org/")
    with pytest.raises(ValueError):
        fixture(valid_from=None)
    with pytest.raises(ValueError):
        fixture(review_record="")
