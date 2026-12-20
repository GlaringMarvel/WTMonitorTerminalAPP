package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.game.Battle
import com.fishfy.wtmonitorterminal.settings.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class P6LifecycleTest {
    private val wifi = ShadowNetwork.newInstance(41)
    private val other = ShadowNetwork.newInstance(42)
    private val link = LinkConfig("test.invalid", 1000, "A2".repeat(16), false, 5)
    private val prefs = Preferences("pc.invalid", link)

    @Test fun deniedLanOfflineManualIntentAndLateLoss() {
        val r = ConnectionRequests(null)
        r.configure(prefs, false)
        val denied = r.game.value
        assertFalse(denied.allowed)
        assertFalse(r.link.value.enabled)
        r.networkChanged(wifi)
        assertSame(denied, r.game.value)
        r.configure(prefs, true)
        assertTrue(r.game.value.allowed)
        r.retryLink()
        val requested = r.link.value
        val game = r.game.value
        r.networkChanged(wifi)
        r.configure(prefs.copy(nickname = "测试", squad = setOf("队友"), keepAwake = true,
            followSystemTheme = true, orientation = Orientation.System,
            mapUpdateUrl = "https://maps.invalid/release", info = InfoOptions(radiusPercent = 50)), true)
        assertSame(requested, r.link.value)
        assertSame(game, r.game.value)
        r.networkChanged(other)
        r.lost(wifi)
        r.networkChanged(other)
        assertEquals(requested.revision + 1, r.link.value.revision)
        assertEquals(game.revision + 1, r.game.value.revision)
        assertTrue(r.link.value.enabled)
        r.disconnectLink()
        val idle = r.link.value
        r.lost(other)
        r.networkChanged(wifi)
        r.configure(prefs, true)
        assertSame(idle, r.link.value)
        assertFalse(r.link.value.enabled)
    }

    @Test fun independentEndpointsOldRequestsAndPermanentRefusal() {
        val r = ConnectionRequests(wifi)
        r.configure(Preferences(), true)
        assertTrue(r.game.value.host.isEmpty())
        assertFalse(r.link.value.enabled)
        val active = prefs.copy(link = link.copy(autoConnect = true))
        r.configure(active, true)
        val first = r.link.value
        assertTrue(first.enabled)
        val original = r.game.value
        r.configure(active.copy(gameHost = "new.invalid"), true)
        assertSame(first, r.link.value)
        r.configure(active, true)
        assertNotEquals(original, r.game.value)
        val stable = r.game.value
        r.configure(active.copy(link = active.link!!.copy(port = 1001)), true)
        r.configure(active, true)
        assertSame(stable, r.game.value)
        assertNotEquals(first, r.link.value)
        r.permanentRefusal(first)
        val before = r.link.value
        r.networkChanged(other)
        assertNotEquals(before, r.link.value)
        val refused = r.link.value
        r.permanentRefusal(refused)
        r.networkChanged(wifi)
        r.configure(active, true)
        assertSame(refused, r.link.value)
        r.retryLink()
        assertNotEquals(refused, r.link.value)
        r.disconnectLink()
        r.configure(active, true)
        r.networkChanged(other)
        assertFalse(r.link.value.enabled)
    }

    @Test fun twoSecondsToConfirmLossThenThreeSecondsToStartANewBattle() {
        val b = Battle()
        b.state(true, 0)
        b.state(false, 1_000)
        b.state(false, 2_999)
        assertTrue(b.online)
        b.state(false, 3_000)
        assertFalse(b.online)
        b.state(true, 5_999)
        assertEquals(0L, b.epoch)
        b.state(false, 6_000)
        b.state(false, 8_000)
        b.state(true, 11_000)
        b.state(true, 11_200)
        assertEquals(1L, b.epoch)
    }
}
