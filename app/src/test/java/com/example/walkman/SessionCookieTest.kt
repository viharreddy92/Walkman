package com.example.walkman

import com.example.walkman.data.SessionStore
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionCookieTest {

    @Test
    fun duplicateCookieNamesKeepTheFirstValue() {
        // music.youtube.com first, then www.youtube.com / accounts.google.com: names repeat.
        val header = "YSC=abc; HSID=yt_hsid; SID=g.yt; SSID=yt_ssid; " +
            "HSID=google_hsid; SSID=google_ssid; SIDCC=yt_cc; SIDCC=google_cc"
        assertEquals(
            "YSC=abc; HSID=yt_hsid; SID=g.yt; SSID=yt_ssid; SIDCC=yt_cc",
            SessionStore.dedupeCookieHeader(header)
        )
    }

    @Test
    fun distinctCookiesAreKeptInOrder() {
        val header = "SAPISID=abc; __Secure-1PAPISID=def; LOGIN_INFO=xyz"
        assertEquals(
            "SAPISID=abc; __Secure-1PAPISID=def; LOGIN_INFO=xyz",
            SessionStore.dedupeCookieHeader(header)
        )
    }

    @Test
    fun valuesContainingEqualsArePreserved() {
        val header = "A=b=c; B=d; A=other"
        assertEquals("A=b=c; B=d", SessionStore.dedupeCookieHeader(header))
    }

    @Test
    fun blankAndMalformedPairsAreDropped() {
        val header = " ; A=1;; ; =novalue; B=2; "
        assertEquals("A=1; B=2", SessionStore.dedupeCookieHeader(header))
    }
}
