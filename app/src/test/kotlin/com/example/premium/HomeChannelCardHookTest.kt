package com.example.premium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeChannelCardHookTest {

    @Test
    fun xtreamVodMovieFlagShowsMovieBadge() {
        val isVod = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = true,
            id = "12345",
            streamUrl = "http://server:8080/movie/user/pass/12345.mp4",
            category = "Action"
        )
        assertTrue(isVod)
        assertEquals("MOVIE", HomeChannelCardHook.resolveBadgeLabel(isVod))
    }

    @Test
    fun savedRecentOrFavoriteVodMovieDetectedEvenWithoutFlag() {
        assertTrue(
            HomeChannelCardHook.isMovieOrVodChannel(
                isMovieOrVodFlag = false,
                id = "vod_991",
                streamUrl = "https://example.com/stream",
                category = "Action"
            )
        )
        assertTrue(
            HomeChannelCardHook.isMovieOrVodChannel(
                isMovieOrVodFlag = false,
                id = "custom_1",
                streamUrl = "http://host/movie/user/pass/777.mkv?token=abc",
                category = "Cinema"
            )
        )
        assertTrue(
            HomeChannelCardHook.isMovieOrVodChannel(
                isMovieOrVodFlag = false,
                id = "spiderman_1",
                streamUrl = "https://cdn.example.com/playlist.m3u8",
                category = "VOD Movies"
            )
        )
    }

    @Test
    fun xtreamLiveChannelAndM3uMoviesLiveChannelShowLiveBadge() {
        val xtreamLive = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "xtream_live_42",
            streamUrl = "http://server:8080/live/user/pass/42.ts",
            category = "Sports"
        )
        assertFalse(xtreamLive)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(xtreamLive))

        val liveMovieChannel = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "m3u_sony_max",
            streamUrl = "https://stream.example.com/sonymax/index.m3u8",
            category = "Movies"
        )
        assertFalse(liveMovieChannel)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(liveMovieChannel))
    }

    @Test
    fun recentDemoLiveAndXtreamLiveWithMp4OrLiveUrlAlwaysShowLiveBadge() {
        val demoLive = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "demo_live_skyline_intro",
            streamUrl = "https://assets.mixkit.co/videos/44498/44498-720.mp4",
            category = "Demo Showcase"
        )
        assertFalse(demoLive)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(demoLive))

        val xtreamLiveMp4 = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "xtream_8842",
            streamUrl = "http://server:8080/live/user/pass/8842.mp4",
            category = "Movies"
        )
        assertFalse(xtreamLiveMp4)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(xtreamLiveMp4))

        val xtreamLiveNoLiveSegment = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "xtream_901",
            streamUrl = "http://server:8080/user/pass/901.mp4",
            category = "24/7 VOD"
        )
        assertFalse(xtreamLiveNoLiveSegment)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(xtreamLiveNoLiveSegment))
    }

    @Test
    fun recentDemoVodAndXtreamVodAlwaysShowMovieBadge() {
        val demoVod = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "demo_vod_movie_intro",
            streamUrl = "https://www.w3schools.com/html/mov_bbb.mp4",
            category = "Demo Intro"
        )
        assertTrue(demoVod)
        assertEquals("MOVIE", HomeChannelCardHook.resolveBadgeLabel(demoVod))

        val xtreamVod = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = false,
            id = "vod_4455",
            streamUrl = "http://server:8080/movie/user/pass/4455.mp4",
            category = "Action"
        )
        assertTrue(xtreamVod)
        assertEquals("MOVIE", HomeChannelCardHook.resolveBadgeLabel(xtreamVod))
    }

    @Test
    fun recentChannelsRoomReconstructedDemoLiveWithIsMovieFlagStillShowsLiveBadge() {
        // Room observeRecents() calls Channel(...) without explicit `isMovieOrVod`, causing
        // Channel.<init>$default to compute `isMovieOrVod = true` from the `.mp4` suffix.
        val demoLiveReconstructed = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = true,
            id = "demo_live_skyline_intro",
            streamUrl = "https://assets.mixkit.co/videos/44498/44498-720.mp4",
            category = "Demo Showcase",
            name = "Skyline Flight Intro (Demo)"
        )
        assertFalse(demoLiveReconstructed)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(demoLiveReconstructed))

        // Even with a blank/legacy ID, Mixkit Demo Live metadata should still show LIVE.
        val demoLiveLegacyRow = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = true,
            id = "",
            streamUrl = "https://assets.mixkit.co/videos/44498/44498-720.mp4",
            category = "Demo Showcase",
            name = "Skyline Flight Intro (Demo)"
        )
        assertFalse(demoLiveLegacyRow)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(demoLiveLegacyRow))

        // Real Xtream Live channel reconstructed from Room with .mp4 URL and "24/7 VOD" category
        // should still render LIVE.
        val xtreamLiveReconstructed = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = true,
            id = "xtream_901",
            streamUrl = "http://server:8080/live/user/pass/901.mp4",
            category = "24/7 VOD"
        )
        assertFalse(xtreamLiveReconstructed)
        assertEquals("• LIVE", HomeChannelCardHook.resolveBadgeLabel(xtreamLiveReconstructed))

        // Real Xtream VOD reconstructed from Room must still render MOVIE.
        val xtreamVodReconstructed = HomeChannelCardHook.isMovieOrVodChannel(
            isMovieOrVodFlag = true,
            id = "vod_4455",
            streamUrl = "http://server:8080/movie/user/pass/4455.mp4",
            category = "Action",
            playlistName = "Xtream VOD: Demo"
        )
        assertTrue(xtreamVodReconstructed)
        assertEquals("MOVIE", HomeChannelCardHook.resolveBadgeLabel(xtreamVodReconstructed))
    }
}
