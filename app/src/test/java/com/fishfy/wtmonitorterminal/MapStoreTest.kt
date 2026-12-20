package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.fishfy.wtmonitorterminal.data.maps.MapIndexSource
import com.fishfy.wtmonitorterminal.data.maps.MapStore
import com.fishfy.wtmonitorterminal.data.maps.mapCatalog
import com.fishfy.wtmonitorterminal.data.maps.MapKind
import com.fishfy.wtmonitorterminal.data.maps.decodeMapImage
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MapStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun store() = MapStore(RuntimeEnvironment.getApplication())
    private val index = """{"version":1,"pairs":[],"singles":[{"scene":"甲","x_min":0,"y_min":0,"width":1,"height":1}]}"""

    private fun pack(vararg scenes: String, includeIndex: Boolean = false,
                     badImage: Boolean = false, meta: String = "{}") = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            if (includeIndex) {
                zip.putNextEntry(ZipEntry("dma_map_config.json"))
                zip.write(index.toByteArray())
            }
            for (scene in scenes) {
                zip.putNextEntry(ZipEntry("maps/$scene/meta.json"))
                zip.write(meta.toByteArray())
                zip.putNextEntry(ZipEntry("maps/$scene/base.png"))
                if (badImage) zip.write("broken".toByteArray())
                else Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.JPEG, 90, zip)
            }
        }
    }

    @Test fun confirmMergeAndReopenKeepsUnchangedScenesAndIndex() {
        val store = store()
        store.prepare(pack("甲", "乙", includeIndex = true)).use {
            assertNull(store.maps())
            assertEquals(2, it.added)
            it.commit()
        }
        val updated = """{"scene":"别名"}"""
        store.prepare(pack("乙", "丙", meta = updated)).use {
            assertEquals(MapIndexSource.ACTIVE, it.preview.indexSource)
            assertEquals(1, it.replaced)
            assertEquals(1, it.added)
            it.commit()
        }
        val reopened = store()
        assertEquals("甲", reopened.index().single().scene)
        val maps = reopened.maps()!!
        assertEquals(setOf("甲", "乙", "丙"), maps.list()!!.toSet())
        assertEquals("{}", maps.resolve("甲/meta.json").readText())
        assertEquals(updated, maps.resolve("乙/meta.json").readText())
        assertNotNull(BitmapFactory.decodeFile(maps.resolve("丙/thumb.png").path))
    }

    @Test fun cancelAndBrokenFilesLeaveOldLibraryIntact() {
        val store = store()
        store.prepare(pack("旧")).use { it.commit() }
        val original = store.maps()!!
        store.prepare(pack("取消", includeIndex = true)).close()
        for (invalid in listOf(pack("旧", badImage = true), pack("旧", meta = "bad"))) {
            val error = assertThrows(IllegalArgumentException::class.java) { store.prepare(invalid) }
            assertTrue(error.message.orEmpty().contains("旧"))
        }
        assertEquals(original, store.maps())
        assertEquals(listOf("旧"), original.list()!!.toList())
        assertTrue(original.resolve("旧/base.png").isFile)
        assertEquals(1, original.parentFile!!.parentFile!!.listFiles()!!.count { it.isDirectory })
    }

    @Test fun catalogUsesDirectoryNamesAndKeepsMissingIndexTargetsUnavailable() {
        val store = store()
        store.prepare(pack("无坐标", meta = """{"name":"海港","kind":"naval","public_level":"Port_A","scene":"别名"}"""))
            .use { it.commit() }
        val list = mapCatalog(store.maps(), store.index())
        val installed = list.first()
        assertEquals("无坐标", installed.scene)
        assertEquals(MapKind.NAVAL, installed.kind)
        assertTrue(installed.matches("port_a") && installed.matches("海港") && installed.matches("无坐标"))
        assertNull(installed.area)
        assertTrue(list.drop(1).all { it.directory == null && it.area != null })
        assertEquals(store.index().size + 1, list.size)
    }

    @Test fun importLocalMapPackWhenProvided() {
        val path = System.getenv("WT_MAP_ZIP")
        assumeNotNull(path)
        val store = store()
        store.prepare(File(path)).use { pending ->
            pending.commit()
            val maps = store.maps()!!
            for (scene in pending.preview.scenes) {
                val dir = maps.resolve(scene.scene)
                assertTrue(dir.resolve("base.png").length() > 0)
                assertTrue(dir.resolve("meta.json").length() > 0)
                val thumb = dir.resolve("thumb.png")
                assertTrue(thumb.length() > 0)
                if (!scene.hasThumbnail) assertNotNull(BitmapFactory.decodeFile(thumb.path))
            }
            assertEquals(pending.preview.index, store().index())
            val catalog = mapCatalog(maps, store().index())
            val installed = catalog.filter { it.directory != null }
            assertEquals(pending.preview.scenes.size, installed.size)
            val examples = listOf("沃洛科拉姆斯克", "沃洛科拉姆斯克（空域）", "阿富汗", "不列颠")
            val samples = installed.filter { it.scene in examples }
            samples.forEach { map ->
                val dir = requireNotNull(map.directory)
                dir.resolve("thumb.png").decodeMapImage(160).recycle()
                val image = dir.resolve("base.png").decodeMapImage(2048)
                assertTrue(maxOf(image.width, image.height) <= 2048)
                image.recycle()
                println("preview=${map.scene}, type=${map.kind}, coordinates=${map.area != null}")
            }
            println("catalog=${installed.size}, noCoordinates=${installed.count { it.area == null }}, examples=${samples.size}")
            println("imported=${maps.list()!!.size}, generated=${pending.preview.scenes.count { !it.hasThumbnail }}, index=${store.index().size}")
        }
    }
}
