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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    @Test fun exactContentAndJpegPngReencodingUseTheSameSamplingPipeline() = runBlocking {
        val original = encodedTerrain(1024)
        val map = installed("one", original)
        val other = installed("other", encodedTerrain(1024, variant = 2))
        assertEquals(map, identity.match(original, listOf(other, map)))
        assertEquals(map, identity.match(reencode(original, true), listOf(other, map)))
        val jpeg = reencode(original, true, 98)
        assertEquals(map, identity.match(reencode(jpeg, false), listOf(map, other)))
        assertEquals(map, identity.match(reencode(jpeg, true, 92), listOf(map, other)))
        assertNull(identity.match(encodedTerrain(1024, variant = 4), listOf(map, other)))
    }

    @Test fun proportionalResolutionsMatchButAspectRatioChangesAndCropsDoNot() = runBlocking {
        val original = encodedTerrain(1024)
        val map = installed("large", original)
        assertEquals(map, identity.match(reencode(original, true, side = 512), listOf(map)))
        val rectangular = installed("rectangle", encodedTerrain(1024, 512))
        assertNull(identity.match(original, listOf(rectangular)))
        val image = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        val crop = Bitmap.createBitmap(image, 256, 256, 512, 512)
        try { assertNull(identity.match(encoded(crop), listOf(map))) }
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
            assertNull(identity.match(encoded(changed), listOf(map)))
        } finally { changed.recycle() }
    }

    @Test fun compressedDuplicatesAreAmbiguousEvenWithAnExactByteCandidate() = runBlocking {
        val original = encodedTerrain()
        val png = installed("png", original)
        val jpeg = installed("jpeg", reencode(original, true))
        assertNull(identity.match(original, listOf(png, jpeg)))
        assertNull(identity.match(original, listOf(jpeg, png)))
        // An identical catalog row for the same physical directory does not create another map.
        assertEquals(png, identity.match(original, listOf(png, png.copy())))
        val unavailable = png.copy(scene = "index-only", directory = null)
        assertNull(identity.match(original, listOf(unavailable)))
        assertEquals(png, identity.match(original, listOf(unavailable, png)))
    }

    @Test fun pureAndLowTexturePlaceholdersAreRejectedEvenWhenBytesAreIdentical() = runBlocking {
        val solid = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            solid.eraseColor(Color.rgb(80, 110, 130))
            val bytes = encoded(solid)
            assertNull(identity.match(bytes, listOf(installed("solid", bytes))))
            val pixels = IntArray(512 * 512) { i ->
                val value = 100 + i % 3
                Color.rgb(value, value, value)
            }
            solid.setPixels(pixels, 0, 512, 0, 0, 512, 512)
            val low = encoded(solid)
            assertNull(identity.match(low, listOf(installed("low", low))))
            // Even two large, slightly different flat fields (standard deviation 1) are
            // below the exact-match floor, not just noise lost during downsampling.
            for (i in pixels.indices) {
                val value = if (i < pixels.size / 2) 100 else 102
                pixels[i] = Color.rgb(value, value, value)
            }
            solid.setPixels(pixels, 0, 512, 0, 0, 512, 512)
            assertEquals(1.0, texture(solid), 0.01)
            val flat = encoded(solid)
            assertNull(identity.match(flat, listOf(installed("near-flat", flat))))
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
        assertEquals(map, identity.match(bytes, listOf(map)))
        assertEquals(map, identity.match(bytes, listOf(map, map.copy())))
        // Exact bytes may identify a real low-contrast map. Visual near-matches still require
        // the stronger texture threshold, so a JPEG re-encoding is not accepted on similarity.
        val jpeg = reencode(bytes, true)
        assertFalse(bytes.contentEquals(jpeg))
        assertNull(identity.match(jpeg, listOf(map)))
        val compressed = installed("compressed-low-contrast", jpeg)
        assertNull(identity.match(bytes, listOf(compressed)))
        assertEquals(map, identity.match(bytes, listOf(map, compressed)))
        assertEquals(map, identity.match(bytes, listOf(compressed, map)))
        val copy = installed("second-low-contrast", bytes)
        assertNull(identity.match(bytes, listOf(map, copy)))
        assertNull(identity.match(bytes, listOf(copy, map)))
        assertNull(identity.match(bytes, listOf(map.copy(directory = null))))
    }

    @Test fun invalidSmallTransparentAndAnimatedImagesAreRejected() = runBlocking {
        val valid = encodedTerrain()
        val map = installed("valid", valid)
        assertNull(identity.match(byteArrayOf(), listOf(map)))
        assertNull(identity.match("broken".toByteArray(), listOf(map)))
        val small = encodedTerrain(512, 511)
        assertNull(identity.match(small, listOf(installed("small", small))))
        val transparent = terrain(1024)
        try {
            val opaque = encoded(transparent)
            transparent.setPixel(10, 10, Color.TRANSPARENT)
            val bytes = encoded(transparent)
            val alpha = installed("alpha", bytes)
            // A downsample can lose a single transparent pixel. Check both byte and file paths,
            // and ensure the rejected hash does not mask a later, fully opaque replacement.
            assertNull(identity.match(bytes, listOf(alpha)))
            assertNull(identity.match(opaque, listOf(alpha)))
            requireNotNull(alpha.directory).resolve("base.png").writeBytes(opaque)
            assertEquals(alpha, identity.match(opaque, listOf(alpha)))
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
        assertNull(identity.match(apng, listOf(animated)))
        assertNull(identity.match(valid, listOf(animated)))
        assertEquals(map, identity.match(valid, listOf(animated, map)))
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
        assertEquals(map, identity.match(original, listOf(map)))
        file.writeBytes(second)
        assertTrue(file.setLastModified(modified))
        assertEquals(length.toLong(), file.length())
        assertEquals(modified, file.lastModified())
        assertNull(identity.match(original, listOf(map)))
        assertEquals(map, identity.match(replacement, listOf(map)))
        assertNull(identity.match(replacement, listOf(map.copy(directory = null))))
    }

    @Test fun cancellationIsPropagatedInsteadOfReturningAnUnmatchedMap() = runBlocking {
        val original = encodedTerrain()
        val map = installed("cancelled", original)
        var cancelled = false
        var returned = false
        val job = launch(start = CoroutineStart.LAZY) {
            cancel()
            try {
                identity.match(original, listOf(map))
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
            try { identity.match(original, catalog) }
            catch (_: CancellationException) { cancelled = true }
        }
        job.join()
        assertTrue(cancelled)
    }

    @Test fun contentCachesStayBoundedWhileAnEntireLibraryIsScanned() = runBlocking {
        val catalog = (0 until 46).map { i -> installed("cache-$i", encodedTerrain(variant = i + 1)) }
        val source = encodedTerrain(variant = 90)
        assertNull(identity.match(source, catalog))
        val (coarseBytes, fineBytes) = identity.cacheUsageForTests()
        assertEquals((catalog.size + 1) * 32 * 32 * 3, coarseBytes)
        assertTrue(coarseBytes in 1..2 * 1024 * 1024)
        assertTrue(fineBytes in 1..8 * 1024 * 1024)
        assertTrue(coarseBytes / (32 * 32 * 3) > fineBytes / (256 * 256 * 3))
        assertNull(identity.match(source, catalog))
        assertEquals(coarseBytes to fineBytes, identity.cacheUsageForTests())
        // Its fine data should have been evicted, but a close coarse hit must re-read the file.
        val first = catalog.first()
        val original = requireNotNull(first.directory).resolve("base.png").readBytes()
        assertEquals(first, identity.match(reencode(original, true), catalog))
    }

    @Test fun newSceneImportRechecksLiveFrameWithoutStaleIdentityOrInventedCoordinates() = runBlocking {
        val store = MapStore(RuntimeEnvironment.getApplication())
        val runtime = MapRuntime(this)
        val scene = "future-low-contrast"
        val bytes = lowContrastTerrain(16, 2.0..<4.0)
        val geometry = Geometry(1, 1, Point(0.0, 0.0), Point(8192.0, 8192.0),
            Point(0.0, 8192.0), Point(1024.0, 1024.0), Point(8192.0, 8192.0))
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        suspend fun importScene(name: String, base: ByteArray, includeIndex: Boolean = false) {
            val file = temp.newFile()
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("maps/$name/base.png"))
                zip.write(base)
                zip.putNextEntry(ZipEntry("maps/$name/meta.json"))
                zip.write("{}".toByteArray())
                if (includeIndex) {
                    zip.putNextEntry(ZipEntry("dma_map_config.json"))
                    zip.write("""{"version":1,"pairs":[],"singles":[{"scene":"$name","x_min":0,"y_min":0,"width":8192,"height":8192}]}""".toByteArray())
                }
            }
            store.prepare(file).use { it.commit() }
            val catalog = mapCatalog(store.maps(), store.index())
            runtime.updateLibrary(MapLibraryState(loading = false, catalog = catalog))
            withTimeout(10_000L) { runtime.state.first { it.identity != MapIdentityStatus.RECOGNIZING } }
        }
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
            val unindexed = runtime.state.value
            assertEquals(MapIdentityStatus.MATCHED, unindexed.identity)
            assertEquals(scene, unindexed.sourceScene)
            assertNull(requireNotNull(unindexed.selected).area)
            assertNull(unindexed.targetBounds)
            assertFalse(unindexed.projectionAllowed)

            importScene(scene, bytes, includeIndex = true)
            assertEquals(scene, runtime.state.value.sourceScene)
            assertTrue(runtime.state.value.projectionAllowed)
            assertEquals(geometry.bounds(), runtime.state.value.targetBounds)
            importScene(scene, encodedTerrain(variant = 17))
            assertUnmatched()
            importScene("new-directory", bytes)
            assertEquals("new-directory", runtime.state.value.sourceScene)
            assertFalse(runtime.state.value.projectionAllowed)
            importScene(scene, bytes)
            assertUnmatched() // Two installed directories now have the same original.
        } finally {
            runtime.close()
            image.recycle()
        }
    }

    private fun officialCatalog(): List<LibraryMap> {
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
        return catalog
    }

    @Test fun appendedLowContrastSceneBeyondReferencePackMatchesWithoutDecodingOldLibrary() = runBlocking {
        val catalog = officialCatalog()
        val bytes = lowContrastTerrain(16, 2.0..<4.0)
        val extra = installed("future-scene", bytes)
        assertNull(identity.match(bytes, catalog))
        assertEquals(extra, identity.match(bytes, catalog + extra))
        // No unrelated map summaries should displace the cache for an exact-only lookup.
        assertEquals(32 * 32 * 3 to 256 * 256 * 3, identity.cacheUsageForTests())
        assertNull(identity.match(bytes, listOf(extra) + catalog + installed("late-duplicate", bytes)))
    }

    @Test fun realMapPackSamplesWhenProvided() = runBlocking {
        val catalog = officialCatalog()
        assertTrue("Expected the full reference map pack", catalog.size >= 230)
        val byScene = catalog.associateBy { it.scene }
        val ground = byScene.getValue("沃洛科拉姆斯克")
        val air = byScene.getValue("沃洛科拉姆斯克（空域）")
        val single = byScene.getValue("阿富汗")
        val unindexed = byScene.getValue("不列颠")
        assertEquals(air.scene, ground.area?.pairedScene)
        assertEquals(ground.scene, air.area?.pairedScene)
        assertNull(requireNotNull(single.area).pairedScene)
        assertNull(unindexed.area)
        val low = listOf("幽邃峡谷", "太平洋", "布雷斯劳（空域）", "2271 号测试基地（空域）", "挪威", "map_8f58e90e-2")
            .map(byScene::getValue)
        val mimeTypes = mutableSetOf<String>()
        var pngMatches = 0
        var jpegMatches = 0
        println("mapIdentityReal candidates=${catalog.size}, noCoordinates=${catalog.count { it.area == null }}")
        // The first lookup builds the summaries from a cold cache. Repeating the same lookup
        // checks that cached coarse data still leads to a unique, correctly bound result.
        for (map in listOf(ground, air, single, unindexed)) {
            val file = requireNotNull(map.directory).resolve("base.png")
            val original = file.readBytes()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(original, 0, original.size, options)
            val mime = requireNotNull(options.outMimeType)
            mimeTypes += mime
            val exactMs = measureTimeMillis { assertEquals(map, identity.match(original, catalog)) }
            val warmMs = measureTimeMillis { assertEquals(map, identity.match(original, catalog)) }
            if (map == ground) {
                println("mapIdentityReal candidates=${catalog.size}, scene=${map.scene}, coldMs=$exactMs, warmMs=$warmMs")
            }
            val bitmap = file.decodeMapImage(512)
            val png: ByteArray
            val jpeg: ByteArray
            try { png = encoded(bitmap); jpeg = encoded(bitmap, true, 95) }
            finally { bitmap.recycle() }
            val pngHit = identity.match(png, catalog)
            val jpegHit = identity.match(jpeg, catalog)
            if (pngHit != null) { assertEquals(map, pngHit); pngMatches++ }
            if (jpegHit != null) { assertEquals(map, jpegHit); jpegMatches++ }
            assertNull(identity.match(jpeg, catalog - map))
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
                map, identity.match(file.readBytes(), catalog))
            assertNull(identity.match(file.readBytes(), catalog - map))
            println("mapIdentityReal scene=${map.scene}, matchedLowTexture=$fixtureTexture")
        }
    }

    @Test fun valleyFromPackUsesRealMatcherOnlyWithTrustedGeometryWhenProvided() = runBlocking {
        val catalog = officialCatalog()
        val valley = catalog.single { it.scene == "幽邃峡谷" }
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
            runtime.updateLibrary(MapLibraryState(loading = false, catalog = catalog))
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
                val hit = identity.match(bytes, catalog)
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
