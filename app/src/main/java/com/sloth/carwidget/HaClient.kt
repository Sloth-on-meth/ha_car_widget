package com.sloth.carwidget

import android.content.Context
import android.net.Network
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Minimal Home Assistant REST client.
 *
 * With [context] + [useMobileData], while on Wi-Fi every request gets a short head start on
 * Wi-Fi and is then also sent over mobile data; the first answer wins. All calls we make
 * (read state, lock, unlock, door turn_on) are safe to send twice.
 */
class HaClient(
    private val baseUrl: String,
    private val token: String,
    private val context: Context? = null,
    private val useMobileData: Boolean = false,
) {

    data class EntityState(
        val state: String,
        val unit: String,
        val name: String,
        val attrs: JSONObject = JSONObject(),
        val lastChanged: String = "",
    )

    fun getState(entityId: String): EntityState {
        val json = JSONObject(request("GET", "/api/states/$entityId", null))
        val attrs = json.optJSONObject("attributes") ?: JSONObject()
        return EntityState(
            state = json.optString("state"),
            unit = attrs.optString("unit_of_measurement", ""),
            name = attrs.optString("friendly_name", entityId),
            attrs = attrs,
            lastChanged = json.optString("last_changed"),
        )
    }

    fun callService(domain: String, service: String, entityId: String) {
        request("POST", "/api/services/$domain/$service", JSONObject().put("entity_id", entityId).toString())
    }

    /** Downloads an image; relative URLs (/api/...) go to HA with the token. */
    fun downloadBytes(url: String): ByteArray {
        val full = if (url.startsWith("http")) url else baseUrl + url
        val conn = URL(full).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            if (!url.startsWith("http") || full.startsWith(baseUrl)) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            if (conn.responseCode !in 200..299) throw RuntimeException("image HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun request(method: String, path: String, body: String?): String {
        val ctx = context
        if (ctx == null || !useMobileData || !CellNet.onWifi(ctx)) return single(null, method, path, body)

        val results = LinkedBlockingQueue<Result<String>>()
        thread { results.put(runCatching { single(null, method, path, body) }) }

        // Wi-Fi gets a head start, unless mobile data recently had to rescue us.
        val headStart = if (System.currentTimeMillis() < CellNet.preferUntil) 0L else HEAD_START_MS
        val first = if (headStart > 0) results.poll(headStart, TimeUnit.MILLISECONDS) else null
        if (first?.isSuccess == true) return first.getOrThrow()

        thread {
            results.put(runCatching {
                val net = CellNet.get(ctx) ?: throw RuntimeException("No mobile data")
                single(net, method, path, body).also {
                    CellNet.preferUntil = System.currentTimeMillis() + 60_000
                }
            })
        }
        var lastError = first?.exceptionOrNull()
        repeat(if (first == null) 2 else 1) {
            val r = results.poll(40, TimeUnit.SECONDS) ?: return@repeat
            if (r.isSuccess) return r.getOrThrow()
            lastError = r.exceptionOrNull()
        }
        throw lastError ?: RuntimeException("HA: timed out")
    }

    private fun single(network: Network?, method: String, path: String, body: String?): String {
        val url = URL(baseUrl + path)
        val conn = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 8_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw RuntimeException(
                    when (code) {
                        401 -> "HA: bad token"
                        404 -> "HA: entity not found"
                        else -> "HA: HTTP $code"
                    }
                )
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val HEAD_START_MS = 1_500L
    }
}
