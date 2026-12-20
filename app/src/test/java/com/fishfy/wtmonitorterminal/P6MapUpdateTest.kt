package com.fishfy.wtmonitorterminal

import android.content.ContextWrapper
import android.os.storage.StorageManager
import com.fishfy.wtmonitorterminal.data.maps.MapArea
import com.fishfy.wtmonitorterminal.data.maps.MapIndexSource
import com.fishfy.wtmonitorterminal.data.maps.MapStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], shadows = [P6MapStorageShadow::class])
class P6MapUpdateTest {
    @get:Rule val temp = TemporaryFolder()
    private val home by lazy { temp.newFolder("private-map-test") }
    private fun store() = MapStore(object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir(): File = home
    })

    @Before fun resetSpace() { P6MapStorageShadow.allocatable = Long.MAX_VALUE }

    private data class Snapshot(val version: Long?, val index: List<MapArea>, val files: Map<String, List<Byte>>)

    private fun snapshot(store: MapStore): Snapshot {
        val maps = store.maps()
        val files = maps?.walkTopDown()?.filter { it.isFile }?.associate {
            it.relativeTo(maps).invariantSeparatorsPath to it.readBytes().toList()
        }.orEmpty()
        return Snapshot(store.resourceVersion(), store.index(), files)
    }

    private fun install(store: MapStore, server: LoopbackMapServer, files: Map<String, ByteArray>, version: Long) {
        val release = server.publish(files, version)
        store.prepareUpdate(store.checkUpdate(release.url)).use { it.commit() }
    }

    private fun assertDelta(store: MapStore, server: LoopbackMapServer, files: Map<String, ByteArray>,
                            version: Long, changed: Set<String>) {
        val before = store.resourceVersion()
        val release = server.publish(files, version)
        val plan = store.checkUpdate(release.url)
        assertEquals(version, plan.resourceVersion)
        assertEquals(changed.size, plan.changedCount)
        assertEquals(changed.sumOf { files.getValue(it).size.toLong() }, plan.downloadBytes)
        assertEquals(listOf("/release.json"), server.paths())
        server.clearRequests()
        store.prepareUpdate(plan).use { pending ->
            assertEquals(before, store.resourceVersion())
            pending.commit()
        }
        assertEquals(changed.map { release.paths.getValue(it) }.toSet(), server.paths().toSet())
        assertEquals(changed.size, server.paths().size)
        assertEquals(version, requireNotNull(store().resourceVersion()))
        for ((path, bytes) in files) {
            assertArrayEquals(bytes, store.maps()!!.parentFile!!.resolve(path).readBytes())
        }
    }

    @Test fun firstReleaseShowsEstimateAndActivatesOnlyAfterConfirmation() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            val release = server.publish(files, 10)
            val plan = store.checkUpdate(release.url)
            assertEquals(10L, plan.resourceVersion)
            assertEquals(files.size, plan.changedCount)
            assertEquals(files.values.sumOf { it.size.toLong() }, plan.downloadBytes)
            assertEquals(listOf("/release.json"), server.paths())
            assertNull(store.resourceVersion())
            assertNull(store.maps())
            store.prepareUpdate(plan).use { pending ->
                assertNull(store.maps())
                assertEquals(10L, requireNotNull(pending.preview.resourceVersion))
                assertEquals(MapIndexSource.ZIP, pending.preview.indexSource)
                pending.commit()
            }
            assertEquals(10L, requireNotNull(store().resourceVersion()))
            assertEquals(listOf("甲"), store().index().map { it.scene })
            assertTrue(store.maps()!!.resolve("甲/thumb.png").isFile)
            assertEquals(setOf("/release.json") + release.paths.values, server.paths().toSet())
            assertEquals(files.size + 1, server.paths().size)
            assertTrue(server.requests.all { it.headers["accept-encoding"] == "identity" })
        }
    }

    @Test fun indexOnlyImageOnlyAndCombinedChangesDownloadOnlyDifferentFiles() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 20)
            files["dma_map_config.json"] = P6MapFixtures.index("甲", left = 15)
            assertDelta(store, server, files, 21, setOf("dma_map_config.json"))
            assertEquals(15.0, store.index().single().left, 0.0)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xffdd2211.toInt())
            assertDelta(store, server, files, 22, setOf("maps/甲/base.png"))
            files["dma_map_config.json"] = P6MapFixtures.index("甲", left = -20)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff11cc22.toInt())
            assertDelta(store, server, files, 23, setOf("dma_map_config.json", "maps/甲/base.png"))
        }
    }

    @Test fun metadataAndOptionalThumbnailParticipateInDifferenceAndEstimate() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library(thumbnail = true)
            install(store, server, files, 24)
            files["maps/甲/meta.json"] = "{\"name\":\"自造新名称\"}".toByteArray()
            files["maps/甲/thumb.png"] = P6MapFixtures.png(0xffaa33bb.toInt())
            assertDelta(store, server, files, 25, setOf("maps/甲/meta.json", "maps/甲/thumb.png"))
        }
    }

    @Test fun zeroDifferenceVersionUpgradeStillRequiresConfirmationAndNoDownloads() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 30)
            val release = server.publish(files, 31)
            val plan = store.checkUpdate(release.url)
            assertEquals(0, plan.changedCount)
            assertEquals(0L, plan.downloadBytes)
            server.clearRequests()
            store.prepareUpdate(plan).close()
            assertEquals(30L, requireNotNull(store.resourceVersion()))
            assertTrue(server.paths().isEmpty())
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(31L, requireNotNull(store().resourceVersion()))
            assertTrue(server.paths().isEmpty())
        }
    }

    @Test fun missingFormalIndexReferenceFailsThenCanBeRetried() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 40)
            val before = snapshot(store)
            files["dma_map_config.json"] = P6MapFixtures.index("甲", "缺失场景")
            val release = server.publish(files, 41)
            val failure = assertThrows(IllegalArgumentException::class.java) {
                store.prepareUpdate(store.checkUpdate(release.url))
            }
            assertTrue(failure.message.orEmpty().contains("缺失场景"))
            assertEquals(before, snapshot(store()))
            files["dma_map_config.json"] = P6MapFixtures.index("甲", left = 1)
            install(store, server, files, 41)
            assertEquals(41L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun indexOnlyPublicationMergesInstalledMapsAndFullPublicationRetainsExtraScenes() {
        LoopbackMapServer().use { server ->
            val store = store()
            val first = P6MapFixtures.library()
            install(store, server, first, 42)
            store.prepare(P6MapFixtures.zip(temp, P6MapFixtures.library("乙", withIndex = false))).use { it.commit() }
            val onlyIndex = linkedMapOf("dma_map_config.json" to P6MapFixtures.index("甲", "乙", left = 7))
            assertDelta(store, server, onlyIndex, 43, setOf("dma_map_config.json"))
            assertEquals(setOf("甲", "乙"), store.maps()!!.list()!!.toSet())
            assertEquals(setOf("甲", "乙"), store.index().map { it.scene }.toSet())
            first["maps/甲/base.png"] = P6MapFixtures.png(0xff112244.toInt())
            install(store, server, first, 44)
            assertEquals(setOf("甲", "乙"), store.maps()!!.list()!!.toSet())
            assertTrue(store.maps()!!.resolve("乙/base.png").isFile)
        }
    }

    @Test fun noIndexPublicationKeepsValidExternalIndexWithoutRequiringBundledLibrary() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library(withIndex = false)
            install(store, server, files, 45)
            assertEquals(45L, requireNotNull(store.resourceVersion()))
            val indexed = P6MapFixtures.library(left = 29)
            install(store, server, indexed, 46)
            val index = store.index()
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff447722.toInt())
            val release = server.publish(files, 47)
            store.prepareUpdate(store.checkUpdate(release.url)).use { pending ->
                assertEquals(MapIndexSource.ACTIVE, pending.preview.indexSource)
                pending.commit()
            }
            assertEquals(index, store().index())
        }
    }

    @Test fun formalNoIndexReleaseStillChecksEverySceneInExternalIndex() {
        LoopbackMapServer().use { server ->
            val store = store()
            install(store, server, P6MapFixtures.library(withIndex = false), 49)
            val offline = P6MapFixtures.library("乙", withIndex = false)
            offline["dma_map_config.json"] = P6MapFixtures.index("甲", "缺失场景")
            store.prepare(P6MapFixtures.zip(temp, offline)).use { it.commit() }
            assertEquals(setOf("甲", "缺失场景"), store().index().map { it.scene }.toSet())
            val before = snapshot(store())
            val brokenRelease = P6MapFixtures.library("乙", withIndex = false)
            val broken = server.publish(brokenRelease, 50)
            val error = assertThrows(IllegalArgumentException::class.java) {
                store.prepareUpdate(store.checkUpdate(broken.url))
            }
            assertTrue(error.message.orEmpty().contains("缺失场景"))
            assertEquals(before, snapshot(store()))

            val fixed = P6MapFixtures.library("乙", withIndex = false)
            fixed.putAll(P6MapFixtures.library("缺失场景", withIndex = false))
            install(store, server, fixed, 50)
            assertEquals(setOf("甲", "乙", "缺失场景"), store.maps()!!.list()!!.toSet())
            assertEquals(setOf("甲", "缺失场景"), store.index().map { it.scene }.toSet())
        }
    }

    @Test fun historicalEmptyIndexEntriesDoNotCreateMissingResourceFailures() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            val json = JSONObject(files.getValue("dma_map_config.json").decodeToString())
            json.getJSONArray("singles").put(JSONObject().put("scene", ""))
                .put(JSONObject().put("scene", JSONObject.NULL))
            files["dma_map_config.json"] = json.toString().toByteArray()
            install(store, server, files, 48)
            assertEquals(listOf("甲"), store.index().map { it.scene })
        }
    }

    @Test fun checksumMismatchKeepsOldLibraryAndSamePlanCanRetry() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 50)
            val before = snapshot(store)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff993344.toInt())
            val release = server.publish(files, 51)
            val plan = store.checkUpdate(release.url)
            val path = release.paths.getValue("maps/甲/base.png")
            val damaged = files.getValue("maps/甲/base.png").clone().apply { this[0] = (this[0].toInt() xor 1).toByte() }
            server.respond(path, Reply(damaged))
            assertThrows(IllegalArgumentException::class.java) { store.prepareUpdate(plan) }
            assertEquals(before, snapshot(store()))
            server.respond(path, Reply(files.getValue("maps/甲/base.png")))
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(51L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun interruptedAndWrongLengthResponsesKeepOldLibraryAndPermitRetry() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 52)
            val before = snapshot(store)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff887755.toInt())
            val release = server.publish(files, 53)
            val plan = store.checkUpdate(release.url)
            val bytes = files.getValue("maps/甲/base.png")
            val path = release.paths.getValue("maps/甲/base.png")
            for (reply in listOf(Reply(bytes, sendBytes = bytes.size / 2), Reply(bytes, length = bytes.size.toLong() + 1))) {
                server.respond(path, reply)
                assertThrows(Exception::class.java) { store.prepareUpdate(plan) }
                assertEquals(before, snapshot(store()))
            }
            server.respond(path, Reply(bytes))
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(53L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun invalidDownloadedImageMetadataOrIndexCannotReplaceWorkingResources() {
        LoopbackMapServer().use { server ->
            val store = store()
            val good = P6MapFixtures.library()
            install(store, server, good, 54)
            val before = snapshot(store)
            for ((path, bytes) in listOf("maps/甲/base.png" to "broken image".toByteArray(),
                "maps/甲/meta.json" to "{".toByteArray(), "dma_map_config.json" to "{\"version\":99}".toByteArray())) {
                val broken = LinkedHashMap(good).apply { this[path] = bytes }
                val release = server.publish(broken, 55)
                assertThrows(Exception::class.java) { store.prepareUpdate(store.checkUpdate(release.url)) }
                assertEquals(before, snapshot(store()))
            }
            install(store, server, good, 55)
            assertEquals(55L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun insufficientSpaceChecksEntireStageBeforeDownloadingAndCanRecover() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 56)
            val before = snapshot(store)
            files["dma_map_config.json"] = P6MapFixtures.index("甲", left = 2)
            val release = server.publish(files, 57)
            val plan = store.checkUpdate(release.url)
            server.clearRequests()
            P6MapStorageShadow.allocatable = files.values.sumOf { it.size.toLong() } - 1
            try {
                val error = assertThrows(IllegalArgumentException::class.java) { store.prepareUpdate(plan) }
                assertTrue(error.message.orEmpty().contains("空间"))
                assertEquals(before, snapshot(store()))
                assertTrue(server.paths().isEmpty())
            } finally { P6MapStorageShadow.allocatable = Long.MAX_VALUE }
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(57L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun insufficientSpaceForRetainedScenesAndOfflineZipKeepsOldLibrary() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            files["maps/甲/meta.json"] = JSONObject().put("name", "自造".repeat(5000)).toString().toByteArray()
            install(store, server, files, 58)
            val before = snapshot(store)
            val onlyIndex = linkedMapOf("dma_map_config.json" to P6MapFixtures.index("甲", left = 3))
            val release = server.publish(onlyIndex, 59)
            val plan = store.checkUpdate(release.url)
            P6MapStorageShadow.allocatable = plan.downloadBytes + 1
            try {
                assertThrows(IllegalArgumentException::class.java) { store.prepareUpdate(plan) }
                assertEquals(before, snapshot(store()))
                P6MapStorageShadow.allocatable = 0
                assertThrows(IllegalArgumentException::class.java) {
                    store.prepare(P6MapFixtures.zip(temp, P6MapFixtures.library("乙", withIndex = false)))
                }
                assertEquals(before, snapshot(store()))
            } finally { P6MapStorageShadow.allocatable = Long.MAX_VALUE }
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(59L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun olderResourceAndFutureAppVersionsFailDuringCheck() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 60)
            val before = snapshot(store)
            val older = server.publish(files, 59)
            assertThrows(IllegalArgumentException::class.java) { store.checkUpdate(older.url) }
            assertEquals(listOf("/release.json"), server.paths())
            val future = server.publish(files, 61, BuildConfig.VERSION_CODE + 1)
            assertThrows(IllegalArgumentException::class.java) { store.checkUpdate(future.url) }
            assertEquals(listOf("/release.json"), server.paths())
            assertEquals(before, snapshot(store()))
        }
    }

    @Test fun rejectsRedirectsCompressionAndEveryNon200ForManifestAndFile() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 62)
            val before = snapshot(store)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff552288.toInt())
            val release = server.publish(files, 63)
            val plan = store.checkUpdate(release.url)
            val manifest = P6MapFixtures.manifest(files, 63).toString().toByteArray()
            val imagePath = release.paths.getValue("maps/甲/base.png")
            for (resource in listOf(false, true)) {
                val path = if (resource) imagePath else "/release.json"
                val bytes = if (resource) files.getValue("maps/甲/base.png") else manifest
                for (reply in listOf(Reply(bytes, status = 302, headers = mapOf("Location" to server.url("/unexpected"))),
                    Reply(bytes, status = 206), Reply(bytes, status = 404),
                    Reply(bytes, headers = mapOf("Content-Encoding" to "gzip")))) {
                    server.respond(path, reply)
                    assertThrows(Exception::class.java) {
                        if (resource) store.prepareUpdate(plan) else store.checkUpdate(release.url)
                    }
                    assertEquals(before, snapshot(store()))
                    assertFalse(server.paths().contains("/unexpected"))
                }
                server.respond(path, Reply(bytes))
            }
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(63L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun crossPortResourceIsRejectedWithoutRequestingOtherOrigin() {
        LoopbackMapServer().use { server ->
            LoopbackMapServer().use { other ->
                val store = store()
                val files = P6MapFixtures.library()
                install(store, server, files, 64)
                val before = snapshot(store)
                val release = server.publish(files, 65)
                val manifest = P6MapFixtures.manifest(files, 65)
                manifest.getJSONArray("files").getJSONObject(0).put("url", other.url("/forbidden"))
                server.respond("/release.json", Reply(manifest.toString().toByteArray()))
                assertThrows(IllegalArgumentException::class.java) { store.checkUpdate(release.url) }
                assertTrue(other.paths().isEmpty())
                assertEquals(before, snapshot(store()))
            }
        }
    }

    @Test fun cancellationBeforeCheckOrPreparationLeavesOriginalAndAllowsRetry() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 66)
            val before = snapshot(store)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff119988.toInt())
            val release = server.publish(files, 67)
            val cancelled = { throw CancellationException("synthetic cancellation") }
            assertThrows(CancellationException::class.java) { store.checkUpdate(release.url, cancelled) }
            assertTrue(server.paths().isEmpty())
            val plan = store.checkUpdate(release.url)
            server.clearRequests()
            assertThrows(CancellationException::class.java) { store.prepareUpdate(plan, cancelled) }
            assertTrue(server.paths().isEmpty())
            assertEquals(before, snapshot(store()))
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(67L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun cancelActiveTransferDisconnectsAndOriginalRemainsRetryable() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 68)
            val before = snapshot(store)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff991188.toInt())
            val release = server.publish(files, 69)
            val plan = store.checkUpdate(release.url)
            val path = release.paths.getValue("maps/甲/base.png")
            val bytes = files.getValue("maps/甲/base.png")
            val started = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val cancelled = AtomicBoolean(false)
            server.respond(path, Reply(bytes, sendBytes = bytes.size / 2, sent = started, hold = finish))
            val executor = Executors.newSingleThreadExecutor()
            val future = executor.submit<MapStore.Pending> {
                store.prepareUpdate(plan) { if (cancelled.get()) throw CancellationException("synthetic cancellation") }
            }
            try {
                assertTrue("controlled transfer did not start", started.await(5, TimeUnit.SECONDS))
                cancelled.set(true)
                store.cancelUpdate()
                finish.countDown()
                val error = assertThrows(ExecutionException::class.java) { future.get(5, TimeUnit.SECONDS) }
                assertNotNull(error.cause)
                assertEquals(before, snapshot(store()))
            } finally {
                cancelled.set(true)
                finish.countDown()
                store.cancelUpdate()
                executor.shutdownNow()
                executor.awaitTermination(5, TimeUnit.SECONDS)
            }
            server.respond(path, Reply(bytes))
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(69L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun uncommittedPreparationIsInvisibleOnReopenAndDiscardableAfterInterruption() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 70)
            val before = snapshot(store)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff99aa88.toInt())
            val release = server.publish(files, 71)
            val plan = store.checkUpdate(release.url)
            store.prepareUpdate(plan).use {
                val reopened = store()
                assertEquals(before, snapshot(reopened))
                reopened.discardUncommitted()
                assertEquals(before, snapshot(reopened))
                assertEquals(1, reopened.root.listFiles()!!.count { it.isDirectory })
            }
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(71L, requireNotNull(store().resourceVersion()))
        }
    }

    @Test fun stalePlansAndStalePendingConfirmationCannotOverwriteNewLocalImport() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 72)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff99aabb.toInt())
            val release = server.publish(files, 73)
            val plan = store.checkUpdate(release.url)
            store.prepareUpdate(plan).use { pending ->
                store.prepare(P6MapFixtures.zip(temp, P6MapFixtures.library("乙", withIndex = false))).use { it.commit() }
                val afterImport = snapshot(store)
                assertThrows(IllegalStateException::class.java) { pending.commit() }
                server.clearRequests()
                assertThrows(IllegalStateException::class.java) { store.prepareUpdate(plan) }
                assertTrue(server.paths().isEmpty())
                assertEquals(afterImport, snapshot(store()))
            }
            install(store, server, files, 73)
            assertEquals(setOf("甲", "乙"), store.maps()!!.list()!!.toSet())
        }
    }

    @Test fun changedLocalSnapshotFailsWithoutSilentlyDownloadingAnUnplannedFile() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 74)
            val before = snapshot(store)
            files["dma_map_config.json"] = P6MapFixtures.index("甲", left = 4)
            val release = server.publish(files, 75)
            val plan = store.checkUpdate(release.url)
            val image = store.maps()!!.resolve("甲/base.png")
            val bytes = image.readBytes()
            image.writeBytes(bytes.clone().apply { this[0] = (this[0].toInt() xor 1).toByte() })
            server.clearRequests()
            try {
                assertThrows(IllegalArgumentException::class.java) { store.prepareUpdate(plan) }
                assertFalse(server.paths().contains(release.paths.getValue("maps/甲/base.png")))
            } finally { image.writeBytes(bytes) }
            assertEquals(before, snapshot(store()))
            store.prepareUpdate(plan).use { it.commit() }
            assertEquals(75L, requireNotNull(store.resourceVersion()))
        }
    }

    @Test fun versionedOfflineZipIsConfirmedAtomicallyAndRejectsOlderKnownVersions() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 80)
            files["maps/甲/base.png"] = P6MapFixtures.png(0xff7788aa.toInt())
            val manifest = P6MapFixtures.manifest(files, 81, urls = false).toString().toByteArray()
            store.prepare(P6MapFixtures.zip(temp, files, manifest)).use { pending ->
                assertEquals(81L, requireNotNull(pending.preview.resourceVersion))
                assertEquals(80L, requireNotNull(store.resourceVersion()))
                pending.commit()
            }
            val before = snapshot(store())
            val old = P6MapFixtures.manifest(files, 80, urls = false).toString().toByteArray()
            assertThrows(IllegalArgumentException::class.java) { store.prepare(P6MapFixtures.zip(temp, files, old)) }
            val release = server.publish(files, 80)
            assertThrows(IllegalArgumentException::class.java) { store.checkUpdate(release.url) }
            assertEquals(before, snapshot(store()))
        }
    }

    @Test fun unversionedZipOverwriteMarksUnknownVersionButPreservesHistoricalFloor() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 90)
            val replacement = P6MapFixtures.library(color = 0xffcc8899.toInt(), withIndex = false)
            store.prepare(P6MapFixtures.zip(temp, replacement)).use { pending ->
                assertNull(pending.preview.resourceVersion)
                assertEquals(90L, requireNotNull(store.resourceVersion()))
                pending.commit()
            }
            assertNull(store().resourceVersion())
            val before = snapshot(store())
            val older = server.publish(files, 89)
            assertThrows(IllegalArgumentException::class.java) { store().checkUpdate(older.url) }
            val oldManifest = P6MapFixtures.manifest(files, 89, urls = false).toString().toByteArray()
            assertThrows(IllegalArgumentException::class.java) { store().prepare(P6MapFixtures.zip(temp, files, oldManifest)) }
            assertEquals(before, snapshot(store()))
            install(store, server, files, 90)
            assertEquals(90L, requireNotNull(store().resourceVersion()))
        }
    }

    @Test fun unversionedAppendPreservesVersionAndNewIndexMarksUnknownWithoutResettingFloor() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            install(store, server, files, 100)
            val activeIndex = store.index()
            store.prepare(P6MapFixtures.zip(temp, P6MapFixtures.library("乙", withIndex = false))).use { pending ->
                assertNull(pending.preview.resourceVersion)
                pending.commit()
            }
            assertEquals(100L, requireNotNull(store().resourceVersion()))
            assertEquals(activeIndex, store.index())
            val extra = P6MapFixtures.library("丙", withIndex = false)
            extra["dma_map_config.json"] = P6MapFixtures.index("甲", "乙", "丙")
            store.prepare(P6MapFixtures.zip(temp, extra)).use { it.commit() }
            assertNull(store().resourceVersion())
            assertEquals(setOf("甲", "乙", "丙"), store.maps()!!.list()!!.toSet())
            val older = server.publish(files, 99)
            assertThrows(IllegalArgumentException::class.java) { store().checkUpdate(older.url) }
        }
    }

    @Test fun unversionedFirstZipWorksAndBadManifestCannotReplaceIt() {
        LoopbackMapServer().use { server ->
            val store = store()
            val files = P6MapFixtures.library()
            store.prepare(P6MapFixtures.zip(temp, files)).use { it.commit() }
            assertNull(store.resourceVersion())
            val before = snapshot(store)
            val manifest = P6MapFixtures.manifest(files, 1, urls = false)
            manifest.getJSONArray("files").getJSONObject(0).put("sha256", "0".repeat(64))
            assertThrows(IllegalArgumentException::class.java) {
                store.prepare(P6MapFixtures.zip(temp, files, manifest.toString().toByteArray()))
            }
            assertEquals(before, snapshot(store()))
            install(store, server, files, 1)
            assertEquals(1L, requireNotNull(store.resourceVersion()))
        }
    }
}

@Implements(StorageManager::class)
class P6MapStorageShadow {
    @Implementation fun getUuidForPath(path: File): UUID = UUID(0, 1)
    @Implementation fun getAllocatableBytes(uuid: UUID): Long = allocatable

    companion object {
        var allocatable = Long.MAX_VALUE
        @JvmStatic @Resetter fun reset() { allocatable = Long.MAX_VALUE }
    }
}

private data class Reply(val bytes: ByteArray, val status: Int = 200,
                         val headers: Map<String, String> = emptyMap(),
                         val length: Long = bytes.size.toLong(), val sendBytes: Int = bytes.size,
                         val sent: CountDownLatch? = null, val hold: CountDownLatch? = null)

/** A loopback-only, bounded HTTP fixture. It never contacts a real publishing service. */
private class LoopbackMapServer : Closeable {
    data class Request(val path: String, val headers: Map<String, String>)
    data class Release(val url: String, val paths: Map<String, String>)
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val replies = ConcurrentHashMap<String, Reply>()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    val requests = CopyOnWriteArrayList<Request>()
    private val workers = Executors.newCachedThreadPool { task -> Thread(task, "p6-map-http-worker").apply { isDaemon = true } }
    private val acceptor = thread(isDaemon = true, name = "p6-map-http-accept") {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (_: SocketException) { break }
            clients.add(client)
            workers.execute {
                try { client.use { handle(it) } }
                catch (_: java.io.IOException) { /* Disconnects are intentional in the failure tests. */ }
                finally { clients.remove(client) }
            }
        }
    }

    fun url(path: String) = "http://127.0.0.1:${socket.localPort}$path"
    fun paths(): List<String> = requests.map { it.path }
    fun clearRequests() = requests.clear()
    fun respond(path: String, reply: Reply) { replies[path] = reply }

    fun publish(files: Map<String, ByteArray>, version: Long, minAppVersion: Int = BuildConfig.VERSION_CODE): Release {
        replies.clear()
        clearRequests()
        val paths = linkedMapOf<String, String>()
        files.entries.forEachIndexed { i, (path, bytes) ->
            paths[path] = "/file/$i"
            respond("/file/$i", Reply(bytes))
        }
        respond("/release.json", Reply(P6MapFixtures.manifest(files, version, minAppVersion).toString().toByteArray()))
        return Release(url("/release.json"), paths)
    }

    private fun handle(client: Socket) {
        client.soTimeout = 5000
        val reader = client.getInputStream().bufferedReader(StandardCharsets.ISO_8859_1)
        val first = reader.readLine() ?: return
        val path = first.substringAfter(' ').substringBefore(' ')
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        requests.add(Request(path, headers))
        val reply = replies[path] ?: Reply("missing fixture".toByteArray(), status = 404)
        val output = client.getOutputStream()
        val head = buildString {
            append("HTTP/1.1 ${reply.status} Test\r\n")
            append("Content-Length: ${reply.length}\r\nConnection: close\r\n")
            reply.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        output.write(reply.bytes, 0, reply.sendBytes)
        output.flush()
        reply.sent?.countDown()
        reply.hold?.await(5, TimeUnit.SECONDS)
    }

    override fun close() {
        replies.values.forEach { it.hold?.countDown() }
        socket.close()
        clients.forEach { it.close() }
        workers.shutdownNow()
        acceptor.join(5000)
        workers.awaitTermination(5, TimeUnit.SECONDS)
    }
}
