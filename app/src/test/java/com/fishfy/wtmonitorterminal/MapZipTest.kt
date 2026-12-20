package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.maps.*
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MapZipTest {
    @get:Rule val temp = TemporaryFolder()
    private val bundled = readMapIndex(File("src/main/assets/dma_map_config.json").readText())
    private val active = bundled.take(1)
    private val json = """{"version":1,"pairs":[],"singles":[{"scene":"城区","x_min":0,"y_min":0,"width":1,"height":1}]}"""

    private fun archive(vararg entries: Pair<String, String>) = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun scene(dir: String) = arrayOf("$dir/base.png" to "image", "$dir/meta.json" to "{}")

    @Test fun zipIndexWinsAndUnmappedScenesRemainVisible() {
        val file = archive(*scene("maps/城区"), *scene("maps/无坐标 • 夜"),
            "maps/城区/thumb.png" to "preview", "maps/dma_map_config.json" to json)
        val result = inspectMapZip(file, bundled, active)
        assertEquals(MapIndexSource.ZIP, result.indexSource)
        assertEquals("城区", result.index.single().scene)
        assertEquals(listOf(MapZipScene("城区", true), MapZipScene("无坐标 • 夜", false)), result.scenes)
    }

    @Test fun missingIndexKeepsCurrentOrUsesBundled() {
        val file = archive(*scene("外层/data/maps/城区"))
        val result = inspectMapZip(file, bundled, active)
        assertEquals("外层/data/maps", result.root)
        assertEquals(MapIndexSource.ACTIVE, result.indexSource)
        assertSame(active, result.index)
        assertSame(bundled, inspectMapZip(file, bundled).index)
        val withIndex = archive(*scene("data/maps/城区"), "dma_map_config.json" to json)
        assertEquals(MapIndexSource.ZIP, inspectMapZip(withIndex, bundled).indexSource)
    }

    @Test fun badOrAmbiguousIndexCannotSilentlyFallBack() {
        for (bad in listOf("broken", """{"version":1,"pairs":[],"singles":[]}""")) {
            val file = archive(*scene("maps/城区"), "maps/dma_map_config.json" to bad)
            assertThrows(Exception::class.java) { inspectMapZip(file, bundled, active) }
        }
        val file = archive(*scene("maps/城区"), "dma_map_config.json" to json, "maps/dma_map_config.json" to json)
        assertThrows(IllegalArgumentException::class.java) { inspectMapZip(file, bundled) }
    }

    @Test fun rejectUnsafeOrIncompletePackages() {
        for (file in listOf(
            archive("maps/A/meta.json" to "{}"),
            archive("maps/A/base.png" to "x"),
            archive(*scene("maps/A"), *scene("data/maps/B")),
            archive(*scene("maps/..")),
            archive(*scene("maps/A"), "maps/A/extra.exe" to "x")
        )) assertThrows(IllegalArgumentException::class.java) { inspectMapZip(file, bundled) }
    }

    @Test fun rejectTruncatedZipEvenWhenAllLocalFilesAreReadable() {
        val file = archive(*scene("maps/城区"))
        file.writeBytes(file.readBytes().dropLast(22).toByteArray())
        assertThrows(IllegalArgumentException::class.java) { inspectMapZip(file, bundled) }
    }

    @Test fun gbkUnmarkedAndUtf8MarkedNames() {
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream(), charset("GBK")).use { out ->
            for ((path, data) in scene("maps/城区")) {
                out.putNextEntry(ZipEntry(path))
                out.write(data.toByteArray())
            }
        }
        assertEquals("城区", inspectMapZip(zip, bundled).scenes.single().scene)
        val utf = archive(*scene("maps/库尔斯克 • 炽烈之径"))
        assertEquals("库尔斯克 • 炽烈之径", inspectMapZip(utf, bundled).scenes.single().scene)
    }

    @Test fun checkLocalMapPackWhenProvided() {
        val path = System.getenv("WT_MAP_ZIP")
        assumeNotNull(path)
        val result = inspectMapZip(File(path), bundled)
        val names = result.scenes.map { it.scene }.toSet()
        val matched = result.index.count { it.scene in names }
        println("scenes=${names.size}, thumbnails=${result.scenes.count { it.hasThumbnail }}, " +
            "index=${result.indexSource}, matched=$matched/${result.index.size}")
        assertTrue(names.isNotEmpty())
    }
}
