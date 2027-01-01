package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class P6SettingsTest {
    private val secret = "Ab09".repeat(8)
    private val link = LinkConfig("relay.test.invalid", 4021, secret, false, 7)
    private val configured = Preferences(
        gameHost = "192.0.2.31", link = link, nickname = "本机合成用户", light = false,
        followSystemTheme = true, orientation = Orientation.System, keepAwake = true,
        mapSource = MapSource.AIR, fullMap = false, fixedCrop = true, squad = setOf("合成队友乙", "合成队友甲"),
        effects = LinkEffects(true, true, true, true, true, 1800, 5, 600, 6, 48, 0, 100),
        display = MapDisplay(false, false, false, false, false, false, true, true, false, true, 10.0, 30, 50),
        info = InfoOptions(
            players = FieldGroups(emptySet(), setOf(PlayerField.PROTECTION), setOf(PlayerField.HEADING)),
            rockets = AmmoOptions(false, false, false, false, 0, -5000, 0.1,
                FieldGroups(setOf(AmmoField.ALTITUDE), emptySet(), setOf(AmmoField.MACH))),
            bombs = AmmoOptions(true, true, true, true, 5000, 5000, 500.0,
                FieldGroups(setOf(AmmoField.MACH), setOf(AmmoField.MODEL), emptySet())),
            circleEnabled = true, radiusPercent = 50, hold = true, priority = QuickPriority.QUICK, collapsed = true
        ),
        mapUpdateUrl = "http://127.0.0.1:43817/synthetic/manifest.json"
    )

    private fun full(value: Preferences = configured) = JSONObject(exportConfig(value, ConfigKind.FULL))

    @Test fun retiredFieldMigrationIsScopedToPlayersAndPreservesOtherPreferences() {
        val ranges = ThreatRanges(6.0, 9.0, 18.0, 2.0, 3.0, 9.0)
        val both = configured.copy(frpLink = link.copy(host = "direct.invalid"),
            linkFollow = LinkFollowOptions(true, 7, 2.5),
            info = configured.info.copy(aimWarning = AimWarning(enabled = true),
                missileWarning = MissileWarning(enabled = true, ground = ranges, air = ranges.copy(outer = 900.0))))
        val fields = FieldGroups(setOf(PlayerField.PLAYER, PlayerField.PROTECTION), emptySet(), emptySet())
        for (version in 1..3) {
            val source = if (version == 3) full(both) else full(configured).asLegacy(version)
            val original = parse(source, both).next
            val groups = source.getJSONObject("info").getJSONObject("players")
            groups.put("normal", JSONArray(listOf("PLAYER", "RELOAD", "PROTECTION")))
                .put("quick", JSONArray(listOf("RELOAD"))).put("circle", JSONArray())
            val migrated = parse(source, both)
            assertEquals(version, migrated.sourceVersion)
            assertEquals(original.copy(info = original.info.copy(players = fields)), migrated.next)
            assertEquals(both.frpLink, migrated.next.frpLink)
            val exported = exportConfig(migrated.next, ConfigKind.FULL)
            assertFalse(exported.contains("RELOAD"))
            assertEquals(migrated.next, readLocalJson(exported))
            if (version >= 2) {
                val local = readLocalJson(source.toString())
                assertEquals(if (version == 2) migrated.next.copy(frpLink = null) else migrated.next, local)
            }
            groups.put("quick", JSONArray(listOf("RELOAD", "UNKNOWN")))
            rejected(source.toString())
            groups.put("quick", JSONArray(listOf("reload")))
            rejected(source.toString())
        }
        for (name in listOf("rockets", "bombs")) {
            val bad = full(both)
            bad.getJSONObject("info").getJSONObject(name).getJSONObject("fields")
                .put("circle", JSONArray(listOf("RELOAD")))
            rejected(bad.toString())
        }
    }

    @Test fun portableLinkFollowIsOptionalCompleteAndIndependentOfTheSavedCamera() {
        assertFalse(full().has("link_follow"))
        for (zoom in listOf(.25, 1.23456789, 50.0)) for (pause in listOf(1, 30)) {
            val value = configured.copy(linkFollow = LinkFollowOptions(true, pause, zoom))
            assertEquals(value, readLocalJson(value.toLocalJson()))
            assertEquals(value, parse(full(value)).next)
            assertEquals(value, parse(JSONObject(value.toLocalJson())).next)
            assertEquals(configured, parse(full(), value).next)
            val connection = exportConfig(value, ConfigKind.CONNECTION)
            assertFalse(connection.contains("link_follow"))
            assertEquals(value.linkFollow, prepareConfig(connection, value).next.linkFollow)
            for (section in SettingsSection.entries) {
                val reset = section == SettingsSection.MAP || section == SettingsSection.ALL
                assertEquals(if (reset) LinkFollowOptions() else value.linkFollow, value.reset(section).linkFollow)
            }
        }
    }

    @Test fun invalidFollowGroupsAreRejectedBeforeApplyingAnything() {
        fun group() = JSONObject().put("enabled", true).put("pause_s", 3).put("zoom", 2)
        for (bad in listOf(JSONObject.NULL, "wrong", group().put("unknown", true), group().put("zoom", .24),
            group().put("zoom", 50.01), group().put("pause_s", 0), group().put("pause_s", 31),
            group().put("pause_s", "1"), group().put("enabled", 1), group().put("zoom", "2"),
            group().apply { remove("pause_s") })) {
            assertThrows(IllegalArgumentException::class.java) { parse(full().put("link_follow", bad)) }
        }
        for (zoom in listOf("1e400", "NaN", "1,\"zoom\":2")) {
            val bad = full().put("link_follow", group().put("zoom", "bad")).toString().replace("\"bad\"", zoom)
            assertThrows(IllegalArgumentException::class.java) { prepareConfig(bad, configured) }
        }
    }
    private fun parse(json: JSONObject, current: Preferences = Preferences(), useGameHost: Boolean = false) =
        prepareConfig(json.toString(), current, useGameHost)
    private fun rejected(text: String): IllegalArgumentException =
        assertThrows(IllegalArgumentException::class.java) { prepareConfig(text, configured) }.also {
            assertNull(it.cause)
            assertFalse(it.message.orEmpty().contains(secret))
            assertFalse(it.message.orEmpty().contains(configured.nickname))
        }

    @Test fun fullBackupRoundTripsAllP5SettingsAndNewFieldsWithoutRuntimeOrResources() {
        val text = exportConfig(configured, ConfigKind.FULL)
        val preview = prepareConfig(text, Preferences())
        assertEquals(ConfigKind.FULL, preview.kind)
        assertEquals(CONFIG_SCHEMA_VERSION, preview.sourceVersion)
        assertEquals(configured, preview.next)
        assertEquals(configured, readLocalJson(text))
        assertEquals(configured, readLocalJson(configured.toLocalJson()))
        assertEquals(6, preview.next.effects.airSize)
        assertTrue(preview.next.followSystemTheme)
        assertFalse(preview.next.light)
        val json = JSONObject(text)
        for (name in listOf("cid", "installation", "session", "snapshot", "manual_scene", "camera", "map_library",
            "active_version", "crosshair", "ghosts", "animation", "circle_center", "quick_active", "layout")) {
            assertFalse(name, json.has(name))
        }
        for (summary in preview.summary) {
            assertFalse(summary.contains(secret))
            assertFalse(summary.contains(configured.gameHost))
            assertFalse(summary.contains(configured.mapUpdateUrl))
            assertFalse(summary.contains(configured.nickname))
        }
        assertFalse(preview.toString().contains(secret))
        assertTrue(preview.summary.contains("Hub 连接密钥已变更"))
    }

    @Test fun connectionMergeIsFieldBasedAndPreservesLocalIdentityDisplayAndOptionalGameAddress() {
        val partial = JSONObject("""{"schemaVersion":2,"kind":"connection","heartbeat_port":5987}""")
        assertEquals(configured.copy(link = link.copy(port = 5987)), parse(partial, configured).next)
        val keyOnly = JSONObject("""{"schemaVersion":2,"kind":"connection","preferred_server":null,"auto_connect":true}""")
        assertEquals(configured.copy(link = link.copy(autoConnect = true, preferredServer = null)), parse(keyOnly, configured).next)
        rejected(partial.toString().replace("5987", "0"))
        assertThrows(IllegalArgumentException::class.java) { parse(partial, Preferences()) }

        val source = configured.copy(gameHost = "192.0.2.90", link = link.copy(host = "other.test.invalid", key = "CD".repeat(16)))
        val connection = exportConfig(source, ConfigKind.CONNECTION, includeGameHost = true)
        val keep = prepareConfig(connection, configured)
        assertEquals(configured.copy(link = source.link), keep.next)
        assertTrue(keep.summary.contains("8111 地址保持不变"))
        assertTrue(keep.summary.contains("Hub 连接密钥已变更"))
        assertEquals(configured.copy(link = source.link, gameHost = source.gameHost),
            prepareConfig(connection, configured, useGameHost = true).next)
        val names = JSONObject(connection).keys().asSequence().toSet()
        assertEquals(setOf("schemaVersion", "kind", "heartbeat_host", "heartbeat_port", "client_key",
            "auto_connect", "preferred_server", "game_host"), names)
        val noGame = exportConfig(source, ConfigKind.CONNECTION)
        assertFalse(JSONObject(noGame).has("game_host"))
        assertEquals(configured.copy(link = source.link), prepareConfig(noGame, configured, true).next)
        assertThrows(IllegalArgumentException::class.java) { exportConfig(Preferences(), ConfigKind.CONNECTION) }
        rejected(JSONObject(connection).put("nickname", "不能导入的身份").toString())
        rejected(JSONObject(connection).put("cid", "不能导入的标识").toString())
    }

    @Test fun explicitGameOnlyConnectionCanBeKeptOrClearedWithoutChangingLink() {
        val clear = """{"schemaVersion":2,"kind":"connection","game_host":""}"""
        assertEquals(configured, prepareConfig(clear, configured).next)
        assertEquals(configured.copy(gameHost = ""), prepareConfig(clear, configured, true).next)
        rejected("""{"schemaVersion":2,"kind":"connection"}""")
    }

    @Test fun v1MigrationAddsDefaultsAndPreservesEveryValidExistingField() {
        val original = full().asLegacy().apply { remove("follow_system_theme"); remove("map_update_url") }
        val migrated = parse(original)
        assertEquals(1, migrated.sourceVersion)
        assertEquals(configured.copy(followSystemTheme = false, mapUpdateUrl = ""), migrated.next)
        assertTrue(migrated.summary.any { "迁移" in it })
        assertEquals(Preferences(), prepareConfig("""{"schemaVersion":1,"kind":"full"}""", configured).next)
        val oldConnection = JSONObject(exportConfig(configured, ConfigKind.CONNECTION, true)).apply {
            put("schemaVersion", 1); put("cid", "合成旧标识"); put("nickname", "旧资料中的无关昵称")
        }
        assertEquals(configured, parse(oldConnection, configured, true).next)
        assertEquals(link, readProfile(oldConnection.toString().toByteArray()).link)
        // The existing connection-only entry keeps its v1 contract.
        assertThrows(IllegalArgumentException::class.java) {
            readProfile(exportConfig(configured, ConfigKind.CONNECTION).toByteArray())
        }
        rejected(full().put("schemaVersion", 4).toString())
        rejected(full().put("schemaVersion", 2.0).toString().replace("\"schemaVersion\":2", "\"schemaVersion\":2.0"))
        rejected(full().put("kind", "desktop").toString())
    }

    @Test fun strictSyntaxRejectsDuplicatesLeniencyMalformedNumbersAndMultipleRoots() {
        val minimal = """{"schemaVersion":1,"kind":"full"}"""
        val invalid = listOf(
            """{"schemaVersion":1,"schemaVersion":1,"kind":"full"}""",
            """{"schemaVersion":1,"kind":"full","info":{"hold":true,"hold":false}}""",
            """{"schemaVersion":1,"kind":"full","\u006bind":"full"}""",
            "{'schemaVersion':1,'kind':'full'}", "{schemaVersion:1,kind:full}",
            """{"schemaVersion":1,"kind":"full",}""", "$minimal {}", "$minimal trailing",
            "/* ignored */$minimal", "// ignored\n$minimal", "[]", "null",
            """{"schemaVersion":01,"kind":"full"}""", """{"schemaVersion":+1,"kind":"full"}""",
            """{"schemaVersion":1.,"kind":"full"}""", """{"schemaVersion":1e,"kind":"full"}""",
            """{"schemaVersion":1,"kind":"full","nickname":"\x61"}""",
            """{"schemaVersion":1,"kind":"full","nickname":"\uD800"}""",
            """{"schemaVersion":1,"kind":"full","nickname":"\uDC00"}""",
            """{"schemaVersion":1,"kind":"full","squad":["x",]}"""
        )
        invalid.forEach(::rejected)
        assertEquals(Preferences(), prepareConfig("\uFEFF \r\n$minimal\t", configured).next)
        val unicode = """{"schemaVersion":1,"kind":"full","nickname":"\uD83D\uDE80"}"""
        assertEquals("\uD83D\uDE80", prepareConfig(unicode, configured).next.nickname)
    }

    @Test fun cameraModesMatchTheSettingsPageAndLegacyDormantFlagsMigrate() {
        for (crop in listOf(false, true)) for (follow in listOf(false, true)) for (zoom in listOf(false, true)) {
            val json = full().put("fixed_crop", crop)
            json.getJSONObject("display").put("follow", follow).put("auto_zoom", zoom)
            val expected = configured.copy(fixedCrop = crop && !follow,
                display = configured.display.copy(follow = follow, autoZoom = zoom && !crop && !follow))
            if (listOf(crop, follow, zoom).count { it } > 1) {
                assertTrue(rejected(json.toString()).message.orEmpty().contains("固定裁切"))
            } else assertEquals(expected, parse(json).next)
            assertEquals(expected, parse(json.asLegacy()).next)
        }
        val legacy = prepareConfig("""{"kind":"full","schemaVersion":1,"fixed_crop":true}""", Preferences()).next
        assertTrue(legacy.fixedCrop)
        assertFalse(legacy.display.autoZoom)
    }

    @Test fun strictValidationDoesNotCoerceWrongTypesOrSilentlyRepairRanges() {
        val badRoots = listOf(
            "light" to "true", "orientation" to "future", "map_source" to "future", "nickname" to 4,
            "game_host" to "http://192.0.2.8/", "follow_system_theme" to 1, "map_update_url" to "file:///x",
            "squad" to JSONArray(listOf("重复", "重复")), "squad" to JSONArray(listOf("", 1)),
            "squad" to JSONArray(listOf(" 空白 ")), "effects" to JSONObject.NULL, "info" to JSONArray()
        )
        badRoots.forEach { (name, bad) -> rejected(full().put(name, bad).toString()) }
        rejected(full().put("light", true).put("follow_system_theme", true).toString())
        rejected(full().put("cid", "合成标识").toString())
        rejected(full().apply { remove("nickname") }.toString())
        rejected(full().put("client_key", secret.dropLast(1)).toString())
        for ((name, bad) in listOf("enemy_seconds" to 4, "ally_seconds" to 1801, "ghost_seconds" to 601,
            "air_size" to 5, "ground_size" to 49, "air_opacity" to -1, "ground_opacity" to 101,
            "air_size" to 12.5, "enemy_seconds" to 4294967296L)) {
            rejected(full().apply { getJSONObject("effects").put(name, bad) }.toString())
        }
        for ((name, bad) in listOf("follow_zoom" to 0.9, "fill" to 29, "warning_percent" to 51, "follow" to "true")) {
            rejected(full().apply { getJSONObject("display").put(name, bad) }.toString())
        }
        for ((name, bad) in listOf("min_speed" to -1, "min_speed" to 5001, "min_closure" to -5001,
            "max_distance_km" to 0.09, "max_distance_km" to 500.01, "min_speed" to "480")) {
            rejected(full().apply { getJSONObject("info").getJSONObject("rockets").put(name, bad) }.toString())
        }
        rejected(full().apply { getJSONObject("info").put("radius_percent", 4) }.toString())
        rejected(full().apply { getJSONObject("info").getJSONObject("players").put("normal", JSONArray(listOf("UNKNOWN"))) }.toString())
        rejected(full().apply { getJSONObject("info").getJSONObject("players").put("normal", JSONArray(listOf("PLAYER", "PLAYER"))) }.toString())
        val nonFinite = full().toString().replace("\"follow_zoom\":10", "\"follow_zoom\":1e9999")
        rejected(nonFinite)
        assertThrows(IllegalArgumentException::class.java) {
            exportConfig(configured.copy(display = MapDisplay(fill = 0)), ConfigKind.FULL)
        }
        assertThrows(IllegalArgumentException::class.java) {
            exportConfig(configured.copy(light = true, followSystemTheme = true), ConfigKind.FULL)
        }
    }

    @Test fun bytesDepthNodeAndUtf8LimitsAreCheckedBeforeAnyApplication() {
        rejected(" ".repeat(MAX_CONFIG_BYTES + 1))
        rejected("中".repeat(MAX_CONFIG_BYTES / 2))
        rejected("""{"schemaVersion":1,"kind":"full","effects":${"[".repeat(14)}0${"]".repeat(14)}}""")
        rejected("""{"schemaVersion":1,"kind":"full","squad":[${List(9000) { "0" }.joinToString(",") }]}""")
        assertThrows(IllegalArgumentException::class.java) { readConfigText(ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28))) }
        assertThrows(IllegalArgumentException::class.java) { readConfigText(ByteArrayInputStream(ByteArray(0))) }
        assertThrows(IllegalArgumentException::class.java) {
            readConfigText(ByteArrayInputStream(ByteArray(MAX_CONFIG_BYTES + 1) { 32 }))
        }
        val good = exportConfig(configured, ConfigKind.FULL)
        assertEquals(good, readConfigText(good.byteInputStream()))
        val failing = object : InputStream() {
            override fun read(): Int = throw java.io.IOException(secret)
        }
        val error = assertThrows(IllegalArgumentException::class.java) { readConfigText(failing) }
        assertFalse(error.message.orEmpty().contains(secret))
        assertNull(error.cause)
    }

    @Test fun previewSizeChecksIncludeMergedSettingsMigratedDefaultsAndSavedFormatting() {
        val v1 = JSONObject().put("schemaVersion", 1).put("kind", "full")
            .put("nickname", "x".repeat(MAX_CONFIG_BYTES - 150)).toString()
        assertTrue(v1.toByteArray().size < MAX_CONFIG_BYTES)
        rejected(v1)

        val compact = full().put("nickname", "")
        val padding = MAX_CONFIG_BYTES - compact.toString().toByteArray().size - 8
        val nearLimit = compact.put("nickname", "x".repeat(padding)).toString()
        assertTrue(nearLimit.toByteArray().size < MAX_CONFIG_BYTES)
        rejected(nearLimit)

        val large = configured.copy(nickname = "x".repeat(MAX_CONFIG_BYTES))
        val partialConnection = """{"schemaVersion":2,"kind":"connection","heartbeat_port":5987}"""
        assertThrows(IllegalArgumentException::class.java) { prepareConfig(partialConnection, large) }
        // Ordinary sizeable values still round-trip and can be applied after preview.
        val accepted = configured.copy(nickname = "合成".repeat(2000))
        val preview = prepareConfig(exportConfig(accepted, ConfigKind.FULL), configured)
        assertEquals(accepted, preview.next)
        assertEquals(accepted, readLocalJson(exportConfig(preview.next, ConfigKind.FULL)))
    }

    @Test fun mapUrlValidatorAcceptsLocalTestUrlsAndRejectsCredentialsFragmentsAndInvalidAuthority() {
        listOf("http://127.0.0.1:43817/manifest.json", "https://example.invalid/maps?channel=stable",
            "http://localhost:8112/", "http://[::1]:9876/index.json", "HTTPS://EXAMPLE.INVALID/path",
            "https://example.invalid:65535/").forEach { assertTrue(it, isMapUpdateUrl(it)) }
        listOf("", " ", "/relative", "//example.invalid/a", "ftp://example.invalid/a", "file:///a",
            "http:relative", "http:///missing-host", "http://bad host/", "http://example.invalid:",
            "http://example.invalid:0/", "http://example.invalid:65536/", "http://example.invalid:-1/",
            "http://example.invalid:abc/", "http://example.invalid/#", "http://example.invalid/#part",
            "http://user:password@example.invalid/", "http://@example.invalid/", "http://example.invalid/ ",
            "http://256.1.1.1/", "http://127.01.0.1/", "http://.invalid/", "http://-bad.invalid/",
            "http://example.invalid/%ZZ", "http://[fe80::1%25eth0]/").forEach { assertFalse(it, isMapUpdateUrl(it)) }
        rejected(full().put("map_update_url", "https://secret-user:$secret@example.invalid/maps#private").toString())
    }

    @Test fun sharedMapSyntaxGuardHasSeparateLimitsAndStillRejectsDuplicateKeys() {
        validateMapJson("[${List(10000) { "0" }.joinToString(",")}]")
        validateMapJson("{\"name\":\"${"合成".repeat(40000)}\"}")
        assertThrows(IllegalArgumentException::class.java) { validateMapJson("{\"id\":1,\"id\":2}") }
        assertThrows(IllegalArgumentException::class.java) { validateMapJson("{\"items\":[1,]}") }
        assertThrows(IllegalArgumentException::class.java) { validateMapJson("{} {}") }
        assertThrows(IllegalArgumentException::class.java) { validateMapJson("[".repeat(50) + "0" + "]".repeat(50)) }
        assertThrows(IllegalArgumentException::class.java) { validateMapJson(" ".repeat(2 * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) {
            validateMapJson("[${List(180001) { "0" }.joinToString(",")}]")
        }
    }

    @Test fun everyResetSectionIsScopedAndDisplayResetsLeaveTriggersRadiusNetworkAndNamesUntouched() {
        val d = Preferences()
        assertEquals(configured.copy(gameHost = "", link = null), configured.reset(SettingsSection.CONNECTION))
        assertEquals(configured.copy(nickname = "", squad = emptySet()), configured.reset(SettingsSection.IDENTITY))
        assertEquals(configured.copy(mapSource = d.mapSource, fullMap = d.fullMap, fixedCrop = d.fixedCrop,
            effects = d.effects, display = d.display), configured.reset(SettingsSection.MAP))
        assertEquals(configured.copy(info = configured.info.copy(players = d.info.players)), configured.reset(SettingsSection.PLAYER_FIELDS))
        assertEquals(configured.copy(info = configured.info.copy(rockets = configured.info.rockets.copy(fields = d.info.rockets.fields))),
            configured.reset(SettingsSection.ROCKET_FIELDS))
        assertEquals(configured.copy(info = configured.info.copy(bombs = configured.info.bombs.copy(fields = d.info.bombs.fields))),
            configured.reset(SettingsSection.BOMB_FIELDS))
        val filters = configured.reset(SettingsSection.AMMO_FILTERS)
        assertEquals(d.info.rockets.copy(draw = configured.info.rockets.draw, fields = configured.info.rockets.fields), filters.info.rockets)
        assertEquals(d.info.bombs.copy(draw = configured.info.bombs.draw, fields = configured.info.bombs.fields), filters.info.bombs)
        assertEquals(configured.copy(info = filters.info), filters)
        assertEquals(configured.copy(light = false, followSystemTheme = false, orientation = Orientation.Portrait,
            keepAwake = false, mapUpdateUrl = ""), configured.reset(SettingsSection.APPLICATION))
        assertEquals(configured.copy(info = configured.info.copy(circleEnabled = false, radiusPercent = 15,
            hold = false, priority = QuickPriority.BALANCED, collapsed = false)), configured.reset(SettingsSection.QUICK_AND_CIRCLE))
        assertEquals(d, configured.reset(SettingsSection.ALL))
        for (section in SettingsSection.entries) {
            val next = configured.reset(section)
            assertEquals(next, prepareConfig(exportConfig(next, ConfigKind.FULL), configured).next)
            assertEquals(next, next.reset(section))
        }
    }
}
