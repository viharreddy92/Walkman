package com.example.walkman.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Walkman's own preferences, kept in SharedPreferences.
 *
 * The names and defaults follow the desktop reference (`tmp/ytm-rs`) settings
 * that can actually be wired on Android: playback, content and song-info
 * behaviour. Desktop-only settings (tray, window material, mini player, mouse
 * hotkeys, Stream Deck, etc.) are intentionally not here.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Called on the writing thread after any preference changes. */
    fun addListener(listener: () -> Unit) { listeners.add(listener) }

    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    private fun notifyChanged() { listeners.forEach { it() } }

    private fun bool(key: String, def: Boolean) = prefs.getBoolean(key, def)
    private fun putBool(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        notifyChanged()
    }

    private fun putFloat(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
        notifyChanged()
    }

    private fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
        notifyChanged()
    }

    // -- Playback ------------------------------------------------------------

    /** Keep playing similar songs (song radio) when the queue ends. ytm-rs: `autoplay`. */
    var autoplay: Boolean
        get() = bool(KEY_AUTOPLAY, true)
        set(value) = putBool(KEY_AUTOPLAY, value)

    /**
     * Prefer the higher-bitrate Opus stream (itag 251) over AAC (itag 140).
     * ytm-rs: `high_quality`.
     */
    var highQualityAudio: Boolean
        get() = bool(KEY_HIGH_QUALITY, true)
        set(value) = putBool(KEY_HIGH_QUALITY, value)

    /** Skip silences in the audio stream. ytm-rs: `skip_silence`. */
    var skipSilence: Boolean
        get() = bool(KEY_SKIP_SILENCE, false)
        set(value) = putBool(KEY_SKIP_SILENCE, value)

    /** Keep the Now Playing screen on while music plays. ytm-rs: `keep_screen_on`. */
    var keepScreenOn: Boolean
        get() = bool(KEY_KEEP_SCREEN_ON, false)
        set(value) = putBool(KEY_KEEP_SCREEN_ON, value)

    /** Playback speed multiplier (1.0 = normal). ytm-rs: `tempo`. */
    var playbackSpeed: Float
        get() = prefs.getFloat(KEY_SPEED, 1.0f)
        set(value) = putFloat(KEY_SPEED, value)

    /** Keep the pitch while the speed changes. ytm-rs: `keep_pitch`. */
    var keepPitch: Boolean
        get() = bool(KEY_KEEP_PITCH, true)
        set(value) = putBool(KEY_KEEP_PITCH, value)

    // -- Content --------------------------------------------------------------

    /** Leave songs marked explicit out of lists, search and the queue. ytm-rs: `hide_explicit`. */
    var hideExplicit: Boolean
        get() = bool(KEY_HIDE_EXPLICIT, false)
        set(value) = putBool(KEY_HIDE_EXPLICIT, value)

    // -- Lyrics ---------------------------------------------------------------

    /** Try LRCLib's timed lyrics before YouTube Music's plain text. */
    var preferSyncedLyrics: Boolean
        get() = bool(KEY_PREFER_SYNCED, true)
        set(value) = putBool(KEY_PREFER_SYNCED, value)

    // -- Song info (the language/country YouTube Music answers in) -------------

    /** ytm-rs: `song_info_language` (`hl`). */
    var songLanguage: String
        get() = prefs.getString(KEY_LANG, "en")?.takeIf { it.isNotBlank() } ?: "en"
        set(value) = putString(KEY_LANG, value)

    /** ytm-rs: `song_info_country` (`gl`). */
    var songCountry: String
        get() = prefs.getString(KEY_COUNTRY, "US")?.takeIf { it.isNotBlank() } ?: "US"
        set(value) = putString(KEY_COUNTRY, value)

    // -- Downloads --------------------------------------------------------------

    /** Prefer Opus (.webm) over AAC (.m4a) when downloading. */
    var preferOpusDownloads: Boolean
        get() = bool(KEY_OPUS_DOWNLOADS, true)
        set(value) = putBool(KEY_OPUS_DOWNLOADS, value)

    // -- Storage: songs kept on disk as you play them --------------------------

    /**
     * Keep played songs on disk, so playing one again doesn't download it again.
     * ytm-rs: `audio_cache` (Settings › Storage › Keep played songs on disk).
     */
    var audioCache: Boolean
        get() = bool(KEY_AUDIO_CACHE, true)
        set(value) = putBool(KEY_AUDIO_CACHE, value)

    /** How many played songs are kept. ytm-rs caps by GB (`audio_cache_gb`); Walkman caps by count. */
    var audioCacheSongs: Int
        get() = prefs.getInt(KEY_AUDIO_CACHE_SONGS, AudioCache.MAX_SONGS)
        set(value) = prefs.edit().putInt(KEY_AUDIO_CACHE_SONGS, value).apply().also { notifyChanged() }

    companion object {
        private const val PREFS = "walkman-settings"

        // Keys keep the desktop reference's names where one exists.
        const val KEY_AUTOPLAY = "autoplay"
        const val KEY_HIGH_QUALITY = "high_quality"
        const val KEY_SKIP_SILENCE = "skip_silence"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_SPEED = "tempo"
        const val KEY_KEEP_PITCH = "keep_pitch"
        const val KEY_HIDE_EXPLICIT = "hide_explicit"
        const val KEY_PREFER_SYNCED = "prefer_synced_lyrics"
        const val KEY_LANG = "song_info_language"
        const val KEY_COUNTRY = "song_info_country"
        const val KEY_OPUS_DOWNLOADS = "opus_downloads"
        const val KEY_AUDIO_CACHE = "audio_cache"
        const val KEY_AUDIO_CACHE_SONGS = "audio_cache_songs"

        val SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

        /** How many played songs the cache may keep: 25, 50, 100 (default), 200 or 500. */
        val CACHE_SONG_CHOICES = listOf(25, 50, 100, 200, 500)

        /** Language/country names for the Song info picker (code, label). */
        val LANGUAGES = listOf(
            "en" to "English",
            "hi" to "Hindi",
            "es" to "Spanish",
            "pt" to "Portuguese",
            "fr" to "French",
            "de" to "German",
            "it" to "Italian",
            "ja" to "Japanese",
            "ko" to "Korean",
            "ru" to "Russian",
            "zh" to "Chinese",
            "ar" to "Arabic",
            "id" to "Indonesian",
            "tr" to "Turkish",
            "nl" to "Dutch",
            "pl" to "Polish",
            "sv" to "Swedish",
            "vi" to "Vietnamese",
            "th" to "Thai",
            "uk" to "Ukrainian"
        )

        val COUNTRIES = listOf(
            "US" to "United States",
            "IN" to "India",
            "GB" to "United Kingdom",
            "CA" to "Canada",
            "AU" to "Australia",
            "DE" to "Germany",
            "FR" to "France",
            "ES" to "Spain",
            "BR" to "Brazil",
            "MX" to "Mexico",
            "IT" to "Italy",
            "JP" to "Japan",
            "KR" to "South Korea",
            "ID" to "Indonesia",
            "NL" to "Netherlands",
            "PL" to "Poland",
            "RU" to "Russia",
            "TR" to "Turkey",
            "SE" to "Sweden",
            "ZA" to "South Africa"
        )
    }
}
