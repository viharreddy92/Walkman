package com.example.walkman.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import com.example.walkman.data.AppServices
import com.example.walkman.data.QueueStore
import com.example.walkman.data.Track
import java.io.File

/** Builds Media3 playlist items for a queue and starts them on a controller. */
object PlayerStarter {

    fun mediaItemFor(track: Track): MediaItem {
        val downloads = AppServices.repository.downloads
        val local: File? = downloads.fileFor(track.id)
        val uri: Uri = when {
            track.directUrl != null -> Uri.parse(track.directUrl)
            local != null -> Uri.fromFile(local)
            else -> PlaybackService.streamUri(track.id)
        }
        val art = track.thumbUrl(512)?.let { Uri.parse(it) }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artistLine)
            .setArtworkUri(art)
            .setAlbumTitle(track.album?.name)
            .build()
        return MediaItem.Builder()
            .setUri(uri)
            .setMediaId(track.id)
            .setMediaMetadata(metadata)
            .build()
    }

    fun playQueue(controller: MediaController, tracks: List<Track>, startIndex: Int) {
        if (tracks.isEmpty()) return
        QueueStore.set(tracks, startIndex)
        controller.setMediaItems(tracks.map { mediaItemFor(it) }, startIndex, 0L)
        controller.prepare()
        controller.play()
    }

    fun playNext(controller: MediaController, track: Track) {
        val at = if (controller.mediaItemCount == 0) 0 else controller.currentMediaItemIndex + 1
        controller.addMediaItems(at, listOf(mediaItemFor(track)))
    }

    fun append(controller: MediaController, tracks: List<Track>) {
        val known = (0 until controller.mediaItemCount)
            .mapNotNull { controller.getMediaItemAt(it).mediaId }.toSet()
        val fresh = tracks.filter { it.id !in known }
        if (fresh.isEmpty()) return
        controller.addMediaItems(fresh.map { mediaItemFor(it) })
    }
}
