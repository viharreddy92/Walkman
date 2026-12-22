package com.example.walkman

object DemoCatalog {
    data class Track(
        val title: String,
        val artist: String,
        val url: String
    )

    val tracks: List<Track> = List(6) { n ->
        Track(
            title = "SoundHelix Song ${n + 1}",
            artist = "SoundHelix",
            url = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-${n + 1}.mp3"
        )
    }
}
