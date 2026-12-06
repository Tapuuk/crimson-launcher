package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinRenderTest {
    private val transparent = 0

    private fun skin(height: Int = 64, fill: (x: Int, y: Int) -> Int = { _, _ -> transparent }) =
        SkinPixels(64, height, IntArray(64 * height) { fill(it % 64, it / 64) })

    private fun SkinPixels.paint(x: Int, y: Int, w: Int, h: Int, color: Int) {
        for (yy in y until y + h) for (xx in x until x + w) argb[yy * 64 + xx] = color
    }

    private fun SkinView.at(x: Int, y: Int) = this[x, y]
    @Test
    fun aCapeHangsFromTheShouldersOverTheBack() {
        val s = skin().apply { paint(32, 20, 8, 12, CHEST) }
        val cape = skin(height = 32).apply {
            paint(1, 1, 10, 16, 0xFF0000AA.toInt())
            argb[1 * 64 + 1] = transparent
        }
        val v = SkinRender.withCape(SkinRender.back(s, slim = false), cape)
        assertEquals(16, v.width)
        assertEquals(0xFF0000AA.toInt(), v.at(3, 23))
        assertEquals(0xFF0000AA.toInt(), v.at(12, 8))
        assertEquals("a clear cape pixel shows the arm under it", 0xFF000000.toInt(), v.at(3, 8))
        assertEquals(0xFF0000AA.toInt(), v.at(4, 8))
        assertEquals(transparent, v.at(3, 24))
    }

    @Test
    fun elytraSpreadWiderThanThePlayerWithTheRightWingMirrored() {
        val s = skin().apply { paint(24, 8, 8, 8, FACE) }
        val cape = skin(height = 32).apply {
            paint(36, 2, 10, 20, 0xFF00AA00.toInt())
            paint(36, 2, 1, 20, 0xFFAA0000.toInt())
        }
        val v = SkinRender.withElytra(SkinRender.back(s, slim = false), cape)
        assertEquals(SkinRender.ELYTRA_WIDTH, v.width)
        assertEquals(32, v.height)
        assertEquals("the head moves to the middle", FACE, v.at(8, 0))
        assertEquals(transparent, v.at(4, 0))
        assertEquals(0xFFAA0000.toInt(), v.at(2, 8))
        assertEquals(0xFF00AA00.toInt(), v.at(11, 27))
        assertEquals(0xFFAA0000.toInt(), v.at(21, 8))
        assertEquals(transparent, v.at(1, 8))
        assertEquals(transparent, v.at(2, 28))
    }

    @Test
    fun theFrontShowsEachPartsFrontFaceWhereTheGameDrawsIt() {
        val s = skin()
        s.paint(8, 8, 8, 8, FACE)
        s.paint(20, 20, 8, 12, CHEST)
        s.paint(44, 20, 4, 12, RIGHT_ARM)
        s.paint(36, 52, 4, 12, LEFT_ARM)
        s.paint(4, 20, 4, 12, RIGHT_LEG)
        s.paint(20, 52, 4, 12, LEFT_LEG)
        val v = SkinRender.front(s, slim = false)
        assertEquals(16, v.width)
        assertEquals(32, v.height)
        assertEquals(FACE, v.at(4, 0))
        assertEquals(FACE, v.at(11, 7))
        assertEquals(CHEST, v.at(4, 8))
        assertEquals(RIGHT_ARM, v.at(0, 8))
        assertEquals(LEFT_ARM, v.at(15, 19))
        assertEquals(RIGHT_LEG, v.at(4, 20))
        assertEquals(LEFT_LEG, v.at(11, 31))
        assertEquals(transparent, v.at(0, 0))
        assertEquals(transparent, v.at(0, 20))
    }

    @Test
    fun theBackShowsBackFacesWithTheLeftLimbsOnTheViewersLeft() {
        val s = skin()
        s.paint(24, 8, 8, 8, FACE)
        s.paint(32, 20, 8, 12, CHEST)
        s.paint(52, 20, 4, 12, RIGHT_ARM)
        s.paint(44, 52, 4, 12, LEFT_ARM)
        s.paint(12, 20, 4, 12, RIGHT_LEG)
        s.paint(28, 52, 4, 12, LEFT_LEG)
        val v = SkinRender.back(s, slim = false)
        assertEquals(FACE, v.at(4, 0))
        assertEquals(CHEST, v.at(11, 19))
        assertEquals(LEFT_ARM, v.at(0, 8))
        assertEquals(RIGHT_ARM, v.at(15, 8))
        assertEquals(LEFT_LEG, v.at(4, 20))
        assertEquals(RIGHT_LEG, v.at(8, 20))
    }

    @Test
    fun slimArmsAreThreeWideAndReadFromTheirOwnColumns() {
        val s = skin()
        s.paint(44, 20, 3, 12, RIGHT_ARM)
        s.paint(51, 20, 3, 12, CHEST)
        val front = SkinRender.front(s, slim = true)
        assertEquals(transparent, front.at(0, 8))
        assertEquals(RIGHT_ARM, front.at(1, 8))
        assertEquals(RIGHT_ARM, front.at(3, 8))
        assertEquals(CHEST, SkinRender.back(s, slim = true).at(12, 8))
        assertEquals(transparent, SkinRender.back(s, slim = true).at(15, 8))
    }

    @Test
    fun theOuterLayerGoesOverTheBaseAndTheBaseIsOpaque() {
        val s = skin()
        s.paint(8, 8, 8, 8, 0x00123456)
        s.paint(40, 8, 4, 8, HAT)
        s.paint(44, 8, 4, 8, 0x80FFFFFF.toInt())
        s.paint(20, 36, 8, 12, JACKET)
        val v = SkinRender.front(s, slim = false)
        assertEquals(HAT, v.at(4, 0))
        val blended = v.at(11, 0)
        assertEquals(0xFF, blended ushr 24)
        assertTrue((blended shr 16 and 0xFF) in 0x13 until 0xFF)
        assertEquals(JACKET, v.at(4, 8))
        assertEquals(blended, SkinRender.head(s)[7, 7])
        s.paint(40, 8, 8, 8, 0)
        assertEquals(0xFF123456.toInt(), SkinRender.head(s)[7, 7])
    }

    @Test
    fun anOldSkinMirrorsTheRightLimbsAndHidesASolidHat() {
        val s = skin(height = 32)
        s.paint(32, 0, 32, 16, HAT)
        s.paint(32, 16, 32, 16, HAT)
        s.paint(44, 20, 1, 12, RIGHT_ARM)
        s.paint(45, 20, 3, 12, CHEST)
        s.paint(8, 8, 8, 8, FACE)
        val v = SkinRender.front(s, slim = false)
        assertEquals(FACE, v.at(4, 0))
        assertEquals(RIGHT_ARM, v.at(0, 8))
        assertEquals(CHEST, v.at(12, 8))
        assertEquals(RIGHT_ARM, v.at(15, 8))
        assertFalse(SkinRender.looksSlim(s))

        s.paint(40, 8, 1, 1, 0)
        assertEquals(FACE, SkinRender.front(s, slim = false).at(4, 0))
        assertEquals(HAT, SkinRender.front(s, slim = false).at(5, 0))
    }

    @Test
    fun slimIsReadFromTheEmptyColumnsOfTheRightArm() {
        val classic = skin { x, y -> if (y in 16 until 32 && x in 40 until 56) RIGHT_ARM else transparent }
        val slim = skin { x, y -> if (y in 16 until 32 && x in 40 until 54) RIGHT_ARM else transparent }
        assertFalse(SkinRender.looksSlim(classic))
        assertTrue(SkinRender.looksSlim(slim))
    }

    @Test
    fun theHeadIsTheFaceWithTheHatOverIt() {
        val s = skin()
        s.paint(8, 8, 8, 8, FACE)
        s.paint(40, 8, 8, 1, HAT)
        val head = SkinRender.head(s)
        assertEquals(HAT, head[0, 0])
        assertEquals(FACE, head[0, 1])
    }

    @Test
    fun onlySkinSizedPngsUnderTheCapPass() {
        fun png(w: Int, h: Int, extra: Int = 0): ByteArray {
            fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
            return byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + int(13) + "IHDR".toByteArray() + int(w) + int(h) + ByteArray(20 + extra)
        }
        assertTrue(isSkinPng(png(64, 64)))
        assertTrue(isSkinPng(png(64, 32)))
        assertFalse(isSkinPng(png(128, 128)))
        assertFalse(isSkinPng(png(64, 48)))
        assertFalse(isSkinPng(png(64, 64, extra = MAX_SKIN_BYTES)))
        assertFalse(isSkinPng("GIF89a............................".toByteArray()))
    }

    private companion object {
        const val FACE = 0xFFC08060.toInt()
        const val CHEST = 0xFF2050A0.toInt()
        const val RIGHT_ARM = 0xFFA02020.toInt()
        const val LEFT_ARM = 0xFF20A020.toInt()
        const val RIGHT_LEG = 0xFF404040.toInt()
        const val LEFT_LEG = 0xFF606000.toInt()
        const val HAT = 0xFFFFD700.toInt()
        const val JACKET = 0xFF8000FF.toInt()
    }
}
