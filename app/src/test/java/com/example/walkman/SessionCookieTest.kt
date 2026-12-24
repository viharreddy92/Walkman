package com.example.walkman

import com.example.walkman.data.InnerTubeClient
import com.example.walkman.data.SessionStore
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun rotatedCookiesReplaceInPlaceAndAppendNewOnes() {
        val updated = SessionStore.updatedCookieHeader(
            "SID=old; SIDCC=oldcc; SAPISID=s1",
            listOf(
                "SIDCC=newcc; Domain=.youtube.com; Path=/; Secure",
                "__Secure-1PSIDTS=ts1; Domain=.youtube.com; Path=/"
            )
        )
        assertEquals("SID=old; SIDCC=newcc; SAPISID=s1; __Secure-1PSIDTS=ts1", updated)
    }

    @Test
    fun unchangedOrUntrustedSetCookiesYieldNoUpdate() {
        // Same value back: nothing changed.
        assertNull(SessionStore.updatedCookieHeader("SID=a", listOf("SID=a; Domain=.youtube.com")))
        // Not youtube.com-wide: never taken (a google.com cookie must not overwrite the session's).
        assertNull(SessionStore.updatedCookieHeader("SID=a", listOf("SID=b; Domain=.google.com")))
        // Deletion: left alone, a revoked session shows up as signed-out answers instead.
        assertNull(SessionStore.updatedCookieHeader("SID=a", listOf("SID=; Domain=.youtube.com; Expires=Thu, 01 Jan 1970 00:00:00 GMT")))
        assertNull(SessionStore.updatedCookieHeader("SID=a", listOf("SID=b; Domain=.youtube.com; Max-Age=0")))
        assertNull(SessionStore.updatedCookieHeader("SID=a", emptyList()))
    }

    @Test
    fun loggedOutAnswersAreDetected() {
        val out = JsonParser.parseString(
            """{"responseContext":{"serviceTrackingParams":[{"service":"CSI","params":[{"key":"logged_in","value":"0"}]}]}}"""
        ).asJsonObject
        assertTrue(InnerTubeClient.answeredLoggedOut(out))
        val inside = JsonParser.parseString(
            """{"responseContext":{"serviceTrackingParams":[{"service":"CSI","params":[{"key":"logged_in","value":"1"}]}]}}"""
        ).asJsonObject
        assertFalse(InnerTubeClient.answeredLoggedOut(inside))
        assertFalse(InnerTubeClient.answeredLoggedOut(JsonParser.parseString("{}").asJsonObject))
    }

    @Test
    fun signedInPageYieldsVisitorIndexAndBrandChannel() {
        val brand = """{"VISITOR_DATA":"vis123","USER_SESSION_ID":"u1","SESSION_INDEX":"2","datasyncId":"page9||user7"}"""
        val parsed = InnerTubeClient.parseSessionPage(brand)
        assertEquals("vis123", parsed?.visitorData)
        assertEquals(2, parsed?.sessionIndex)
        assertEquals("page9", parsed?.pageId)
        assertEquals("user7", parsed?.userId)

        val own = """{"VISITOR_DATA":"vis123","USER_SESSION_ID":"u1","SESSION_INDEX":"0","datasyncId":"user7||"}"""
        val ownParsed = InnerTubeClient.parseSessionPage(own)
        assertEquals(0, ownParsed?.sessionIndex)
        assertNull(ownParsed?.pageId)
        assertEquals("user7", ownParsed?.userId)

        // A signed-out page has no USER_SESSION_ID.
        assertNull(InnerTubeClient.parseSessionPage("""{"VISITOR_DATA":"vis123"}"""))
    }

    @Test
    fun blankAndMalformedPairsAreDropped() {
        val header = " ; A=1;; ; =novalue; B=2; "
        assertEquals("A=1; B=2", SessionStore.dedupeCookieHeader(header))
    }
}
