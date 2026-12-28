package com.echobar.app

import android.util.LruCache
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern
import org.json.JSONArray

data class TranslateResult(val text: String, val providerUsed: String)

/** Key-free dual translator (Bing + Google) with LRU cache and automatic fallback. */
object Translator {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val health = Health()
    private val cache = LruCache<String, String>(250)

    private data class BingAuth(
        val host: String,
        val ig: String,
        val iid: String,
        val key: String,
        val token: String,
        val fetchedAt: Long,
    )

    @Volatile private var bingAuth: BingAuth? = null
    private val bingLock = Any()

    private val igPattern = Pattern.compile("IG:\"([0-9A-F]{32})\"")
    private val iidPattern = Pattern.compile("data-iid=\"([^\"]+)\"")
    private val abusePattern =
        Pattern.compile(
            "params_AbusePreventionHelper\\s*=\\s*\\[\\s*(\\d+),\\s*\"([^\"]+)\",\\s*(\\d+)\\]"
        )

    fun translate(
        rawText: String,
        sourceLang: LangOption,
        targetLang: LangOption,
        preferredProvider: String,
    ): TranslateResult? {
        val text = rawText.trim()
        if (text.isEmpty()) return null
        if (sourceLang.id != "auto" && sourceLang.id == targetLang.id) {
            return TranslateResult(text, "passthrough")
        }

        val order =
            if (preferredProvider == AppPrefs.PROVIDER_GOOGLE) {
                listOf(AppPrefs.PROVIDER_GOOGLE, AppPrefs.PROVIDER_BING)
            } else {
                listOf(AppPrefs.PROVIDER_BING, AppPrefs.PROVIDER_GOOGLE)
            }

        for (p in health.order(order[0], order[1], android.os.SystemClock.elapsedRealtime())) {
            val cacheKey = "$p|${sourceLang.id}|${targetLang.id}|$text"
            cache.get(cacheKey)?.let {
                return TranslateResult(it, p)
            }

            Metrics.requests.incrementAndGet()
            val start = android.os.SystemClock.elapsedRealtime()
            val translated =
                try {
                    if (p == AppPrefs.PROVIDER_BING) {
                        translateBing(text, sourceLang.bingCode, targetLang.bingCode)
                    } else {
                        translateGoogle(text, sourceLang.googleCode, targetLang.googleCode)
                    }
                } catch (_: Exception) {
                    if (p == AppPrefs.PROVIDER_BING) {
                        synchronized(bingLock) { bingAuth = null }
                    }
                    null
                }

            val end = android.os.SystemClock.elapsedRealtime()
            health.record(p, end - start, !translated.isNullOrBlank(), end)
            if (!translated.isNullOrBlank()) {
                val polished = GeminiAudioTranslator.cleanupSubtitle(translated)
                if (polished.isNotEmpty()) {
                    cache.put(cacheKey, polished)
                    return TranslateResult(polished, p)
                }
            }
        }
        return null
    }

    private fun translateGoogle(text: String, from: String, to: String): String? {
        val encoded = URLEncoder.encode(text, "UTF-8")
        val url =
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$from&tl=$to&dt=t&q=$encoded"
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 3200
                setRequestProperty("User-Agent", UA)
            }
        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONArray(body)
            val segs = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until segs.length()) {
                val seg = segs.optJSONArray(i) ?: continue
                sb.append(seg.optString(0, ""))
            }
            sb.toString().trim().ifEmpty { null }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchBingAuth(): BingAuth? {
        val hosts = listOf("https://cn.bing.com", "https://www.bing.com")
        for (host in hosts) {
            val conn =
                (URL("$host/translator").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 2000
                    readTimeout = 3200
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", UA)
                }
            try {
                if (conn.responseCode !in 200..299) continue
                val html = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val igM = igPattern.matcher(html)
                val iidM = iidPattern.matcher(html)
                val abM = abusePattern.matcher(html)
                if (igM.find() && iidM.find() && abM.find()) {
                    return BingAuth(
                        host = host,
                        ig = igM.group(1) ?: continue,
                        iid = iidM.group(1) ?: continue,
                        key = abM.group(1) ?: continue,
                        token = abM.group(2) ?: continue,
                        fetchedAt = System.currentTimeMillis(),
                    )
                }
            } catch (_: Exception) {
                // Try next Bing host.
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun getOrRefreshBingAuth(): BingAuth? =
        synchronized(bingLock) {
            val cur = bingAuth
            if (cur != null && System.currentTimeMillis() - cur.fetchedAt < 45 * 60_000L) {
                return cur
            }
            val fresh = fetchBingAuth()
            bingAuth = fresh
            fresh
        }

    private fun translateBing(text: String, from: String, to: String): String? {
        val auth = getOrRefreshBingAuth() ?: return null
        if (text.length > 950) return null
        val clipped = text
        val endpoint =
            "${auth.host}/ttranslatev3?isVertical=1&IG=${auth.ig}&IID=${URLEncoder.encode(auth.iid, "UTF-8")}"
        val payload =
            listOf(
                    "text" to clipped,
                    "fromLang" to from,
                    "to" to to,
                    "token" to auth.token,
                    "key" to auth.key,
                )
                .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

        val conn =
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 2000
                readTimeout = 3200
                setRequestProperty("User-Agent", UA)
                setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8",
                )
                setRequestProperty("Origin", auth.host)
                setRequestProperty("Referer", "${auth.host}/translator")
            }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(body)
            val first = arr.optJSONObject(0) ?: return null
            val translations = first.optJSONArray("translations") ?: return null
            val item = translations.optJSONObject(0) ?: return null
            item.optString("text", "").trim().ifEmpty { null }
        } finally {
            conn.disconnect()
        }
    }
}
