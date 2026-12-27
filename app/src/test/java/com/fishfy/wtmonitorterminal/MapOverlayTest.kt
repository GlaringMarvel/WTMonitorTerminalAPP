package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.ui.MapOverlay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapOverlayTest {
    @Test fun confirmedTapHasItsOwnFourSecondsAndCannotReopenAfterHiding() = runTest {
        val overlay = MapOverlay(this, 4000)
        overlay.mapDown()
        overlay.mapUp(300)
        advanceTimeBy(299)
        assertFalse(overlay.visible)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(overlay.visible)
        advanceTimeBy(3999)
        assertTrue(overlay.visible)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(overlay.visible)
        overlay.display(true)
        advanceTimeBy(3900)
        overlay.mapDown()
        overlay.mapUp(300)
        advanceTimeBy(200)
        assertTrue(overlay.visible)
        advanceTimeBy(200)
        assertFalse(overlay.visible)
    }

    @Test fun dragAndHeldButtonProtectTheOverlayAndCancellationInvalidatesPendingTaps() = runTest {
        val overlay = MapOverlay(this, 4000)
        overlay.mapDown()
        overlay.mapUp(300)
        advanceTimeBy(100)
        overlay.cancelInput()
        advanceTimeBy(500)
        assertFalse(overlay.visible)
        overlay.display(true)
        advanceTimeBy(3900)
        overlay.mapDown()
        advanceTimeBy(5000)
        assertTrue(overlay.visible)
        overlay.mapUp()
        advanceTimeBy(3900)
        assertTrue(overlay.visible)
        overlay.buttonDown(true)
        advanceTimeBy(5000)
        assertTrue(overlay.visible)
        overlay.buttonDown(false)
        overlay.display(false)
        advanceTimeBy(100)
        overlay.display(true)
        advanceTimeBy(3999)
        assertTrue(overlay.visible)
        advanceTimeBy(2)
        assertFalse(overlay.visible)
    }
}
