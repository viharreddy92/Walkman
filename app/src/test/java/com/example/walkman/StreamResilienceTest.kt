package com.example.walkman

import com.example.walkman.data.RefreshBudget
import com.example.walkman.data.StreamResolver
import com.example.walkman.data.Want
import com.example.walkman.playback.HlsFallbackPolicy
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamResilienceTest {

    private fun parse(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun secondHostRewritesQueryForm() {
        val url = "https://rr1---sn-u15hn5-5n.googlevideo.com/videoplayback?expire=1&mvi=1&mn=sn-u15hn5-5n%2Csn-oj5hn5-5g&fvip=3&sig=AB"
        assertEquals(
            "https://rr3---sn-oj5hn5-5g.googlevideo.com/videoplayback?expire=1&mvi=1&mn=sn-u15hn5-5n%2Csn-oj5hn5-5g&fvip=3&sig=AB",
            StreamResolver.secondHost(url)
        )
    }

    @Test
    fun secondHostRejectsNonGooglevideoAndAlreadySecond() {
        assertNull(StreamResolver.secondHost("https://example.com/videoplayback?mn=sn-a,sn-b&fvip=2"))
        val second = "https://rr3---sn-b.googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=3"
        assertNull(StreamResolver.secondHost(second))
        assertNull(StreamResolver.secondHost("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a&fvip=3"))
        assertNull(StreamResolver.secondHost("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a,evil&fvip=3"))
        assertNull(StreamResolver.secondHost("https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a,sn-b.evil.com/x&fvip=3"))
    }

    @Test
    fun refusalFallsBackToSecondHostBeforeRefreshing() {
        var refreshed = 0
        val budget = RefreshBudget()
        val url = "https://rr1---sn-a.googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=2"
        val next = StreamResolver.nextUrlOnRefusal(url, budget) { refreshed++; "https://fresh/x" }
        assertEquals("https://rr2---sn-b.googlevideo.com/videoplayback?mn=sn-a%2Csn-b&fvip=2", next)
        assertEquals(0, refreshed)
        assertEquals(0, budget.used)
    }

    @Test
    fun refusalRefreshesAtMostTwiceWhenNoSecondHost() {
        val budget = RefreshBudget(maxRefreshes = 2)
        val url = "https://example.com/a"
        assertEquals("https://fresh/1", StreamResolver.nextUrlOnRefusal(url, budget) { "https://fresh/1" })
        assertEquals("https://fresh/2", StreamResolver.nextUrlOnRefusal(url, budget) { "https://fresh/2" })
        assertNull(StreamResolver.nextUrlOnRefusal(url, budget) { "https://fresh/3" })
        assertEquals(2, budget.used)
    }

    @Test
    fun pickAudioCarriesTheResolvingClientsUserAgent() {
        val json = """
            {"streamingData":{"adaptiveFormats":[
              {"itag":251,"url":"https://a/251?expire=2000000000","contentLength":"2200000","approxDurationMs":"182000","averageBitrate":140000}
            ]}}
        """.trimIndent()
        val stream = StreamResolver.pickAudio(parse(json), "vid1", Want.PLAY, "UA-X")
        assertEquals("UA-X", stream.userAgent)
        val default = StreamResolver.pickAudio(parse(json), "vid1", Want.PLAY)
        assertEquals(StreamResolver.VISIONOS_UA, default.userAgent)
        assertTrue(default.opus)
    }

    private val masterPlaylist = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="Original",YT-EXT-AUDIO-CONTENT-ID="trackA",URI="https://cdn.example/a/234/index.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="Dub",YT-EXT-AUDIO-CONTENT-ID="trackB",URI="dub/234/index.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="235",NAME="Other",URI="https://cdn.example/other/index.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1
        variant.m3u8
    """.trimIndent()

    @Test
    fun hlsPicksMatchingAudioTrackIn234Group() {
        assertEquals(
            "https://cdn.example/a/234/index.m3u8",
            StreamResolver.hlsAudioMediaUrl(masterPlaylist, "https://cdn.example/master.m3u8", "trackA")
        )
    }

    @Test
    fun hlsFallsBackToFirst234RenditionAndResolvesRelativeUri() {
        assertEquals(
            "https://cdn.example/a/234/index.m3u8",
            StreamResolver.hlsAudioMediaUrl(masterPlaylist, "https://cdn.example/a/234/../master.m3u8", "missing")
        )
        assertEquals(
            "https://cdn.example/dub/234/index.m3u8",
            StreamResolver.hlsAudioMediaUrl(masterPlaylist, "https://cdn.example/master.m3u8", "trackB")
        )
    }

    @Test
    fun hlsReturnsNullWithout234AudioRendition() {
        val noAudio234 = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"235\",URI=\"x.m3u8\"\n"
        assertNull(StreamResolver.hlsAudioMediaUrl(noAudio234, "https://cdn.example/m.m3u8", null))
        assertNull(StreamResolver.hlsAudioMediaUrl("", "https://cdn.example/m.m3u8", null))
    }

    @Test
    fun firstRefusalLatchesHlsAndReopensVideoOnce() {
        val policy = HlsFallbackPolicy()
        assertTrue(policy.onFileRefused("vid1"))
        assertTrue(policy.hlsOnly)
        // A second refusal for the same video must not reopen it again (no loop).
        assertTrue(!policy.onFileRefused("vid1"))
        // A different video still gets its one reopen.
        assertTrue(policy.onFileRefused("vid2"))
    }

    @Test
    fun hlsOnlyTransformsStreamItemsButNotDownloads() {
        val policy = HlsFallbackPolicy()
        assertTrue(!policy.shouldTransformToHls(isStreamItem = true))
        policy.onFileRefused("vid1")
        assertTrue(policy.shouldTransformToHls(isStreamItem = true))
        assertTrue(!policy.shouldTransformToHls(isStreamItem = false))
    }
}
