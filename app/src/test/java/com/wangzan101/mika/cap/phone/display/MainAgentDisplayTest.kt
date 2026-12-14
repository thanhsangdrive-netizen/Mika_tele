package com.wangzan101.mika.cap.phone.display

import android.view.Display
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest
import com.wangzan101.mika.settings.Prerequisites
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainAgentDisplayTest {

    @Test
    fun previewSizeScalesShortSideTo360() {
        assertEquals(360 to 800, MainAgentDisplay.previewSize(1080, 2400))
        assertEquals(800 to 360, MainAgentDisplay.previewSize(2400, 1080))
        assertEquals(300 to 500, MainAgentDisplay.previewSize(300, 500))
    }

    @Test
    fun secureShotClearsCacheAndSkipsShellFallback() = runBlocking {
        var shellCalls = 0
        val display = MainAgentDisplay(
            captureA11y = { ScreenAccessibility.MainShot.Secure },
            captureShellPng = { shellCalls++; ByteArray(0) },
            displaySize = { 1080 to 2400 },
            monoNanos = { 1_000_000L },
            uptimeMs = { 5_000L },
        )
        assertEquals(Display.DEFAULT_DISPLAY, display.displayId)
        assertTrue(display.isMainDisplay)
        assertFalse(display.refreshFrame(minTimestampNanos = 500L, force = true))
        assertEquals(0, shellCalls)
        assertNull(display.lastFrameAt())
        assertNull(display.frames.value)
    }

    @Test
    fun failedA11yShotFallsBackToShellCapture() = runBlocking {
        var shellCalls = 0
        val display = MainAgentDisplay(
            captureA11y = { ScreenAccessibility.MainShot.Failed(3) },
            captureShellPng = { shellCalls++; null },
            displaySize = { 1080 to 2400 },
            monoNanos = { 1_000_000L },
            uptimeMs = { 5_000L },
        )
        assertFalse(display.refreshFrame(minTimestampNanos = 500L, force = true))
        assertEquals(1, shellCalls)
    }

    @Test
    fun featureFlagUseMainScreenDefaultsFalseAndPersists() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        assertFalse(flags.useMainScreen())
        flags.setUseMainScreen(true)
        assertTrue(flags.useMainScreen())
        flags.setUseMainScreen(false)
        assertFalse(flags.useMainScreen())
    }

    @Test
    fun requiresMainScreenOnlyOnAndroid10And11() {
        assertFalse(Prerequisites.requiresMainScreen(0))
        assertFalse(Prerequisites.requiresMainScreen(28))
        assertTrue(Prerequisites.requiresMainScreen(29))
        assertTrue(Prerequisites.requiresMainScreen(30))
        assertFalse(Prerequisites.requiresMainScreen(31))
        assertFalse(Prerequisites.requiresMainScreen(34))
    }
}
