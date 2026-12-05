package ru.ventusceleri.pary

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Anonymous daily "I'm in use" ping for the coverage summary (server/stats).
 * Sends a random install id (UUID made here, not tied to the person or device), the active group id,
 * the platform and the app version — at most once a day. App and widget share the prefs.
 */
object Stats {
    /** Yandex Cloud function URL; empty turns the ping off. */
    private const val ENDPOINT = "https://functions.yandexcloud.net/d4efmrvvs6u24bcjqnhn"
    /** Filters stray traffic on the server; not a secret. */
    private const val KEY = "pary-stats-v1"
    private const val PREFS = "pary"

    suspend fun pingIfNeeded(ctx: Context, group: Int?) = withContext(Dispatchers.IO) {
        if (ENDPOINT.isEmpty() || group == null) return@withContext
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = Schedule.today().toString()
        if (p.getString("statsLastPingDay", null) == today) return@withContext
        val install = p.getString("installId", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("installId", it).apply()
        }
        runCatching {
            val body = JSONObject().put("i", install).put("g", group).put("p", "android")
                .put("v", BuildConfigCompat.versionName(ctx)).toString().toByteArray()
            val c = URL(ENDPOINT).openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.connectTimeout = 10_000
                c.readTimeout = 10_000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("X-Pary-Key", KEY)
                c.outputStream.use { it.write(body) }
                if (c.responseCode in 200..299) p.edit().putString("statsLastPingDay", today).apply()
            } finally {
                c.disconnect()
            }
        }
    }
}
