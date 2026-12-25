package com.minglu.assistant.upgrade

// Mirror the server filter before the consent dialog. The original stays in the local case.
private val masks = listOf(
    Regex("""(?<!\d)\d{6}[ -]?\d{8}[ -]?\d{3}[0-9Xx](?!\d)""") to "[证件号码]",
    Regex("""(?<!\d)(?:\+?86[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?!\d)""") to "[手机号]",
    Regex("""(?<!\d)(?:\d[ -]?){14,18}\d(?!\d)""") to "[长号码]",
    Regex("""(?:详细地址|住址|居住地|家庭地址|收货地址|现住址|住在|地址)\s*[：:]?\s*[^，。；\n]{4,100}""") to "[地址]",
    Regex("""[\u4e00-\u9fff]{2,12}(?:路|街|巷|小区)\s*[0-9一二三四五六七八九十百零-]+(?:号|栋|幢)[^，。；\n]{0,36}""") to "[地址]"
)

internal fun forCloud(value: String) = masks.fold(value) { text, (pattern, label) ->
    pattern.replace(text, label)
}
