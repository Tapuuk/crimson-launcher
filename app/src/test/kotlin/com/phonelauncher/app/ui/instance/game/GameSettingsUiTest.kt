package com.phonelauncher.app.ui.instance.game

import com.phonelauncher.engine.gameoptions.GamePreset
import com.phonelauncher.engine.gameoptions.PresetSelection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameSettingsUiTest {
    private fun ui(selection: PresetSelection, locked: Boolean = false) = GameSettingsUi(loading = false, supported = true, selection = selection, locked = locked)

    @Test
    fun theOptionsUnderThePresetsAreLockedWhileANamedPresetIsSelected() {
        assertFalse(ui(PresetSelection.Named(GamePreset.BATTERY)).optionsEditable)
        assertFalse(ui(PresetSelection.None).optionsEditable)
    }

    @Test
    fun theyOpenWhenCustomIsSelected() {
        assertTrue(ui(PresetSelection.Custom).optionsEditable)
    }

    @Test
    fun aRunningGameLocksThemEvenUnderCustom() {
        assertFalse(ui(PresetSelection.Custom, locked = true).optionsEditable)
    }
}
