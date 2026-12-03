package app.carouselmaker.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.carouselmaker.data.MediaImporter
import app.carouselmaker.data.ProjectRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Decodes project media at a requested size, caching results. Reading [version] makes draws reactive.
 * See [ImageSizing] for why decodes are right-sized and why a cached tier is drawn while a sharper one loads.
 */
class ImageStore(private val repo: ProjectRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Cached tiers per "projectId/name", so lookups don't scan the cache every frame. */
    private val tiers = ConcurrentHashMap<String, MutableSet<Int>>()

    private val cache = object : LruCache<String, ImageBitmap>(ImageSizing.cacheBytes(Runtime.getRuntime().maxMemory())) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: ImageBitmap, newValue: ImageBitmap?) {
            if (newValue != null) return
            val at = key.lastIndexOf('@')
            tiers[key.substring(0, at)]?.remove(key.substring(at + 1).toIntOrNull())
        }
    }
    private val pending = Collections.synchronizedSet(HashSet<String>())

    var version by mutableIntStateOf(0)
        private set

    private fun base(projectId: String, name: String) = "$projectId/$name"
    private fun key(projectId: String, name: String, maxDim: Int) = "${base(projectId, name)}@$maxDim"

    private fun put(projectId: String, name: String, maxDim: Int, bmp: ImageBitmap) {
        tiers.getOrPut(base(projectId, name)) { Collections.synchronizedSet(HashSet()) }.add(maxDim)
        cache.put(key(projectId, name, maxDim), bmp)
    }

    /** File to decode for a media name (videos use their thumbnail). */
    private fun fileFor(projectId: String, name: String) =
        repo.mediaFile(projectId, if (name.endsWith(".mp4")) MediaImporter.thumbName(name) else name)

    /**
     * Non-blocking: returns the best cached bitmap for [maxDim] (a bigger tier, or a smaller one as a stand-in
     * while the sharp one decodes in the background), or null if nothing is cached yet.
     */
    fun get(projectId: String, name: String, maxDim: Int): ImageBitmap? {
        cache.get(key(projectId, name, maxDim))?.let { return it }
        val cached = tiers[base(projectId, name)]?.let { synchronized(it) { it.toList() } }.orEmpty()
        val (tier, needDecode) = ImageSizing.pickCached(cached, maxDim)
        val stand = tier?.let { cache.get(key(projectId, name, it)) }
        if (!needDecode && stand != null) return stand
        val k = key(projectId, name, maxDim)
        if (pending.add(k)) {
            scope.launch {
                try {
                    decode(projectId, name, maxDim)?.let {
                        put(projectId, name, maxDim, it)
                        version++
                    }
                } finally {
                    pending.remove(k)
                }
            }
        }
        return stand
    }

    fun getBlocking(projectId: String, name: String, maxDim: Int): ImageBitmap? {
        cache.get(key(projectId, name, maxDim))?.let { return it }
        val bmp = decode(projectId, name, maxDim) ?: return null
        put(projectId, name, maxDim, bmp)
        return bmp
    }

    fun invalidate(projectId: String, name: String) {
        val prefix = "${base(projectId, name)}@"
        cache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { cache.remove(it) }
        tiers.remove(base(projectId, name))
        version++
    }

    /** Decode at most [maxDim] px on the long side (power-of-two sampling, then an exact downscale). */
    private fun decode(projectId: String, name: String, maxDim: Int): ImageBitmap? = runCatching {
        val f = fileFor(projectId, name)
        if (!f.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = ImageSizing.sampleSize(bounds.outWidth, bounds.outHeight, maxDim) }
        val raw = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return null
        val (w, h) = ImageSizing.fitWithin(raw.width, raw.height, maxDim)
        val bmp = if (w == raw.width && h == raw.height) raw else Bitmap.createScaledBitmap(raw, w, h, true).also { if (it !== raw) raw.recycle() }
        bmp.asImageBitmap()
    }.getOrNull()
}
