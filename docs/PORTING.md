# Porting note: Library and Settings from `tmp/ytm-rs` (Aeri)

Reference: `tmp/ytm-rs` (package `ytm-rs`, binary `aeri`, GPL-3.0-only), a
desktop YouTube Music client in Rust + egui + rodio. This note records what
the desktop app's Library and Settings do (behaviour only, no copied source)
and what Walkman now ports of them on Android.

## 1. The spinning disc (PlayerActivity)

**Problem:** the vinyl disc under-drew the space the player gives it.

- `activity_player.xml` sized `vinyl` as a 1:1 square inside `discArea`, but
  `ic_vinyl_disc.xml` drew its body at `cx=256, r=252` in a 512 viewport and
  the `ImageView` used `scaleType="fitCenter"`, so the circle stopped short of
  the square's edge. On a 1080x1920 screen the drawn disc was 968 px wide in a
  974 px square.
- The album-art label and the amber ring were inset with hard-coded
  `layout_margin="82dp"` / `"81dp"` (26% of the disc each side), so the art
  only filled 462 px of the 974 px disc and the outer 5 groove rings sat in an
  empty band around it.

**Fix:**

- `ic_vinyl_disc.xml` body circle now has `r=254` with a 4-unit stroke, so the
  rim touches the 512-unit viewport edge.
- `vinylDisc` uses `scaleType="fitXY"` so the circle fills the whole square.
- `PlayerActivity.layoutVinylLabel()` sets the art's and ring's margins as
  fractions of the measured disc side (`ART_INSET = 0.045`, `RING_INSET = 0.040`)
  whenever `vinyl` is laid out, so the art fills the disc.
- The grooves moved to a new `ic_vinyl_grooves.xml` drawn **over** the artwork
  (`vinylGrooves`), like `tmp/ytm-rs`'s `widgets::paint_disc` then the groove
  strokes in `ui/nowplaying.rs` (rings at 0.52..0.92 of the disc radius). The
  old `ic_vinyl_disc.xml` grooves under the art were invisible once the art
  grew. No spindle hole: a dark dot in the middle of the cover art hides the
  subject of the picture.
- Artwork is fetched at `thumbUrl(1024)` for the player (was 512).
- Verified on the emulator: the disc now measures 974x976 px inside the
  974x974 `vinyl` square, the art covers 888 px of it (inset 43 px = 4.5%), and
  the groove rings are detected drawn over the art across the whole disc.

## 2. ytm-rs Library → Walkman Library

ytm-rs has a `LibTab` enum (`src/ui/mod.rs`) with 9 tabs and a `library()`
page (`src/ui/pages.rs`), backed by `src/backend.rs::library()` and the
functions in `src/ytm.rs`. Walkman's `LibraryActivity` (opened from the
bottom-nav **Library** button) has the same tabs:

| ytm-rs `LibTab` | InnerTube endpoint (ytm-rs) | Walkman | Notes |
| --- | --- | --- | --- |
| Playlists | `browse` with a fixed continuation token (`4qmFsgIrEhdGRW11c2ljX2xpa2VkX3BsYXlsaXN0c...`) | ✅ Playlists tab | grid cards via `YtmParser.parseLibraryGrid` |
| Albums | `browse` with a fixed continuation token (`4qmFsgIoEhRGRW11c2ljX2xpa2VkX2FsYnVtc...`) | ✅ Albums tab | grid cards (same parser) |
| Songs (Library › Songs) | `browseId=FEmusic_liked_videos` | ✅ Songs tab | `YtmParser.parseLibrarySongs` skips the "Shuffle all" row |
| Liked songs (Liked Music `LM`) | `browseId=VLLM` | ✅ Liked tab | `YtmParser.parseCollection` |
| Artists | `browseId=FEmusic_library_corpus_artists` | ✅ Artists tab | list rows as cards (`parseLibraryListCards`) |
| History | `browseId=FEmusic_history`, `params=oggECgIIAQ%3D%3D` | ✅ History tab | track rows |
| Uploads | `browseId=FEmusic_library_privately_owned_tracks` | ✅ Uploads tab | track rows |
| Downloads | local files only | ✅ Downloads tab | works signed out; shows saved metadata (title/artist/album/duration) |
| Podcasts | `browseId=FEmusic_library_non_music_audio_list` | ❌ not ported | no podcast UI or playback yet |

Also ported: an **All** tab that merges Liked songs + Songs, deduplicated by
video id (ytm-rs has no such tab; it is the "Songs" list on the website).

Library continuation pages (ytm-rs loops on `continuations[0].nextContinuationData.continuation`
up to 100 pages): **not** ported yet. Walkman loads the first page of each tab.

## 3. Home feed chips, continuation and Community playlists (ytm-rs)

Ported from ytm-rs's `ytm::home` / `parse_home_with` / `parse_home_more`
(`src/ytm.rs`) and `Filter::Community`:

- **Mood chips**: `YtmParser.parseHomeChips` reads the `chipCloudRenderer` in the
  home `sectionListRenderer.header` (11 chips on the test account: Podcasts,
  Energize, Feel good, Relax, Workout, Party, Commute, Focus, Romance, Sad,
  Sleep). Podcasts is skipped (no podcast support). The selected chip's params come
  from `onDeselectedCommand` (tapping it returns to the default feed).
  `MainActivity.renderHomeChips` draws them above the feed; tapping one loads
  `browse { browseId: FEmusic_home, params }`.
- **Continuation**: `YtmParser.parseHomePage` also handles
  `continuationContents.sectionListContinuation` and returns the next token from
  `continuations[0].nextContinuationData.continuation`. `MainActivity.loadMoreHome`
  appends the next page's shelves when the feed scrolls near the end
  (`FeedAdapter.append`).
- **Community playlists**: `SearchFilter.COMMUNITY` uses ytm-rs's
  `Filter::Community` params (`EgeKAQQoAEABahIQAxAEEAkQDhAKEAUQERAQEBU%3D`), and
  the existing `YtmParser.parseSearchCards` / `listCard` turn the
  `musicResponsiveListItemRenderer` rows into playlist cards.

Not ported yet: the Explore page (`FEmusic_explore`: new releases, charts,
Moods & genres, trending), the home feed's "more" continuation beyond what the
scroll listener loads, and the Explore search scope.

Not ported yet (ytm-rs features tied to the library): saving/unsaving songs
and albums, editing playlists, pinning/hiding playlists, per-list sorting and
find box, upload file picking, podcast shows, offline "keep playlist" sync,
"shuffle all" and "play all" buttons, and undo toasts.

## 4. ytm-rs Settings → Walkman Settings

ytm-rs's `SettingsTab` (`src/ui/pages.rs`) has **18 categories in 4 groups**:

- **Listening:** Playback, Sound, Equalizer, Lyrics, Videos, Content
- **Look:** Themes, Appearance, Mini, AppIcon
- **Accounts:** Account, Connections, Discord
- **App:** General, Downloads, Shortcuts, Advanced, About

Its settings keys live in `src/ui/mod.rs` (`App` init), its exportable key list
in `src/ui/settings_file.rs::KEYS`, and the English text in
`locales/en-US/settings.ftl` (≈ 200 rows).

Walkman's `SettingsActivity` (opened from the **Settings** button in the top-right
header, where the profile icon used to be) ports the rows whose effect can be
wired on Android. The bottom bar keeps three items: Home, Search, Library.
Sign-in/sign-out lives in Settings › Account (and the Library prompt). Stored in
SharedPreferences `walkman-settings` via `SettingsStore`; keys keep ytm-rs's
names where one exists.

| Walkman section | Setting | ytm-rs key | Wired behaviour |
| --- | --- | --- | --- |
| Account | Sign in / Sign out | — | WebView sign-in (`LoginActivity`), `SessionStore.signOut()` |
| Playback | Autoplay | `autoplay` | `PlayerActivity.seedRadio()` only seeds song radio at queue end when on |
| Playback | Playback speed | `tempo` | `PlaybackService` sets `PlaybackParameters(speed, pitch)`; 50%–200% |
| Playback | Keep the pitch | `keep_pitch` | pitch = 1.0 when on, else follows speed |
| Playback | Skip silence at the end | `skip_silence` | `ExoPlayer.skipSilenceEnabled` |
| Playback | Keep the screen on while music plays | `keep_screen_on` | `FLAG_KEEP_SCREEN_ON` in `PlayerActivity` |
| Sound | High quality audio | `high_quality` | `StreamResolver.Want.fromHighQuality` (Opus 251 when on, AAC 140 when off) |
| Content | Hide explicit songs | `hide_explicit` | filters `Track.explicit` in the Library list |
| Lyrics | Prefer timed lyrics | — | `LyricsRepository` tries LRCLib first when on, YouTube Music text first when off |
| Downloads | Prefer Opus downloads | — | `DownloadsRepository` asks for `Want.PLAY` (Opus) when on, `Want.AAC` when off |
| Song info | Language / Country | `song_info_language`, `song_info_country` | sends `hl` / `gl` in every InnerTube context |
| About | Version | — | shows `BuildConfig.VERSION_NAME` |

Not ported (desktop-only or needs more wiring), grouped by ytm-rs category:

- **Equalizer** (10-band EQ) — needs a Media3 `AudioProcessor` or
  `android.media.audiofx.Equalizer`; not implemented.
- **Sound** extras: volume normalization, logarithmic volume, volume step,
  fade when pausing, output device / pinned devices, headphone crossfeed,
  mono, balance.
- **Playback** extras: pick up the queue from other devices, resume on open,
  shuffle only unplayed album tracks, smart shuffle, gapless, crossfade
  (length/style/when skipping), double-click to play.
- **Videos**: music-video settings, SponsorBlock, animated covers, ambient
  light.
- **Content** extras: podcasts, playlist suggestions, comments, Restricted Mode,
  song ratings.
- **Lyrics** extras: romanization, translation, translate-into, lyric style /
  size / weight / font, timing offsets, lyric source order.
- **Themes / Appearance**: 30 themes, accent colour, zoom, animated
  background, frosted glass, visualizer, fonts, etc. Walkman has one fixed
  Walkman black + amber theme, plus the theme names in `themes.xml` that are
  not selectable yet.
- **Mini player**, **App icon**.
- **Connections**: Stream Deck, Last.fm, ListenBrainz, Spotify transfer.
- **Discord** presence, **Shortcuts** (system-wide hotkeys), **Advanced**:
  proxy, cache/storage size + clear, listening history, backup stream,
  settings export/import.
- **General / Window**: language of the UI (23 languages), open on page,
  hidden Home sections, sharing links, close to tray, autostart, updates.
- **Downloads** extras: download folder picker, per-list/per-artist folders,
  file format picker (AAC/Opus/MP3), embedding lyrics, download liked songs,
  kept-download playlist sync.
- **Playback › Sources**: user-provided lossless audio sources.

## 5. Files changed / added in Walkman

- `app/src/main/res/drawable/ic_vinyl_disc.xml` — full-bleed disc circle.
- `app/src/main/res/layout/activity_player.xml` — `fitXY` disc, `artRing` id.
- `app/src/main/java/com/example/walkman/PlayerActivity.kt` — proportional
  label/ring margins, `keepScreenOn`, autoplay gate on `seedRadio()`.
- `app/src/main/java/com/example/walkman/data/SettingsStore.kt` — NEW.
- `app/src/main/java/com/example/walkman/data/Library.kt` — NEW (`LibraryApi`).
- `app/src/main/java/com/example/walkman/data/YtmParser.kt` — NEW library
  parsers (`parseLibrarySongs`, `parseLibraryGrid`, `parseLibraryListCards`,
  public `browseSections`), home page parsers (`parseHomePage`, `parseHomeChips`,
  `continuationTokenOf`).
- `app/src/main/java/com/example/walkman/data/InnerTubeClient.kt` — takes
  `SettingsStore`, sends `hl`/`gl` from song info settings.
- `app/src/main/java/com/example/walkman/data/StreamResolver.kt` — `Want.fromHighQuality`.
- `app/src/main/java/com/example/walkman/data/Lyrics.kt` — synced-first option.
- `app/src/main/java/com/example/walkman/data/Downloads.kt` — stores track
  metadata with downloads, `allTracks()`, `trackFor()`, Opus preference.
- `app/src/main/java/com/example/walkman/data/Repository.kt` — `AppServices.settings`;
  `home(params, cb)` returning `HomePage`; `homeMore(continuation, cb)`;
  `SearchFilter.COMMUNITY`; `collection()` signs in.
- `app/src/main/java/com/example/walkman/data/Model.kt` — `HomeChip`, `HomePage`.
- `app/src/main/java/com/example/walkman/data/AudioCache.kt` — NEW (100-song played-songs cache).
- `app/src/main/java/com/example/walkman/playback/PlaybackDataSource.kt` — NEW
  (`RoutingDataSource`: cache only for `walkman://stream/<videoId>`).
- `app/src/main/java/com/example/walkman/playback/PlaybackService.kt` — applies
  skip-silence and speed/pitch on start and on settings changes; cache chain.
- `app/src/main/java/com/example/walkman/LibraryActivity.kt` — NEW.
- `app/src/main/java/com/example/walkman/SettingsActivity.kt` — NEW.
- `app/src/main/res/layout/activity_library.xml`,
  `activity_settings.xml`, `view_setting_toggle.xml`,
  `view_setting_choice.xml`, `view_setting_section.xml` — NEW.
- `app/src/main/java/com/example/walkman/MainActivity.kt` — Library bottom-nav
  button opens `LibraryActivity`; the top-right header button opens
  `SettingsActivity`; bottom bar is Home, Search, Library; mood chips above the
  feed; loads the next home page on scroll; Community search filter.
- `app/src/main/AndroidManifest.xml` — registers both activities.
- `app/src/main/res/values/strings.xml` — new strings.
- `app/build.gradle.kts` — `buildFeatures.buildConfig = true`.
- `app/src/main/java/com/example/walkman/FeedAdapter.kt` — `append(shelves)`,
  `shelfCount()` for home continuation.
- `app/src/test/java/com/example/walkman/YtmParserTest.kt` — library, home
  chips/continuation and community search parser tests.
- `app/src/test/java/com/example/walkman/AudioCacheTest.kt` — playback cache tests.
