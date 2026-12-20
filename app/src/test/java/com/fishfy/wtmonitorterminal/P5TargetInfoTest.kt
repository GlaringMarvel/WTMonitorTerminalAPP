package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Munition
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import kotlin.math.sqrt

class P5TargetInfoTest {
    private val zero = Vec3(0f, 0f, 0f)
    private val playerFields = PlayerField.entries.toSet()
    private val ammoFields = AmmoField.entries.toSet()
    private val allPlayers = FieldGroups(playerFields, playerFields, playerFields)
    private val allAmmo = FieldGroups(ammoFields, ammoFields, ammoFields)
    private val noFilters = AmmoOptions(speedOn = false, closureOn = false, distanceOn = false, fields = allAmmo)
    private val me = Entity(0, 1, 1, false, 0, 0, zero, 0, Vec3(100f, 0f, 0f), null, null, null,
        "me", "fighter", "exp_fighter")
    private val enemy = me.copy(slot = 1, id = 2, enemy = true, position = Vec3(300f, 400f, 0f), yaw = 16384,
        velocity = Vec3(-3f, -4f, 0f), reload = 16, protect = 1, superTime = 1.25f,
        name = "Enemy\nPilot", vehicle = "F-16\r\nA")
    private val ammo = Munition(0, 3, 1, Vec3(1000f, 0f, 0f), Vec3(-480f, 0f, 0f), " AIM\n120 ")

    private fun info(row: Entity = enemy, own: Entity? = me, air: Boolean = true,
                     fields: FieldGroups<PlayerField> = allPlayers, previous: TargetInfo? = null,
                     now: Long = 1000) = requireNotNull(playerInfo(row, own, air, fields, previous, now))

    private fun block(row: Entity = enemy, own: Entity? = me, air: Boolean = true) =
        info(row, own, air).select(quick = false, inside = false)

    private fun ammoBlock(row: Munition = ammo, own: Entity? = me, air: Boolean = true,
                          options: AmmoOptions = noFilters) =
        requireNotNull(ammoInfo(row, own, air, options)).select(quick = false, inside = false)

    @Test fun onlyLiveEnemiesHavePlayerInformationAndDecodedNullsStayMissing() {
        assertNull(playerInfo(enemy.copy(enemy = false), me, true, allPlayers, null, 0))
        assertNull(playerInfo(enemy.copy(state = 255), me, true, allPlayers, null, 0))
        assertNull(playerInfo(enemy.copy(position = Vec3(Float.NaN, 0f, 0f)), me, true, allPlayers, null, 0))
        val missing = block(enemy.copy(yaw = null, reload = null, protect = null, superTime = null, velocity = null))
        assertEquals(listOf("Enemy Pilot", "F-16 A", "D:500m", "H:400m"), missing.lines)
        assertNull(missing.heading)
        assertNull(missing.reloadAt(1000))
        assertFalse(missing.shield)
        assertNull(missing.protectionTime)
    }

    @Test fun allNinePlayerFieldsUseThreeDimensionalValuesAndPcDisplayOrder() {
        val shown = block()
        assertEquals(listOf("Enemy Pilot", "F-16 A", "D:500m", "H:400m · V:18Km/h", "C:+234Km/h"), shown.lines)
        assertEquals(0f, requireNotNull(shown.heading), 0f)
        assertEquals(1f, requireNotNull(shown.reloadAt(1000)), 0f)
        assertTrue(shown.shield)
        // Exactly representable 1.25 is rounded to even by Python's fixed-point formatting.
        assertEquals("1.2s", shown.protectionTime)
        assertEquals(90f, requireNotNull(block(enemy.copy(yaw = 0)).heading), 0f)
        assertEquals(270f, requireNotNull(block(enemy.copy(yaw = 32768)).heading), 0f)
        assertEquals(180f, requireNotNull(block(enemy.copy(yaw = 49152)).heading), 0f)
    }

    @Test fun selectedGroupsNeverMergeAndEmptyGroupKeepsTheTarget() {
        val fields = FieldGroups(setOf(PlayerField.PLAYER), setOf(PlayerField.VEHICLE), emptySet())
        val shown = info(fields = fields)
        assertEquals(listOf("Enemy Pilot"), shown.select(false, false).lines)
        assertEquals(listOf("F-16 A"), shown.select(true, false).lines)
        val empty = shown.select(true, true)
        assertTrue(empty.lines.isEmpty())
        assertNull(empty.heading)
        assertFalse(empty.shield)
        assertNull(empty.protectionTime)
        assertNull(empty.reloadAt(1000))
        assertSame(empty, shown.select(false, true))
        assertSame(shown.select(true, false), shown.select(true, false))
        val same = info()
        assertSame(same.select(false, false), same.select(true, false))
        assertSame(same.select(false, false), same.select(false, true))
        val ammoOptions = noFilters.copy(fields = FieldGroups(setOf(AmmoField.MODEL), setOf(AmmoField.DISTANCE), emptySet()))
        val rocket = requireNotNull(ammoInfo(ammo, me, true, ammoOptions))
        assertEquals(listOf("AIM 120"), rocket.select(false, false).lines)
        assertEquals(listOf("D:1.00km"), rocket.select(true, false).lines)
        assertTrue(rocket.select(true, true).lines.isEmpty())
    }

    @Test fun validZeroValuesAreDifferentFromMissingAndProtectionPartsAreIndependent() {
        val still = enemy.copy(position = zero, velocity = zero, yaw = 0, reload = 0, protect = 0, superTime = 0f)
        val shown = block(still)
        assertEquals(listOf("Enemy Pilot", "F-16 A", "D:0m", "H:0m · V:0Km/h"), shown.lines)
        assertEquals(90f, requireNotNull(shown.heading), 0f)
        assertNull(shown.reloadAt(1000))
        assertFalse(shown.shield)
        assertNull(shown.protectionTime)
        assertTrue(block(still.copy(protect = 1)).shield)
        assertNull(block(still.copy(protect = 1)).protectionTime)
        val timeOnly = block(still.copy(protect = null, superTime = .06f))
        assertFalse(timeOnly.shield)
        assertEquals("0.1s", timeOnly.protectionTime)
        assertNull(block(still.copy(superTime = .04f)).protectionTime)
        assertNull(block(still.copy(superTime = -1f)).protectionTime)
        assertNull(block(still.copy(superTime = Float.POSITIVE_INFINITY)).protectionTime)
    }

    @Test fun speedAndClosureFollowAirModeAndMissingOwnDataDoesNotInventDistance() {
        assertEquals(listOf("Enemy Pilot", "F-16 A", "D:500m", "H:400m"), block(air = false).lines)
        assertEquals(listOf("Enemy Pilot", "F-16 A", "H:400m · V:18Km/h"), block(own = null).lines)
        assertEquals(block(own = null).lines, block(own = me.copy(state = 1)).lines)
        val invalid = block(enemy.copy(velocity = Vec3(Float.NaN, 0f, 0f)))
        assertEquals(listOf("Enemy Pilot", "F-16 A", "D:500m", "H:400m"), invalid.lines)
        assertFalse(block(own = me.copy(velocity = null)).lines.any { it.startsWith("C:") })
    }

    @Test fun speedConvertsMetresPerSecondBeforeRoundingInEveryFieldGroup() {
        val speedOnly = setOf(PlayerField.SPEED)
        val fields = FieldGroups(speedOnly, speedOnly, speedOnly)
        for ((velocity, expected) in listOf(
            zero to "V:0Km/h",
            Vec3(.625f, 0f, 0f) to "V:2Km/h",
            Vec3(1.25f, 0f, 0f) to "V:5Km/h",
            Vec3(3f, 4f, 0f) to "V:18Km/h",
            Vec3(-100f, 0f, 0f) to "V:360Km/h",
            Vec3(0f, 0f, 200f) to "V:720Km/h"
        )) {
            val shown = info(row = enemy.copy(velocity = velocity), fields = fields)
            for ((quick, inside) in listOf(false to false, true to false, false to true, true to true)) {
                assertEquals(listOf(expected), shown.select(quick, inside).lines)
            }
        }
        assertTrue(info(row = enemy.copy(velocity = null), fields = fields).select(false, false).lines.isEmpty())
        assertTrue(info(air = false, fields = fields).select(false, false).lines.isEmpty())
    }

    @Test fun closureConvertsBeforeRoundingAndSignsOnlyNonzeroValuesForPlayersAndAmmo() {
        val direct = enemy.copy(position = ammo.position, velocity = zero)
        val stationary = ammo.copy(velocity = zero)
        for ((mps, expected) in listOf(
            1.25f to "C:+5Km/h", -1.25f to "C:-5Km/h",
            .5f to "C:+2Km/h", -.5f to "C:-2Km/h",
            .1f to "C:0Km/h", 0f to "C:0Km/h", -.1f to "C:0Km/h",
            -65f to "C:-234Km/h"
        )) {
            val own = me.copy(velocity = Vec3(mps, 0f, 0f))
            assertEquals(expected, block(direct, own).lines.last())
            assertEquals(expected, ammoBlock(stationary, own).lines.last())
        }
    }

    @Test fun signedIntegerRoundingIsHalfAwayFromZeroAndDistanceUnitsMatchEachPcRule() {
        val row = enemy.copy(position = Vec3(1f, -2.5f, 0f), velocity = zero)
        assertTrue(block(row).lines.contains("H:-3m · V:0Km/h"))
        val nearKm = enemy.copy(position = Vec3(999.5f, 0f, 0f))
        assertTrue(block(nearKm).lines.contains("D:1.00km"))
        assertTrue(ammoBlock(ammo.copy(position = nearKm.position)).lines.contains("D:1000m"))
        assertTrue(ammoBlock(ammo.copy(position = Vec3(1000f, 0f, 0f))).lines.contains("D:1.00km"))
    }

    @Test fun reloadTransitionsLast150MillisecondsAndEarlyFramesStartAtTheVisualValue() {
        val first = info(row = enemy.copy(reload = 16), now = 1000)
        assertEquals(0L, first.animationEnd)
        val changed = info(row = enemy.copy(reload = 8), previous = first, now = 1100)
        assertEquals(1250L, changed.animationEnd)
        assertEquals(1f, requireNotNull(changed.select(false, false).reloadAt(1090)), 0f)
        assertEquals(1f, requireNotNull(changed.select(false, false).reloadAt(1100)), 0f)
        assertEquals(.75f, requireNotNull(changed.select(false, false).reloadAt(1175)), .00001f)
        assertEquals(.5f, requireNotNull(changed.select(false, false).reloadAt(1250)), 0f)
        assertEquals(.5f, requireNotNull(changed.select(false, false).reloadAt(5000)), 0f)
        val repeated = info(row = enemy.copy(reload = 8), previous = changed, now = 1150)
        assertEquals(1250L, repeated.animationEnd)
        assertEquals(.75f, requireNotNull(repeated.select(false, false).reloadAt(1175)), .00001f)
        val early = info(row = enemy.copy(reload = 24), previous = changed, now = 1175)
        assertEquals(.75f, requireNotNull(early.select(false, false).reloadAt(1175)), .00001f)
        assertEquals(1.125f, requireNotNull(early.select(false, false).reloadAt(1250)), .00001f)
        assertEquals(1.5f, requireNotNull(early.select(false, false).reloadAt(1325)), .00001f)
        assertEquals(1.5f, requireNotNull(info(row = enemy.copy(reload = 255)).select(false, false).reloadAt(1000)), 0f)
        val hidden = info(row = enemy.copy(reload = 0), previous = early, now = 1200)
        assertNull(hidden.select(false, false).reloadAt(1200))
        assertEquals(0L, hidden.animationEnd)
        val restored = info(previous = hidden, now = 1210)
        assertEquals(1f, requireNotNull(restored.select(false, false).reloadAt(1210)), 0f)
    }

    @Test fun ammunitionUsesFullThreeDimensionalSpeedHeightDistanceAndSignedClosure() {
        val row = ammo.copy(position = Vec3(300f, 400f, 0f), velocity = Vec3(-3f, -4f, 0f))
        assertEquals(listOf("AIM 120", "D:500m", "H:400m", "0.0M", "C:+234Km/h"), ammoBlock(row).lines)
        assertEquals(listOf("AIM 120", "D:500m", "H:400m", "0.0M"), ammoBlock(row, air = false).lines)
        assertEquals(listOf("AIM 120", "H:400m", "0.0M"), ammoBlock(row, own = null).lines)
    }

    @Test fun machSuffixKeepsOneDecimalAndCompactFormatInEveryFieldGroup() {
        val machOnly = setOf(AmmoField.MACH)
        val options = noFilters.copy(fields = FieldGroups(machOnly, machOnly, machOnly))
        for ((mach, expected) in listOf(0.0 to "0.0M", 1.0 to "1.0M", 2.2 to "2.2M")) {
            val row = ammo.copy(position = Vec3(1000f, 0f, 0f),
                velocity = Vec3((soundSpeed(0.0) * mach).toFloat(), 0f, 0f))
            val shown = requireNotNull(ammoInfo(row, me, true, options))
            for ((quick, inside) in listOf(false to false, true to false, false to true, true to true)) {
                assertEquals(listOf(expected), shown.select(quick, inside).lines)
            }
        }
    }

    @Test fun rocketsAndBombsCanIndependentlyHideAndRestoreTheSameSample() {
        val options = InfoOptions()
        val slow = ammo.copy(velocity = Vec3(-479.9f, 0f, 0f))
        assertNull(ammoInfo(slow, me, true, options.rockets))
        assertNotNull(ammoInfo(slow, me, true, options.bombs))
        val changed = options.copy(rockets = options.rockets.copy(speedOn = false),
            bombs = options.bombs.copy(speedOn = true))
        assertNotNull(ammoInfo(slow, me, true, changed.rockets))
        assertNull(ammoInfo(slow, me, true, changed.bombs))
        // Exactly 480 m/s in the vertical component, 340 m/s closing, 30 km away.
        val vertical = ammo.copy(position = Vec3(0f, 30000f, 0f), velocity = Vec3(0f, -480f, 0f))
        val own = me.copy(velocity = Vec3(0f, -140f, 0f))
        for (type in listOf(options.rockets, options.bombs)) {
            val filters = type.copy(speedOn = true, closureOn = true, distanceOn = true)
            val visible = requireNotNull(ammoInfo(vertical, own, true, filters))
            assertEquals("C:+1224Km/h", visible.select(true, false).lines.last())
            // 339.9 m/s also displays as 1224 Km/h, but is below the raw 340 m/s cutoff.
            assertNull(ammoInfo(vertical, own.copy(velocity = Vec3(0f, -140.1f, 0f)), true, filters))
            assertNull(ammoInfo(vertical.copy(position = Vec3(0f, 30000.1f, 0f)), own, true, filters))
            assertNotNull(ammoInfo(vertical, null, true, filters))
            assertNull(ammoInfo(vertical, own, true, filters.copy(draw = false)))
        }
    }

    @Test fun ammunitionFiltersUseUnroundedValuesKeepEqualityAndSkipMissingMetrics() {
        val own = me.copy(velocity = zero)
        val exact = ammo.copy(velocity = Vec3(-480f, 0f, 0f))
        val limits = AmmoOptions(minSpeed = 480, minClosure = 480, maxDistanceKm = 1.0, fields = allAmmo)
        assertNotNull(ammoInfo(exact, own, true, limits))
        assertNull(ammoInfo(exact.copy(velocity = Vec3(-479.99f, 0f, 0f)), own, true, limits))
        assertNull(ammoInfo(exact.copy(position = Vec3(1000.01f, 0f, 0f)), own, true, limits))
        // A speed that rounds to the threshold is still filtered using its raw value.
        assertNull(ammoInfo(exact.copy(velocity = Vec3(-479.9f, 0f, 0f)), own, true, limits.copy(closureOn = false)))
        assertNull(ammoInfo(exact.copy(velocity = Vec3(480f, 0f, 0f)), own, true, limits))
        assertNotNull(ammoInfo(exact, null, true, limits))
        assertNotNull(ammoInfo(exact.copy(position = zero), own, true, limits))
        assertNotNull(ammoInfo(exact, own.copy(velocity = null), true, limits))
        assertNotNull(ammoInfo(exact.copy(velocity = Vec3(Float.NaN, 0f, 0f)), own, true, limits))
        assertNotNull(ammoInfo(exact.copy(velocity = Vec3(480f, 0f, 0f)), own, false, limits))
        assertNull(ammoInfo(exact, own, true, limits.copy(draw = false)))
        assertNotNull(ammoInfo(exact, own, true, limits.copy(fields = FieldGroups(emptySet(), emptySet(), emptySet()))))
        val retreating = exact.copy(velocity = Vec3(340f, 0f, 0f))
        val negativeLimit = limits.copy(speedOn = false, minClosure = -340)
        assertNotNull(ammoInfo(retreating, own, true, negativeLimit))
        assertNull(ammoInfo(retreating.copy(velocity = Vec3(340.01f, 0f, 0f)), own, true, negativeLimit))
    }

    @Test fun ammunitionDirectionUsesTheHorizontalPlaneAndRetainsTheLastValidAngle() {
        assertEquals(0f, requireNotNull(ammoHeading(Vec3(0f, 0f, 1f), null)), 0f)
        assertEquals(90f, requireNotNull(ammoHeading(Vec3(1f, 0f, 0f), null)), 0f)
        assertEquals(180f, requireNotNull(ammoHeading(Vec3(0f, 0f, -1f), null)), 0f)
        assertEquals(270f, requireNotNull(ammoHeading(Vec3(-1f, 0f, 0f), null)), 0f)
        assertEquals(45f, requireNotNull(ammoHeading(Vec3(1f, 900f, 1f), null)), .00001f)
        assertNull(ammoHeading(Vec3(.99f, 0f, 0f), null))
        assertEquals(37f, requireNotNull(ammoHeading(Vec3(0f, 1000f, 0f), 37f)), 0f)
        assertEquals(37f, requireNotNull(ammoHeading(Vec3(Float.NaN, 0f, 0f), 37f)), 0f)
        assertEquals(37f, requireNotNull(ammoHeading(Vec3(10f, Float.NaN, 0f), 37f)), 0f)
    }

    @Test fun machUsesEveryPcAtmosphericLayerAndClampsAltitude() {
        fun expected(kelvin: Double) = sqrt(1.4 * 287.05287 * kelvin)
        for ((height, temperature) in listOf(0.0 to 288.15, 11000.0 to 216.65, 20000.0 to 216.65,
            32000.0 to 228.65, 47000.0 to 270.65, 51000.0 to 270.65, 71000.0 to 214.65,
            84852.0 to 186.946)) {
            assertEquals(expected(temperature), soundSpeed(height), .0000001)
            val sonic = ammo.copy(position = Vec3(0f, height.toFloat(), 0f), velocity = Vec3(soundSpeed(height).toFloat(), 0f, 0f))
            assertTrue(ammoBlock(sonic).lines.contains("1.0M"))
        }
        assertEquals(soundSpeed(0.0), soundSpeed(-500.0), 0.0)
        assertEquals(soundSpeed(84852.0), soundSpeed(100000.0), 0.0)
        assertEquals(expected(255.65), soundSpeed(5000.0), .0000001)
    }

    @Test fun fixedPointTextIsLocaleIndependentAndWhitespaceOnlyNamesAreHidden() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val shown = ammoBlock(ammo.copy(name = "\n  \t", position = Vec3(1250f, 0f, 0f)))
            assertEquals("D:1.25km", shown.lines.first())
            assertTrue(shown.lines.any { it == "1.4M" })
            assertTrue(block(enemy.copy(name = " ", vehicle = "\t")).lines.none { it.isBlank() })
        } finally {
            Locale.setDefault(before)
        }
    }
}
