package com.phonelauncher.app.ui.settings.skins

import com.phonelauncher.app.ui.components.SkinTextures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkinLinkTest {
    private val hash = "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b"

    @Test
    fun textureLinksAndBareIdsBecomeHttpsTextureLinks() {
        val expected = "https://textures.minecraft.net/texture/$hash"
        assertEquals(expected, SkinTextures.textureLink("http://textures.minecraft.net/texture/$hash"))
        assertEquals(expected, SkinTextures.textureLink("  https://textures.minecraft.net/texture/$hash\n"))
        assertEquals(expected, SkinTextures.textureLink(hash))
    }

    @Test
    fun otherSitesAndOtherPathsAreRefused() {
        assertNull(SkinTextures.textureLink("https://s.namemc.com/i/abcdef0123456789.png"))
        assertNull(SkinTextures.textureLink("https://textures.minecraft.net.evil.com/texture/$hash"))
        assertNull(SkinTextures.textureLink("https://textures.minecraft.net/other/$hash"))
        assertNull(SkinTextures.textureLink("https://textures.minecraft.net/texture/not-a-hash"))
        assertNull(SkinTextures.textureLink("Steve"))
        assertNull(SkinTextures.textureLink(""))
    }
}
