package com.example.walkman.data

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

/**
 * The signed-in Google session for music.youtube.com requests: the cookies the
 * sign-in WebView captured, plus the anonymous visitor cache.
 *
 * Prototype storage (plain SharedPreferences). Treat the cookie value like a
 * password; it is never logged.
 */
class SessionStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("walkman-session", Context.MODE_PRIVATE)

    /**
     * Raw `Cookie:` header value for youtube.com, or null when signed out.
     *
     * Normalized on both read and write: one value per cookie name, first one
     * wins. The sign-in WebView joins cookies read from music.youtube.com,
     * www.youtube.com and accounts.google.com, which repeats names with
     * different values (e.g. `HSID`, `SSID`, `SIDCC`); YouTube answers such a
     * header as signed out.
     */
    var cookie: String?
        get() = prefs.getString(KEY_COOKIE, null)?.takeIf { it.isNotBlank() }?.let(::dedupeCookieHeader)
        set(value) {
            val clean = value?.takeIf { it.isNotBlank() }?.let(::dedupeCookieHeader)
            prefs.edit().apply {
                if (clean == null) remove(KEY_COOKIE) else putString(KEY_COOKIE, clean)
            }.apply()
        }

    /** Which browser account slot the session belongs to (0-based). */
    var authUser: Int
        get() = prefs.getInt(KEY_AUTH_USER, 0)
        set(value) { prefs.edit().putInt(KEY_AUTH_USER, value).apply() }

    val signedIn: Boolean get() = cookie != null && hasAuthCookie(cookie!!)

    fun signOut() {
        prefs.edit().remove(KEY_COOKIE).apply()
    }

    fun cookieValue(name: String): String? {
        val header = cookie ?: return null
        for (part in header.split(';')) {
            val kv = part.trim()
            if (kv.startsWith("$name=")) return kv.substring(name.length + 1)
        }
        return null
    }

    fun hasAuthCookie(header: String): Boolean =
        listOf("SAPISID", "__Secure-1PAPISID").any { name ->
            header.split(';').any { it.trim().startsWith("$name=") && it.trim().substringAfter('=').isNotBlank() }
        }

    /**
     * `SAPISIDHASH` authorization for [origin], as the web clients send it:
     * scheme, space, epoch, underscore, SHA-1 of "epoch sid origin".
     */
    fun authorization(origin: String): String? {
        val ts = System.currentTimeMillis() / 1000
        val schemes = listOf(
            "SAPISIDHASH" to "SAPISID",
            "SAPISID1PHASH" to "__Secure-1PAPISID",
            "SAPISID3PHASH" to "__Secure-3PAPISID"
        )
        val parts = schemes.mapNotNull { (scheme, cookieName) ->
            val sid = cookieValue(cookieName)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val hash = sha1Hex("$ts $sid $origin")
            "$scheme ${ts}_$hash"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    // -- anonymous visitor identity (client version + visitor id) -------------

    var webVersion: String?
        get() = prefs.getString(KEY_VERSION, null)
        set(value) { prefs.edit().putString(KEY_VERSION, value).apply() }

    var visitorData: String?
        get() = prefs.getString(KEY_VISITOR, null)
        set(value) { prefs.edit().putString(KEY_VISITOR, value).apply() }

    var webReadAtMs: Long
        get() = prefs.getLong(KEY_WEB_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_WEB_AT, value).apply() }

    companion object {
        private const val KEY_COOKIE = "cookie"
        private const val KEY_AUTH_USER = "auth_user"
        private const val KEY_VERSION = "web_version"
        private const val KEY_VISITOR = "visitor_data"
        private const val KEY_WEB_AT = "web_read_at"

        fun sha1Hex(input: String): String =
            MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /**
         * One `name=value` per cookie name, in first-seen order, joined with `; `.
         * The first value for a name is kept, so cookies read for music.youtube.com
         * (listed first by the sign-in screen) win over the other domains' copies.
         */
        fun dedupeCookieHeader(header: String): String {
            val seen = HashSet<String>()
            val out = ArrayList<String>()
            for (raw in header.split(';')) {
                val pair = raw.trim()
                if (pair.isEmpty()) continue
                val name = pair.substringBefore('=').trim()
                if (name.isEmpty()) continue
                if (!seen.add(name)) continue
                out += pair
            }
            return out.joinToString("; ")
        }
    }
}
