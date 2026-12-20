package com.fishfy.wtmonitorterminal.data.maps

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.sqrt

/** Conservative visual identity matching for already-installed maps only. */
internal class MapIdentity {
    /**
     * Return a map only when exactly one installed catalog entry has a reliable identity match.
     * The caller owns the IO dispatcher. Visual sampling is capped at a 512px long side; alpha
     * is verified in bounded strips before accepting a downsampled PNG. Cache keys are content hashes.
     */
    suspend fun match(bytes: ByteArray, catalog: List<LibraryMap>): LibraryMap? {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
        val sourceHash = sha256(bytes, context::ensureActive)
        if (rejected(sourceHash)) return null
        val source = cached(sourceHash)?.takeIf { it.fine != null } ?: try {
            decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), { bytes.inputStream() }, context::ensureActive)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        // ByteArray is normally immutable once published by GameClient, but do not cache or return
        // an answer if a caller mutates it while the native decoder is running.
        context.ensureActive()
        if (sourceHash != sha256(bytes, context::ensureActive)) return null
        cache(sourceHash, source)

        // A low-contrast source cannot qualify for visual matching. As the library grows,
        // avoid decoding unrelated maps; only equal-length files could have identical bytes.
        val exactOnly = source.texture < MIN_VISUAL_TEXTURE
        val seen = hashSetOf<String>()
        var match: Pair<LibraryMap, String>? = null
        for (entry in catalog) {
            context.ensureActive()
            val directory = entry.directory ?: continue
            val base = directory.resolve("base.png")
            val fingerprint = try {
                if (!seen.add(directory.canonicalPath) || !base.isFile) continue
                val length = base.length()
                if (length !in 1L..MAX_IMAGE_BYTES || (exactOnly && length != bytes.size.toLong())) continue
                sha256(base, context::ensureActive)
            } catch (_: IOException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
            // The source already passed format, dimensions, opacity and minimum texture checks.
            // Only different bytes need visual comparison. Never return the first exact hit:
            // another directory may contain the same map, including a re-encoded copy.
            if (fingerprint != sourceHash) {
                if (exactOnly || rejected(fingerprint)) continue
                val candidate = cached(fingerprint) ?: fileSummary(base, fingerprint, context::ensureActive)
                    ?: continue
                if (!passesCoarseFilter(source, candidate)) continue
                val detailed = candidate.takeIf { it.fine != null }
                    ?: fileSummary(base, fingerprint, context::ensureActive) ?: continue
                if (!visuallyMatches(source, detailed, context::ensureActive)) continue
            }
            context.ensureActive()
            if (match != null) return null
            match = entry to fingerprint
        }
        context.ensureActive()
        val (entry, fingerprint) = match ?: return null
        return try {
            entry.takeIf { sha256(entry.directory!!.resolve("base.png"), context::ensureActive) == fingerprint }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun fileSummary(file: File, fingerprint: String, checkCancelled: () -> Unit): Summary? = try {
        val value = decode(ImageDecoder.createSource(file), { file.inputStream() }, checkCancelled)
        // An update between the streaming hash and native decode must never be cached under
        // the earlier content's fingerprint.
        if (sha256(file, checkCancelled) == fingerprint) {
            cache(fingerprint, value)
            value
        } else null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun decode(
        source: ImageDecoder.Source,
        open: () -> InputStream,
        checkCancelled: () -> Unit
    ): Summary? {
        var decoded: Bitmap? = null
        var fine: Bitmap? = null
        var sourceWidth = 0
        var sourceHeight = 0
        var hasAlpha = false
        return try {
            decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                checkCancelled()
                val width = info.size.width
                val height = info.size.height
                sourceWidth = width
                sourceHeight = height
                require(!info.isAnimated && (info.mimeType == "image/jpeg" || info.mimeType == "image/png"))
                require(width >= MIN_IMAGE_SIDE && height >= MIN_IMAGE_SIDE)
                require(width <= MAX_IMAGE_SIDE && height <= MAX_IMAGE_SIDE)
                if (info.mimeType == "image/png") hasAlpha = open().use { pngHasAlpha(it, checkCancelled) }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val longSide = max(width, height)
                if (longSide > SAMPLE_SIDE) {
                    decoder.setTargetSize(
                        (width.toLong() * SAMPLE_SIDE / longSide).toInt().coerceAtLeast(1),
                        (height.toLong() * SAMPLE_SIDE / longSide).toInt().coerceAtLeast(1)
                    )
                }
            }
            checkCancelled()
            val image = requireNotNull(decoded)
            if (hasAlpha && !isOpaque(image, checkCancelled)) return null
            if (hasAlpha && max(sourceWidth, sourceHeight) > SAMPLE_SIDE &&
                !opaqueBeforeSampling(open, checkCancelled)) return null
            fine = Bitmap.createScaledBitmap(image, FINE_SIDE, FINE_SIDE, true)
            val fineRgb = rgbBytes(fine, checkCancelled)
            val coarseRgb = coarseRgb(fineRgb, checkCancelled)
            val texture = texture(fineRgb, checkCancelled)
            // Exclude near-flat placeholders even for identical bytes. This minimum is
            // independent of the stronger contrast required for comparing different images.
            if (texture < MIN_EXACT_TEXTURE) null else Summary(
                width = sourceWidth,
                height = sourceHeight,
                coarse = coarseRgb,
                fine = fineRgb,
                texture = texture
            )
        } finally {
            if (fine !== decoded) fine?.recycle()
            decoded?.recycle()
        }
    }

    /** Area-average the fine image, so the coarse filter does not depend on a few sampled pixels. */
    private fun coarseRgb(fine: ByteArray, checkCancelled: () -> Unit): ByteArray {
        val scale = FINE_SIDE / COARSE_SIDE
        val count = scale * scale
        val output = ByteArray(COARSE_SIDE * COARSE_SIDE * 3)
        for (y in 0 until COARSE_SIDE) {
            checkCancelled()
            for (x in 0 until COARSE_SIDE) for (channel in 0 until 3) {
                var sum = 0
                for (dy in 0 until scale) for (dx in 0 until scale) {
                    sum += fine[((y * scale + dy) * FINE_SIDE + x * scale + dx) * 3 + channel].toInt() and 255
                }
                output[(y * COARSE_SIDE + x) * 3 + channel] = ((sum + count / 2) / count).toByte()
            }
        }
        return output
    }

    // One transparent pixel may disappear entirely when ImageDecoder samples a large PNG. Do not
    // reject every RGBA file: many real maps carry an entirely opaque alpha channel.
    @Suppress("DEPRECATION") // The one-argument overload requires API 31; we also support API 30.
    private fun opaqueBeforeSampling(open: () -> InputStream, checkCancelled: () -> Unit): Boolean {
        checkCancelled()
        val decoder = open().use { BitmapRegionDecoder.newInstance(it, false) } ?: return false
        try {
            val width = decoder.width
            val height = decoder.height
            if (width !in MIN_IMAGE_SIDE..MAX_IMAGE_SIDE || height !in MIN_IMAGE_SIDE..MAX_IMAGE_SIDE) return false
            val rows = MAX_STRIP_PIXELS / width
            for (y in 0 until height step rows) {
                checkCancelled()
                val rect = Rect(0, y, width, minOf(height, y + rows))
                val strip = decoder.decodeRegion(rect, null) ?: return false
                try {
                    if (!isOpaque(strip, checkCancelled)) return false
                } finally { strip.recycle() }
            }
            return true
        } finally { decoder.recycle() }
    }

    private fun isOpaque(bitmap: Bitmap, checkCancelled: () -> Unit): Boolean {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            if (y and 15 == 0) checkCancelled()
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            if (row.any { (it ushr 24) != 255 }) return false
        }
        return true
    }

    private fun rgbBytes(bitmap: Bitmap, checkCancelled: () -> Unit): ByteArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val output = ByteArray(pixels.size * 3)
        for (i in pixels.indices) {
            if (i and 0x3fff == 0) checkCancelled()
            val color = pixels[i]
            val out = i * 3
            output[out] = (color ushr 16).toByte()
            output[out + 1] = (color ushr 8).toByte()
            output[out + 2] = color.toByte()
        }
        return output
    }

    private fun texture(rgb: ByteArray, checkCancelled: () -> Unit): Double {
        var sum = 0.0
        var sumSquares = 0.0
        var i = 0
        while (i < rgb.size) {
            if (i and 0x3fff == 0) checkCancelled()
            val gray = ((rgb[i].toInt() and 255) + (rgb[i + 1].toInt() and 255) +
                (rgb[i + 2].toInt() and 255)) / 3.0
            sum += gray
            sumSquares += gray * gray
            i += 3
        }
        val count = rgb.size / 3.0
        return sqrt((sumSquares / count - (sum / count) * (sum / count)).coerceAtLeast(0.0))
    }

    private fun passesCoarseFilter(a: Summary, b: Summary): Boolean {
        if (a.width.toLong() * b.height != b.width.toLong() * a.height) return false
        if (minOf(a.texture, b.texture) < MIN_VISUAL_TEXTURE) return false
        return meanAbsoluteDifference(a.coarse, b.coarse) <= COARSE_MEAN_LIMIT
    }

    private fun visuallyMatches(a: Summary, b: Summary, checkCancelled: () -> Unit): Boolean {
        val fineA = requireNotNull(a.fine)
        val fineB = requireNotNull(b.fine)
        var absolute = 0L
        var squared = 0.0
        var maximum = 0
        for (i in fineA.indices) {
            if (i and 0x3fff == 0) checkCancelled()
            val delta = kotlin.math.abs((fineA[i].toInt() and 255) - (fineB[i].toInt() and 255))
            absolute += delta
            squared += delta.toDouble() * delta
            maximum = max(maximum, delta)
        }
        val channels = fineA.size.toDouble()
        if (absolute / channels > FINE_MEAN_LIMIT || squared / channels > FINE_MSE_LIMIT ||
            maximum > MAX_CHANNEL_DELTA
        ) return false

        for (by in 0 until FINE_SIDE step BLOCK_SIDE) {
            checkCancelled()
            for (bx in 0 until FINE_SIDE step BLOCK_SIDE) {
                var blockAbsolute = 0L
                for (y in by until by + BLOCK_SIDE) {
                    for (x in bx until bx + BLOCK_SIDE) {
                        val start = (y * FINE_SIDE + x) * 3
                        repeat(3) { channel ->
                            blockAbsolute += kotlin.math.abs(
                                (fineA[start + channel].toInt() and 255) -
                                    (fineB[start + channel].toInt() and 255)
                            )
                        }
                    }
                }
                if (blockAbsolute / (BLOCK_SIDE * BLOCK_SIDE * 3.0) > BLOCK_MEAN_LIMIT) return false
            }
        }
        return true
    }

    private fun meanAbsoluteDifference(a: ByteArray, b: ByteArray): Double {
        var total = 0L
        for (i in a.indices) total += kotlin.math.abs((a[i].toInt() and 255) - (b[i].toInt() and 255))
        return total / a.size.toDouble()
    }

    private fun sha256(bytes: ByteArray, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var offset = 0
        while (offset < bytes.size) {
            checkCancelled()
            val count = minOf(HASH_CHUNK, bytes.size - offset)
            digest.update(bytes, offset, count)
            offset += count
        }
        return digest.hex()
    }

    private fun sha256(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_CHUNK)
        var total = 0L
        file.inputStream().use { input ->
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_IMAGE_BYTES) throw IOException("Map image is too large")
                digest.update(buffer, 0, count)
            }
        }
        return digest.hex()
    }

    private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

    // Some Android versions expose an APNG as a static PNG. acTL and tRNS precede the first IDAT.
    // Read the same bounded header for both game bytes and files, including palette transparency.
    private fun pngHasAlpha(stream: InputStream, checkCancelled: () -> Unit): Boolean {
        val input = DataInputStream(stream.buffered())
        val header = ByteArray(33) // signature + IHDR + CRC
        input.readFully(header)
        require(PNG_SIGNATURE.indices.all { header[it] == PNG_SIGNATURE[it] })
        require(String(header, 12, 4, Charsets.US_ASCII) == "IHDR")
        var alpha = header[25].toInt() == 4 || header[25].toInt() == 6
        var remaining = PNG_HEADER_LIMIT - header.size
        val type = ByteArray(4)
        while (remaining >= 8) {
            checkCancelled()
            val length = input.readInt()
            require(length >= 0)
            input.readFully(type)
            when (String(type, Charsets.US_ASCII)) {
                "acTL" -> throw IllegalArgumentException("Animated map")
                "tRNS" -> alpha = true
                "IDAT" -> return alpha
            }
            require(length <= remaining - 12)
            require(input.skipBytes(length + 4) == length + 4)
            remaining -= 12 + length
        }
        throw IllegalArgumentException("Invalid PNG header")
    }

    private data class Summary(
        val width: Int,
        val height: Int,
        val coarse: ByteArray,
        val fine: ByteArray?,
        val texture: Double
    )

    private fun rejected(hash: String) = synchronized(CACHE_LOCK) { hash in CACHE && CACHE[hash] == null }

    private fun cached(hash: String): Summary? = synchronized(CACHE_LOCK) {
        CACHE[hash]?.copy(fine = FINE_CACHE[hash])
    }

    // All summaries use fixed RGB array sizes. Charge a rejected (transparent or low-texture)
    // image one full coarse slot too, so even a library of rejected images remains bounded.
    private fun cache(hash: String, value: Summary?) = synchronized(CACHE_LOCK) {
        CACHE[hash] = value?.copy(fine = null)
        if (CACHE.size > MAX_COARSE_ENTRIES) {
            val eldest = CACHE.keys.first()
            CACHE.remove(eldest)
            FINE_CACHE.remove(eldest)
        }
        value?.fine?.let { FINE_CACHE[hash] = it }
        if (FINE_CACHE.size > MAX_FINE_ENTRIES) FINE_CACHE.remove(FINE_CACHE.keys.first())
    }

    internal fun cacheUsageForTests() = synchronized(CACHE_LOCK) {
        CACHE.values.sumOf { it?.coarse?.size ?: 0 } to FINE_CACHE.values.sumOf { it.size }
    }

    internal fun clearCacheForTests() = synchronized(CACHE_LOCK) {
        CACHE.clear()
        FINE_CACHE.clear()
    }

    companion object {
        private const val MIN_IMAGE_SIDE = 512
        private const val MAX_IMAGE_SIDE = 8192
        private const val MAX_IMAGE_BYTES = 64L * 1024 * 1024
        private const val SAMPLE_SIDE = 512
        private const val MAX_STRIP_PIXELS = 1024 * 1024
        private const val FINE_SIDE = 256
        private const val COARSE_SIDE = 32
        private const val BLOCK_SIDE = 16
        private const val HASH_CHUNK = 64 * 1024
        private const val PNG_HEADER_LIMIT = 1024 * 1024
        private const val MIN_EXACT_TEXTURE = 2.0
        private const val MIN_VISUAL_TEXTURE = 8.0
        private const val COARSE_MEAN_LIMIT = 1.2
        private const val FINE_MEAN_LIMIT = 2.5
        private const val FINE_MSE_LIMIT = 16.0
        private const val MAX_CHANNEL_DELTA = 48
        private const val BLOCK_MEAN_LIMIT = 5.0
        private const val MAX_COARSE_ENTRIES = 2 * 1024 * 1024 / (COARSE_SIDE * COARSE_SIDE * 3)
        private const val MAX_FINE_ENTRIES = 8 * 1024 * 1024 / (FINE_SIDE * FINE_SIDE * 3)
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private val CACHE_LOCK = Any()
        private val CACHE = LinkedHashMap<String, Summary?>(32, 0.75f, true)
        private val FINE_CACHE = LinkedHashMap<String, ByteArray>(32, 0.75f, true)
    }
}
