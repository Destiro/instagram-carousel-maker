package app.carouselmaker

import app.carouselmaker.render.ImageSizing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSizingTest {
    private val mb = 1024L * 1024

    @Test fun sampleSizeKeepsLongSideAtLeastMaxDim() {
        assertEquals(1, ImageSizing.sampleSize(2560, 1920, 2200))
        assertEquals(2, ImageSizing.sampleSize(2560, 1920, 1024))
        assertEquals(8, ImageSizing.sampleSize(2560, 1920, 256))
    }

    @Test fun fitWithinDownscalesButNeverUpscales() {
        assertEquals(2048 to 1536, ImageSizing.fitWithin(2560, 1920, 2048))
        assertEquals(1536 to 2048, ImageSizing.fitWithin(1920, 2560, 2048))
        assertEquals(800 to 600, ImageSizing.fitWithin(800, 600, 2048))
    }

    @Test fun tierRoundsUpToPowerOfTwoWithinCap() {
        assertEquals(256, ImageSizing.tier(10f, 2048))
        assertEquals(512, ImageSizing.tier(300f, 2048))
        assertEquals(1024, ImageSizing.tier(1024f, 2048))
        assertEquals(2048, ImageSizing.tier(1500f, 2048))
        assertEquals(2048, ImageSizing.tier(9000f, 2048))
        assertEquals(1400, ImageSizing.tier(1300f, 1400))
    }

    @Test fun neededSourcePxMatchesCoverScale() {
        // 4:3 landscape into a 1080x1080 frame at 1 px/unit: height must fill 1080, so long side = 1440
        assertEquals(1440f, ImageSizing.neededSourcePx(1080f, 1080f, 1f, 4000, 3000)!!, 0.5f)
        // same frame zoomed out to a third
        assertEquals(480f, ImageSizing.neededSourcePx(1080f, 1080f, 1f / 3, 4000, 3000)!!, 0.5f)
        // cropping to the left half doubles what's needed
        assertEquals(2160f, ImageSizing.neededSourcePx(1080f, 1080f, 1f, 4000, 3000, cropR = 0.5f)!!, 0.5f)
        assertNull(ImageSizing.neededSourcePx(1080f, 1080f, 1f, 0, 0))
    }

    @Test fun pickCachedPrefersSmallestBigEnoughTier() {
        assertEquals(1024 to false, ImageSizing.pickCached(listOf(512, 1024, 2048), 700))
        assertEquals(1024 to true, ImageSizing.pickCached(listOf(256, 1024), 2048))
        assertEquals(null to true, ImageSizing.pickCached(emptyList(), 512))
    }

    @Test fun cacheBudgetScalesWithHeap() {
        assertEquals(48 * mb, ImageSizing.cacheBytes(64 * mb).toLong())
        assertEquals(256 * mb / 3, ImageSizing.cacheBytes(256 * mb).toLong())
        assertEquals(160 * mb, ImageSizing.cacheBytes(1024 * mb).toLong())
    }

    /** Regression for issue #1: 15 photos on screen must fit in the cache together, or the store thrashes. */
    @Test fun fifteenPhotosFitInCacheAtEditorZoom() {
        val budget = ImageSizing.cacheBytes(256 * mb) // a typical phone heap
        val photos = 15
        val imported = 2560 to 1920 // MediaImporter.MAX_EDGE

        // old behaviour: every photo requested at 2200 px, sampling never shrinks a 2560 px file
        val oldSample = ImageSizing.sampleSize(imported.first, imported.second, 2200)
        val oldBytes = photos * ImageSizing.bytesOf(imported.first / oldSample, imported.second / oldSample)
        assertTrue("old sizing should overflow the cache", oldBytes > budget)

        // new behaviour, worst case: zoomed so one 1080-wide slide fills a 1080 px screen,
        // and every photo is a full-slide cover photo
        fun bytesAt(pxPerUnit: Float): Long {
            val tier = ImageSizing.tier(ImageSizing.neededSourcePx(1080f, 1350f, pxPerUnit, imported.first, imported.second)!!, 2048)
            val (w, h) = ImageSizing.fitWithin(imported.first, imported.second, tier)
            return photos * ImageSizing.bytesOf(w, h)
        }
        // the whole carousel fitted on screen (default editor zoom)
        assertTrue("fitted view should fit the cache", bytesAt(0.3f) < budget)
        // only ~3 photos are visible at 1:1, but even all 15 drawn at that size stay bounded per photo
        val (w, h) = ImageSizing.fitWithin(imported.first, imported.second, 2048)
        assertFalse(ImageSizing.bytesOf(w, h) > budget / 6)
    }
}
