package com.example.premium

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamDemoHookTest {

    @Suppress("unused")
    private class FakeChannel(
        private val id: String,
        private val playlistName: String,
        private val streamUrl: String
    ) {
        fun getId(): String = id
        fun getPlaylistName(): String = playlistName
        fun getStreamUrl(): String = streamUrl
    }

    @Test
    fun demoLiveAndVodChannelsAreRecognizedAsXtreamAfterSwitchingAccount() {
        val demoLive = FakeChannel(
            id = "demo_live_skyline_intro",
            playlistName = "Demo TV",
            streamUrl = "https://assets.mixkit.co/videos/44498/44498-720.mp4"
        )
        val demoVod = FakeChannel(
            id = "demo_vod_movie_intro",
            playlistName = "Demo TV",
            streamUrl = "https://www.w3schools.com/html/mov_bbb.mp4"
        )

        // Simulate switching to a different Xtream account whose IDs/URLs do not contain the demo video
        val otherAccountIds = setOf("xtream_101", "vod_202")
        val otherAccountUrls = setOf("http://server:80/live/u/p/101.ts")

        assertTrue(XtreamDemoHook.isXtreamChannelItem(demoLive, otherAccountIds, otherAccountUrls))
        assertTrue(XtreamDemoHook.isXtreamChannelItem(demoVod, otherAccountIds, otherAccountUrls))
    }

    @Test
    fun regularPlaylistChannelsAreNotMisclassifiedAsXtream() {
        val indiaChannel = FakeChannel(
            id = "in_dd_news",
            playlistName = "India Channels",
            streamUrl = "https://example.com/ddnews.m3u8"
        )
        assertFalse(
            XtreamDemoHook.isXtreamChannelItem(
                indiaChannel,
                setOf("xtream_101"),
                setOf("http://server:80/live/u/p/101.ts")
            )
        )
    }
}
