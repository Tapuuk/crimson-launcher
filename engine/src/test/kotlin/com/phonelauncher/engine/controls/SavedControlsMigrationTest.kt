package com.phonelauncher.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedControlsMigrationTest {
    private fun scrollButtons(version: Int) = ControlLayout(
        version = version,
        buttons = listOf(
            ControlButton(id = "up", keys = listOf(ControlKeys.SCROLL_UP)),
            ControlButton(id = "down", keys = listOf(ControlKeys.SCROLL_DOWN)),
        ),
    )

    private fun roundTrip(layout: ControlLayout) =
        ControlLayoutStore.decode(ControlLayoutStore.json.encodeToString(ControlLayout.serializer(), layout))!!

    @Test fun scrollButtonsSavedBeforeTheFlipKeepTheirDirection() {
        val read = roundTrip(scrollButtons(1))
        assertEquals(ControlLayout.VERSION, read.version)
        assertEquals(listOf(ControlKeys.SCROLL_DOWN), read.buttons.first { it.id == "up" }.keys)
        assertEquals(listOf(ControlKeys.SCROLL_UP), read.buttons.first { it.id == "down" }.keys)
    }

    @Test fun scrollButtonsSavedAfterTheFlipStayAsTheyAre() {
        val read = roundTrip(scrollButtons(ControlLayout.VERSION))
        assertEquals(listOf(ControlKeys.SCROLL_UP), read.buttons.first { it.id == "up" }.keys)
    }

    private fun stick(version: Int, forwardLock: Boolean) = ControlLayoutStore.decode(
        """{"version":$version,"buttons":[{"id":"move","kind":"JOYSTICK","width":120,"height":120,"forwardLock":$forwardLock}]}""",
    )!!.buttons.first { it.kind == ControlKind.JOYSTICK }

    @Test fun aVersion2ForwardLockWasEdgeSprintAndStartsOff() {
        assertFalse(stick(2, forwardLock = true).forwardLock)
        assertFalse(stick(1, forwardLock = false).forwardLock)
    }

    @Test fun aVersion3ForwardLockIsKept() {
        assertTrue(stick(3, forwardLock = true).forwardLock)
    }

    @Test fun aSprintButtonSavedBeforeVersion5BecomesAToggle() {
        fun sprint(version: Int) = ControlLayoutStore.decode(
            """{"version":$version,"buttons":[{"id":"sprint","keys":[341],"width":50,"height":50}]}""",
        )!!.buttons.first { it.id == "sprint" }
        assertTrue(sprint(4).toggle)
        assertFalse("a version 5 choice is kept", sprint(5).toggle)
    }

    @Test fun padScrollRemapsSavedWithoutAVersionAreFlipped() {
        val s = ControlSettings.decode("""{"padMap":{"5":${ControlKeys.SCROLL_UP},"6":${ControlKeys.SCROLL_DOWN},"7":32}}""")
        assertEquals(mapOf(5 to ControlKeys.SCROLL_DOWN, 6 to ControlKeys.SCROLL_UP, 7 to 32), s.pad.worldMap)
        assertEquals(ControlSettings.VERSION, s.version)
    }

    @Test fun version2PadSettingsMoveIntoThePadWithTheDeadZoneOnBothSticks() {
        val s = ControlSettings.decode("""{"version":2,"padDeadzone":1.5,"padMap":{"5":${ControlKeys.SCROLL_UP}},"gyro":true}""")
        assertEquals(mapOf(5 to ControlKeys.SCROLL_UP), s.pad.worldMap)
        assertEquals(1.5f, s.pad.leftDeadzone)
        assertEquals(1.5f, s.pad.rightDeadzone)
        assertEquals(PadSettings().menuMap, s.pad.menuMap)
        assertTrue(s.gyro)
        assertEquals(ControlSettings.VERSION, s.version)
    }

    @Test fun version2WithoutPadSettingsGetsTheDefaults() {
        val s = ControlSettings.decode("""{"version":2,"longPressMs":400}""")
        assertEquals(PadSettings(), s.pad)
        assertEquals(400, s.longPressMs)
    }

    @Test fun padSettingsSavedAtTheCurrentVersionAreKept() {
        val s = ControlSettings.decode(
            """{"version":${ControlSettings.VERSION},"pad":{"worldMap":{"5":${ControlKeys.SCROLL_UP}},"invertY":true,"leftDeadzone":9}}""",
        )
        assertEquals(mapOf(5 to ControlKeys.SCROLL_UP), s.pad.worldMap)
        assertTrue(s.pad.invertY)
        assertEquals("clamped", PadSettings.MAX_DEADZONE, s.pad.leftDeadzone)
    }

    @Test fun anOldLayoutWithoutAttackAndUseKeepsTapAndHoldGestures() {
        val old = ControlLayout(buttons = listOf(ControlButton(id = "jump", keys = listOf(32))))
        assertFalse(old.hasAttackAndUse)
        assertTrue(DefaultLayout.layout.hasAttackAndUse)
        assertFalse("hidden buttons can't be pressed", DefaultLayout.layout.copy(hidden = true).hasAttackAndUse)
    }

    @Test fun v8MenuCornerTrioMovesInwardOnlyWhenStillAtOldDefaults() {
        val m = DefaultLayout.MENU
        val v8Default = """
            {"version":8,"buttons":[
              {"id":"controls","keys":[${ControlKeys.MENU}],"alignX":"CENTER","alignY":"START","x":58,"y":2,"width":27,"height":27,"showInGame":true,"showInMenus":false},
              {"id":"controls-menus","keys":[${ControlKeys.MENU}],"alignX":"END","alignY":"START","x":8,"y":4,"width":$m,"height":$m,"showInGame":false,"showInMenus":true,"opacity":0.5},
              {"id":"keyboard","keys":[${ControlKeys.KEYBOARD}],"alignX":"END","alignY":"START","x":48,"y":4,"width":$m,"height":$m,"showInGame":false,"showInMenus":true},
              {"id":"back","keys":[256],"alignX":"END","alignY":"START","x":88,"y":4,"width":$m,"height":$m,"showInGame":false,"showInMenus":true}
            ]}
        """.trimIndent()
        val migrated = ControlLayoutStore.decode(v8Default)!!
        assertEquals(ControlLayout.VERSION, migrated.version)
        val byId = migrated.buttons.associateBy { it.id }
        assertEquals(40f, byId.getValue("controls-menus").x)
        assertEquals(0.5f, byId.getValue("controls-menus").opacity)
        assertEquals(80f, byId.getValue("keyboard").x)
        assertEquals(120f, byId.getValue("back").x)

        val v8Custom = """
            {"version":8,"buttons":[
              {"id":"controls","keys":[${ControlKeys.MENU}],"alignX":"CENTER","alignY":"START","x":58,"y":2,"width":27,"height":27,"showInGame":true,"showInMenus":false},
              {"id":"controls-menus","keys":[${ControlKeys.MENU}],"alignX":"END","alignY":"START","x":16,"y":4,"width":$m,"height":$m,"showInGame":false,"showInMenus":true},
              {"id":"keyboard","keys":[${ControlKeys.KEYBOARD}],"alignX":"END","alignY":"START","x":48,"y":12,"width":$m,"height":$m,"showInGame":false,"showInMenus":true},
              {"id":"back","keys":[256],"alignX":"END","alignY":"START","x":88,"y":4,"width":40,"height":40,"showInGame":false,"showInMenus":true}
            ]}
        """.trimIndent()
        val kept = ControlLayoutStore.decode(v8Custom)!!.buttons.associateBy { it.id }
        assertEquals(16f, kept.getValue("controls-menus").x)
        assertEquals(48f, kept.getValue("keyboard").x)
        assertEquals(12f, kept.getValue("keyboard").y)
        assertEquals(88f, kept.getValue("back").x)
    }
}
