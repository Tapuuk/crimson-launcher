package com.phonelauncher.app

import com.phonelauncher.app.work.NotEnoughSpaceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallSpaceTest {
    private val mb = 1L shl 20

    @Test
    fun aNearlyFullPhoneShowsItsRealFreeSpaceNotZero() {
        val e = NotEnoughSpaceException.unless(bytes = 477 * mb, allocatable = 0, usable = 250 * mb)!!
        assertEquals(250 * mb, e.freeBytes)
        assertEquals("the need is always more than what's free", 727 * mb, e.neededBytes)
    }

    @Test
    fun theGapIsWhatHasToBeFreedWhenAndroidHoldsSomeBack() {
        val e = NotEnoughSpaceException.unless(bytes = 477 * mb, allocatable = 300 * mb, usable = 600 * mb)!!
        assertEquals(600 * mb, e.freeBytes)
        assertEquals(177 * mb, e.neededBytes - e.freeBytes)
    }

    @Test
    fun enoughAllocatableSpaceIsNoProblem() {
        assertNull(NotEnoughSpaceException.unless(bytes = 477 * mb, allocatable = 477 * mb, usable = 100 * mb))
    }
}
