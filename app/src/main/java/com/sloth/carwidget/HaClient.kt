package com.sloth.carwidget

import android.content.Context
import android.net.Network
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal Home Assistant REST client.
 *
 * With [context] + [useMobileData], requests go over mobile data even while the phone is on
 * Wi-Fi (bad home Wi-Fi far from the router); Wi-Fi is only used if mobile data is unavailable.
 */
class HaClient(
    private val baseUrl: String,
    private val token: String,
    private val context: Context? = null,
    private val useMobileData: Boolean = false,
) {

    /** Which network the last request actually went over ("mobile" / "Wi-Fi" / "default"). */
    @Volatile var via = ""
        private set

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
        if (ctx == null || !useMobileData || !CellNet.onWifi(ctx)) {
            via = "default"
            return single(null, method, path, body)
        }
        // On Wi-Fi: go over mobile data; fall back to Wi-Fi quickly if it isn't there or fails.
        val net = CellNet.get(ctx)
        if (net != null) {
            try {
                return single(net, method, path, body, connectMs = 5_000).also { via = "mobile" }
            } catch (e: java.io.IOException) {
                CellNet.markUnavailable()
            }
        }
        via = "Wi-Fi"
        return single(null, method, path, body)
    }

    private fun single(
        network: Network?, method: String, path: String, body: String?, connectMs: Int = 8_000,
    ): String {
        val url = URL(baseUrl + path)
        val conn = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectMs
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
}
