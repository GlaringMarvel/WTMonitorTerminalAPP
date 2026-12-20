package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.maps.*
import com.fishfy.wtmonitorterminal.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

class PublicLayoutTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun parsesBoundsAndPublicMissionPoints() {
        val layouts = readPublicLayouts(JSONObject("""
            {"public_layouts":[{"id":"mission/realistic","name":"任务 · 历史",
              "crop_bounds":[0.1,0.2,0.8,0.9],"objects":[
                {"x":0.25,"y":"0.5","type":"capture_zone","zone_label":"A"},
                {"x":0.4,"y":0.6,"type":"respawn_base_tank","color":"#174dff"},
                {"x":0.7,"y":0.8,"icon":"bombing_point"},
                {"x":0.8,"y":0.9,"type":"defending_point"},
                {"x":1.1,"y":0.5,"type":"capture_zone"},
                {"x":0.2,"y":0.3,"type":"ground_model"}] }]}
        """))

        val layout = layouts.single()
        assertEquals("mission/realistic", layout.id)
        assertEquals("任务 · 历史", layout.title)
        assertEquals(PublicLayoutBounds(0.1, 0.2, 0.8, 0.9), layout.bounds)
        assertEquals(listOf(MarkerKind.CAPTURE, MarkerKind.SPAWN, MarkerKind.BOMBING, MarkerKind.DEFENDING),
            layout.markers.map { it.kind })
        assertEquals("A", layout.markers.first().label)
        assertEquals(MarkerSide.FRIEND, layout.markers[1].side)
        assertEquals(Uv(0.25, 0.5), layout.markers.first().point)
    }

    @Test fun replacementFiltersOnlyRepresentedStaticCategoriesAndKeepsSegments() {
        val layout = readPublicLayouts(JSONObject("""
            {"public_layouts":[{"id":"one","name":"布局","objects":[
              {"x":0.1,"y":0.2,"type":"respawn_base_tank","color":"#fa0c00"},
              {"x":0.3,"y":0.4,"type":"capture_zone","zone_id":2}] }]}
        """ )).single()
        val original = listOf(
            MapMarker(Uv(.1, .1), MarkerKind.SPAWN, MarkerSide.FRIEND),
            MapMarker(Uv(.2, .2), MarkerKind.SPAWN, MarkerSide.ENEMY),
            MapMarker(Uv(.3, .3), MarkerKind.CAPTURE, MarkerSide.NEUTRAL),
            MapMarker(Uv(.4, .4), MarkerKind.BOMBING, MarkerSide.ENEMY),
            MapMarker(Uv(.5, .5), MarkerKind.UNIT, MarkerSide.ENEMY),
            MapMarker(Uv(-.1, .5), MarkerKind.SEGMENT, MarkerSide.NEUTRAL, end = Uv(1.1, .5))
        )

        val replaced = layout.replace(original)
        assertEquals(listOf(MarkerKind.BOMBING, MarkerKind.UNIT, MarkerKind.SEGMENT,
            MarkerKind.SPAWN, MarkerKind.CAPTURE), replaced.map { it.kind })
        assertEquals(1, replaced.count { it.kind == MarkerKind.SPAWN })
        assertEquals(1, replaced.count { it.kind == MarkerKind.CAPTURE })
        assertEquals("C", replaced.last().label)
        assertEquals(MarkerSide.ENEMY, replaced[3].side)
        assertSame(original[5], replaced[2])
        assertEquals(listOf(MarkerKind.SPAWN, MarkerKind.SPAWN, MarkerKind.CAPTURE,
            MarkerKind.BOMBING, MarkerKind.UNIT, MarkerKind.SEGMENT), original.map { it.kind })
    }

    @Test fun invalidBoundsAndPointsAreIgnoredWithoutDiscardingUsableLayout() {
        val layouts = readPublicLayouts(JSONObject("""
            {"public_layouts":[
              {"id":"invalid-rect","name":"点位布局","crop_bounds":[0.8,0.2,0.1,0.9],"objects":[
                {"x":"NaN","y":0.4,"type":"capture_zone"},
                {"x":0.1,"y":0.4,"type":"capture_zone"}]},
              {"id":"empty","name":"空布局","objects":[]},
              {"id":"","name":"invalid-id","objects":[{"x":0.2,"y":0.2,"type":"capture_zone"}]}
            ]}
        """))

        assertEquals(1, layouts.size)
        assertNull(layouts.single().bounds)
        assertEquals(1, layouts.single().markers.size)
        assertEquals(emptyList<PublicLayout>(), readPublicLayouts(JSONObject("{}")))
    }

    @Test fun catalogLoadsLayoutsFromInstalledMetadataAndKeepsConstructorDefault() {
        val root = temp.newFolder("maps")
        val directory = root.resolve("scene").apply { mkdir() }
        directory.resolve("base.png").writeBytes(byteArrayOf(1))
        directory.resolve("meta.json").writeText("""
            {"name":"地图","kinds":["ground"],"public_layouts":[
              {"id":"mission","name":"任务","crop_bounds":[0,0,1,1]}]}
        """.trimIndent())

        val map = mapCatalog(root, emptyList()).single()
        assertEquals("地图", map.title)
        assertEquals("任务", map.layouts.single().title)
        assertEquals(emptyList<PublicLayout>(), LibraryMap("scene", "scene", MapKind.GROUND,
            null, null, emptyList()).layouts)
    }

    @Test fun samplesPublicLayoutsFromProvidedMapZip() {
        val path = System.getenv("WT_MAP_ZIP")
        assumeNotNull(path)
        var sample: Pair<String, List<PublicLayout>>? = null
        ZipFile(File(path), Charset.forName("GBK")).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements() && sample == null) {
                val entry = entries.nextElement()
                if (entry.isDirectory || !entry.name.endsWith("/meta.json")) continue
                val text = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val layouts = runCatching { readPublicLayouts(JSONObject(text.removePrefix("\uFEFF"))) }
                    .getOrNull().orEmpty()
                if (layouts.isNotEmpty()) sample = entry.name to layouts
            }
        }
        val (entry, layouts) = requireNotNull(sample) { "正式地图包中没有可用公开布局" }
        println("public layout sample=$entry layouts=${layouts.size} points=${layouts.sumOf { it.markers.size }}")
        assertTrue(layouts.any { it.title.isNotBlank() && (it.bounds != null || it.markers.isNotEmpty()) })
    }
}
