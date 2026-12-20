package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import com.fishfy.wtmonitorterminal.data.maps.MapIndexSource
import com.fishfy.wtmonitorterminal.data.maps.inspectMapZip
import com.fishfy.wtmonitorterminal.data.maps.readMapManifest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class P6ManifestTest {
    @get:Rule val temp = TemporaryFolder()
    private val origin = URI("https://maps.example.test/releases/manifest.json")

    private fun read(json: JSONObject, base: URI? = origin) =
        readMapManifest(json.toString().toByteArray(), base)

    private fun rejected(json: JSONObject, base: URI? = origin) {
        assertThrows(IllegalArgumentException::class.java) { read(json, base) }
    }

    @Test fun normalizesMapPathsAndResolvesOnlySameOriginDownloads() {
        val files = P6MapFixtures.library(thumbnail = true)
        val json = P6MapFixtures.manifest(files, version = 17)
        val entries = json.getJSONArray("files")
        for (i in 0 until entries.length()) {
            val item = entries.getJSONObject(i)
            if (item.getString("path").startsWith("maps/")) {
                item.put("path", "data/" + item.getString("path"))
            }
            item.put("sha256", item.getString("sha256").uppercase())
        }
        val parsed = read(json)
        assertEquals(17L, parsed.resourceVersion)
        assertEquals(files.keys.toList(), parsed.files.map { it.path })
        assertEquals(files.values.sumOf { it.size.toLong() }, parsed.files.sumOf { it.size })
        parsed.files.forEachIndexed { i, item ->
            assertEquals(origin.resolve("file/$i"), item.url)
            assertEquals(P6MapFixtures.sha256(files.getValue(item.path)), item.sha256)
        }
        assertEquals("甲", parsed.scenes.single().scene)
        assertTrue(parsed.scenes.single().hasThumbnail)
    }

    @Test fun defaultPortsAndHostCaseRemainSameOrigin() {
        val json = P6MapFixtures.manifest(P6MapFixtures.library())
        val entries = json.getJSONArray("files")
        for (i in 0 until entries.length()) {
            entries.getJSONObject(i).put("url", "https://MAPS.EXAMPLE.TEST:443/files/$i")
        }
        assertEquals(entries.length(), read(json).files.size)
    }

    @Test fun rejectsCrossOriginHostPortAndScheme() {
        for (url in listOf(
            "https://other.example.test/file", "https://maps.example.test:444/file",
            "http://maps.example.test/file", "//other.example.test/file", "file:///tmp/base.png",
            "https://user:password@maps.example.test/file"
        )) {
            val json = P6MapFixtures.manifest(P6MapFixtures.library())
            json.getJSONArray("files").getJSONObject(0).put("url", url)
            rejected(json)
        }
    }

    @Test fun offlineManifestDoesNotRequireDownloadUrls() {
        val json = P6MapFixtures.manifest(P6MapFixtures.library(), version = 19, urls = false)
        val parsed = read(json, null)
        assertEquals(19L, parsed.resourceVersion)
        assertTrue(parsed.files.all { it.url == null })
        rejected(json)
    }

    @Test fun indexOnlyReleaseAndMissingOptionalThumbnailAreValid() {
        val onlyIndex = linkedMapOf("dma_map_config.json" to P6MapFixtures.index("甲"))
        assertTrue(read(P6MapFixtures.manifest(onlyIndex)).scenes.isEmpty())
        val maps = read(P6MapFixtures.manifest(P6MapFixtures.library()))
        assertFalse(maps.scenes.single().hasThumbnail)
    }

    @Test fun strictVersionsRejectUnknownFormatFutureAppAndNonIntegers() {
        val files = P6MapFixtures.library()
        for (field in listOf("formatVersion", "resourceVersion", "minAppVersion")) {
            for (value in listOf(0, -1, 1.5, "1", JSONObject.NULL)) {
                rejected(P6MapFixtures.manifest(files).put(field, value))
            }
            rejected(P6MapFixtures.manifest(files).apply { remove(field) })
        }
        rejected(P6MapFixtures.manifest(files).put("formatVersion", 2))
        rejected(P6MapFixtures.manifest(files).put("minAppVersion", BuildConfig.VERSION_CODE + 1))
        assertEquals(1L, read(P6MapFixtures.manifest(files).put("minAppVersion", 1)).resourceVersion)
    }

    @Test fun rejectsInvalidJsonEncodingTrailingContentAndWrongFilesShape() {
        val good = P6MapFixtures.manifest(P6MapFixtures.library()).toString()
        assertEquals(1L, readMapManifest(("\uFEFF" + good).toByteArray(), origin).resourceVersion)
        for (bytes in listOf(
            byteArrayOf(0xc3.toByte(), 0x28), "[]".toByteArray(), "{".toByteArray(),
            (good + " {}").toByteArray()
        )) {
            assertThrows(IllegalArgumentException::class.java) { readMapManifest(bytes, origin) }
        }
        rejected(P6MapFixtures.manifest(P6MapFixtures.library()).apply { remove("files") })
        rejected(P6MapFixtures.manifest(P6MapFixtures.library()).put("files", JSONObject()))
        rejected(P6MapFixtures.manifest(P6MapFixtures.library()).put("files", JSONArray()))
        rejected(P6MapFixtures.manifest(P6MapFixtures.library()).put("files", JSONArray().put("bad")))
        val tooMany = JSONArray()
        repeat(8193) { tooMany.put(JSONObject().put("path", "dma_map_config.json")) }
        rejected(P6MapFixtures.manifest(P6MapFixtures.library()).put("files", tooMany))
        assertThrows(IllegalArgumentException::class.java) {
            readMapManifest(ByteArray(2 * 1024 * 1024 + 1), origin)
        }
    }

    @Test fun rejectsUnsafeUnsupportedAndDuplicateLogicalPaths() {
        val files = P6MapFixtures.library()
        for (path in listOf(
            "../base.png", "/maps/甲/base.png", "maps/../base.png", "maps/甲/../base.png",
            "maps\\甲\\base.png", "maps//base.png", "maps/甲./base.png", "maps/ 甲/base.png",
            "maps/C:/base.png", "maps/甲/run.js", "settings.json", "data/data/maps/甲/base.png"
        )) {
            val json = P6MapFixtures.manifest(files)
            json.getJSONArray("files").getJSONObject(0).put("path", path)
            rejected(json)
        }
        val duplicate = P6MapFixtures.manifest(files)
        val entries = duplicate.getJSONArray("files")
        val base = JSONObject(entries.getJSONObject(1).toString())
        entries.put(base.put("path", "data/maps/甲/base.png"))
        rejected(duplicate)
    }

    @Test fun everyDeclaredSceneRequiresBaseAndMetadata() {
        val files = P6MapFixtures.library()
        for (missing in listOf("maps/甲/base.png", "maps/甲/meta.json")) {
            rejected(P6MapFixtures.manifest(files.filterKeys { it != missing }))
        }
        rejected(P6MapFixtures.manifest(linkedMapOf("maps/乙/thumb.png" to byteArrayOf(1))))
    }

    @Test fun rejectsInvalidDigestsAndInvalidOrOversizedFileLengths() {
        val files = P6MapFixtures.library(thumbnail = true)
        for (hash in listOf("", "a".repeat(63), "g".repeat(64), "a".repeat(65))) {
            val json = P6MapFixtures.manifest(files)
            json.getJSONArray("files").getJSONObject(0).put("sha256", hash)
            rejected(json)
        }
        for (size in listOf(0, -1, 1.5, "1", JSONObject.NULL)) {
            val json = P6MapFixtures.manifest(files)
            json.getJSONArray("files").getJSONObject(0).put("size", size)
            rejected(json)
        }
        val limits = mapOf("dma_map_config.json" to 2L * 1024 * 1024,
            "base.png" to 64L * 1024 * 1024, "meta.json" to 2L * 1024 * 1024,
            "thumb.png" to 8L * 1024 * 1024)
        for ((name, limit) in limits) {
            val json = P6MapFixtures.manifest(files)
            val entries = json.getJSONArray("files")
            for (i in 0 until entries.length()) {
                val item = entries.getJSONObject(i)
                if (item.getString("path").substringAfterLast('/') == name) item.put("size", limit + 1)
            }
            rejected(json)
        }
    }

    @Test fun rejectsExpandedTotalAboveOneGiB() {
        val entries = JSONArray()
        repeat(17) { i ->
            for ((name, size) in listOf("base.png" to 64L * 1024 * 1024, "meta.json" to 1L)) {
                entries.put(JSONObject().put("path", "maps/场景$i/$name").put("size", size)
                    .put("sha256", "a".repeat(64)).put("url", "file/$i/$name"))
            }
        }
        rejected(P6MapFixtures.manifest(P6MapFixtures.library()).put("files", entries))
    }

    @Test fun zipManifestIsOptionalAndVersionedWrappedZipAcceptsOmittedUrls() {
        val files = P6MapFixtures.library()
        val plain = inspectMapZip(P6MapFixtures.zip(temp, files), emptyList())
        assertNull(plain.resourceVersion)
        assertEquals(MapIndexSource.ZIP, plain.indexSource)
        val manifest = P6MapFixtures.manifest(files, version = 23, urls = false).toString().toByteArray()
        val wrapped = inspectMapZip(P6MapFixtures.zip(temp, files, manifest, "自造中文包"), emptyList())
        assertEquals(23L, requireNotNull(wrapped.resourceVersion))
        assertEquals("自造中文包/data/maps", wrapped.root)
        assertEquals(listOf("甲"), wrapped.scenes.map { it.scene })
    }

    @Test fun zipManifestRejectsMissingExtraAndMismatchedContents() {
        val files = P6MapFixtures.library()
        val manifest = P6MapFixtures.manifest(files, urls = false).toString().toByteArray()
        val corrupt = LinkedHashMap(files).apply {
            this["maps/甲/base.png"] = getValue("maps/甲/base.png").clone().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        }
        val extra = LinkedHashMap(files).apply { this["maps/甲/thumb.png"] = P6MapFixtures.png(0xff112233.toInt()) }
        val missing = LinkedHashMap(files).apply { remove("maps/甲/meta.json") }
        val wrongLength = LinkedHashMap(files).apply { this["maps/甲/meta.json"] = "{\"longer\":true}".toByteArray() }
        for (contents in listOf(corrupt, extra, missing, wrongLength)) {
            assertThrows(IllegalArgumentException::class.java) {
                inspectMapZip(P6MapFixtures.zip(temp, contents, manifest), emptyList())
            }
        }
    }

    @Test fun explicitlyBrokenOrUnsupportedZipManifestFails() {
        val files = P6MapFixtures.library()
        for (manifest in listOf(
            "{".toByteArray(),
            P6MapFixtures.manifest(files, urls = false).put("formatVersion", 2).toString().toByteArray(),
            P6MapFixtures.manifest(files, urls = false).put("minAppVersion", BuildConfig.VERSION_CODE + 1).toString().toByteArray()
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                inspectMapZip(P6MapFixtures.zip(temp, files, manifest), emptyList())
            }
        }
    }
}

/** All bytes used by the P6 protocol tests are created locally in the test process. */
internal object P6MapFixtures {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    fun png(color: Int = 0xff336699.toInt()): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    fun index(vararg scenes: String, left: Int = 0): ByteArray {
        val singles = JSONArray()
        scenes.forEach { scene ->
            singles.put(JSONObject().put("scene", scene).put("x_min", left).put("y_min", 0)
                .put("width", 100).put("height", 200))
        }
        return JSONObject().put("version", 1).put("pairs", JSONArray()).put("singles", singles).toString().toByteArray()
    }

    fun library(scene: String = "甲", color: Int = 0xff336699.toInt(), left: Int = 0,
                withIndex: Boolean = true, thumbnail: Boolean = false): LinkedHashMap<String, ByteArray> =
        linkedMapOf<String, ByteArray>().apply {
            if (withIndex) put("dma_map_config.json", index(scene, left = left))
            put("maps/$scene/base.png", png(color))
            put("maps/$scene/meta.json", JSONObject().put("name", "自造场景$scene").toString().toByteArray())
            if (thumbnail) put("maps/$scene/thumb.png", png(color))
        }

    fun manifest(files: Map<String, ByteArray>, version: Long = 1,
                 minAppVersion: Int = BuildConfig.VERSION_CODE, urls: Boolean = true): JSONObject {
        val entries = JSONArray()
        files.entries.forEachIndexed { i, (path, bytes) ->
            entries.put(JSONObject().put("path", path).put("size", bytes.size).put("sha256", sha256(bytes))
                .apply { if (urls) put("url", "file/$i") })
        }
        return JSONObject().put("formatVersion", 1).put("resourceVersion", version)
            .put("minAppVersion", minAppVersion).put("files", entries)
    }

    fun zip(temp: TemporaryFolder, files: Map<String, ByteArray>, manifest: ByteArray? = null,
            wrapper: String = ""): File = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { output ->
            fun entry(path: String, bytes: ByteArray) {
                val name = if (wrapper.isEmpty()) path else if (path.startsWith("maps/")) "$wrapper/data/$path" else "$wrapper/$path"
                output.putNextEntry(ZipEntry(name))
                output.write(bytes)
                output.closeEntry()
            }
            files.forEach { (path, bytes) -> entry(path, bytes) }
            if (manifest != null) entry("manifest.json", manifest)
        }
    }
}
