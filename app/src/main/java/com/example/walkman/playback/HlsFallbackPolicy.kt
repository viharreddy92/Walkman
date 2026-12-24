package com.example.walkman.playback

/**
 * Session state for the visionOS HLS fallback (ytm-rs behavior):
 *
 * Progressive file URLs from a tokenless client get refused past ~1 MiB, and
 * fresh URLs for the same file are refused too. The first time that happens
 * here, [hlsOnly] latches: every later catalog stream in this service session
 * opens as HLS segments instead of a file, and the refused song is reopened
 * as HLS at its current position, once per video ([onFileRefused] returning
 * true). Downloaded files and direct URLs are never transformed.
 */
class HlsFallbackPolicy {

    @Volatile
    var hlsOnly: Boolean = false
        private set

    private val reopened = mutableSetOf<String>()

    /**
     * Records that [videoId]'s file stream was refused even after URL
     * refreshes. Returns true when the caller should reopen this video as
     * HLS now; false when it was already reopened once (loop guard).
     */
    @Synchronized
    fun onFileRefused(videoId: String): Boolean {
        hlsOnly = true
        return reopened.add(videoId)
    }

    /** Whether a playlist item with this shape should become an HLS item when added. */
    fun shouldTransformToHls(isStreamItem: Boolean): Boolean = hlsOnly && isStreamItem
}
