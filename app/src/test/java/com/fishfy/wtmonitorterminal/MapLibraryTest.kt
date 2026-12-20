package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import com.fishfy.wtmonitorterminal.data.maps.MapImportPhase
import com.fishfy.wtmonitorterminal.data.maps.MapLibrary
import com.fishfy.wtmonitorterminal.data.maps.MapStore
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MapLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val index = """{"version":1,"pairs":[],"singles":[{"scene":"甲","x_min":0,"y_min":0,"width":1,"height":1}]}"""

    private fun zip() = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("dma_map_config.json"))
            zip.write(index.toByteArray())
            zip.putNextEntry(ZipEntry("maps/甲/meta.json"))
            zip.write("{}".toByteArray())
            zip.putNextEntry(ZipEntry("maps/甲/base.png"))
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try { bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip) } finally { bitmap.recycle() }
        }
    }

    private fun library(scope: CoroutineScope) = MapLibrary(app, scope).also { waitUntil { !it.state.value.loading } }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() >= deadline) fail("Timed out waiting for map import state")
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertNoTemporaryFiles() {
        assertTrue(app.cacheDir.resolve("map-import").listFiles().orEmpty().isEmpty())
    }

    @Test fun duplicateSelectionIsIgnoredAndReadFailureKeepsInstalledLibrary() {
        val store = MapStore(app)
        store.prepare(zip()).use { it.commit() }
        val original = store.maps()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val library = library(scope)
        try {
            assertEquals(1, library.state.value.mapCount)
            assertTrue(library.beginSelection())
            assertFalse(library.beginSelection())
            library.select(null)
            assertEquals(MapImportPhase.IDLE, library.state.value.phase)
            assertNull(library.state.value.error)

            assertTrue(library.beginSelection())
            library.selectionFailed()
            assertTrue(library.state.value.error!!.contains("文件选择器"))

            val uri = Uri.parse("content://maps.test/read-failure")
            shadowOf(app.contentResolver).registerInputStream(uri, object : InputStream() {
                override fun read(): Int = throw IOException("synthetic read failure")
            })
            assertTrue(library.beginSelection())
            library.select(uri)
            waitUntil { library.state.value.error != null }
            waitUntil { app.cacheDir.resolve("map-import").listFiles().orEmpty().isEmpty() }
            assertEquals(1, library.state.value.mapCount)
            assertEquals(original, store.maps())
            assertTrue(original!!.resolve("甲/base.png").isFile)
            assertNoTemporaryFiles()
        } finally {
            library.close()
            scope.cancel()
        }
    }

    @Test fun cancellingAStreamCleansTheTemporaryZipAndRestoresIdle() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val library = library(scope)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val uri = Uri.parse("content://maps.test/blocking")
        shadowOf(app.contentResolver).registerInputStream(uri, object : InputStream() {
            override fun read(): Int = error("Buffered reads expected")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                reading.countDown()
                if (!release.await(10, TimeUnit.SECONDS)) throw IOException("read timeout")
                bytes[offset] = 1
                return 1
            }
            override fun close() { release.countDown() }
        })
        try {
            assertTrue(library.beginSelection())
            library.select(uri)
            assertTrue(reading.await(10, TimeUnit.SECONDS))
            assertEquals(MapImportPhase.READING, library.state.value.phase)
            library.cancelImport()
            assertEquals(MapImportPhase.CANCELLING, library.state.value.phase)
            assertFalse(library.beginSelection())
            waitUntil { library.state.value.phase == MapImportPhase.IDLE }
            assertNull(library.state.value.error)
            assertNull(MapStore(app).maps())
            assertNoTemporaryFiles()
        } finally {
            release.countDown()
            library.close()
            scope.cancel()
        }
    }

    @Test fun closingWithAnUnconfirmedImportDeletesItsStage() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val library = library(scope)
        try {
            val uri = Uri.parse("content://maps.test/pending")
            shadowOf(app.contentResolver).registerInputStream(uri, zip().inputStream())
            assertTrue(library.beginSelection())
            library.select(uri)
            waitUntil { library.state.value.phase == MapImportPhase.CONFIRMING }
            assertNoTemporaryFiles()
            assertEquals(1, app.noBackupFilesDir.resolve("map-library").listFiles()!!.count { it.isDirectory })
            scope.cancel()
            library.close()
            waitUntil { app.noBackupFilesDir.resolve("map-library").listFiles().orEmpty().none { it.isDirectory } }
            assertNull(MapStore(app).maps())
        } finally {
            library.close()
            scope.cancel()
        }
    }

    @Test fun startupDiscardsAbandonedStageButKeepsActiveMaps() {
        val store = MapStore(app)
        store.prepare(zip()).use { it.commit() }
        val active = store.maps()!!
        val abandoned = active.parentFile!!.parentFile!!.resolve(UUID.randomUUID().toString())
        assertTrue(abandoned.mkdirs())
        abandoned.resolve("unfinished").writeText("incomplete")
        val cache = app.cacheDir.resolve("map-import")
        assertTrue(cache.mkdirs())
        cache.resolve("interrupted.zip").writeText("partial")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val library = library(scope)
        try {
            assertEquals(1, library.state.value.mapCount)
            assertEquals(listOf("甲"), library.state.value.areas.map { it.scene })
            assertEquals(active, store.maps())
            assertFalse(abandoned.exists())
            assertNoTemporaryFiles()
        } finally {
            library.close()
            scope.cancel()
        }
    }

    @Test fun cancellationWhilePreparingRemovesStageAndKeepsActiveVersion() {
        val store = MapStore(app)
        store.prepare(zip()).use { it.commit() }
        val original = store.maps()!!
        val root = original.parentFile!!.parentFile!!
        val bytes = original.resolve("甲/base.png").readBytes()
        assertThrows(CancellationException::class.java) {
            store.prepare(zip()) {
                if (root.listFiles().orEmpty().count { it.isDirectory } > 1) {
                    throw CancellationException("synthetic preparation cancellation")
                }
            }
        }
        assertEquals(original, store.maps())
        assertArrayEquals(bytes, original.resolve("甲/base.png").readBytes())
        assertEquals(1, root.listFiles().orEmpty().count { it.isDirectory })
    }

    @Test fun fastViewModelRecreationWaitsForConfirmedCommit() {
        val oldScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val oldLibrary = library(oldScope)
        val uri = Uri.parse("content://maps.test/commit-before-recreate")
        shadowOf(app.contentResolver).registerInputStream(uri, zip().inputStream())
        assertTrue(oldLibrary.beginSelection())
        oldLibrary.select(uri)
        waitUntil { oldLibrary.state.value.phase == MapImportPhase.CONFIRMING }

        oldLibrary.confirmImport()
        oldLibrary.close()
        oldScope.cancel()

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val newLibrary = library(newScope)
        try {
            assertEquals(1, newLibrary.state.value.mapCount)
            assertEquals(listOf("甲"), newLibrary.state.value.areas.map { it.scene })
            assertEquals(listOf("甲"), MapStore(app).maps()!!.listFiles()!!.map { it.name })
            assertEquals(1, app.noBackupFilesDir.resolve("map-library").listFiles()!!.count { it.isDirectory })
            assertNoTemporaryFiles()
        } finally {
            newLibrary.close()
            newScope.cancel()
        }
    }
}
