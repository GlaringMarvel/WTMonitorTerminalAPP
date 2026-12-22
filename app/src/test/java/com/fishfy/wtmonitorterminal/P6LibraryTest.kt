package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import com.fishfy.wtmonitorterminal.data.maps.*
import com.fishfy.wtmonitorterminal.domain.bounds
import com.fishfy.wtmonitorterminal.settings.LocalSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A local-only synthetic release with request accounting, never a production source. */
internal class TestMapOrigin : Closeable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url = "http://127.0.0.1:${server.address.port}/manifest.json"
    val visits = CopyOnWriteArrayList<String>()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    @Volatile var waitFor: String? = null
    @Volatile private var responses = emptyMap<String, ByteArray>()

    init {
        server.createContext("/") { exchange ->
            exchange.use {
                val path = it.requestURI.path.drop(1)
                visits += path
                val body = responses[path] ?: return@use it.sendResponseHeaders(404, -1)
                it.sendResponseHeaders(200, body.size.toLong())
                if (path == waitFor) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                it.responseBody.write(body)
            }
        }
        server.start()
    }

    fun publish(version: Long, left: Int, color: Int) {
        val bitmap = Bitmap.createBitmap(20, 12, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val index = """{"version":1,"pairs":[],"singles":[{"scene":"sample","x_min":$left,"y_min":0,"width":20,"height":12}]}"""
        val content = mapOf("dma_map_config.json" to index.toByteArray(), "maps/sample/base.png" to png.toByteArray(),
            "maps/sample/meta.json" to "{}".toByteArray())
        val items = JSONArray()
        for ((path, bytes) in content) {
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            items.put(JSONObject().put("path", path).put("url", path).put("size", bytes.size).put("sha256", hash))
        }
        val manifest = JSONObject().put("formatVersion", 1).put("resourceVersion", version).put("minAppVersion", 3)
            .put("files", items)
        responses = content + ("manifest.json" to manifest.toString().toByteArray())
        visits.clear()
    }

    override fun close() {
        release.countDown()
        server.stop(0)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class P6LibraryTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() > deadline) fail("Waiting for library or image")
            Thread.sleep(5)
        }
    }

    private fun check(library: MapLibrary, source: TestMapOrigin) {
        library.checkUpdate(source.url)
        library.checkUpdate(source.url)
        assertFalse(library.beginSelection())
        until { library.state.value.phase != MapImportPhase.CHECKING }
        assertEquals(library.state.value.error, MapImportPhase.UPDATE_READY, library.state.value.phase)
        assertEquals(listOf("manifest.json"), source.visits.toList())
    }

    private fun commit(library: MapLibrary) {
        library.confirmUpdate()
        library.confirmUpdate()
        until { !library.state.value.busy }
        assertNull(library.state.value.error)
        assertTrue(library.state.value.message.orEmpty().contains("地图更新成功"))
    }

    @Test fun confirmationThenLiveReprojectionSameNameImageReplacementAndColdReopen() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val library = MapLibrary(app, scope)
        val runtime = MapRuntime(scope)
        val settings = LocalSettings(app)
        val id = settings.clientId
        settings.change { it.copy(nickname = "甲", squad = setOf("乙")) }
        val before = settings.value
        scope.launch { library.state.collect(runtime::updateLibrary) }
        try {
            until { !library.state.value.loading }
            TestMapOrigin().use { source ->
                source.publish(10, 0, Color.RED)
                check(library, source)
                assertEquals(3, library.state.value.update!!.changedCount)
                library.cancelUpdate()
                assertNull(MapStore(app).maps())
                assertEquals(1, source.visits.size)
                source.visits.clear()
                check(library, source)
                commit(library)
                runtime.selectManual("sample")
                until { runtime.state.value.manualSelection && runtime.state.value.image != null }
                val original = runtime.state.value
                assertEquals(Color.RED, original.image!!.getPixel(0, 0))
                val published = library.state.value
                assertTrue(published.isCurrent())
                source.publish(11, 125, Color.RED)
                check(library, source)
                assertEquals(1, library.state.value.update!!.changedCount)
                assertEquals(10L, library.state.value.resourceVersion)
                assertTrue(published.isCurrent())
                commit(library)
                assertFalse(published.isCurrent())
                assertTrue(library.state.value.isCurrent())
                val area = library.state.value.areas.single()
                assertEquals(125.0, area.left, 0.0)
                until { runtime.state.value.targetBounds == area.bounds() }
                assertNotEquals(original.viewKey, runtime.state.value.viewKey)
                assertEquals(listOf("manifest.json", "dma_map_config.json"), source.visits.toList())
                source.publish(12, 125, Color.BLUE)
                check(library, source)
                commit(library)
                until { runtime.state.value.image?.getPixel(0, 0) == Color.BLUE }
                assertEquals(listOf("manifest.json", "maps/sample/base.png"), source.visits.toList())
                assertTrue(runtime.state.value.manualSelection)
                assertEquals(area.bounds(), runtime.state.value.targetBounds)
                source.publish(13, 125, Color.BLUE)
                check(library, source)
                assertEquals(MapUpdatePreview(13, 0, 0), library.state.value.update)
                commit(library)
                assertEquals(1, source.visits.size)
                library.checkUpdate(source.url)
                until { !library.state.value.busy }
                assertTrue(library.state.value.message.orEmpty().contains("已是最新版本"))
            }
            library.close()
            val reopened = MapLibrary(app, scope)
            until { !reopened.state.value.loading }
            assertEquals(13L, reopened.state.value.resourceVersion)
            assertEquals(1, reopened.state.value.mapCount)
            assertEquals(125.0, reopened.state.value.areas.single().left, 0.0)
            assertEquals(before, LocalSettings(app).value)
            assertEquals(id, LocalSettings(app).clientId)
            reopened.close()
        } finally {
            runtime.close()
            library.close()
            scope.cancel()
        }
    }

    @Test fun cancelTransferLeavesOldPointerAndAllowsRetryWithoutLeakingRequestAddress() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val library = MapLibrary(app, scope)
        val store = MapStore(app)
        try {
            until { !library.state.value.loading }
            TestMapOrigin().use { source ->
                library.checkUpdate(source.url + "?private=not-for-errors")
                until { !library.state.value.busy }
                val error = requireNotNull(library.state.value.error)
                assertFalse(error.contains("not-for-errors") || error.contains("127.0.0.1"))
                source.publish(1, 0, Color.RED)
                check(library, source)
                commit(library)
                val original = store.maps()
                val published = library.state.value
                source.publish(2, 15, Color.BLUE)
                source.waitFor = "maps/sample/base.png"
                check(library, source)
                library.confirmUpdate()
                until { source.entered.count == 0L }
                library.cancelNetworkTransfer()
                source.release.countDown()
                until { !library.state.value.busy }
                assertEquals("已取消地图更新", library.state.value.message)
                assertEquals(original, store.maps())
                assertTrue(published.isCurrent())
                assertEquals(1L, store.resourceVersion())
                assertEquals(1, store.root.listFiles().orEmpty().count { it.isDirectory })
                source.visits.clear()
                check(library, source)
                commit(library)
                assertEquals(2L, store.resourceVersion())
            }
        } finally {
            library.close()
            scope.cancel()
        }
    }
}
