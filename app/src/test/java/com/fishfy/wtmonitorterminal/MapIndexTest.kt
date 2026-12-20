package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.maps.readMapIndex
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MapIndexTest {
    @Test fun bundledIndexHasUniqueValidScenesWithoutMapImages() {
        val assets = File("src/main/assets")
        val list = readMapIndex(assets.resolve("dma_map_config.json").readText())
        assertTrue(list.isNotEmpty())
        assertTrue(list.any { it.air } && list.any { !it.air })
        assertEquals(list.size, list.map { it.scene }.toSet().size)
        assertTrue(list.all { it.scene.isNotBlank() && it.width > 0 && it.height > 0 })
        assets.walkTopDown().filter { it.isFile }.forEach {
            val name = it.relativeTo(assets).invariantSeparatorsPath
            assertTrue(name, name == "dma_map_config.json" || name.startsWith("datalink/") && name.endsWith(".svg"))
        }
    }

    @Test fun emptyScenesSkippedAndDuplicateRejected() {
        val entry = """{"scene":"A","x_min":-4,"y_min":-4,"width":8,"height":8}"""
        fun read(singles: String) = readMapIndex("""{"version":1,"pairs":[],"singles":[$singles]}""")
        assertEquals("A", read("""{"scene":""},$entry""").single().name)
        assertThrows(IllegalArgumentException::class.java) { read("$entry,$entry") }
        assertThrows(IllegalArgumentException::class.java) { read(entry.replace("8", "0")) }
    }
}
