package com.example.walkman

import androidx.media3.common.util.UnstableApi
import com.example.walkman.data.AudioCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class AudioCacheTest {

    @Test
    fun evictsTheLeastRecentlyPlayedSongWhenFull() {
        val evictor = AudioCache.CountCacheEvictor(maxSongs = 3)
        evictor.recordEntry("a", length = 3_000_000, lastTouch = 100)
        evictor.recordEntry("b", length = 3_000_000, lastTouch = 200)
        evictor.recordEntry("c", length = 3_000_000, lastTouch = 300)
        assertEquals(listOf("a", "b", "c"), evictor.trackedOldestFirst())

        // "d" starts: list is full, so "a" (oldest) goes first.
        assertEquals("a", evictor.evictFor("d"))
        evictor.recordEntry("d", length = 3_000_000, lastTouch = 400)
        assertEquals(listOf("b", "c", "d"), evictor.trackedOldestFirst())
    }

    @Test
    fun noEvictionWhileBelowCap() {
        val evictor = AudioCache.CountCacheEvictor(maxSongs = 100)
        evictor.recordEntry("a", 1000, 10)
        evictor.recordEntry("b", 1000, 20)
        assertNull(evictor.evictFor("c"))
        assertEquals(listOf("a", "b"), evictor.trackedOldestFirst())
    }

    @Test
    fun playingASongAgainMakesItTheNewest() {
        val evictor = AudioCache.CountCacheEvictor(maxSongs = 2)
        evictor.recordEntry("a", 1000, 100)
        evictor.recordEntry("b", 1000, 200)
        // "a" is played again: it is now the most recent, so "b" is the next to go.
        evictor.recordEntry("a", 1000, 300)
        assertEquals(listOf("b", "a"), evictor.trackedOldestFirst())
        assertEquals("b", evictor.evictFor("c"))
    }

    @Test
    fun loweringTheCapTrimsTheOldestFirst() {
        val evictor = AudioCache.CountCacheEvictor(maxSongs = 5)
        for ((i, id) in listOf("a", "b", "c", "d", "e").withIndex()) {
            evictor.recordEntry(id, 1000, (i + 1) * 100L)
        }
        evictor.maxSongs = 3
        assertEquals(listOf("a", "b"), evictor.takeOverflow())
        assertEquals(listOf("c", "d", "e"), evictor.trackedOldestFirst())
    }

    @Test
    fun evictingASongAlreadyInTheListDoesNotDropAnother() {
        val evictor = AudioCache.CountCacheEvictor(maxSongs = 2)
        evictor.recordEntry("a", 1000, 100)
        evictor.recordEntry("b", 1000, 200)
        // "a" starting again is already listed: nothing else is evicted.
        assertNull(evictor.evictFor("a"))
        assertEquals(listOf("a", "b"), evictor.trackedOldestFirst())
    }
}
