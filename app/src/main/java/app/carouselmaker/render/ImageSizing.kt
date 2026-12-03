package app.carouselmaker.render

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure sizing maths for [ImageStore], kept free of Android types so it can be unit tested.
 *
 * Background (issue #1): the editor used to ask for every photo at 2200 px, and the decoder's power-of-two
 * sampling never shrank a 2560 px import, so each photo cost ~20 MB. A 96 MB cache held about four of them;
 * with 10-15 photos every finished decode evicted another photo that was on screen, the redraw asked for it
 * again, and the store looped forever (flicker + a hot phone). Photos are now decoded at the size they are
 * actually shown, in a few fixed tiers, and drawn from any cached tier while a sharper one loads.
 */
object ImageSizing {
    /** Smallest decode tier. Thumbnails ask for less and are served by this tier. */
    const val MIN_TIER = 256

    /** Largest power-of-two `inSampleSize` that keeps the long side at least [maxDim]. */
    fun sampleSize(srcW: Int, srcH: Int, maxDim: Int): Int {
        var sample = 1
        while (max(srcW, srcH) / (sample * 2) >= maxDim) sample *= 2
        return sample
    }

    /** Size that fits [w]x[h] inside [maxDim] on the long side (never upscales). */
    fun fitWithin(w: Int, h: Int, maxDim: Int): Pair<Int, Int> {
        val long = max(w, h)
        if (long <= maxDim || long <= 0) return w to h
        val s = maxDim.toFloat() / long
        return max(1, (w * s).roundToInt()) to max(1, (h * s).roundToInt())
    }

    /** Round a needed pixel size up to a power-of-two tier in [MIN_TIER, cap], so zooming doesn't create endless cache keys. */
    fun tier(neededPx: Float, cap: Int): Int {
        var t = MIN_TIER
        while (t < neededPx && t < cap) t *= 2
        return minOf(t, max(cap, MIN_TIER))
    }

    /**
     * Long-side source pixels needed so a photo drawn "cover" into a frame of [frameW]x[frameH] canvas units,
     * cropped to the given fractions, is sharp at [pxPerUnit] screen pixels per canvas unit.
     * [mw]/[mh] are the media's dimensions (only their ratio matters); returns null when unknown.
     */
    fun neededSourcePx(
        frameW: Float, frameH: Float, pxPerUnit: Float,
        mw: Int, mh: Int,
        cropL: Float = 0f, cropT: Float = 0f, cropR: Float = 1f, cropB: Float = 1f,
    ): Float? {
        if (mw <= 0 || mh <= 0 || frameW <= 0f || frameH <= 0f) return null
        val cw = (cropR - cropL).takeIf { it > 0.01f } ?: 1f
        val ch = (cropB - cropT).takeIf { it > 0.01f } ?: 1f
        val long = max(mw, mh).toFloat()
        // cover scale: the cropped region must fill the frame on both axes
        val needW = frameW * pxPerUnit / cw * (long / mw)
        val needH = frameH * pxPerUnit / ch * (long / mh)
        return max(needW, needH)
    }

    /**
     * Pick a cached tier to draw for a request of [want] px: the smallest cached tier that is at least [want]
     * (no decode needed), else the largest smaller one as a stand-in while the sharp one loads.
     * Returns the chosen tier and whether a decode is still needed.
     */
    fun pickCached(cached: Collection<Int>, want: Int): Pair<Int?, Boolean> {
        val bigEnough = cached.filter { it >= want }.minOrNull()
        if (bigEnough != null) return bigEnough to false
        return cached.maxOrNull() to true
    }

    /** Cache budget for decoded photos: a third of the app heap, kept between 48 and 160 MB. */
    fun cacheBytes(maxHeapBytes: Long): Int =
        (maxHeapBytes / 3).coerceIn(48L * 1024 * 1024, 160L * 1024 * 1024).toInt()

    fun bytesOf(w: Int, h: Int): Long = w.toLong() * h * 4
}
