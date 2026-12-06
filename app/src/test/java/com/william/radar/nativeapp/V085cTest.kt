package com.william.radar.nativeapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.8.5: the always-visible 2D | 3D control and the rules behind it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V085cTest {
    @get:Rule val rule = createComposeRule()
    private val M = Logic.Mode3d

    @Test fun toggleShowsBothSidesAndSwitchesModes() {
        var is3d by mutableStateOf(false); var log = ""
        rule.setContent { Mode3dToggle(is3d, on2d = { log += "2"; is3d = false }, on3d = { log += "3"; is3d = true }) }
        rule.onNodeWithTag(TAG_MODE_2D).assertIsDisplayed(); rule.onNodeWithTag(TAG_MODE_3D).assertIsDisplayed()
        rule.onNodeWithTag(TAG_MODE_3D).performClick(); rule.waitForIdle()
        assertEquals("3", log); assertTrue(is3d)
        rule.onNodeWithTag(TAG_MODE_2D).performClick(); rule.waitForIdle()
        assertEquals("32", log); assertFalse(is3d)
    }

    @Test fun centreIsTheOfferedStormThenTheTapThenTheRadar() {
        val offer = 35.4 to -97.6; val tap = 35.2 to -97.4; val radar = 35.33 to -97.28
        assertEquals(offer, M.centre(offer, tap, radar)); assertEquals(tap, M.centre(null, tap, radar)); assertEquals(radar, M.centre(null, null, radar))
    }

    @Test fun noteSaysLevelTwoIsOffAndStatesTheSizeUnderDataSaver() {
        assertEquals("3D needs Level II: turn it on in Layers", M.note(false, false, true))
        assertFalse("with Level II off 3D does not open", M.opens(false)); assertTrue(M.opens(true))
        assertEquals("Data Saver is on: 3D downloads one volume (about 5–15 MB)", M.note(true, false, true))
        assertEquals("Data Saver is on: 3D downloads one volume (about 3 MB)", M.note(true, true, true))
        assertNull("no note without Data Saver", M.note(true, false, false))
    }
}
