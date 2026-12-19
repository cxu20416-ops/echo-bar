package com.echobar.app

data class LangOption(
    val id: String,
    val label: String,
    val speechTag: String?,
    val bingCode: String,
    val googleCode: String
)

object Languages {
    val SOURCE_OPTIONS = listOf(
        LangOption("auto", "自动检测（按系统默认）", null, "auto-detect", "auto"),
        LangOption("en", "英语 (English)", "en-US", "en", "en"),
        LangOption("ja", "日语 (日本語)", "ja-JP", "ja", "ja"),
        LangOption("ko", "韩语 (한국어)", "ko-KR", "ko", "ko"),
        LangOption("zh-CN", "中文 (普通话)", "zh-CN", "zh-Hans", "zh-CN"),
        LangOption("fr", "法语 (Français)", "fr-FR", "fr", "fr"),
        LangOption("de", "德语 (Deutsch)", "de-DE", "de", "de"),
        LangOption("es", "西班牙语 (Español)", "es-ES", "es", "es"),
        LangOption("ru", "俄语 (Русский)", "ru-RU", "ru", "ru")
    )

    val TARGET_OPTIONS = listOf(
        LangOption("zh-CN", "简体中文", "zh-CN", "zh-Hans", "zh-CN"),
        LangOption("es", "西班牙语 (Español)", "es-ES", "es", "es"),
        LangOption("en", "英语 (English)", "en-US", "en", "en"),
        LangOption("ja", "日语 (日本語)", "ja-JP", "ja", "ja"),
        LangOption("ko", "韩语 (한국어)", "ko-KR", "ko", "ko"),
        LangOption("zh-TW", "繁体中文", "zh-TW", "zh-Hant", "zh-TW")
    )

    fun sourceById(id: String): LangOption =
        SOURCE_OPTIONS.firstOrNull { it.id == id } ?: SOURCE_OPTIONS[1]

    fun targetById(id: String): LangOption =
        TARGET_OPTIONS.firstOrNull { it.id == id } ?: TARGET_OPTIONS[0]
}
