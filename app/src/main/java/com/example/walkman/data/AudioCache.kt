package com.example.walkman.data

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Songs you played, kept on disk so playing them again does not download them again.
 *
 * Mirrors `tmp/ytm-rs`'s `src/audio_cache.rs` ("Keep played songs on disk"): songs
 * streamed are kept as YouTube sent them; downloads come first; the least recently
 * played goes when the cap is reached.
 *
 * ytm-rs caps by total size in GB (CAPS_GB = 1/2/5/10, default 2). Walkman caps
 * by song count instead: [MAX_SONGS] songs (100) by default, least recently played
 * evicted first.
 *
 * Media3's [SimpleCache] does the storing; [CountCacheEvictor] enforces the count.
 * `CacheDataSource` reads from here before the network and writes to it while
 * streaming, so a cached song plays offline without resolving a stream at all.
 */
@UnstableApi
class AudioCache private constructor(private val appContext: Context) {

    companion object {
        /** How many played songs are kept on disk by default. */
        const val MAX_SONGS = 100

        private const val DIR = "audio-cache"

        @Volatile
        private var instance: AudioCache? = null

        /** Process-wide cache, created on first use. */
        fun get(context: Context): AudioCache {
            val ctx = context.applicationContext
            instance?.let { if (it.appContext === ctx) return it }
            return synchronized(this) {
                instance?.takeIf { it.appContext === ctx } ?: AudioCache(ctx).also { instance = it }
            }
        }
    }

    val dir: File = File(appContext.filesDir, DIR).apply { mkdirs() }

    private val evictor = CountCacheEvictor(MAX_SONGS)

    /**
     * Media3's [SimpleCache] locks its folder, so only one instance per process may
     * exist. It is opened on first access; a second activity gets the same one.
     */
    val cache: SimpleCache by lazy {
        val opened = SimpleCache(dir, evictor, StandaloneDatabaseProvider(appContext))
        evictor.attach(opened)
        opened
    }

    /** The evictor, so the settings can change the count kept. */
    val cacheEvictor: CountCacheEvictor get() = evictor

    /** Keys of the songs kept. */
    fun keys(): Set<String> = cache.keys

    /** How many songs are kept. */
    fun count(): Int = cache.keys.size

    /** Total bytes kept. */
    fun sizeBytes(): Long = cache.getCacheSpace()

    /** Drop one kept song. */
    fun remove(videoId: String) {
        cache.removeResource(videoId)
    }

    /** Drop every kept song. */
    fun clear() {
        for (key in cache.keys.toList()) cache.removeResource(key)
    }

    /**
     * Evicts whole songs down to [maxSongs], least recently played first.
     *
     * Media3 calls the evictor for each span as it is added, touched or removed.
     * A song is one key with (usually) one span, so the entry list is one entry
     * per song, keyed by video id, and its touch time is what "least recently
     * played" means.
     *
     * Lock order: [SimpleCache]'s own monitor is always taken before [entries],
     * never the other way round: cache calls are made after [entries] is released.
     */
    class CountCacheEvictor(@Volatile var maxSongs: Int) : CacheEvictor {

        private class Entry(@Volatile var length: Long, @Volatile var lastTouch: Long)

        private val entries = HashMap<String, Entry>()

        @Volatile
        private var cache: SimpleCache? = null

        override fun requiresCacheSpanTouches(): Boolean = true

        override fun onCacheInitialized() {}

        /**
         * Seed the entry list from what is already on disk, then enforce the cap.
         *
         * SimpleCache's own monitor is taken first (by reading its keys and spans), and
         * only afterwards is [entries] locked: never the other way round. Holding
         * [entries] while calling into SimpleCache deadlocks against the cache's init
         * thread, which holds SimpleCache's monitor and calls into [recordEntry].
         */
        fun attach(simpleCache: SimpleCache) {
            cache = simpleCache
            val seed = mutableListOf<Triple<String, Long, Long>>()
            for (key in simpleCache.keys) {
                val cached = simpleCache.getCachedSpans(key).filter { it.isCached }
                if (cached.isEmpty()) continue
                seed += Triple(key, cached.sumOf { it.length }, cached.maxOf { it.lastTouchTimestamp })
            }
            synchronized(entries) {
                entries.clear()
                for ((key, length, lastTouch) in seed) {
                    entries[key] = Entry(length, lastTouch)
                }
            }
            evictDownToCap()
        }

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            // Called with SimpleCache's monitor held. Only the entries map changes here;
            // the eviction itself runs after it is released.
            val victim = evictFor(key)
            if (victim != null) {
                this.cache?.removeResource(victim)
            }
        }

        /**
         * Called as a song starts being written: if it is new and the list is full, the
         * least recently played one is taken out and returned.
         */
        internal fun evictFor(key: String): String? = synchronized(entries) {
            if (!entries.containsKey(key) && entries.size >= maxSongs) takeOldestLocked() else null
        }

        override fun onSpanAdded(cache: Cache, span: CacheSpan) = record(span)

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            synchronized(entries) {
                entries.remove(span.key)
            }
        }

        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = record(newSpan)

        private fun record(span: CacheSpan) {
            if (!span.isCached || span.isHoleSpan) return
            recordEntry(span.key, span.length, span.lastTouchTimestamp)
        }

        /** Records a kept song's size and last-played time (also used by tests). */
        internal fun recordEntry(key: String, length: Long, lastTouch: Long) {
            synchronized(entries) {
                val e = entries[key]
                if (e == null) {
                    entries[key] = Entry(length, lastTouch)
                } else {
                    e.length = length
                    e.lastTouch = lastTouch
                }
            }
        }

        /** Removes and returns the least recently played key. Caller holds [entries]. */
        private fun takeOldestLocked(): String? {
            val victim = entries.entries.minByOrNull { it.value.lastTouch } ?: return null
            entries.remove(victim.key)
            return victim.key
        }

        /** Trim down to the current count. Call after the limit changes. */
        fun evictDownToCap() {
            for (key in takeOverflow()) cache?.removeResource(key)
        }

        /** Takes out the keys over the cap (least recently played first) and returns them. */
        internal fun takeOverflow(): List<String> {
            val victims = mutableListOf<String>()
            synchronized(entries) {
                while (entries.size > maxSongs) {
                    victims += takeOldestLocked() ?: break
                }
            }
            return victims
        }

        /** Keys currently tracked, oldest first (for tests/logging). */
        internal fun trackedOldestFirst(): List<String> = synchronized(entries) {
            entries.entries.sortedBy { it.value.lastTouch }.map { it.key }
        }
    }
}
