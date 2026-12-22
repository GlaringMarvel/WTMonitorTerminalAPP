package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.fishfy.wtmonitorterminal.data.game.GameStatus
import com.fishfy.wtmonitorterminal.data.game.Geometry
import com.fishfy.wtmonitorterminal.data.game.LiveMap
import com.fishfy.wtmonitorterminal.data.game.Point
import com.fishfy.wtmonitorterminal.data.maps.LibraryMap
import com.fishfy.wtmonitorterminal.data.maps.MapIdentity
import com.fishfy.wtmonitorterminal.data.maps.MapIdentityStatus
import com.fishfy.wtmonitorterminal.data.maps.MapKind
import com.fishfy.wtmonitorterminal.data.maps.MapLibraryState
import com.fishfy.wtmonitorterminal.data.maps.MapRuntime
import com.fishfy.wtmonitorterminal.data.maps.MapStore
import com.fishfy.wtmonitorterminal.data.maps.decodeMapImage
import com.fishfy.wtmonitorterminal.data.maps.mapCatalog
import com.fishfy.wtmonitorterminal.data.maps.readMapIndex
import com.fishfy.wtmonitorterminal.data.maps.readMapZip
import com.fishfy.wtmonitorterminal.data.maps.recognitionCandidates
import com.fishfy.wtmonitorterminal.domain.bounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeNotNull
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.system.measureTimeMillis

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MapIdentityTest {
    @get:Rule val temp = TemporaryFolder()
    private val identity = MapIdentity()

    @Before fun resetContentCache() { identity.clearCacheForTests() }

    private fun terrain(width: Int = 512, height: Int = width, variant: Int = 0): Bitmap {
        val pixels = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val u = x.toDouble() / width
            val v = y.toDouble() / height
            val value = (120 + 43 * sin(u * 16 + variant * 0.7) +
                34 * sin(v * 12 + variant * 0.3) + 12 * sin((u + v) * 27)).toInt()
            pixels[y * width + x] = Color.rgb(value.coerceIn(0, 255),
                (value * 0.86 + 11).toInt().coerceIn(0, 255),
                (value * 0.68 + 23).toInt().coerceIn(0, 255))
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun encoded(bitmap: Bitmap, jpeg: Boolean = false, quality: Int = 94): ByteArray =
        ByteArrayOutputStream().use { output ->
            assertTrue(bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG,
                quality, output))
            output.toByteArray()
        }

    private fun encodedTerrain(width: Int = 512, height: Int = width, variant: Int = 0,
                               jpeg: Boolean = false, quality: Int = 94): ByteArray {
        val bitmap = terrain(width, height, variant)
        return try { encoded(bitmap, jpeg, quality) } finally { bitmap.recycle() }
    }

    private fun installed(name: String, bytes: ByteArray): LibraryMap {
        val dir = temp.newFolder(name)
        dir.resolve("base.png").writeBytes(bytes)
        return LibraryMap(name, name, MapKind.GROUND, null, dir, emptyList())
    }

    private fun reencode(bytes: ByteArray, jpeg: Boolean, quality: Int = 94, side: Int? = null): ByteArray {
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        val target = if (side == null) image else Bitmap.createScaledBitmap(image, side,
            (image.height.toLong() * side / image.width).toInt(), true)
        return try { encoded(target, jpeg, quality) } finally {
            if (target !== image) target.recycle()
            image.recycle()
        }
    }

    private fun texture(bitmap: Bitmap): Double {
        val fine = Bitmap.createScaledBitmap(bitmap, 256, 256, true)
        try {
            val pixels = IntArray(256 * 256)
            fine.getPixels(pixels, 0, 256, 0, 0, 256, 256)
            var sum = 0.0
            var squared = 0.0
            for (pixel in pixels) {
                val gray = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3.0
                sum += gray
                squared += gray * gray
            }
            return sqrt((squared / pixels.size - (sum / pixels.size) * (sum / pixels.size)).coerceAtLeast(0.0))
        } finally { if (fine !== bitmap) fine.recycle() }
    }

    private fun samplePng(bytes: ByteArray, width: Int, height: Int): ByteArray? {
        val method = MapIdentity::class.java.getDeclaredMethod("pngAreaSample",
            Function0::class.java, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Function0::class.java)
        method.isAccessible = true
        val open = { bytes.inputStream() }
        val checkCancelled = { Unit }
        return method.invoke(identity, open, width, height, checkCancelled) as ByteArray?
    }

    @Test fun pngAreaSamplingCoversNonDivisibleDimensionsAndStripBoundaries() {
        for ((width, height) in listOf(1537 to 1301, 8192 to 512, 512 to 8192)) {
            val image = terrain(width, height)
            try {
                val pixels = IntArray(width * height)
                image.getPixels(pixels, 0, width, 0, 0, width, height)
                val expected = ByteArray(256 * 256 * 3)
                for (dy in 0 until 256) for (dx in 0 until 256) {
                    val left = dx * width / 256
                    val right = (dx + 1) * width / 256
                    val top = dy * height / 256
                    val bottom = (dy + 1) * height / 256
                    val count = (right - left) * (bottom - top)
                    for (channel in 0 until 3) {
                        val shift = 16 - channel * 8
                        var sum = 0
                        for (y in top until bottom) for (x in left until right) {
                            sum += (pixels[y * width + x] ushr shift) and 255
                        }
                        expected[(dy * 256 + dx) * 3 + channel] = ((sum + count / 2) / count).toByte()
                    }
                }
                assertArrayEquals("$width x $height", expected, samplePng(encoded(image), width, height))
            } finally { image.recycle() }
        }
    }

    @Test fun pngAreaSamplingRejectsSingleTransparentPixelsAcrossStripBoundary() {
        val image = terrain(1537, 1301)
        try {
            // A strip holds floor(1048576 / 1537) = 682 rows.
            for ((x, y) in listOf(0 to 681, 100 to 682, 1536 to 1300)) {
                val previous = image.getPixel(x, y)
                image.setPixel(x, y, Color.TRANSPARENT)
                assertNull("transparent pixel $x,$y", samplePng(encoded(image), image.width, image.height))
                image.setPixel(x, y, previous)
            }
        } finally { image.recycle() }
    }

    @Test fun exactContentAndJpegPngReencodingUseTheSameSamplingPipeline() = runBlocking {
        val original = encodedTerrain(1024)
        val map = installed("one", original)
        val other = installed("other", encodedTerrain(1024, variant = 2))
        assertEquals(map, identity.matchStrict(original, listOf(other, map)))
        assertEquals(map, identity.matchStrict(reencode(original, true), listOf(other, map)))
        val jpeg = reencode(original, true, 98)
        assertEquals(map, identity.matchStrict(reencode(jpeg, false), listOf(map, other)))
        assertEquals(map, identity.matchStrict(reencode(jpeg, true, 92), listOf(map, other)))
        assertNull(identity.matchStrict(encodedTerrain(1024, variant = 4), listOf(map, other)))
    }

    @Test fun proportionalResolutionsMatchButAspectRatioChangesAndCropsDoNot() = runBlocking {
        val original = encodedTerrain(1024)
        val map = installed("large", original)
        assertEquals(map, identity.matchStrict(reencode(original, true, side = 512), listOf(map)))
        val rectangular = installed("rectangle", encodedTerrain(1024, 512))
        assertNull(identity.matchStrict(original, listOf(rectangular)))
        val image = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        val crop = Bitmap.createBitmap(image, 256, 256, 512, 512)
        try { assertNull(identity.matchStrict(encoded(crop), listOf(map))) }
        finally { crop.recycle(); image.recycle() }
    }

    @Test fun localizedChangesCannotHideBehindSmallWholeImageDifference() = runBlocking {
        val original = encodedTerrain()
        val map = installed("terrain", original)
        val source = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        val changed = requireNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
        source.recycle()
        try {
            // 32px of a 512px source becomes exactly one 16px comparison block. The global
            // mean and mean-square remain small, while this block exceeds the PC limit of 5.
            for (y in 224 until 256) for (x in 224 until 256) {
                val color = changed.getPixel(x, y)
                changed.setPixel(x, y, Color.rgb(Color.red(color) + 20,
                    Color.green(color) + 20, Color.blue(color) + 20))
            }
            assertNull(identity.matchStrict(encoded(changed), listOf(map)))
        } finally { changed.recycle() }
    }

    @Test fun compressedDuplicatesAreAmbiguousEvenWithAnExactByteCandidate() = runBlocking {
        val original = encodedTerrain()
        val png = installed("png", original)
        val jpeg = installed("jpeg", reencode(original, true))
        assertNull(identity.matchStrict(original, listOf(png, jpeg)))
        assertNull(identity.matchStrict(original, listOf(jpeg, png)))
        // An identical catalog row for the same physical directory does not create another map.
        assertEquals(png, identity.matchStrict(original, listOf(png, png.copy())))
        val unavailable = png.copy(scene = "index-only", directory = null)
        assertNull(identity.matchStrict(original, listOf(unavailable)))
        assertEquals(png, identity.matchStrict(original, listOf(unavailable, png)))
    }

    @Test fun pureAndLowTexturePlaceholdersAreRejectedEvenWhenBytesAreIdentical() = runBlocking {
        val solid = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            solid.eraseColor(Color.rgb(80, 110, 130))
            val bytes = encoded(solid)
            assertNull(identity.matchStrict(bytes, listOf(installed("solid", bytes))))
            val pixels = IntArray(512 * 512) { i ->
                val value = 100 + i % 3
                Color.rgb(value, value, value)
            }
            solid.setPixels(pixels, 0, 512, 0, 0, 512, 512)
            val low = encoded(solid)
            assertNull(identity.matchStrict(low, listOf(installed("low", low))))
            // Even two large, slightly different flat fields (standard deviation 1) are
            // below the exact-match floor, not just noise lost during downsampling.
            for (i in pixels.indices) {
                val value = if (i < pixels.size / 2) 100 else 102
                pixels[i] = Color.rgb(value, value, value)
            }
            solid.setPixels(pixels, 0, 512, 0, 0, 512, 512)
            assertEquals(1.0, texture(solid), 0.01)
            val flat = encoded(solid)
            assertNull(identity.matchStrict(flat, listOf(installed("near-flat", flat))))
        } finally { solid.recycle() }
    }

    private fun lowContrastTerrain(divisor: Int, expected: OpenEndRange<Double>): ByteArray {
        val bitmap = terrain()
        return try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (i in pixels.indices) {
                val value = 110 + Color.red(pixels[i]) / divisor
                pixels[i] = Color.rgb(value, value, value)
            }
            bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue(texture(bitmap) in expected)
            encoded(bitmap)
        } finally { bitmap.recycle() }
    }

    @Test fun lowContrastExactBytesMatchWithoutRelaxingVisualSimilarityOrAmbiguity() = runBlocking {
        val bytes = lowContrastTerrain(8, 4.0..<8.0)
        val map = installed("low-contrast", bytes)
        assertEquals(map, identity.matchStrict(bytes, listOf(map)))
        assertEquals(map, identity.matchStrict(bytes, listOf(map, map.copy())))
        // Exact bytes may identify a real low-contrast map. Visual near-matches still require
        // the stronger texture threshold, so a JPEG re-encoding is not accepted on similarity.
        val jpeg = reencode(bytes, true)
        assertFalse(bytes.contentEquals(jpeg))
        assertNull(identity.matchStrict(jpeg, listOf(map)))
        val compressed = installed("compressed-low-contrast", jpeg)
        assertNull(identity.matchStrict(bytes, listOf(compressed)))
        assertEquals(map, identity.matchStrict(bytes, listOf(map, compressed)))
        assertEquals(map, identity.matchStrict(bytes, listOf(compressed, map)))
        val copy = installed("second-low-contrast", bytes)
        assertNull(identity.matchStrict(bytes, listOf(map, copy)))
        assertNull(identity.matchStrict(bytes, listOf(copy, map)))
        assertNull(identity.matchStrict(bytes, listOf(map.copy(directory = null))))
    }

    @Test fun fallbackNeverRunsForExactVisualConflictInvalidOrStaleInputs() = runBlocking {
        val original = encodedTerrain()
        val png = installed("exact", original)
        val jpeg = installed("similar", reencode(original, true))
        val other = installed("different", encodedTerrain(variant = 3))
        val strict = MapIdentity { fail("Unexpected structural scan of " + it.scene) }
        assertEquals(png, strict.match(original, listOf(other, png, png.copy())))
        assertEquals(jpeg, strict.match(original, listOf(other, jpeg)))
        assertNull(strict.match(original, listOf(png, jpeg)))
        assertNull(strict.match(original, listOf(jpeg, png)))
        assertNull(strict.match(original, emptyList()))
        assertNull(strict.match(original, listOf(png.copy(directory = null))))
        assertNull(strict.match(original, listOf(installed("bad", byteArrayOf(1, 2, 3)))))
        assertNull(strict.match(original, listOf(installed("ratio", encodedTerrain(512, 768)))))
        assertNull(strict.match(byteArrayOf(1, 2), listOf(png)))
        assertNull(strict.match(encodedTerrain(512, 511), listOf(png)))
        val flat = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            flat.eraseColor(Color.GRAY)
            assertNull(strict.match(encoded(flat), listOf(png)))
            flat.setPixel(0, 0, Color.TRANSPARENT)
            assertNull(strict.match(encoded(flat), listOf(png)))
        } finally { flat.recycle() }
        var checks = 0
        val stale = MapIdentity(isCurrent = { ++checks <= 2 }) { fail("Obsolete library") }
        assertNull(stale.match(original, listOf(other)))
        assertEquals(0, identity.grayBytesForTests())
    }

    @Test fun fallbackRestoresDifferentLengthsAndRejectsTwoEquallyCloseScenes() = runBlocking {
        val bytes = lowContrastTerrain(8, 4.0..<8.0)
        val query = bytes.copyOf(bytes.size + 64)
        val target = installed("low", bytes)
        val twin = installed("low-twin", bytes)
        val other = installed("unrelated", encodedTerrain(variant = 5))
        val visited = mutableListOf<String>()
        val matcher = MapIdentity { visited.add(it.scene) }
        assertNull(matcher.matchStrict(query, listOf(other, target)))
        assertTrue(visited.isEmpty())
        assertEquals(target, matcher.match(query, listOf(other, target)))
        assertEquals(setOf(other.scene, target.scene), visited.toSet())
        assertEquals(2 * 128 * 128, matcher.grayBytesForTests())
        visited.clear()
        assertNull(matcher.match(query, listOf(target, twin)))
        assertEquals(2, visited.size)
        visited.clear()
        assertNull(matcher.match(bytes, listOf(target, twin)))
        assertTrue(visited.isEmpty())
        assertEquals(target, matcher.match(query, listOf(target, target.copy())))
    }

    @Test fun fallbackRechecksInputAndTargetAndDoesNotReuseReplacedPixels() = runBlocking {
        val bytes = lowContrastTerrain(8, 4.0..<8.0)
        val second = lowContrastTerrain(16, 2.0..<4.0)
        val length = maxOf(bytes.size, second.size) + 32
        val entry = installed("replace", bytes.copyOf(length))
        val file = requireNotNull(entry.directory).resolve("base.png")
        val time = file.lastModified()
        assertEquals(entry, identity.match(bytes, listOf(entry)))
        val changed = MapIdentity {
            file.writeBytes(second.copyOf(length))
            assertTrue(file.setLastModified(time))
        }
        assertNull(changed.match(bytes, listOf(entry)))
        assertEquals(entry, identity.match(second, listOf(entry)))
        val changedInput = MapIdentity { second[0] = 0 }
        assertNull(changedInput.match(second, listOf(entry)))
    }

    @Test fun fallbackCacheEvictionNeverTruncatesTheSearch() = runBlocking {
        val target = lowContrastTerrain(8, 4.0..<8.0)
        val others = encodedTerrain(variant = 5, jpeg = true)
        val catalog = (0 until 196).map { i ->
            val bytes = others.copyOf(others.size + 1)
            bytes[bytes.lastIndex] = i.toByte()
            installed("scene-$i", bytes)
        }
        val last = installed("after-eviction", target)
        val query = target.copyOf(target.size + 1)
        var comparisons = 0
        val matcher = MapIdentity { comparisons++ }
        assertEquals(last, matcher.match(query, catalog + last))
        assertEquals(catalog.size + 1, comparisons)
        assertEquals(3 * 1024 * 1024, matcher.grayBytesForTests())
        val duplicate = installed("another-directory", target)
        assertNull(matcher.match(query, listOf(last) + catalog + duplicate))
        assertEquals(3 * 1024 * 1024, matcher.grayBytesForTests())
        matcher.clearCacheForTests()
        assertEquals(0, matcher.grayBytesForTests())
    }

    @Test fun fallbackDoesNotRescueAnIncompleteScan() = runBlocking {
        val bytes = encodedTerrain()
        val other = installed("other", encodedTerrain(variant = 3))
        val lost = installed("disappeared", bytes)
        val file = requireNotNull(lost.directory).resolve("base.png")
        val interrupted = object : AbstractList<LibraryMap>() {
            override val size = 2
            override fun get(index: Int): LibraryMap {
                if (index == 0) return lost
                assertTrue(file.delete()) // remove the already enumerated temporary fixture
                return other
            }
        }
        val matcher = MapIdentity { fail("Missing file must invalidate the scan") }
        assertNull(matcher.match(bytes, interrupted))
        assertEquals(0, matcher.grayBytesForTests())
    }

    @Test fun fallbackCancellationStopsTheFirstComparisonAndPropagates() = runBlocking {
        val bytes = lowContrastTerrain(8, 4.0..<8.0)
        val refs = listOf(installed("a", bytes), installed("b", bytes))
        var calls = 0
        var cancelled = false
        val job = launch {
            val matcher = MapIdentity { calls++; cancel() }
            try {
                matcher.match(bytes.copyOf(bytes.size + 1), refs)
                fail("Cancellation returned a result")
            } catch (_: CancellationException) { cancelled = true }
        }
        job.join()
        assertTrue(cancelled)
        assertEquals(1, calls)
    }

    @Test fun fallbackUsesOnlyActiveIndexAndSkipsUntrustedAndSettledFrames() = runBlocking {
        val original = lowContrastTerrain(8, 4.0..<8.0)
        val query = original.copyOf(original.size + 1)
        val local = installed("future-low", original)
        val duplicate = installed("future-copy", original)
        val runtime = MapRuntime(this)
        val g = Geometry(1, 1, Point(0.0, 0.0), Point(8192.0, 8192.0),
            Point(0.0, 8192.0), Point(1024.0, 1024.0), Point(8192.0, 8192.0))
        val image = requireNotNull(BitmapFactory.decodeByteArray(query, 0, query.size))
        val live = LiveMap(g, image, query)
        val frame = GameStatus(online = true, info = g, map = live, epoch = 1)
        fun library(vararg names: String) {
            val areas = readMapIndex(P6MapFixtures.index(*names).decodeToString())
            runtime.updateLibrary(MapLibraryState(loading = false, areas = areas, catalog = mapCatalog(temp.root, areas)))
        }
        suspend fun result() = withTimeout(10_000L) {
            runtime.state.first { it.identity != MapIdentityStatus.RECOGNIZING }
        }
        try {
            library(local.scene)
            runtime.updateGame(frame.copy(map = live.copy(geometryTrusted = false)))
            assertNull(result().sourceScene)
            runtime.updateGame(frame.copy(battleClosed = true))
            assertNull(result().sourceScene)
            assertEquals(0, identity.grayBytesForTests())
            runtime.updateGame(frame)
            assertEquals(local.scene, result().sourceScene)
            assertTrue(result().projectionAllowed)
            library(local.scene, duplicate.scene)
            assertNull(result().sourceScene)
            assertFalse(result().projectionAllowed)
            library(duplicate.scene)
            assertEquals(duplicate.scene, result().sourceScene)
            library("not-installed")
            assertNull(result().sourceScene)
            assertFalse(result().projectionAllowed)
            runtime.selectManual(local.scene)
            withTimeout(10_000L) { runtime.state.first { it.manualSelection && !it.loading } }
            assertEquals(local.scene, result().selected?.scene)
            assertFalse(result().projectionAllowed)
        } finally {
            runtime.close()
            image.recycle()
        }
    }

    @Test fun invalidSmallTransparentAndAnimatedImagesAreRejected() = runBlocking {
        val valid = encodedTerrain()
        val map = installed("valid", valid)
        assertNull(identity.matchStrict(byteArrayOf(), listOf(map)))
        assertNull(identity.matchStrict("broken".toByteArray(), listOf(map)))
        val small = encodedTerrain(512, 511)
        assertNull(identity.matchStrict(small, listOf(installed("small", small))))
        val transparent = terrain(1024)
        try {
            val opaque = encoded(transparent)
            transparent.setPixel(10, 10, Color.TRANSPARENT)
            val bytes = encoded(transparent)
            val alpha = installed("alpha", bytes)
            // A downsample can lose a single transparent pixel. Check both byte and file paths,
            // and ensure the rejected hash does not mask a later, fully opaque replacement.
            assertNull(identity.matchStrict(bytes, listOf(alpha)))
            assertNull(identity.matchStrict(opaque, listOf(alpha)))
            requireNotNull(alpha.directory).resolve("base.png").writeBytes(opaque)
            assertEquals(alpha, identity.matchStrict(opaque, listOf(alpha)))
        } finally { transparent.recycle() }
        // Insert a valid animation control chunk after IHDR. The first frame itself still decodes
        // as PNG, but using it as a persistent map identity would discard the other frames.
        val chunk = ByteArrayOutputStream().use { output ->
            output.write(byteArrayOf(0, 0, 0, 8))
            val data = "acTL".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, 2, 0, 0, 0, 0)
            output.write(data)
            val crc = CRC32().apply { update(data) }.value
            output.write(byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(),
                (crc shr 8).toByte(), crc.toByte()))
            output.toByteArray()
        }
        val apng = valid.copyOfRange(0, 33) + chunk + valid.copyOfRange(33, valid.size)
        val animated = installed("animated", apng)
        assertNull(identity.matchStrict(apng, listOf(animated)))
        assertNull(identity.matchStrict(valid, listOf(animated)))
        assertEquals(map, identity.matchStrict(valid, listOf(animated, map)))
    }

    @Test fun replacedFilesAreRehashedEvenWhenPathLengthAndModifiedTimeAreUnchanged() = runBlocking {
        val original = encodedTerrain(jpeg = true)
        val replacement = encodedTerrain(variant = 3, jpeg = true)
        val length = maxOf(original.size, replacement.size) + 64
        // Trailing JPEG bytes do not change the image but make both on-disk lengths identical.
        val first = original.copyOf(length)
        val second = replacement.copyOf(length)
        val map = installed("updated", first)
        val file = requireNotNull(map.directory).resolve("base.png")
        val modified = file.lastModified()
        assertEquals(map, identity.matchStrict(original, listOf(map)))
        file.writeBytes(second)
        assertTrue(file.setLastModified(modified))
        assertEquals(length.toLong(), file.length())
        assertEquals(modified, file.lastModified())
        assertNull(identity.matchStrict(original, listOf(map)))
        assertEquals(map, identity.matchStrict(replacement, listOf(map)))
        assertNull(identity.matchStrict(replacement, listOf(map.copy(directory = null))))
    }

    @Test fun cancellationIsPropagatedInsteadOfReturningAnUnmatchedMap() = runBlocking {
        val original = encodedTerrain()
        val map = installed("cancelled", original)
        var cancelled = false
        var returned = false
        val job = launch(start = CoroutineStart.LAZY) {
            cancel()
            try {
                identity.matchStrict(original, listOf(map))
                returned = true
            } catch (_: CancellationException) { cancelled = true }
        }
        job.start()
        job.join()
        assertTrue(cancelled)
        assertFalse(returned)
    }

    @Test fun cancellationDuringCatalogTraversalStopsBeforeReadingFurtherEntries() = runBlocking {
        val original = encodedTerrain()
        val map = installed("first", original)
        var cancelled = false
        val job = launch {
            val scope = this
            val catalog = object : AbstractList<LibraryMap>() {
                override val size = 3
                override fun get(index: Int): LibraryMap {
                    if (index == 1) scope.cancel()
                    check(index < 2) { "Catalog traversal continued after cancellation" }
                    return map
                }
            }
            try { identity.matchStrict(original, catalog) }
            catch (_: CancellationException) { cancelled = true }
        }
        job.join()
        assertTrue(cancelled)
    }

    @Test fun contentCachesStayBoundedWhileAnEntireLibraryIsScanned() = runBlocking {
        val catalog = (0 until 46).map { i -> installed("cache-$i", encodedTerrain(variant = i + 1)) }
        val source = encodedTerrain(variant = 90)
        assertNull(identity.matchStrict(source, catalog))
        val (coarseBytes, fineBytes) = identity.cacheUsageForTests()
        assertEquals((catalog.size + 1) * 32 * 32 * 3, coarseBytes)
        assertTrue(coarseBytes in 1..2 * 1024 * 1024)
        assertTrue(fineBytes in 1..8 * 1024 * 1024)
        assertTrue(coarseBytes / (32 * 32 * 3) > fineBytes / (256 * 256 * 3))
        assertNull(identity.matchStrict(source, catalog))
        assertEquals(coarseBytes to fineBytes, identity.cacheUsageForTests())
        // Its fine data should have been evicted, but a close coarse hit must re-read the file.
        val first = catalog.first()
        val original = requireNotNull(first.directory).resolve("base.png").readBytes()
        assertEquals(first, identity.matchStrict(reencode(original, true), catalog))
    }

    @Test fun newSceneImportRechecksLiveFrameWithoutStaleIdentityOrInventedCoordinates() = runBlocking {
        val store = MapStore(RuntimeEnvironment.getApplication())
        val runtime = MapRuntime(this)
        val scene = "future-low-contrast"
        val bytes = lowContrastTerrain(16, 2.0..<4.0)
        val geometry = Geometry(1, 1, Point(0.0, 0.0), Point(8192.0, 8192.0),
            Point(0.0, 8192.0), Point(1024.0, 1024.0), Point(8192.0, 8192.0))
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        suspend fun applyFiles(files: Map<String, ByteArray>, version: Long? = null) {
            val manifest = version?.let { P6MapFixtures.manifest(files, it).toString().toByteArray() }
            store.prepare(P6MapFixtures.zip(temp, files, manifest)).use { it.commit() }
            val areas = store.index()
            runtime.updateLibrary(MapLibraryState(loading = false, areas = areas, catalog = mapCatalog(store.maps(), areas)))
            withTimeout(10_000L) { runtime.state.first { it.identity != MapIdentityStatus.RECOGNIZING } }
        }
        suspend fun importScene(name: String, base: ByteArray) = applyFiles(mapOf(
            "maps/$name/base.png" to base,
            "maps/$name/meta.json" to """{"scene":"$scene","alias":"$scene"}""".toByteArray()
        ))
        suspend fun replaceIndex(version: Long, vararg names: String) =
            applyFiles(mapOf("dma_map_config.json" to P6MapFixtures.index(*names)), version)
        fun assertUnmatched() {
            val state = runtime.state.value
            assertEquals(MapIdentityStatus.UNMATCHED, state.identity)
            assertSame(image, state.image)
            assertNull(state.sourceScene)
            assertNull(state.selected)
            assertFalse(state.projectionAllowed)
        }
        try {
            // Send one trusted frame only. Every subsequent transition must come from the library.
            runtime.updateGame(GameStatus(online = true, info = geometry, map = LiveMap(geometry, image, bytes)))
            assertUnmatched()
            importScene(scene, bytes)
            assertUnmatched()

            replaceIndex(1, scene)
            assertEquals(scene, runtime.state.value.sourceScene)
            assertTrue(runtime.state.value.projectionAllowed)
            assertEquals(geometry.bounds(), runtime.state.value.targetBounds)
            importScene(scene, encodedTerrain(variant = 17))
            assertUnmatched()
            val other = "new-directory"
            importScene(other, bytes)
            assertUnmatched() // Even identical bytes and a matching metadata alias cannot opt in.
            importScene(scene, bytes)
            assertEquals(scene, runtime.state.value.sourceScene)
            replaceIndex(2, scene, other)
            assertUnmatched() // Both copies now participate in the strict conflict check.
            replaceIndex(3, other)
            assertEquals(other, runtime.state.value.sourceScene)
            assertTrue(runtime.state.value.projectionAllowed)
            assertTrue(requireNotNull(store.maps()).resolve("$scene/base.png").isFile)
        } finally {
            runtime.close()
            image.recycle()
        }
    }

    @Test fun fallbackSeesThreeDirectoryUpgradeOnlyAfterAtomicCommit() = runBlocking {
        val store = MapStore(RuntimeEnvironment.getApplication())
        fun files(scene: String, bytes: ByteArray) =
            P6MapFixtures.library(scene, withIndex = false, thumbnail = true).apply {
                put("maps/$scene/base.png", bytes)
            }
        fun pack(files: Map<String, ByteArray>, version: Long) = P6MapFixtures.zip(
            temp, files, P6MapFixtures.manifest(files, version).toString().toByteArray())
        val newImage = lowContrastTerrain(8, 4.0..<8.0)
        val query = newImage.copyOf(newImage.size + 1)
        val keep = files("keep", encodedTerrain(variant = 4))
        val previous = keep + files("replace", encodedTerrain(variant = 10)) +
            ("dma_map_config.json" to P6MapFixtures.index("keep", "replace"))
        val delta = files("replace", newImage) + files("extra-a", encodedTerrain(variant = 7)) +
            files("extra-b", encodedTerrain(variant = 8)) +
            ("dma_map_config.json" to P6MapFixtures.index("keep", "replace", "extra-a", "extra-b"))
        val upgrade = pack(delta, 2)
        assertThrows(IllegalArgumentException::class.java) { store.prepare(upgrade).close() }
        assertNull(store.maps())
        val full = pack(keep + delta, 2)
        val fullIndex = store.prepare(full).use { it.preview.index }
        assertNull(store.maps())
        store.prepare(pack(previous, 1)).use { it.commit() }
        fun current(): List<LibraryMap> {
            val areas = store.index()
            return MapLibraryState(false, areas, mapCatalog(store.maps(), areas))
                .recognitionCandidates().values.toList()
        }
        val old = store.maps()
        store.prepare(upgrade).use {
            assertEquals(2, it.added)
            assertEquals(1, it.replaced)
            assertNull(identity.match(query, current()))
        }
        assertEquals(old, store.maps())
        store.prepare(upgrade).use { it.commit() }
        assertEquals(fullIndex, store.index())
        val catalog = current()
        assertEquals(4, catalog.size)
        assertNull(identity.matchStrict(query, catalog))
        assertEquals("replace", identity.match(query, catalog)?.scene)
        for (entry in catalog) {
            val actual = requireNotNull(entry.directory).resolve("base.png").readBytes()
            assertArrayEquals((keep + delta).getValue("maps/${entry.scene}/base.png"), actual)
        }
    }

    private fun officialLibrary(): MapLibraryState {
        val path = System.getenv("WT_MAP_ZIP")
        assumeNotNull(path)
        // Read the complete external fixture with the production ZIP parser. Only the rule's
        // temporary directory receives files; no application library or PC files are modified.
        val stage = temp.newFolder("pack")
        val maps = stage.resolve("maps").apply { check(mkdir()) }
        val bundled = readMapIndex(File("src/main/assets/dma_map_config.json").readText())
        val preview = readMapZip(File(requireNotNull(path)), bundled, null, stage)
        val catalog = mapCatalog(maps, preview.index).filter { it.directory != null }
        assertEquals(preview.scenes.size, catalog.size)
        assertTrue("Expected a map pack with installed scenes", catalog.isNotEmpty())
        return MapLibraryState(loading = false, areas = preview.index, catalog = catalog)
    }

    private fun officialCatalog() = officialLibrary().catalog

    @Test fun appendedLowContrastSceneBeyondReferencePackMatchesWithoutDecodingOldLibrary() = runBlocking {
        val catalog = officialCatalog()
        val bytes = lowContrastTerrain(16, 2.0..<4.0)
        val extra = installed("future-scene", bytes)
        assertNull(identity.matchStrict(bytes, catalog))
        assertEquals(extra, identity.matchStrict(bytes, catalog + extra))
        // No unrelated map summaries should displace the cache for an exact-only lookup.
        assertEquals(32 * 32 * 3 to 256 * 256 * 3, identity.cacheUsageForTests())
        assertNull(identity.matchStrict(bytes, listOf(extra) + catalog + installed("late-duplicate", bytes)))
    }

    @Test fun realMapPackSamplesWhenProvided() = runBlocking {
        val library = officialLibrary()
        val catalog = library.catalog
        assertTrue("Expected the full reference map pack", catalog.size >= 230)
        val byScene = catalog.associateBy { it.scene }
        val candidates = library.recognitionCandidates()
        assertEquals(library.areas.map { it.scene }.toSet(), candidates.keys)
        val air = candidates.getValue("沃洛科拉姆斯克（空域）")
        val ground = candidates.getValue(requireNotNull(air.area?.pairedScene))
        val single = candidates.getValue("阿富汗")
        val unindexed = byScene.getValue("不列颠")
        assertFalse(candidates.containsKey(unindexed.scene))
        assertFalse(requireNotNull(ground.area).air)
        assertTrue(air.area.air)
        assertEquals(air.scene, ground.area.pairedScene)
        assertNull(requireNotNull(single.area).pairedScene)
        assertNull(unindexed.area)
        val low = listOf("幽邃峡谷", "太平洋", "布雷斯劳（空域）", "2271 号测试基地（空域）", "挪威", "map_8f58e90e-2")
            .map(byScene::getValue)
        val mimeTypes = mutableSetOf<String>()
        var pngMatches = 0
        var jpegMatches = 0
        println("mapIdentityReal installed=${catalog.size}, automatic=${candidates.size}, ground=${ground.scene}")
        // The first lookup builds the summaries from a cold cache. Repeating the same lookup
        // checks that cached coarse data still leads to a unique, correctly bound result.
        for (map in listOf(ground, air, single, unindexed)) {
            val file = requireNotNull(map.directory).resolve("base.png")
            val original = file.readBytes()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(original, 0, original.size, options)
            val mime = requireNotNull(options.outMimeType)
            mimeTypes += mime
            val exactMs = measureTimeMillis { assertEquals(map, identity.matchStrict(original, catalog)) }
            val warmMs = measureTimeMillis { assertEquals(map, identity.matchStrict(original, catalog)) }
            if (map == ground) {
                println("mapIdentityReal candidates=${catalog.size}, scene=${map.scene}, coldMs=$exactMs, warmMs=$warmMs")
            }
            val bitmap = file.decodeMapImage(512)
            val png: ByteArray
            val jpeg: ByteArray
            try { png = encoded(bitmap); jpeg = encoded(bitmap, true, 95) }
            finally { bitmap.recycle() }
            val pngHit = identity.matchStrict(png, catalog)
            val jpegHit = identity.matchStrict(jpeg, catalog)
            if (pngHit != null) { assertEquals(map, pngHit); pngMatches++ }
            if (jpegHit != null) { assertEquals(map, jpegHit); jpegMatches++ }
            assertNull(identity.matchStrict(jpeg, catalog - map))
            println("mapIdentityReal scene=${map.scene}, mime=$mime, exactMs=$exactMs, warmMs=$warmMs, " +
                "png=${pngHit?.scene}, jpeg=${jpegHit?.scene}, excluded=null")
        }
        assertTrue(mimeTypes.containsAll(listOf("image/jpeg", "image/png")))
        assertTrue("No reencoded PNG matched", pngMatches > 0)
        assertTrue("No reencoded JPEG matched", jpegMatches > 0)
        for (map in low) {
            val file = requireNotNull(map.directory).resolve("base.png")
            val bitmap = file.decodeMapImage(512)
            val fixtureTexture = try { texture(bitmap) } finally { bitmap.recycle() }
            assertTrue("Not a low-texture fixture: ${map.scene}, $fixtureTexture", fixtureTexture in 4.0..<8.0)
            assertEquals("Low-contrast map must match its installed bytes: ${map.scene}",
                map, identity.matchStrict(file.readBytes(), catalog))
            assertNull(identity.matchStrict(file.readBytes(), catalog - map))
            println("mapIdentityReal scene=${map.scene}, matchedLowTexture=$fixtureTexture")
        }
    }

    @Test fun sunCityReencodedFromPackWhenProvided() = runBlocking {
        val catalog = officialCatalog()
        val misses = mutableListOf<String>()
        for (scene in listOf("日耀之城", "日耀之城（空域）")) {
            val map = catalog.single { it.scene == scene }
            val original = requireNotNull(map.directory).resolve("base.png").readBytes()
            for (side in listOf(2048, 1024, 512)) for (quality in listOf(0, 95, 85, 75)) {
                // Exercise a simulated two-stage reduction for the 512px fixtures. The game's
                // actual resampling chain is unknown; this is not a captured 8111 frame.
                val input = if (side == 512) reencode(original, false, side = 1024) else original
                val bytes = reencode(input, quality != 0, quality, side)
                val hit = identity.matchStrict(bytes, catalog)
                if (hit != map) misses += "$scene/$side/$quality"
            }
        }
        assertTrue("misses=$misses", misses.isEmpty())
    }

    @Test fun valleyFromPackUsesRealMatcherOnlyWithTrustedGeometryWhenProvided() = runBlocking {
        val library = officialLibrary()
        val valley = library.catalog.single { it.scene == "幽邃峡谷" }
        val area = requireNotNull(valley.area)
        assertTrue(area.air)
        val file = requireNotNull(valley.directory).resolve("base.png")
        // Simulate an 8111 frame from the pack, not a recording of a live battle.
        val geometry = Geometry(1, 0, Point(area.left, area.bottom),
            Point(area.left + area.width, area.bottom + area.height), Point(area.left, area.bottom + area.height),
            Point(8192.0, 8192.0), Point(area.width, area.height))
        val source = LiveMap(geometry, file.decodeMapImage(512), file.readBytes())
        val frame = GameStatus(online = true, info = geometry, map = source)
        val runtime = MapRuntime(this)
        try {
            runtime.updateLibrary(library)
            runtime.updateGame(frame)
            val result = withTimeout(60_000L) {
                runtime.state.first { it.identity != MapIdentityStatus.RECOGNIZING }
            }
            assertEquals(MapIdentityStatus.MATCHED, result.identity)
            assertEquals(valley.scene, result.sourceScene)
            assertEquals(valley, result.selected)
            assertTrue(result.projectionAllowed)
            assertEquals(geometry.bounds(), result.targetBounds)
            val next = geometry.copy(generation = 2, max = Point(32768.0, 32768.0))
            runtime.updateGame(frame.copy(info = next, map = source.copy(info = next, geometryTrusted = false)))
            val pending = runtime.state.value
            assertEquals(MapIdentityStatus.UNMATCHED, pending.identity)
            assertNull(pending.sourceScene)
            assertNull(pending.selected)
            assertFalse(pending.projectionAllowed)
            assertSame(source.image, pending.image)
        } finally {
            runtime.close()
            source.image.recycle()
        }
    }

    // Classify the fixture independently of MapIdentity. A PNG with an alpha channel can be
    // fully opaque, and downsampling could hide isolated transparent pixels.
    private fun containsTransparency(bytes: ByteArray): Boolean {
        val full = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            if (!full.hasAlpha()) return false
            val row = IntArray(full.width)
            for (y in 0 until full.height) {
                full.getPixels(row, 0, full.width, 0, y, full.width, 1)
                if (row.any { Color.alpha(it) != 255 }) return true
            }
            return false
        } finally { full.recycle() }
    }

    @Test fun fullCatalogMatchesOpaqueOriginalsAndRejectsTransparentImagesWhenProvided() = runBlocking {
        val catalog = officialCatalog()
        val failures = mutableListOf<String>()
        var matched = 0
        var transparentRejected = 0
        val elapsed = measureTimeMillis {
            for ((i, map) in catalog.withIndex()) {
                val file = requireNotNull(map.directory).resolve("base.png")
                val bytes = file.readBytes()
                val transparent = containsTransparency(bytes)
                val hit = identity.matchStrict(bytes, catalog)
                when {
                    transparent && hit == null -> transparentRejected++
                    !transparent && hit == map -> matched++
                    else -> {
                        val bitmap = file.decodeMapImage(512)
                        val fixtureTexture = try { texture(bitmap) } finally { bitmap.recycle() }
                        failures += "${map.scene} -> ${hit?.scene ?: "unmatched"}, " +
                            "transparent=$transparent, texture=$fixtureTexture"
                    }
                }
                if ((i + 1) % 25 == 0 || i == catalog.lastIndex) {
                    println("mapIdentityAll checked=${i + 1}/${catalog.size}, failures=${failures.size}")
                }
            }
        }
        println("mapIdentityAll originals=${catalog.size}, matched=$matched, " +
            "transparentRejected=$transparentRejected, failures=${failures.size}, elapsedMs=$elapsed")
        assertTrue("Original map matching failures: ${failures.joinToString()}", failures.isEmpty())
    }
}
