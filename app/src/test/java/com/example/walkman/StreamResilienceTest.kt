package com.example.walkman

import com.example.walkman.data.RefreshBudget
import com.example.walkman.data.StreamResolver
import com.example.walkman.data.Want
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
}
