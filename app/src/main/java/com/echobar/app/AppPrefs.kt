package com.echobar.app

import android.content.Context

object AppPrefs {
    private const val PREF = "echobar_prefs"

    const val ENGINE_FREE_SYSTEM = "free_system"
    const val ENGINE_GEMINI = "gemini"

    const val SOURCE_INTERNAL = "internal"
    const val SOURCE_MIC = "mic"

    const val PROVIDER_BING = "bing"
    const val PROVIDER_GOOGLE = "google"

    const val MODE_SUBTITLE = "subtitle"
    const val MODE_DANMAKU = "danmaku"

    const val SIZE_SMALL = 0
    const val SIZE_MEDIUM = 1
    const val SIZE_LARGE = 2

    const val STYLE_NATURAL = "natural"
    const val STYLE_CINEMA = "cinema"
    const val STYLE_FORMAL = "formal"

    const val FONT_NORMAL = 0
    const val FONT_BOLD = 1
    const val FONT_ITALIC = 2

    val SUBTITLE_COLOR_PRESETS = listOf(
        "#FFFFFF" to "纯白",
        "#FFE066" to "暖黄",
        "#7AC7FF" to "冰蓝",
        "#86EFAC" to "薄荷",
        "#F9A8D4" to "柔粉",
        "#FDBA74" to "琥珀"
    )

    val GEMINI_MODELS = listOf(
        "gemini-flash-lite-latest",
        "gemini-flash-latest",
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite"
    )

    private fun sp(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun engineMode(context: Context): String = sp(context).getString("engine_mode", ENGINE_FREE_SYSTEM) ?: ENGINE_FREE_SYSTEM
    fun setEngineMode(context: Context, v: String) = sp(context).edit().putString("engine_mode", v).apply()

    fun geminiApiKey(context: Context): String = sp(context).getString("gemini_api_key", "") ?: ""
    fun setGeminiApiKey(context: Context, v: String) = sp(context).edit().putString("gemini_api_key", v.trim()).apply()

    fun geminiModel(context: Context): String = sp(context).getString("gemini_model", GEMINI_MODELS[0]) ?: GEMINI_MODELS[0]
    fun setGeminiModel(context: Context, v: String) = sp(context).edit().putString("gemini_model", v).apply()

    fun cachedGeminiModels(context: Context): List<String> {
        val raw = sp(context).getString("gemini_cached_models", null)
        val parsed = raw?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return if (parsed.isNotEmpty()) parsed else GEMINI_MODELS
    }

    fun setCachedGeminiModels(context: Context, models: List<String>) {
        if (models.isEmpty()) return
        sp(context).edit().putString("gemini_cached_models", models.joinToString(",")).apply()
    }

    fun sourceLang(context: Context): String = sp(context).getString("source_lang", "es") ?: "es"
    fun setSourceLang(context: Context, v: String) = sp(context).edit().putString("source_lang", v).apply()

    fun targetLang(context: Context): String = sp(context).getString("target_lang", "zh-CN") ?: "zh-CN"
    fun setTargetLang(context: Context, v: String) = sp(context).edit().putString("target_lang", v).apply()

    fun audioSource(context: Context): String = sp(context).getString("audio_source", SOURCE_MIC) ?: SOURCE_MIC
    fun setAudioSource(context: Context, v: String) = sp(context).edit().putString("audio_source", v).apply()

    fun provider(context: Context): String = sp(context).getString("provider", PROVIDER_BING) ?: PROVIDER_BING
    fun setProvider(context: Context, v: String) = sp(context).edit().putString("provider", v).apply()

    fun displayMode(context: Context): String = sp(context).getString("display_mode", MODE_SUBTITLE) ?: MODE_SUBTITLE
    fun setDisplayMode(context: Context, v: String) = sp(context).edit().putString("display_mode", v).apply()

    fun fontSize(context: Context): Int = sp(context).getInt("font_size", SIZE_MEDIUM)
    fun setFontSize(context: Context, v: Int) {
        sp(context).edit().putInt("font_size", v).apply()
        val spVal = when (v) {
            SIZE_SMALL -> 14
            SIZE_LARGE -> 20
            else -> 16
        }
        setFontSizeSp(context, spVal)
    }

    fun fontSizeSp(context: Context): Int = sp(context).getInt("font_size_sp", 16).coerceIn(12, 28)
    fun setFontSizeSp(context: Context, v: Int) = sp(context).edit().putInt("font_size_sp", v.coerceIn(12, 28)).apply()

    fun fontStyle(context: Context): Int = sp(context).getInt("font_style", FONT_BOLD)
    fun setFontStyle(context: Context, v: Int) = sp(context).edit().putInt("font_style", v).apply()

    fun textColorHex(context: Context): String = sp(context).getString("text_color_hex", "#FFFFFF") ?: "#FFFFFF"
    fun setTextColorHex(context: Context, v: String) = sp(context).edit().putString("text_color_hex", v).apply()

    fun bgOpacityPct(context: Context): Int = sp(context).getInt("bg_opacity_pct", 76).coerceIn(0, 95)
    fun setBgOpacityPct(context: Context, v: Int) = sp(context).edit().putInt("bg_opacity_pct", v.coerceIn(0, 95)).apply()

    fun historyLayers(context: Context): Int = sp(context).getInt("history_layers", 2).coerceIn(1, 5)
    fun setHistoryLayers(context: Context, v: Int) = sp(context).edit().putInt("history_layers", v.coerceIn(1, 5)).apply()

    fun liveDraftEnabled(context: Context): Boolean = sp(context).getBoolean("live_draft_enabled", true)
    fun setLiveDraftEnabled(context: Context, v: Boolean) = sp(context).edit().putBoolean("live_draft_enabled", v).apply()

    fun overlayLocked(context: Context): Boolean = sp(context).getBoolean("overlay_locked", false)
    fun setOverlayLocked(context: Context, v: Boolean) = sp(context).edit().putBoolean("overlay_locked", v).apply()

    fun showOriginal(context: Context): Boolean = sp(context).getBoolean("show_original", true)
    fun setShowOriginal(context: Context, v: Boolean) = sp(context).edit().putBoolean("show_original", v).apply()

    fun translateStyle(context: Context): String = sp(context).getString("translate_style", STYLE_NATURAL) ?: STYLE_NATURAL
    fun setTranslateStyle(context: Context, v: String) = sp(context).edit().putString("translate_style", v).apply()
}
