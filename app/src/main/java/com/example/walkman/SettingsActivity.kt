package com.example.walkman

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.walkman.data.AppServices
import com.example.walkman.data.SettingsStore
import com.example.walkman.databinding.ActivitySettingsBinding
import com.example.walkman.databinding.ViewSettingChoiceBinding
import com.example.walkman.databinding.ViewSettingSectionBinding
import com.example.walkman.databinding.ViewSettingToggleBinding

/**
 * Walkman Settings.
 *
 * Ported from `tmp/ytm-rs`'s `ui/pages.rs::SettingsTab` (18 categories in
 * 4 groups), keeping only the categories whose settings can actually be wired
 * on Android:
 *
 * - Account: sign in / sign out (WebView sign-in, as ytm-rs opens a sign-in window)
 * - Playback: autoplay, playback speed, keep pitch, skip silence, keep screen on
 * - Sound: high quality audio (Opus vs AAC)
 * - Content: hide explicit songs
 * - Lyrics: prefer timed lyrics
 * - Downloads: prefer Opus downloads
 * - Song info: language and country (`hl`/`gl`)
 * - About: version and attribution
 *
 * See `docs/PORTING.md` for the full list of ytm-rs settings and why the
 * rest (Themes, Mini player, App icon, Connections, Discord, Shortcuts,
 * Updates, Window, Proxy...) are desktop-only or not yet wired.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(this)
        settings = AppServices.settings
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        build()
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun section(title: String) {
        val b = ViewSettingSectionBinding.inflate(layoutInflater, binding.settingsContainer, false)
        b.sectionTitle.text = title
        binding.settingsContainer.addView(b.root)
    }

    private fun toggle(
        title: String,
        desc: String?,
        value: () -> Boolean,
        onChange: (Boolean) -> Unit
    ) {
        val b = ViewSettingToggleBinding.inflate(layoutInflater, binding.settingsContainer, false)
        b.settingTitle.text = title
        if (desc.isNullOrEmpty()) {
            b.settingDesc.visibility = android.view.View.GONE
        } else {
            b.settingDesc.text = desc
        }
        b.settingSwitch.isChecked = value()
        val apply = { on: Boolean ->
            onChange(on)
            b.settingSwitch.isChecked = value()
        }
        b.settingSwitch.setOnCheckedChangeListener { _, isChecked -> apply(isChecked) }
        b.root.setOnClickListener { b.settingSwitch.toggle() }
        binding.settingsContainer.addView(b.root)
    }

    private fun choice(
        title: String,
        desc: String?,
        current: () -> String,
        onPick: () -> Unit
    ) {
        val b = ViewSettingChoiceBinding.inflate(layoutInflater, binding.settingsContainer, false)
        b.settingTitle.text = title
        if (desc.isNullOrEmpty()) {
            b.settingDesc.visibility = android.view.View.GONE
        } else {
            b.settingDesc.text = desc
        }
        b.settingValue.text = current()
        b.root.setOnClickListener { onPick() }
        binding.settingsContainer.addView(b.root)
    }

    private fun pickFrom(
        title: String,
        labels: List<String>,
        selectedIndex: Int,
        onPick: (Int) -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selectedIndex) { dialog, which ->
                onPick(which)
                dialog.dismiss()
                build()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun build() {
        binding.settingsContainer.removeAllViews()

        // -- Account ----------------------------------------------------------
        section(getString(R.string.settings_account))
        val signedIn = AppServices.repository.signedIn
        val accountRow = ViewSettingChoiceBinding.inflate(
            layoutInflater, binding.settingsContainer, false
        )
        accountRow.settingTitle.text =
            getString(if (signedIn) R.string.settings_signed_in else R.string.settings_signed_out)
        accountRow.settingDesc.text =
            if (signedIn) "Your feed, library and likes come from this account."
            else "Sign in to get your feed, library and likes."
        accountRow.settingValue.text =
            getString(if (signedIn) R.string.settings_sign_out else R.string.settings_sign_in_with_google)
        accountRow.root.setOnClickListener {
            if (signedIn) {
                AppServices.store.signOut()
                build()
            } else {
                startActivity(Intent(this, LoginActivity::class.java))
            }
        }
        binding.settingsContainer.addView(accountRow.root)

        // -- Playback ---------------------------------------------------------
        section(getString(R.string.settings_playback))
        toggle(
            getString(R.string.settings_autoplay),
            getString(R.string.settings_autoplay_desc),
            { settings.autoplay },
            { settings.autoplay = it }
        )
        choice(
            getString(R.string.settings_speed),
            getString(R.string.settings_speed_desc),
            { speedLabel(settings.playbackSpeed) },
            {
                val speeds = SettingsStore.SPEEDS
                val idx = speeds.indexOfFirst { kotlin.math.abs(it - settings.playbackSpeed) < 0.001f }
                    .coerceAtLeast(0)
                pickFrom(
                    getString(R.string.settings_speed),
                    speeds.map { speedLabel(it) },
                    idx
                ) { which ->
                    settings.playbackSpeed = speeds[which]
                }
            }
        )
        toggle(
            getString(R.string.settings_keep_pitch),
            getString(R.string.settings_keep_pitch_desc),
            { settings.keepPitch },
            { settings.keepPitch = it }
        )
        toggle(
            getString(R.string.settings_skip_silence),
            getString(R.string.settings_skip_silence_desc),
            { settings.skipSilence },
            { settings.skipSilence = it }
        )
        toggle(
            getString(R.string.settings_keep_screen_on),
            getString(R.string.settings_keep_screen_on_desc),
            { settings.keepScreenOn },
            { settings.keepScreenOn = it }
        )

        // -- Sound ---------------------------------------------------------------
        section(getString(R.string.settings_sound))
        toggle(
            getString(R.string.settings_high_quality),
            getString(R.string.settings_high_quality_desc),
            { settings.highQualityAudio },
            { settings.highQualityAudio = it }
        )

        // -- Content ------------------------------------------------------------
        section(getString(R.string.settings_content))
        toggle(
            getString(R.string.settings_hide_explicit),
            getString(R.string.settings_hide_explicit_desc),
            { settings.hideExplicit },
            { settings.hideExplicit = it }
        )

        // -- Lyrics --------------------------------------------------------------
        section(getString(R.string.settings_lyrics))
        toggle(
            getString(R.string.settings_prefer_synced),
            getString(R.string.settings_prefer_synced_desc),
            { settings.preferSyncedLyrics },
            { settings.preferSyncedLyrics = it }
        )

        // -- Downloads -----------------------------------------------------------
        section(getString(R.string.settings_downloads))
        toggle(
            getString(R.string.settings_prefer_opus),
            getString(R.string.settings_prefer_opus_desc),
            { settings.preferOpusDownloads },
            { settings.preferOpusDownloads = it }
        )

        // -- Song info -----------------------------------------------------------
        section(getString(R.string.settings_song_info))
        choice(
            getString(R.string.settings_song_language),
            getString(R.string.settings_song_language_desc),
            { SettingsStore.LANGUAGES.firstOrNull { it.first == settings.songLanguage }?.second
                ?: settings.songLanguage },
            {
                val list = SettingsStore.LANGUAGES
                val idx = list.indexOfFirst { it.first == settings.songLanguage }.coerceAtLeast(0)
                pickFrom(
                    getString(R.string.settings_song_language),
                    list.map { it.second },
                    idx
                ) { which -> settings.songLanguage = list[which].first }
            }
        )
        choice(
            getString(R.string.settings_song_country),
            getString(R.string.settings_song_country_desc),
            { SettingsStore.COUNTRIES.firstOrNull { it.first == settings.songCountry }?.second
                ?: settings.songCountry },
            {
                val list = SettingsStore.COUNTRIES
                val idx = list.indexOfFirst { it.first == settings.songCountry }.coerceAtLeast(0)
                pickFrom(
                    getString(R.string.settings_song_country),
                    list.map { it.second },
                    idx
                ) { which -> settings.songCountry = list[which].first }
            }
        )

        // -- Storage -----------------------------------------------------------
        section(getString(R.string.settings_storage))
        val cache = com.example.walkman.data.AudioCache.get(this)
        val cacheUsed = formatBytes(cache.sizeBytes())
        val cacheCount = cache.count()
        toggle(
            getString(R.string.settings_audio_cache),
            getString(R.string.settings_audio_cache_desc) + " " + getString(R.string.settings_cache_applies_next),
            { settings.audioCache },
            { settings.audioCache = it }
        )
        choice(
            getString(R.string.settings_audio_cache_songs),
            getString(R.string.settings_audio_cache_songs_desc),
            { getString(R.string.settings_audio_cache_used, cacheUsed, cacheCount) },
            {
                val list = SettingsStore.CACHE_SONG_CHOICES
                val idx = list.indexOf(settings.audioCacheSongs).coerceAtLeast(0)
                pickFrom(
                    getString(R.string.settings_audio_cache_songs),
                    list.map { "$it songs" },
                    idx
                ) { which ->
                    settings.audioCacheSongs = list[which]
                    cache.cacheEvictor.maxSongs = list[which]
                    cache.cacheEvictor.evictDownToCap()
                }
            }
        )
        choice(
            getString(R.string.settings_clear_cache),
            getString(R.string.settings_clear_cache_desc),
            { "" },
            {
                cache.clear()
                android.widget.Toast.makeText(
                    this, R.string.settings_cache_cleared, android.widget.Toast.LENGTH_SHORT
                ).show()
                build()
            }
        )

        // -- About -----------------------------------------------------------------
        section(getString(R.string.settings_about))
        val about = ViewSettingChoiceBinding.inflate(
            layoutInflater, binding.settingsContainer, false
        )
        about.settingTitle.text = getString(R.string.settings_version, BuildConfig.VERSION_NAME)
        about.settingDesc.text = getString(R.string.settings_about_text)
        about.settingValue.text = ""
        binding.settingsContainer.addView(about.root)
    }

    private fun speedLabel(speed: Float): String {
        val pct = Math.round(speed * 100)
        return "$pct%"
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes <= 0L -> getString(R.string.settings_audio_cache_empty)
        bytes >= 1024L * 1024L * 1024L -> String.format("%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format("%.0f MB", bytes / (1024.0 * 1024.0))
        else -> String.format("%.0f KB", bytes / 1024.0)
    }
}
