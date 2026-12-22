package com.fishfy.wtmonitorterminal.data.maps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.sqrt

/** Conservative visual identity matching for already-installed maps only. */
internal class MapIdentity(
    private val isCurrent: () -> Boolean = { true },
    private val onCompare: ((LibraryMap) -> Unit)? = null
) {
    /** Both entry points use the same strict scan. The caller owns the IO dispatcher. */
    suspend fun match(bytes: ByteArray, catalog: List<LibraryMap>) = scan(bytes, catalog, allowFallback = true)

    suspend fun matchStrict(bytes: ByteArray, catalog: List<LibraryMap>) = scan(bytes, catalog, allowFallback = false)

    private class Candidate(val entry: LibraryMap, val file: File, val initial: BasicFileAttributes) {
        fun unchanged(): Boolean {
            val now = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            return now.isRegularFile && now.fileKey() == initial.fileKey() && now.size() == initial.size() &&
                now.lastModifiedTime() == initial.lastModifiedTime()
        }
    }

    private class Reference(val candidate: Candidate, val hash: String)

    private suspend fun scan(bytes: ByteArray, catalog: List<LibraryMap>, allowFallback: Boolean): LibraryMap? {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES || catalog.isEmpty() || !isCurrent()) return null
        return try {
            search(bytes, catalog, allowFallback, context::ensureActive)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null // A failed read or replacement invalidates the whole uniqueness check.
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // Only an initially absent file can be skipped. I/O failures and later disappearances
    // invalidate the scan. File metadata detects changes, never a cache hit.
    private fun installed(catalog: List<LibraryMap>, checkCancelled: () -> Unit): List<Candidate> {
        val seen = hashSetOf<String>()
        return catalog.mapNotNull { entry ->
            checkCancelled()
            val dir = entry.directory ?: return@mapNotNull null
            if (!seen.add(dir.canonicalPath)) return@mapNotNull null
            val file = dir.resolve("base.png")
            val attributes = try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            } catch (_: NoSuchFileException) {
                return@mapNotNull null
            }
            if (!attributes.isRegularFile || attributes.size() !in 1L..MAX_IMAGE_BYTES) return@mapNotNull null
            Candidate(entry, file, attributes)
        }
    }

    private fun search(bytes: ByteArray, catalog: List<LibraryMap>, allowFallback: Boolean,
                       checkCancelled: () -> Unit): LibraryMap? {
        val sourceHash = sha256(bytes, checkCancelled)
        if (rejected(sourceHash)) return null
        val source = cached(sourceHash)?.takeIf { it.fine != null }
            ?: decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), { bytes.inputStream() }, checkCancelled)
            ?: return null
        if (sourceHash != sha256(bytes, checkCancelled)) return null
        cache(sourceHash, source)

        val files = installed(catalog, checkCancelled)
        if (files.isEmpty()) return null
        fun unchanged(): Boolean = files.all {
            checkCancelled()
            it.unchanged()
        }
        val exactOnly = source.texture < MIN_VISUAL_TEXTURE
        val references = mutableListOf<Reference>()
        var hit: Reference? = null
        for (candidate in files) {
            checkCancelled()
            if (!isCurrent()) return null
            if (exactOnly && candidate.initial.size() != bytes.size.toLong()) continue
            val ref = Reference(candidate, sha256(candidate.file, checkCancelled))
            if (ref.hash != sourceHash) {
                if (exactOnly || rejected(ref.hash)) continue
                val summary = cached(ref.hash) ?: fileSummary(ref, checkCancelled) ?: continue
                if (!sameAspect(source, summary)) continue
                if (allowFallback) references.add(ref)
                if (!passesCoarseFilter(source, summary)) continue
                val detailed = summary.takeIf { it.fine != null } ?: fileSummary(ref, checkCancelled) ?: return null
                if (!visuallyMatches(source, detailed, checkCancelled)) continue
            }
            // Exact bytes and a visually matching re-encoding in different directories conflict.
            if (hit != null) return null
            hit = ref
        }
        checkCancelled()
        if (hit == null) {
            if (!allowFallback || !isCurrent() || !unchanged()) return null
            if (sha256(bytes, checkCancelled) != sourceHash) return null
            // The low-texture fast path considered only equal lengths. Restore the complete
            // snapshot here, including other encodings, without relaxing the strict threshold.
            if (exactOnly) for (candidate in files) {
                checkCancelled()
                if (!isCurrent()) return null
                val hash = sha256(candidate.file, checkCancelled)
                if (hash == sourceHash) return null // changed after the exact-only scan
                if (!rejected(hash)) references.add(Reference(candidate, hash))
            }
            hit = fallback(source, references, checkCancelled) ?: return null
        }
        if (!unchanged() || sha256(hit.candidate.file, checkCancelled) != hit.hash ||
            sha256(bytes, checkCancelled) != sourceHash) return null
        checkCancelled()
        return hit.candidate.entry.takeIf { isCurrent() }
    }

    private fun fallback(source: Summary, references: List<Reference>, checkCancelled: () -> Unit): Reference? {
        if (references.isEmpty()) return null
        // Process available fine samples before new decodes can evict them. Score in the
        // original catalog order so cache state cannot affect the winner in a tie.
        val warm = synchronized(CACHE_LOCK) { FINE_CACHE.keys.toSet() + GRAY_CACHE.keys }
        val scores = MutableList<MapVisualMatch.Score?>(references.size) { null }
        val query by lazy(LazyThreadSafetyMode.NONE) {
            MapVisualMatch.gray(requireNotNull(source.fine), checkCancelled)
        }
        for (pass in listOf(true, false)) for ((index, ref) in references.withIndex()) {
            checkCancelled()
            if ((ref.hash in warm) != pass) continue
            if (!isCurrent()) return null
            val summary = cached(ref.hash) ?: fileSummary(ref, checkCancelled) ?: continue
            if (!sameAspect(source, summary)) continue
            val gray = synchronized(CACHE_LOCK) { GRAY_CACHE[ref.hash] } ?: run {
                val fine = summary.fine ?: fileSummary(ref, checkCancelled)?.fine ?: return null
                MapVisualMatch.gray(fine, checkCancelled).also { cacheGray(ref.hash, it) }
            }
            onCompare?.invoke(ref.candidate.entry)
            scores[index] = MapVisualMatch.compare(query, gray, source.coarse, summary.coarse, checkCancelled)
        }
        return MapVisualMatch.winner(scores)?.let { references[it] }
    }

    private fun fileSummary(ref: Reference, checkCancelled: () -> Unit): Summary? {
        val file = ref.candidate.file
        val value = try {
            decode(ImageDecoder.createSource(file), { file.inputStream() }, checkCancelled)
        } catch (failure: ImageDecoder.DecodeException) {
            if (failure.error == ImageDecoder.DecodeException.SOURCE_EXCEPTION) throw failure
            null
        } catch (_: java.io.EOFException) {
            null // truncated PNG header
        } catch (_: IllegalArgumentException) {
            null // explicitly unsupported format, dimensions or animation
        }
        if (sha256(file, checkCancelled) != ref.hash) throw IOException("Map changed during decode")
        cache(ref.hash, value)
        return value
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
        var png = false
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
                png = info.mimeType == "image/png"
                if (png) hasAlpha = open().use { pngHasAlpha(it, checkCancelled) }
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
            val fineRgb = if (png && max(sourceWidth, sourceHeight) > SAMPLE_SIDE) {
                pngAreaSample(open, sourceWidth, sourceHeight, checkCancelled) ?: return null
            } else if (image.width > FINE_SIDE || image.height > FINE_SIDE) {
                fine = Bitmap.createScaledBitmap(image, FINE_SIDE, FINE_SIDE, true)
                rgbBytes(fine, checkCancelled)
            } else {
                rgbBytes(image, checkCancelled)
            }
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

    // PNG subsampling can pick isolated pixels where a scaled JPEG decoder averages a region.
    // Average the original pixels in bounded strips, checking alpha before it can disappear.
    @Suppress("DEPRECATION") // The one-argument overload requires API 31; we also support API 30.
    private fun pngAreaSample(open: () -> InputStream, width: Int, height: Int,
                              checkCancelled: () -> Unit): ByteArray? {
        checkCancelled()
        val decoder = open().use { BitmapRegionDecoder.newInstance(it, false) } ?: return null
        try {
            if (decoder.width != width || decoder.height != height) return null
            val rgb = ByteArray(FINE_SIDE * FINE_SIDE * 3)
            val row = IntArray(width)
            val sums = IntArray(FINE_SIDE * 3)
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
            val rows = MAX_STRIP_PIXELS / width
            var top = 0
            var destY = 0
            for (start in 0 until height step rows) {
                checkCancelled()
                val rect = Rect(0, start, width, minOf(height, start + rows))
                val strip = decoder.decodeRegion(rect, options) ?: return null
                try {
                    for (y in start until rect.bottom) {
                        if (y and 15 == 0) checkCancelled()
                        strip.getPixels(row, 0, width, 0, y - start, width, 1)
                        val bottom = (destY + 1) * height / FINE_SIDE
                        var left = 0
                        for (dx in 0 until FINE_SIDE) {
                            val right = (dx + 1) * width / FINE_SIDE
                            val i = dx * 3
                            for (x in left until right) {
                                val color = row[x]
                                if (color ushr 24 != 255) return null
                                sums[i] += (color ushr 16) and 255
                                sums[i + 1] += (color ushr 8) and 255
                                sums[i + 2] += color and 255
                            }
                            if (y + 1 == bottom) {
                                val n = (bottom - top) * (right - left)
                                for (c in i..i + 2) rgb[destY * sums.size + c] = ((sums[c] + n / 2) / n).toByte()
                            }
                            left = right
                        }
                        if (y + 1 == bottom) {
                            sums.fill(0)
                            top = bottom
                            destY++
                        }
                    }
                } finally { strip.recycle() }
            }
            return rgb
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

    private fun sameAspect(a: Summary, b: Summary) = a.width.toLong() * b.height == b.width.toLong() * a.height

    private fun passesCoarseFilter(a: Summary, b: Summary): Boolean {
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
            GRAY_CACHE.remove(eldest)
        }
        value?.fine?.let { FINE_CACHE[hash] = it }
        if (FINE_CACHE.size > MAX_FINE_ENTRIES) FINE_CACHE.remove(FINE_CACHE.keys.first())
    }

    private fun cacheGray(hash: String, gray: ByteArray) = synchronized(CACHE_LOCK) {
        GRAY_CACHE[hash] = gray
        if (GRAY_CACHE.size > MAX_GRAY_ENTRIES) GRAY_CACHE.remove(GRAY_CACHE.keys.first())
    }

    internal fun grayBytesForTests() = synchronized(CACHE_LOCK) { GRAY_CACHE.size * MapVisualMatch.GRAY_BYTES }

    internal fun cacheUsageForTests() = synchronized(CACHE_LOCK) {
        CACHE.values.sumOf { it?.coarse?.size ?: 0 } to FINE_CACHE.values.sumOf { it.size }
    }

    internal fun clearCacheForTests() = synchronized(CACHE_LOCK) {
        CACHE.clear()
        FINE_CACHE.clear()
        GRAY_CACHE.clear()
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
        private const val MAX_GRAY_ENTRIES = 3 * 1024 * 1024 / MapVisualMatch.GRAY_BYTES
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private val CACHE_LOCK = Any()
        private val CACHE = LinkedHashMap<String, Summary?>(32, 0.75f, true)
        private val FINE_CACHE = LinkedHashMap<String, ByteArray>(32, 0.75f, true)
        private val GRAY_CACHE = LinkedHashMap<String, ByteArray>(32, 0.75f, true)
    }
}
