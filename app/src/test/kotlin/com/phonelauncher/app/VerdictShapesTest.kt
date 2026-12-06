package com.phonelauncher.app

import com.phonelauncher.app.ui.components.levelPolygon
import com.phonelauncher.core.model.Level
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VerdictShapesTest {
    @Test
    fun onlyProblemsGetAShape() {
        assertNull(levelPolygon(Level.WORKS))
        assertNull(levelPolygon(Level.UNKNOWN))
        assertNotNull(levelPolygon(Level.RISKY))
        assertNotNull(levelPolygon(Level.BROKEN))
    }
}
