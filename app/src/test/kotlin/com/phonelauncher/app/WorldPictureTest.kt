package com.phonelauncher.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.imageio.ImageIO

class WorldPictureTest {
    private val w = 2400
    private val h = 1080

    private fun frame(fill: (x: Int, y: Int) -> Int, hud: Boolean = true): IntArray {
        val px = IntArray(w * h) { fill(it % w, it / w) }
        if (hud) for (y in h * 86 / 100 until h * 89 / 100) for (x in w * 34 / 100 until w * 47 / 100) px[y * w + x] = 0xFFFF1313.toInt()
        return px
    }

    private fun gray(l: Int) = 0xFF000000.toInt() or (l shl 16) or (l shl 8) or l

    /** What Forge 1.16.5 showed when the player spawned against a stone block: 96-pixel cells of gray with a few near-black patches. */
    private fun stoneFace(x: Int, y: Int): Int {
        val cx = x / 96
        val cy = y / 96
        val dark = (cx * 7 + cy * 13) % 9 == 0
        return gray(if (dark) 30 else 100 + (cx * 5 + cy * 11) % 4 * 12)
    }

    @Test
    fun aCloseUpOfOneFlatBlockIsADrawnWorld() {
        val px = frame(::stoneFace)
        assertTrue("the fixture must be too coarse for the edge check", WorldPicture.detail(w, h, px) < WorldPicture.MIN_DETAIL)
        assertTrue(WorldPicture.drawn(w, h, px))
    }

    @Test
    fun aBlackWorldUnderTheHudIsNotDrawn() {
        assertFalse(WorldPicture.drawn(w, h, frame({ _, _ -> gray(0) })))
        assertFalse(WorldPicture.drawn(w, h, frame({ _, _ -> gray(8) })))
    }

    @Test
    fun aFlatSkyWithTheHudIsNotDrawn() {
        assertFalse(WorldPicture.drawn(w, h, frame({ _, _ -> 0xFFB5D0FF.toInt() })))
    }

    @Test
    fun aTexturedWorldIsDrawnEvenWhenDark() {
        val noise = frame({ x, y -> gray(15 + (x / 2 * 31 + y * 17) % 40) })
        assertTrue(WorldPicture.drawn(w, h, noise))
    }

    @Test
    fun aFrameWithoutTheHealthBarIsNotDrawn() {
        assertFalse(WorldPicture.drawn(w, h, frame(::stoneFace, hud = false)))
    }

    @Test
    fun aRealSkyOnlyScreenshotWithoutTheHealthBarIsNotDrawn() {
        val image = ImageIO.read(javaClass.getResourceAsStream("/world/sky-only-no-hud.png"))
        val px = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        assertFalse(WorldPicture.drawn(image.width, image.height, px))
    }
}
