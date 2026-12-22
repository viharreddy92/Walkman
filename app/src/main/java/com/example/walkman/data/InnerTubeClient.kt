package com.example.walkman.data

import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class ApiException(val status: Int, message: String) : IOException("HTTP $status: $message")

/**
 * YouTube Music's InnerTube API (`WEB_REMIX` client), the way music.youtube.com
 * calls it: anonymous visitor identity scraped from the site, signed-in requests
 * when a session cookie exists. Blocking calls; run them off the main thread.
 */
class InnerTubeClient(
    private val store: SessionStore,
    private val settings: SettingsStore? = null,
    val http: OkHttpClient = defaultClient()
) {
    data class WebIdentity(val version: String, val visitorData: String)

    private var cachedIdentity: WebIdentity? = null

    val signedIn: Boolean get() = store.signedIn

    fun visitorData(): String {
        ensureIdentity()
        return cachedIdentity?.visitorData.orEmpty()
    }

    /** Client version + visitor id, re-read from music.youtube.com when stale. */
    fun ensureIdentity(forceFresh: Boolean = false): WebIdentity {
        val now = System.currentTimeMillis()
        val stale = forceFresh || store.webReadAtMs == 0L ||
            now - store.webReadAtMs > REFRESH_MS || store.visitorData.isNullOrBlank()
        if (stale) {
            try {
                val fresh = readWeb()
                store.webVersion = fresh.version
                store.visitorData = fresh.visitorData
                store.webReadAtMs = System.currentTimeMillis()
                cachedIdentity = fresh
                return fresh
            } catch (e: Exception) {
                Log.w(TAG, "could not read music.youtube.com: ${e.message}")
                if (store.webReadAtMs == 0L && cachedIdentity == null) {
                    cachedIdentity = WebIdentity(FALLBACK_VERSION, store.visitorData ?: "")
                }
            }
        }
        if (cachedIdentity == null) {
            cachedIdentity = WebIdentity(store.webVersion ?: FALLBACK_VERSION, store.visitorData ?: "")
        }
        return cachedIdentity!!
    }

    private fun readWeb(): WebIdentity {
        val req = Request.Builder()
            .url(ORIGIN)
            .header("User-Agent", WEB_UA)
            .header("Cookie", CONSENT_COOKIE)
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException(resp.code, "music.youtube.com page")
            val cookieVisitor = resp.headers.values("Set-Cookie").firstNotNullOfOrNull { line ->
                if (!line.startsWith("__Secure-YEC=")) return@firstNotNullOfOrNull null
                line.substringAfter('=').substringBefore(';').takeIf { it.isNotEmpty() }
            }
            val html = resp.body.string()
            val visitor = cookieVisitor
                ?: between(html, "\"VISITOR_DATA\":\"", "\"")
                ?: throw IOException("no visitor data on the page")
            val version = between(html, "\"INNERTUBE_CLIENT_VERSION\":\"", "\"")
                ?: between(html, "\"INNERTUBE_CONTEXT_CLIENT_VERSION\":\"", "\"")
                ?: FALLBACK_VERSION
            return WebIdentity(version, visitor)
        }
    }

    /**
     * POST to `/youtubei/v1/[endpoint]`. [auth] uses the signed-in session when
     * one exists. Refused/throttled answers retry a few times with backoff.
     */
    fun call(endpoint: String, body: JsonObject, auth: Boolean = true): JsonObject {
        val useAuth = auth && store.signedIn
        var last: Exception? = null
        val waits = if (useAuth) longArrayOf(700, 2000, 4000) else longArrayOf(500, 1500, 3000)
        for ((attempt, wait) in waits.withIndex()) {
            if (attempt > 0) {
                Thread.sleep(wait + (System.currentTimeMillis() % 300))
            }
            try {
                val fresh = attempt == waits.lastIndex && !useAuth
                return callOnce(endpoint, body, useAuth, fresh)
            } catch (e: ApiException) {
                last = e
                if (!e.retryable()) throw e
            } catch (e: IOException) {
                last = e
            }
        }
        throw last ?: IOException("request failed")
    }

    private fun ApiException.retryable(): Boolean =
        status == 400 || status == 403 || status == 502 || status == 503 || status == 504

    private fun callOnce(endpoint: String, body: JsonObject, useAuth: Boolean, fresh: Boolean): JsonObject {
        val web = ensureIdentity(fresh)
        val payload = JsonParser.parseString(body.toString()).asJsonObject
        // The transport owns the context, as the web client sends it.
        val tz = TimeZone.getDefault()
        val offsetMin = tz.getOffset(System.currentTimeMillis()) / 60000
        val client = JsonObject()
        client.addProperty("clientName", "WEB_REMIX")
        client.addProperty("clientVersion", web.version)
        client.addProperty("platform", "DESKTOP")
        client.addProperty("originalUrl", ORIGIN)
        client.addProperty("visitorData", web.visitorData)
        // Song info language/country: what YouTube Music answers in (ytm-rs does the same).
        client.addProperty("hl", settings?.songLanguage ?: "en")
        client.addProperty("gl", settings?.songCountry ?: "US")
        client.addProperty("timeZone", tz.id)
        client.addProperty("utcOffsetMinutes", offsetMin)
        val requestObj = JsonObject(); requestObj.addProperty("useSsl", true)
        val user = JsonObject(); user.addProperty("lockedSafetyMode", false)
        val context = JsonObject()
        context.add("client", client); context.add("request", requestObj); context.add("user", user)
        payload.add("context", context)

        val builder = Request.Builder()
            .url("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", WEB_UA)
            .header("Origin", ORIGIN)
            .header("X-Origin", ORIGIN)
            .header("Referer", ORIGIN)
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", web.version)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
        if (web.visitorData.isNotEmpty()) builder.header("X-Goog-Visitor-Id", web.visitorData)
        if (useAuth) {
            builder.header("Cookie", store.cookie ?: "")
            store.authorization(ORIGIN)?.let { builder.header("Authorization", it) }
            builder.header("X-Goog-AuthUser", store.authUser.toString())
        } else {
            builder.header("Cookie", CONSENT_COOKIE)
        }
        http.newCall(builder.build()).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                val msg = runCatching {
                    JsonParser.parseString(text).asJsonObject
                        .getAsJsonObject("error")?.get("message")?.asString
                }.getOrNull() ?: ""
                throw ApiException(resp.code, msg)
            }
            return JsonParser.parseString(text).asJsonObject
        }
    }

    companion object {
        private const val TAG = "InnerTube"
        const val ORIGIN = "https://music.youtube.com"
        const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        const val FALLBACK_VERSION = "1.20261213.16.00"
        private const val CONSENT_COOKIE = "SOCS=CAISAiAD"
        private val REFRESH_MS = TimeUnit.HOURS.toMillis(24)
        private val JSON_MEDIA = "application/json".toMediaType()

        fun between(s: String, start: String, end: String): String? {
            val i = s.indexOf(start)
            if (i < 0) return null
            val from = i + start.length
            val j = s.indexOf(end, from)
            if (j < 0) return null
            return s.substring(from, j)
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
