package com.echobar.app

data class LangOption(
    val id: String,
    val label: String,
    val speechTag: String?,
    val bingCode: String,
    val googleCode: String,
    val acousticHint: String = "",
)

object Languages {
    val SOURCE_OPTIONS =
        listOf(
            LangOption(
                id = "auto",
                label = "自动检测",
                speechTag = null,
                bingCode = "auto-detect",
                googleCode = "auto",
                acousticHint =
                    "Auto-detect the spoken language accurately, including code-switching.",
            ),
            LangOption(
                id = "es",
                label = "西班牙语 (Español)",
                speechTag = "es-ES",
                bingCode = "es",
                googleCode = "es",
                acousticHint =
                    "Expect Spanish/Latin American accents, dropped 's', fast linking, and implied subjects.",
            ),
            LangOption(
                id = "en",
                label = "英语 (English)",
                speechTag = "en-US",
                bingCode = "en",
                googleCode = "en",
                acousticHint =
                    "Expect contractions, connected speech (gonna/wanna), phrasal verbs, and idioms across US/UK/AU accents.",
            ),
            LangOption(
                id = "ja",
                label = "日语 (日本語)",
                speechTag = "ja-JP",
                bingCode = "ja",
                googleCode = "ja",
                acousticHint =
                    "Respect honorific vs casual tone, restore omitted subjects from context, handle contractions (-chau/-teru) and katakana loanwords.",
            ),
            LangOption(
                id = "ko",
                label = "韩语 (한국어)",
                speechTag = "ko-KR",
                bingCode = "ko",
                googleCode = "ko",
                acousticHint =
                    "Respect polite vs banmal tone, sound assimilation, omitted subjects, and conversational endings.",
            ),
            LangOption(
                id = "zh-CN",
                label = "中文 (普通话)",
                speechTag = "zh-CN",
                bingCode = "zh-Hans",
                googleCode = "zh-CN",
                acousticHint =
                    "Disambiguate homophones using context and preserve idioms and natural phrasing.",
            ),
            LangOption(
                id = "yue",
                label = "粤语 (粵語)",
                speechTag = "yue-Hant-HK",
                bingCode = "yue",
                googleCode = "yue",
                acousticHint =
                    "Recognize colloquial Cantonese expressions and map their natural meaning accurately.",
            ),
            LangOption(
                id = "fr",
                label = "法语 (Français)",
                speechTag = "fr-FR",
                bingCode = "fr",
                googleCode = "fr",
                acousticHint =
                    "Expect liaisons, elisions, fast rhythm, and colloquial omission of 'ne'.",
            ),
            LangOption(
                id = "de",
                label = "德语 (Deutsch)",
                speechTag = "de-DE",
                bingCode = "de",
                googleCode = "de",
                acousticHint =
                    "Parse compound nouns and separable verbs at clause endings before reordering into the target language.",
            ),
            LangOption(
                id = "pt",
                label = "葡萄牙语 (Português)",
                speechTag = "pt-BR",
                bingCode = "pt",
                googleCode = "pt",
                acousticHint =
                    "Expect Brazilian/European Portuguese vowel reduction and colloquial contractions.",
            ),
            LangOption(
                id = "it",
                label = "意大利语 (Italiano)",
                speechTag = "it-IT",
                bingCode = "it",
                googleCode = "it",
                acousticHint = "Expect fast melodic phrasing, elisions, and implied subjects.",
            ),
            LangOption(
                id = "ru",
                label = "俄语 (Русский)",
                speechTag = "ru-RU",
                bingCode = "ru",
                googleCode = "ru",
                acousticHint = "Preserve case/emphasis nuances and colloquial elliptical phrasing.",
            ),
        )

    val TARGET_OPTIONS =
        listOf(
            LangOption("zh-CN", "简体中文", "zh-CN", "zh-Hans", "zh-CN"),
            LangOption("zh-TW", "繁体中文", "zh-TW", "zh-Hant", "zh-TW"),
            LangOption("en", "英语 (English)", "en-US", "en", "en"),
            LangOption("es", "西班牙语 (Español)", "es-ES", "es", "es"),
            LangOption("ja", "日语 (日本語)", "ja-JP", "ja", "ja"),
            LangOption("ko", "韩语 (한국어)", "ko-KR", "ko", "ko"),
            LangOption("fr", "法语 (Français)", "fr-FR", "fr", "fr"),
            LangOption("de", "德语 (Deutsch)", "de-DE", "de", "de"),
        )

    fun sourceById(id: String): LangOption =
        SOURCE_OPTIONS.firstOrNull { it.id == id } ?: SOURCE_OPTIONS[1]

    fun targetById(id: String): LangOption =
        TARGET_OPTIONS.firstOrNull { it.id == id } ?: TARGET_OPTIONS[0]
}
