package com.phonelauncher.core.model

private val PNG_SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

/** A PNG of at most [MAX_SKIN_BYTES] whose header says 64×64 or the old 64×32 layout. */
fun isSkinPng(b: ByteArray): Boolean {
    if (b.size < 24 || b.size > MAX_SKIN_BYTES || !b.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) return false
    if (String(b, 12, 4, Charsets.US_ASCII) != "IHDR") return false
    fun int(at: Int) = (b[at].toInt() and 0xff shl 24) or (b[at + 1].toInt() and 0xff shl 16) or
        (b[at + 2].toInt() and 0xff shl 8) or (b[at + 3].toInt() and 0xff)
    return int(16) == 64 && int(20) in setOf(32, 64)
}

/** A skin texture's ARGB pixels, row by row, 64 wide and 64 or 32 tall. */
class SkinPixels(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width == 64 && (height == 64 || height == 32) && argb.size == width * height) { "Not a skin texture" }
    }

    operator fun get(x: Int, y: Int): Int = argb[y * width + x]

    val legacy: Boolean get() = height == 32
}

/** A rendered view, [width]×[height] ARGB pixels; transparent where no part covers it. */
class SkinView(val width: Int, val height: Int, val argb: IntArray = IntArray(width * height)) {
    operator fun get(x: Int, y: Int): Int = argb[y * width + x]
}

/**
 * Flat front and back views of a player from its skin, the way the game lays the texture out: base layer forced
 * opaque, the outer layer drawn over it. Old 64×32 skins have no left limbs or outer layer, so the right limbs are
 * mirrored over, as the game does.
 */
object SkinRender {
    const val WIDTH = 16
    const val HEIGHT = 32
    const val ELYTRA_WIDTH = 24

    /** Slim skins leave the last two columns of the right arm's back face empty. */
    fun looksSlim(skin: SkinPixels): Boolean {
        if (skin.legacy) return false
        for (y in 20 until 32) for (x in 54 until 56) if (skin[x, y] ushr 24 != 0) return false
        return true
    }

    fun head(skin: SkinPixels): SkinView = SkinView(8, 8).apply {
        copy(skin, 8, 8, 8, 8, 0, 0, base = true)
        if (hatShows(skin)) copy(skin, 40, 8, 8, 8, 0, 0)
    }

    fun front(skin: SkinPixels, slim: Boolean): SkinView = view(skin, slim, back = false)

    fun back(skin: SkinPixels, slim: Boolean): SkinView = view(skin, slim, back = true)

    private fun view(skin: SkinPixels, slim: Boolean, back: Boolean): SkinView {
        val arm = if (slim) 3 else 4
        val out = SkinView(WIDTH, HEIGHT)
        // Face x offsets inside a limb's texture block: front at 4, back at 8 + width.
        val face = if (back) 8 + arm else 4
        val legFace = if (back) 12 else 4
        val nearArmX = 4 - arm
        out.copy(skin, if (back) 24 else 8, 8, 8, 8, 4, 0, base = true)
        out.copy(skin, if (back) 32 else 20, 20, 8, 12, 4, 8, base = true)
        // From the front the player's right limbs are on the viewer's left; from the back, the left ones are.
        val rightArmX = if (back) 12 else nearArmX
        val leftArmX = if (back) nearArmX else 12
        val rightLegX = if (back) 8 else 4
        val leftLegX = if (back) 4 else 8
        out.copy(skin, 40 + face, 20, arm, 12, rightArmX, 8, base = true)
        out.copy(skin, legFace, 20, 4, 12, rightLegX, 20, base = true)
        if (skin.legacy) {
            out.copy(skin, 40 + face, 20, arm, 12, leftArmX, 8, base = true, mirror = true)
            out.copy(skin, legFace, 20, 4, 12, leftLegX, 20, base = true, mirror = true)
        } else {
            out.copy(skin, 32 + face, 52, arm, 12, leftArmX, 8, base = true)
            out.copy(skin, 16 + legFace, 52, 4, 12, leftLegX, 20, base = true)
            out.copy(skin, if (back) 32 else 20, 36, 8, 12, 4, 8)
            out.copy(skin, 40 + face, 36, arm, 12, rightArmX, 8)
            out.copy(skin, 48 + face, 52, arm, 12, leftArmX, 8)
            out.copy(skin, legFace, 36, 4, 12, rightLegX, 20)
            out.copy(skin, legFace, 52, 4, 12, leftLegX, 20)
        }
        if (hatShows(skin)) out.copy(skin, if (back) 56 else 40, 8, 8, 8, 4, 0)
        return out
    }

    /** The [back] view with the cape hanging from the shoulders, its outer face as Mojang's cape textures lay it out. */
    fun withCape(back: SkinView, cape: SkinPixels): SkinView {
        val out = SkinView(back.width, back.height, back.argb.copyOf())
        out.copy(cape, 1, 1, 10, 16, (back.width - 10) / 2, 8)
        return out
    }

    /**
     * The [back] view, widened to [ELYTRA_WIDTH], with elytra spread from the shoulders. Each wing is the back face of
     * the elytra in the cape texture; the right wing is the left one mirrored, as in the game.
     */
    fun withElytra(back: SkinView, cape: SkinPixels): SkinView {
        val out = SkinView(ELYTRA_WIDTH, back.height)
        val left = (ELYTRA_WIDTH - back.width) / 2
        for (y in 0 until back.height) back.argb.copyInto(out.argb, y * ELYTRA_WIDTH + left, y * back.width, (y + 1) * back.width)
        out.copy(cape, 36, 2, 10, 20, ELYTRA_WIDTH / 2 - 10, 8)
        out.copy(cape, 36, 2, 10, 20, ELYTRA_WIDTH / 2, 8, mirror = true)
        return out
    }

    /** Old skins often fill the hat area with solid colour; the game hides the hat then, and so does this. */
    private fun hatShows(skin: SkinPixels): Boolean {
        if (!skin.legacy) return true
        for (y in 0 until 32) for (x in 32 until 64) if (skin[x, y] ushr 24 < 128) return true
        return false
    }

    private fun SkinView.copy(
        skin: SkinPixels, sx: Int, sy: Int, w: Int, h: Int, dx: Int, dy: Int,
        base: Boolean = false, mirror: Boolean = false,
    ) {
        for (y in 0 until h) for (x in 0 until w) {
            val src = skin[sx + (if (mirror) w - 1 - x else x), sy + y]
            val i = (dy + y) * width + dx + x
            argb[i] = if (base) src or (0xff shl 24) else over(src, argb[i])
        }
    }

    private fun over(src: Int, dst: Int): Int {
        val a = src ushr 24
        if (a == 0xff) return src
        if (a == 0) return dst
        val da = dst ushr 24
        val outA = a + da * (255 - a) / 255
        fun ch(shift: Int): Int {
            val s = src shr shift and 0xff
            val d = dst shr shift and 0xff
            return (s * a + d * da * (255 - a) / 255) / outA
        }
        return (outA shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
