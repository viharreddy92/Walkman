package com.example.walkman.data

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * The account's YouTube Music library, the way the desktop reference
 * (`tmp/ytm-rs`: `ytm.rs` library section + `backend.rs::library`) fetches it.
 *
 * Every tab needs a signed-in session; YouTube answers signed-out requests with
 * an empty library, so the screen asks to sign in first. The browse ids and
 * continuation tokens are the ones music.youtube.com itself uses:
 *
 * - Liked songs: `browseId = "VL" + "LM"` (Liked Music playlist).
 * - Library › Songs: `browseId = "FEmusic_liked_videos"` (liked + songs of saved
 *   albums/playlists), with a "Shuffle all" row and a continuation token.
 * - Playlists: `browse` with a fixed continuation token (sorted by recent activity).
 * - Albums: `browse` with a fixed continuation token.
 * - Artists: `browseId = "FEmusic_library_corpus_artists"`.
 * - History: `browseId = "FEmusic_history"`, params `oggECgIIAQ%3D%3D`.
 * - Uploads: `browseId = "FEmusic_library_privately_owned_tracks"`.
 */
object LibraryApi {
    const val LIBRARY_SONGS = "FEmusic_liked_videos"
    const val LIKED_MUSIC = "LM"
    const val LIKED_MUSIC_BROWSE = "VLLM"
    const val HISTORY_PARAMS = "oggECgIIAQ%3D%3D"
    const val UPLOADS_BROWSE = "FEmusic_library_privately_owned_tracks"

    /** Continuation tokens YouTube uses for the saved-playlists and saved-albums pages. */
    const val PLAYLISTS_TOKEN = "4qmFsgIrEhdGRW11c2ljX2xpa2VkX3BsYXlsaXN0cxoQZ2dNR0tnUUlBQkFCb0FZQg%3D%3D"
    const val ALBUMS_TOKEN = "4qmFsgIoEhRGRW11c2ljX2xpa2VkX2FsYnVtcxoQZ2dNR0tnUUlBQkFCb0FZQg%3D%3D"

    /**
     * Browse a library page.
     *
     * @param params extra request params (e.g. History's ordering params)
     * @param continuation when set, sends `{"continuation": ...}` instead of a browse id
     */
    fun browse(
        api: InnerTubeClient,
        browseId: String? = null,
        params: String? = null,
        continuation: String? = null
    ): JsonObject {
        val body = JsonObject()
        if (continuation != null) {
            body.addProperty("continuation", continuation)
        } else if (browseId != null) {
            body.addProperty("browseId", browseId)
        }
        if (params != null) body.addProperty("params", params)
        return api.call("browse", body, auth = true)
    }

    /** Liked songs (Liked Music playlist, `LM`). */
    fun likedSongs(api: InnerTubeClient): List<Track> {
        val root = browse(api, browseId = LIKED_MUSIC_BROWSE)
        return YtmParser.parseCollection(root, LIKED_MUSIC).tracks
    }

    /** Library › Songs: liked songs plus songs of saved albums/playlists. */
    fun savedSongs(api: InnerTubeClient): List<Track> {
        val root = browse(api, browseId = LIBRARY_SONGS)
        return YtmParser.parseLibrarySongs(root)
    }

    /** Saved playlists as cards. */
    fun playlists(api: InnerTubeClient): List<Card> {
        val root = browse(api, continuation = PLAYLISTS_TOKEN)
        return YtmParser.parseLibraryGrid(root)
    }

    /** Saved albums as cards. */
    fun albums(api: InnerTubeClient): List<Card> {
        val root = browse(api, continuation = ALBUMS_TOKEN)
        return YtmParser.parseLibraryGrid(root)
    }

    /** Subscribed artists as cards. */
    fun artists(api: InnerTubeClient): List<Card> {
        val root = browse(api, browseId = "FEmusic_library_corpus_artists")
        return YtmParser.parseLibraryListCards(root)
    }

    /** Listening history as tracks, newest first. */
    fun history(api: InnerTubeClient): List<Track> = YtmParser.parseLibrarySongs(
        browse(api, browseId = "FEmusic_history", params = HISTORY_PARAMS)
    )

    /** The account's uploaded songs. */
    fun uploads(api: InnerTubeClient): List<Track> =
        YmpList.parseTracks(browse(api, browseId = UPLOADS_BROWSE))
}

/** Kept separate so the library's row-shape differences stay in one place. */
private object YmpList {
    /**
     * Uploaded songs: their rows may name the song only in their menu
     * (`queueAddEndpoint.queueTarget.videoId`), as ytm-rs reads them in `upload_row`.
     */
    fun parseTracks(root: JsonObject): List<Track> {
        val out = mutableListOf<Track>()
        for (sectionEl in YtmParser.browseSections(root)) {
            val section = sectionEl as? JsonObject ?: continue
            val shelf = YtmParser.obj(section, "musicShelfRenderer") ?: continue
            for (itemEl in YtmParser.arr(shelf, "contents")) {
                val r = YtmParser.obj(itemEl, "musicResponsiveListItemRenderer") ?: continue
                YtmParser.listItem(r)?.let { out += it }
            }
        }
        return out
    }
}
