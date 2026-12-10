package com.sloth.carwidget

import android.content.Context
import android.net.Network
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Minimal Home Assistant REST client. */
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

    /**
     * All requested entities in ONE round trip (via HA's template API); entities that don't
     * exist are simply missing from the map. Falls back to one GET per entity in parallel.
     */
    fun getStates(ids: Collection<String>): Map<String, EntityState> {
        val wanted = ids.filter { it.isNotBlank() }.distinct()
        if (wanted.isEmpty()) return emptyMap()
        return try {
            val idList = org.json.JSONArray(wanted).toString()
            val tpl = BULK_TEMPLATE.replace("__IDS__", idList)
            val text = request("POST", "/api/template", JSONObject().put("template", tpl).toString())
            val json = JSONObject(text)
            json.keys().asSequence().associateWith { id ->
                val o = json.getJSONObject(id)
                val attrs = o.optJSONObject("a") ?: JSONObject()
                EntityState(
                    state = o.optString("s"),
                    unit = attrs.optString("unit_of_measurement", ""),
                    name = id,
                    attrs = attrs,
                    lastChanged = o.optString("lc"),
                )
            }
        } catch (e: java.io.IOException) {
            throw e // network problem: per-entity fallback would only be slower
        } catch (e: Exception) {
            // Template API refused (e.g. non-admin token): one GET per entity, in parallel.
            val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
            try {
                wanted.map { id -> id to pool.submit<EntityState?> { runCatching { getState(id) }.getOrNull() } }
                    .mapNotNull { (id, f) -> f.get(30, TimeUnit.SECONDS)?.let { id to it } }
                    .toMap()
                    .also { if (it.isEmpty()) throw e }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    /**
     * On Wi-Fi with [useMobileData]: send over Wi-Fi AND mobile data at the same time, first
     * answer wins. Everything we send (reads, lock, unlock, door on) is safe to send twice.
     */
    private fun request(method: String, path: String, body: String?): String {
        val ctx = context
        if (ctx == null || !useMobileData || !CellNet.onWifi(ctx)) {
            via = "default"
            return single(null, method, path, body)
        }
        val results = LinkedBlockingQueue<Pair<String, Result<String>>>()
        thread(isDaemon = true) {
            results.put("Wi-Fi" to runCatching { single(null, method, path, body) })
        }
        thread(isDaemon = true) {
            results.put("mobile" to runCatching {
                val net = CellNet.get(ctx) ?: throw java.io.IOException("no mobile data")
                single(net, method, path, body)
            })
        }
        var error: Throwable? = null
        repeat(2) {
            val (name, r) = results.poll(35, TimeUnit.SECONDS) ?: return@repeat
            r.onSuccess { via = name; return it }
            val e = r.exceptionOrNull()
            // Prefer an answer from HA (bad token, unknown entity) over a network error.
            if (error == null || (error is java.io.IOException && e !is java.io.IOException)) error = e
        }
        throw error ?: java.io.IOException("timed out")
    }

    private fun single(
        network: Network?, method: String, path: String, body: String?, connectMs: Int = 6_000,
    ): String {
        val url = URL(baseUrl + path)
        val conn = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectMs
            conn.readTimeout = 12_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                // HA's own error text, e.g. the integration's reason a lock call failed.
                val detail = runCatching {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }
                        ?.let { t -> runCatching { JSONObject(t).optString("message") }.getOrDefault(t) }
                        ?.trim()?.take(80)
                }.getOrNull().orEmpty()
                throw HaError(
                    when (code) {
                        401 -> "HA: bad token"
                        404 -> "HA: entity not found"
                        else -> if (detail.isNotEmpty()) "HA: $detail" else "HA: HTTP $code"
                    }
                )
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Renders {entity_id: {s: state, a: {few attrs}, lc: last_changed}} as JSON. */
        private val BULK_TEMPLATE = """
            {%- set keys = ["unit_of_measurement","latitude","longitude","entity_picture","distance","duration"] -%}
            {%- set ns = namespace(out={}) -%}
            {%- for e in __IDS__ -%}{%- set s = states[e] -%}{%- if s -%}
              {%- set a = namespace(d={}) -%}
              {%- for k in keys -%}{%- if s.attributes[k] is defined -%}
                {%- set a.d = dict(a.d, **{k: s.attributes[k]}) -%}
              {%- endif -%}{%- endfor -%}
              {%- set t = (s.attributes.trips or [none])[0] if s.attributes.trips is defined else none -%}
              {%- if t -%}
                {%- set a.d = dict(a.d, trips=[{"id": t.id|string, "end_ts": t.end_ts|string, "end": t.end,
                    "stats": t.stats, "scores": {"global": t.scores.global if t.scores else none}}]) -%}
              {%- endif -%}
              {%- set ns.out = dict(ns.out, **{e: {"s": s.state, "a": a.d, "lc": s.last_changed.isoformat()}}) -%}
            {%- endif -%}{%- endfor -%}
            {{- ns.out | tojson -}}
        """.trimIndent()
    }
}

/** Home Assistant answered and refused the request (as opposed to a network problem). */
class HaError(message: String) : RuntimeException(message)
