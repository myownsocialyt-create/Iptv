package com.example.premium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FiamImageLoaderHelperTest {

    @Test
    fun normalizeInitialUrl_handlesGoogleDriveDropboxAndGithub() {
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOpQrStUvWxYz",
            FiamImageLoaderHelper.normalizeInitialUrl(
                "  \"https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz/view?usp=sharing\"  "
            )
        )
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOpQrStUvWxYz",
            FiamImageLoaderHelper.normalizeInitialUrl(
                "https://drive.google.com/open?id=1AbCdEfGhIjKlMnOpQrStUvWxYz"
            )
        )
        assertEquals(
            "https://www.dropbox.com/s/abc/banner.png?raw=1",
            FiamImageLoaderHelper.normalizeInitialUrl(
                "https://www.dropbox.com/s/abc/banner.png?dl=0"
            )
        )
        assertEquals(
            "https://raw.githubusercontent.com/user/repo/main/promo.png",
            FiamImageLoaderHelper.normalizeInitialUrl(
                "https://github.com/user/repo/blob/main/promo.png"
            )
        )
        assertEquals(
            "https://cdn.example.com/banner.webp",
            FiamImageLoaderHelper.normalizeInitialUrl("//cdn.example.com/banner.webp")
        )
    }

    @Test
    fun extractImageUrlFromHtml_parsesOgAndTwitterMetaAndResolvesRelative() {
        val htmlOg = """
            <html><head>
            <meta property="og:image" content="https://i.ibb.co/xyz/poster.jpg?w=100&amp;q=80" />
            </head></html>
        """.trimIndent()
        assertEquals(
            "https://i.ibb.co/xyz/poster.jpg?w=100&q=80",
            FiamImageLoaderHelper.extractImageUrlFromHtml(htmlOg, "https://ibb.co/xyz")
        )

        val htmlReversed = """
            <html><head>
            <meta content="/assets/hero.png" name="twitter:image" />
            </head></html>
        """.trimIndent()
        assertEquals(
            "https://example.com/assets/hero.png",
            FiamImageLoaderHelper.extractImageUrlFromHtml(htmlReversed, "https://example.com/share/1")
        )

        assertNull(
            FiamImageLoaderHelper.extractImageUrlFromHtml("<html><body>No image</body></html>", "https://example.com")
        )
    }

    @Test
    fun calculateTargetDimensions_preservesAspectRatioAndDownsamplesLargeImages() {
        assertEquals(
            800 to 600,
            FiamImageLoaderHelper.calculateTargetDimensions(800, 600, maxDim = 1440)
        )
        assertEquals(
            1440 to 1080,
            FiamImageLoaderHelper.calculateTargetDimensions(4000, 3000, maxDim = 1440)
        )
        assertEquals(
            720 to 1440,
            FiamImageLoaderHelper.calculateTargetDimensions(2000, 4000, maxDim = 1440)
        )
        assertEquals(
            0 to 0,
            FiamImageLoaderHelper.calculateTargetDimensions(0, 500, maxDim = 1440)
        )
    }

    @Test
    fun calculateInSampleSize_powersOfTwoKeepDetailWithoutOom() {
        assertEquals(1, FiamImageLoaderHelper.calculateInSampleSize(1200, 900, maxDim = 1440))
        assertEquals(2, FiamImageLoaderHelper.calculateInSampleSize(4000, 3000, maxDim = 1440))
        assertEquals(4, FiamImageLoaderHelper.calculateInSampleSize(8000, 6000, maxDim = 1440))
    }

    @Test
    fun notificationImageUrlNormalization_handlesCloudLinksQuotesAndBlanks() {
        assertEquals(
            "",
            NotificationSyncBridge.normalizeNotificationImageUrl(null)
        )
        assertEquals(
            "",
            NotificationSyncBridge.normalizeNotificationImageUrl("   ")
        )
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOpQrStUvWxYz",
            NotificationSyncBridge.normalizeNotificationImageUrl(
                " 'https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz/view?usp=drive_link' "
            )
        )
        assertEquals(
            "https://www.dropbox.com/s/xyz/hero.svg?raw=1",
            NotificationSyncBridge.normalizeNotificationImageUrl(
                "https://www.dropbox.com/s/xyz/hero.svg?dl=0"
            )
        )
        assertEquals(
            "https://raw.githubusercontent.com/org/app/main/banner.png",
            NotificationSyncBridge.normalizeNotificationImageUrl(
                "https://github.com/org/app/blob/main/banner.png"
            )
        )
        assertEquals(
            "https://cdn.example.com/notify.webp",
            NotificationSyncBridge.normalizeNotificationImageUrl("//cdn.example.com/notify.webp")
        )
    }
}
