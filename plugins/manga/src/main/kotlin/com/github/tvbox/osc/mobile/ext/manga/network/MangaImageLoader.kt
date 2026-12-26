package com.github.tvbox.osc.mobile.ext.manga.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

data class DecodedMangaImage(
    val tiles: List<ImageBitmap>,
    val totalWidth: Int,
    val totalHeight: Int,
) {
    val aspectRatio: Float
        get() = if (totalHeight > 0 && totalWidth > 0) {
            (totalWidth.toFloat() / totalHeight.toFloat()).coerceIn(0.08f, 4.0f)
        } else {
            0.7f
        }
}

/**
 * 旗舰漫画高清图像加载、防盗链磁盘缓存与超长条漫 GPU 分块解码器：
 * - 支持自定义防盗链 Header（Referer / Cookie / Basic Auth / X-API-Key）与本地 CBZ/ZIP/EPUB 归档流
 * - 双层缓存：内存 LRU 位图缓存 + `filesDir/manga_ext/img_cache` 持久化文件缓存
 * - **超长条漫自动分片 (`BitmapRegionDecoder`)**：单张高度超过 3200px 的韩漫/国漫长条图自动无损切分为多块纹理，
 *   彻底杜绝 Android 硬件加速 Canvas `Bitmap too large to be uploaded into a texture` 白屏或崩溃
 * - **宽高比记忆 (`aspectRatioCache`)**：记住每页真实宽高比，上下滚动回收复用时 0 跳帧
 */
object MangaImageLoader {
    private const val MAX_DECODE_WIDTH = 1800
    private const val MAX_TILE_HEIGHT = 2800

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val foregroundSemaphore = Semaphore(6)
    private val prefetchSemaphore = Semaphore(2)
    private val inFlightBytes = ConcurrentHashMap<String, CompletableDeferred<File>>()
    private val aspectRatioCache = ConcurrentHashMap<String, Float>()

    private val maxCacheKb: Int = run {
        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        (maxMemKb / 7).coerceIn(24 * 1024, 96 * 1024)
    }

    private val bitmapCache = object : LruCache<String, DecodedMangaImage>(maxCacheKb) {
        override fun sizeOf(key: String, value: DecodedMangaImage): Int {
            var bytes = 0L
            for (tile in value.tiles) {
                bytes += tile.width.toLong() * tile.height.toLong() * 4L
            }
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun cacheKeyForPage(page: MangaPage): String =
        if (page.localArchivePath.isNotEmpty()) {
            "local_" + MangaHttp.md5Hex("${page.localArchivePath}|${page.archiveEntryName}")
        } else {
            "net_" + MangaHttp.md5Hex(page.imageUrl)
        }

    fun cacheKeyForCover(url: String): String =
        "cov_" + MangaHttp.md5Hex(url)

    fun getCachedDecoded(key: String): DecodedMangaImage? = bitmapCache.get(key)

    fun getRememberedAspectRatio(key: String, fallback: Float = 0.70f): Float =
        aspectRatioCache[key] ?: fallback

    fun invalidateKey(key: String) {
        bitmapCache.remove(key)
        runCatching {
            val f = File(MangaStore.imageCacheDirectory(), "$key.img")
            if (f.isFile) f.delete()
        }
    }

    suspend fun loadCover(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        val key = cacheKeyForCover(url)
        bitmapCache.get(key)?.tiles?.firstOrNull()?.let { return@withContext it }

        if (url.startsWith("local-archive://")) {
            val payload = url.removePrefix("local-archive://")
            val sep = payload.indexOf("::")
            if (sep > 0) {
                val archivePath = payload.substring(0, sep)
                val entryName = payload.substring(sep + 2)
                val bytes = readZipEntryBytes(File(archivePath), entryName)
                if (bytes.isNotEmpty()) {
                    val bmp = decodeCoverBitmap(bytes) ?: return@withContext null
                    val img = bmp.asImageBitmap()
                    bitmapCache.put(key, DecodedMangaImage(listOf(img), img.width, img.height))
                    return@withContext img
                }
            }
            return@withContext null
        }

        val diskFile = ensureNetworkFileCached(key, url, headers, highPriority = true)
        val bmp = decodeCoverFile(diskFile) ?: return@withContext null
        val img = bmp.asImageBitmap()
        bitmapCache.put(key, DecodedMangaImage(listOf(img), img.width, img.height))
        img
    }

    suspend fun loadPage(
        page: MangaPage,
        forceReload: Boolean = false,
    ): DecodedMangaImage = withContext(Dispatchers.IO) {
        val key = cacheKeyForPage(page)
        if (forceReload) {
            invalidateKey(key)
        } else {
            bitmapCache.get(key)?.let { return@withContext it }
        }

        val decoded = if (page.localArchivePath.isNotEmpty()) {
            val bytes = readZipEntryBytes(File(page.localArchivePath), page.archiveEntryName)
            if (bytes.isEmpty()) error("本地压缩包图片为空")
            decodeTallSafeFromBytes(bytes)
        } else {
            if (page.imageUrl.isBlank()) error("图片地址为空")
            val file = ensureNetworkFileCached(key, page.imageUrl, page.headers, highPriority = true)
            decodeTallSafeFromFile(file) ?: run {
                // Corrupted or HTML challenge cached file: delete and throw cleanly
                file.delete()
                error("图片解码失败")
            }
        } ?: error("无法解码漫画图片")

        aspectRatioCache[key] = decoded.aspectRatio
        bitmapCache.put(key, decoded)
        decoded
    }

    /**
     * 后台静默预下载后续图片到磁盘（不挤占当前内存 Bitmap 池，滑到时磁盘直读秒开）
     */
    fun prefetchPagesToDisk(pages: List<MangaPage>) {
        if (pages.isEmpty()) return
        for (p in pages) {
            if (p.localArchivePath.isNotEmpty() || p.imageUrl.isBlank()) continue
            val key = cacheKeyForPage(p)
            val diskFile = File(MangaStore.imageCacheDirectory(), "$key.img")
            if (diskFile.isFile && diskFile.length() > 256L) continue
            bgScope.launch {
                runCatching { ensureNetworkFileCached(key, p.imageUrl, p.headers, highPriority = false) }
            }
        }
    }

    suspend fun downloadPageToDiskBlocking(page: MangaPage): Boolean = withContext(Dispatchers.IO) {
        if (page.localArchivePath.isNotEmpty()) return@withContext true
        if (page.imageUrl.isBlank()) return@withContext false
        val key = cacheKeyForPage(page)
        runCatching {
            val f = ensureNetworkFileCached(key, page.imageUrl, page.headers, highPriority = false)
            f.isFile && f.length() > 128L
        }.getOrDefault(false)
    }

    private suspend fun ensureNetworkFileCached(
        key: String,
        url: String,
        headers: Map<String, String>,
        highPriority: Boolean = true,
    ): File {
        val dir = MangaStore.imageCacheDirectory()
        val target = File(dir, "$key.img")
        if (target.isFile && target.length() > 128L) return target

        val existing = inFlightBytes[key]
        if (existing != null) return existing.await()

        val deferred = CompletableDeferred<File>()
        val prev = inFlightBytes.putIfAbsent(key, deferred)
        if (prev != null) return prev.await()

        val sem = if (highPriority) foregroundSemaphore else prefetchSemaphore
        try {
            val file = sem.withPermit {
                if (target.isFile && target.length() > 128L) {
                    target
                } else {
                    val bytes = fetchImageWithMultiUrlFallback(url, headers)
                    val tmp = File(dir, "$key.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(target)) {
                        target.writeBytes(bytes)
                        tmp.delete()
                    }
                    target
                }
            }
            deferred.complete(file)
            return file
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightBytes.remove(key, deferred)
        }
    }

    /**
     * 通用多节点候选图片拉取：支持外部图源以 `url1||url2||url3` 返回主备图床地址，零站点耦合自动容灾切换
     */
    private fun fetchImageWithMultiUrlFallback(url: String, headers: Map<String, String>): ByteArray {
        val candidates = url.split("||").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (candidates.size <= 1) {
            return MangaHttp.getImageBytes(candidates.firstOrNull() ?: url, headers = headers)
        }
        var lastErr: Throwable? = null
        for (candidate in candidates) {
            try {
                return MangaHttp.getImageBytes(candidate, headers = headers)
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw lastErr ?: IllegalStateException("图床连接失败")
    }

    private fun readZipEntryBytes(archiveFile: File, entryName: String): ByteArray {
        if (!archiveFile.isFile) return ByteArray(0)
        return runCatching {
            ZipFile(archiveFile).use { zip ->
                val entry = zip.getEntry(entryName) ?: return ByteArray(0)
                zip.getInputStream(entry).use { it.readBytes() }
            }
        }.getOrDefault(ByteArray(0))
    }

    private fun decodeCoverFile(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxWidth = 540, maxHeight = 800)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    private fun decodeCoverBitmap(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxWidth = 540, maxHeight = 800)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()

    private fun decodeTallSafeFromFile(file: File): DecodedMangaImage? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var widthSample = 1
        while (srcW / (widthSample * 2) >= MAX_DECODE_WIDTH) {
            widthSample *= 2
        }

        val scaledH = srcH / widthSample
        if (scaledH > MAX_TILE_HEIGHT) {
            // Use BitmapRegionDecoder for ultra-tall Webtoon strips!
            @Suppress("DEPRECATION")
            val regionDecoder = BitmapRegionDecoder.newInstance(file.absolutePath, false)
            if (regionDecoder != null) {
                try {
                    val tiles = ArrayList<ImageBitmap>()
                    val stepSrcY = MAX_TILE_HEIGHT * widthSample
                    var y = 0
                    var decodedW = 0
                    var decodedTotalH = 0
                    while (y < srcH) {
                        val bottom = minOf(y + stepSrcY, srcH)
                        val rect = Rect(0, y, srcW, bottom)
                        val opts = BitmapFactory.Options().apply {
                            inSampleSize = widthSample
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        val piece = regionDecoder.decodeRegion(rect, opts)
                        if (piece != null) {
                            decodedW = maxOf(decodedW, piece.width)
                            decodedTotalH += piece.height
                            tiles += piece.asImageBitmap()
                        }
                        y = bottom
                    }
                    if (tiles.isNotEmpty()) {
                        return DecodedMangaImage(tiles, decodedW, decodedTotalH)
                    }
                } finally {
                    regionDecoder.recycle()
                }
            }
        }

        // Standard page (or fallback if format e.g. animated WebP unsupported by RegionDecoder)
        val safeSample = calculateInSampleSize(srcW, srcH, maxWidth = MAX_DECODE_WIDTH, maxHeight = 4000)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = safeSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        sliceBitmapIfNeeded(bmp)
    }.getOrNull()

    private fun decodeTallSafeFromBytes(bytes: ByteArray): DecodedMangaImage? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var widthSample = 1
        while (srcW / (widthSample * 2) >= MAX_DECODE_WIDTH) {
            widthSample *= 2
        }

        val scaledH = srcH / widthSample
        if (scaledH > MAX_TILE_HEIGHT) {
            @Suppress("DEPRECATION")
            val regionDecoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            if (regionDecoder != null) {
                try {
                    val tiles = ArrayList<ImageBitmap>()
                    val stepSrcY = MAX_TILE_HEIGHT * widthSample
                    var y = 0
                    var decodedW = 0
                    var decodedTotalH = 0
                    while (y < srcH) {
                        val bottom = minOf(y + stepSrcY, srcH)
                        val opts = BitmapFactory.Options().apply {
                            inSampleSize = widthSample
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        val piece = regionDecoder.decodeRegion(Rect(0, y, srcW, bottom), opts)
                        if (piece != null) {
                            decodedW = maxOf(decodedW, piece.width)
                            decodedTotalH += piece.height
                            tiles += piece.asImageBitmap()
                        }
                        y = bottom
                    }
                    if (tiles.isNotEmpty()) {
                        return DecodedMangaImage(tiles, decodedW, decodedTotalH)
                    }
                } finally {
                    regionDecoder.recycle()
                }
            }
        }

        val safeSample = calculateInSampleSize(srcW, srcH, maxWidth = MAX_DECODE_WIDTH, maxHeight = 4000)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = safeSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        sliceBitmapIfNeeded(bmp)
    }.getOrNull()

    private fun sliceBitmapIfNeeded(bmp: Bitmap): DecodedMangaImage {
        if (bmp.height <= MAX_TILE_HEIGHT) {
            val img = bmp.asImageBitmap()
            return DecodedMangaImage(listOf(img), img.width, img.height)
        }
        val tiles = ArrayList<ImageBitmap>()
        var y = 0
        val w = bmp.width
        val totalH = bmp.height
        while (y < totalH) {
            val h = minOf(MAX_TILE_HEIGHT, totalH - y)
            val sub = Bitmap.createBitmap(bmp, 0, y, w, h)
            tiles += sub.asImageBitmap()
            y += h
        }
        bmp.recycle()
        return DecodedMangaImage(tiles, w, totalH)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= maxWidth || height / (sample * 2) >= maxHeight) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }
}
