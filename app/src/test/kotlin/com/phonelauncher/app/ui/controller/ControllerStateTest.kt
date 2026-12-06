package com.phonelauncher.app.ui.controller

import com.phonelauncher.engine.controls.PadSettings
import com.phonelauncher.engine.controls.PadSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ControllerStateTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store() = PadSettingsStore.inFiles(tmp.root.resolve("files"), tmp.root.resolve("instance"))

    @Test
    fun editPersistsEvenWhenUiScopeIsCancelledImmediately() = runTest {
        val s = store()
        val uiScope = CoroutineScope(Job())
        val io = StandardTestDispatcher(testScheduler)
        val state = ControllerState(s, uiScope, io)
        state.load()

        state.edit { it.copy(lookSpeed = 2.25f) }
        uiScope.cancel()
        advanceUntilIdle()

        assertEquals(2.25f, s.global().lookSpeed)
    }

    @Test
    fun setOwnAndInstanceEditPersistAfterUiScopeCancel() = runTest {
        val s = store()
        val uiScope = CoroutineScope(Job())
        val io = StandardTestDispatcher(testScheduler)
        val state = ControllerState(s, uiScope, io)
        state.load()

        state.setOwn(true)
        state.edit { it.copy(leftDeadzone = 1.5f) }
        uiScope.cancel()
        advanceUntilIdle()

        val saved = s.instance()!!
        assertTrue(saved.own)
        assertEquals(1.5f, saved.pad.leftDeadzone)
    }

    @Test
    fun reloadPicksUpExternalChangesAndKeepsLoadedTrue() = runTest {
        val s = store()
        val io = StandardTestDispatcher(testScheduler)
        val state = ControllerState(s, this, io)
        state.load()
        assertTrue(state.loaded)
        assertFalse(state.shown.invertY)

        s.setGlobal(PadSettings(invertY = true))
        state.load()

        assertTrue(state.loaded)
        assertTrue(state.shown.invertY)
    }

    @Test
    fun setOwnCopiesGlobalFirstTimeAndKeepsCustomSettingsAcrossToggle() = runTest {
        val s = store()
        s.setGlobal(PadSettings(lookSpeed = 1.75f, swapSticks = true))
        val io = StandardTestDispatcher(testScheduler)
        val state = ControllerState(s, this, io)
        state.load()

        state.setOwn(true)
        assertEquals(1.75f, state.shown.lookSpeed)
        assertTrue(state.shown.swapSticks)

        state.edit { it.copy(lookSpeed = 0.75f) }
        state.setOwn(false)
        assertEquals(1.75f, state.shown.lookSpeed)

        state.setOwn(true)
        assertEquals(0.75f, state.shown.lookSpeed)
    }
}
