package com.example.data.repository

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import org.junit.Before
import org.junit.Test

class ChannelDiskCacheTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("channel_disk_cache_test").toFile()
        ChannelDiskCache.resetForTesting()
        ChannelDiskCache.setCacheDirForTesting(tempDir)
    }

    @After
    fun tearDown() {
        ChannelDiskCache.resetForTesting()
        tempDir.deleteRecursively()
    }

    @Test
    fun roundTripPreservesAllChannelFieldsAndNullables() {
        val records = listOf(
            ChannelDiskCache.ChannelRecord(
                id = "ch_1",
                name = "Aaj Tak हिंदी HD 📺",
                logoUrl = "https://example.com/logo.png",
                category = "News",
                language = "Hindi",
                country = "IN",
                streamUrl = "https://stream.example.com/live/1.m3u8",
                isFavorite = true,
                playlistName = "India",
                userAgent = "CustomAgent/1.0",
                referer = "https://referer.example.com/",
                isMovieOrVod = false
            ),
            ChannelDiskCache.ChannelRecord(
                id = "vod_42",
                name = "Sample Movie (2026)",
                logoUrl = null,
                category = "Movies",
                language = "",
                country = "",
                streamUrl = "https://xtream.example.com/movie/u/p/42.mp4",
                isFavorite = false,
                playlistName = "Xtream VOD",
                userAgent = null,
                referer = null,
                isMovieOrVod = true
            )
        )
        val entry = ChannelDiskCache.RawCacheEntry(
            sourceKey = "https://iptv-org.github.io/iptv/countries/in.m3u",
            savedAtMs = 1700000000123L,
            records = records
        )

        assertTrue(ChannelDiskCache.writeRawEntry("pl_", entry.sourceKey, entry))

        val loaded = ChannelDiskCache.readRawEntry("pl_", entry.sourceKey)
        assertNotNull(loaded)
        assertEquals(entry.sourceKey, loaded!!.sourceKey)
        assertEquals(entry.savedAtMs, loaded.savedAtMs)
        assertEquals(records, loaded.records)
    }

    @Test
    fun largePlaylistRoundTripIsFastAndExact() {
        val count = 5000
        val records = (0 until count).map { idx ->
            ChannelDiskCache.ChannelRecord(
                id = "xtream_$idx",
                name = "Channel #$idx HD",
                logoUrl = if (idx % 2 == 0) "https://cdn.example.com/logos/$idx.png" else null,
                category = "Category ${idx % 25}",
                language = "English",
                country = "US",
                streamUrl = "https://cdn.example.com/live/$idx.ts",
                isFavorite = idx % 10 == 0,
                playlistName = "Xtream Live",
                userAgent = null,
                referer = null,
                isMovieOrVod = false
            )
        }
        val key = "live|1|https://panel.example.com|user1"
        val savedAt = 1700001234567L

        assertTrue(
            ChannelDiskCache.writeRawEntry(
                "xt_",
                key,
                ChannelDiskCache.RawCacheEntry(key, savedAt, records)
            )
        )

        val loaded = ChannelDiskCache.readRawEntry("xt_", key)
        assertNotNull(loaded)
        assertEquals(count, loaded!!.records.size)
        assertEquals(records.first(), loaded.records.first())
        assertEquals(records.last(), loaded.records.last())
    }

    @Test
    fun corruptAndTruncatedFilesReturnNullSafely() {
        val key = "https://example.com/broken.m3u"
        val fileName = ChannelDiskCache.buildFileName("pl_", key)
        val file = File(tempDir, fileName)

        // Wrong magic bytes
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18))
        assertNull(ChannelDiskCache.readRawEntry("pl_", key))

        // Valid write then truncated mid-stream
        val valid = ChannelDiskCache.RawCacheEntry(
            sourceKey = key,
            savedAtMs = 12345L,
            records = listOf(
                ChannelDiskCache.ChannelRecord(
                    id = "1", name = "Test", logoUrl = null, category = "General",
                    language = "", country = "", streamUrl = "http://a/b.m3u8",
                    isFavorite = false, playlistName = "P", userAgent = null,
                    referer = null, isMovieOrVod = false
                )
            )
        )
        assertTrue(ChannelDiskCache.writeRawEntry("pl_", key, valid))
        val bytes = file.readBytes()
        file.writeBytes(bytes.copyOf(bytes.size / 2))
        assertNull(ChannelDiskCache.readRawEntry("pl_", key))
    }

    @Test
    fun keysAreHashedIsolatedAndDeletable() {
        val keyA = "live|1|http://server.one|secretuser"
        val keyB = "vod|1|http://server.one|secretuser"
        val fileA = ChannelDiskCache.buildFileName("xt_", keyA)
        val fileB = ChannelDiskCache.buildFileName("xt_", keyB)

        assertNotEquals(fileA, fileB)
        assertFalse(fileA.contains("secretuser"))
        assertFalse(fileA.contains("server.one"))

        val entryA = ChannelDiskCache.RawCacheEntry(keyA, 1000L, emptyList())
        assertTrue(ChannelDiskCache.writeRawEntry("xt_", keyA, entryA))
        assertNotNull(ChannelDiskCache.readRawEntry("xt_", keyA))
        assertTrue(ChannelDiskCache.deleteFileForKey("xt_", keyA))
        assertNull(ChannelDiskCache.readRawEntry("xt_", keyA))
    }

    @Test
    fun forceRefreshFlagsAndAllPlaylistsStateToggleCleanly() {
        val url = "https://iptv-org.github.io/iptv/countries/in.m3u"
        assertFalse(ChannelDiskCache.isPlaylistForceRefreshPending(url))
        assertFalse(ChannelDiskCache.isPlaylistForceRefreshPending(null))

        ChannelDiskCache.markPlaylistForceRefresh(url)
        assertTrue(ChannelDiskCache.isPlaylistForceRefreshPending(url))
        assertFalse(ChannelDiskCache.isPlaylistForceRefreshPending("https://other.example.com/list.m3u"))

        ChannelDiskCache.markPlaylistForceRefresh(null)
        assertTrue(ChannelDiskCache.isPlaylistForceRefreshPending(null))
        assertTrue(ChannelDiskCache.isPlaylistForceRefreshPending("https://other.example.com/list.m3u"))

        ChannelDiskCache.setAllPlaylistsRefreshing(true)
        assertTrue(ChannelDiskCache.isPlaylistForceRefreshPending(null))

        ChannelDiskCache.setAllPlaylistsRefreshing(false)
        assertFalse(ChannelDiskCache.isPlaylistForceRefreshPending(null))
    }

    private class FakePlaylistSource(
        @Suppress("unused") private val idValue: String,
        @Suppress("unused") private val urlValue: String
    ) {
        fun getId(): String = idValue
        fun getUrl(): String = urlValue
    }

    private class FakePlaylistRepository {
        val playlistCache = java.util.concurrent.ConcurrentHashMap<String, List<Any>>()
    }

    @Test
    fun coldLoadCoalescesConcurrentCollectorsOntoSingleFetch() = kotlinx.coroutines.runBlocking {
        val url = "local://singleflight-test"
        val repo = FakePlaylistRepository()
        val source = FakePlaylistSource("preset_global", url)
        val upstreamCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val expected = listOf("ch_1", "ch_2", "ch_3")

        val upstream = kotlinx.coroutines.flow.flow<List<Any>> {
            upstreamCalls.incrementAndGet()
            gate.await()
            repo.playlistCache[url] = expected
            emit(expected)
        }

        val flow1 = ChannelDiskCache.wrapLoadChannelsFlow(repo, source, upstream)
        val flow2 = ChannelDiskCache.wrapLoadChannelsFlow(repo, source, upstream)

        val d1 = async {
            flow1.firstOrNull()
        }
        val d2 = async {
            flow2.firstOrNull()
        }

        // Wait until the single upstream fetch has actually started.
        withTimeout(2_000L) {
            while (upstreamCalls.get() == 0) {
                kotlinx.coroutines.delay(10L)
            }
        }
        kotlinx.coroutines.delay(60L)
        gate.complete(Unit)

        assertEquals(expected, d1.await())
        assertEquals(expected, d2.await())
        assertEquals(1, upstreamCalls.get())
    }

    @Test
    fun cancellingFirstColdCollectorDoesNotBreakSecondCollector() = kotlinx.coroutines.runBlocking {
        val url = "local://cancel-resilience-test"
        val repo = FakePlaylistRepository()
        val source = FakePlaylistSource("preset_india", url)
        val upstreamCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val expected = listOf("in_1", "in_2")

        val upstream = kotlinx.coroutines.flow.flow<List<Any>> {
            upstreamCalls.incrementAndGet()
            started.complete(Unit)
            gate.await()
            repo.playlistCache[url] = expected
            emit(expected)
        }

        val job1 = launch {
            ChannelDiskCache.wrapLoadChannelsFlow(repo, source, upstream).firstOrNull()
        }
        withTimeout(2_000L) { started.await() }

        // Mimic selectHomePlaylist / selectChannelPlaylist cancelling the earlier flatMapLatest collector.
        job1.cancel()
        job1.join()

        val result2 = async {
            ChannelDiskCache.wrapLoadChannelsFlow(repo, source, upstream).firstOrNull()
        }
        kotlinx.coroutines.delay(40L)
        gate.complete(Unit)

        assertEquals(expected, result2.await())
        assertEquals(1, upstreamCalls.get())
    }

    @Test
    fun emptyColdUpstreamFallsBackToConcurrentlyPopulatedCache() = kotlinx.coroutines.runBlocking {
        val url = "local://empty-fallback-test"
        val repo = FakePlaylistRepository()
        val source = FakePlaylistSource("preset_global", url)
        val expected = listOf("cached_1", "cached_2")

        val upstream = kotlinx.coroutines.flow.flow<List<Any>> {
            // Simulate timeout returning empty after another task populated playlistCache.
            repo.playlistCache[url] = expected
            emit(emptyList())
        }

        val emitted = ChannelDiskCache.wrapLoadChannelsFlow(repo, source, upstream).firstOrNull()
        assertEquals(expected, emitted)
    }

    private suspend fun <T> withTimeout(timeMillis: Long, block: suspend () -> T): T {
        return kotlinx.coroutines.withTimeout(timeMillis) { block() }
    }
}
