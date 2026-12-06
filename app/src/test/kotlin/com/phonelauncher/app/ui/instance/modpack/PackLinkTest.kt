package com.phonelauncher.app.ui.instance.modpack

import org.junit.Assert.assertEquals
import org.junit.Test

class PackLinkTest {
    @Test
    fun modrinthVersionPagesAndFilesNameTheVersion() {
        assertEquals(PackLink.ModrinthVersion("dQ7gxNLB"), PackLink.parse("https://modrinth.com/modpack/optimization/version/dQ7gxNLB"))
        assertEquals(PackLink.ModrinthVersion("Sodium-1.21.1-8.43"), PackLink.parse(" https://modrinth.com/project/ddF4bxsz/version/Sodium-1.21.1-8.43 "))
        assertEquals(
            PackLink.ModrinthVersion("dQ7gxNLB"),
            PackLink.parse("https://cdn.modrinth.com/data/ddF4bxsz/versions/dQ7gxNLB/Optimization%208.43.mrpack"),
        )
    }

    @Test
    fun aModrinthPackPageNamesNoVersion() {
        assertEquals(PackLink.ModrinthProject, PackLink.parse("https://modrinth.com/modpack/optimization"))
        assertEquals(PackLink.ModrinthProject, PackLink.parse("https://modrinth.com/modpack/optimization/versions"))
    }

    @Test
    fun curseForgeLinksAreRecognisedSoTheyCanBeTurnedDown() {
        assertEquals(PackLink.CurseForge, PackLink.parse("curseforge://install?addonId=925200&fileId=5880123"))
        assertEquals(PackLink.CurseForge, PackLink.parse("https://www.curseforge.com/minecraft/modpacks/all-the-mods-10/files/5880123"))
    }

    @Test
    fun otherHostsArePackFilesWithASafeName() {
        assertEquals(
            PackLink.File("https://github.com/me/pack/releases/download/v2/My%20Pack.mrpack", "My_Pack.mrpack"),
            PackLink.parse("https://github.com/me/pack/releases/download/v2/My%20Pack.mrpack"),
        )
        assertEquals(PackLink.File("https://example.com/p/pack.zip", "pack.zip"), PackLink.parse("https://example.com/p/pack.zip"))
    }

    @Test
    fun badLinksSayWhy() {
        assertEquals(PackLink.Bad(PackLinkProblem.NOT_A_LINK), PackLink.parse("optimization 8.43"))
        assertEquals(PackLink.Bad(PackLinkProblem.NOT_HTTPS), PackLink.parse("http://modrinth.com/modpack/optimization/version/x"))
        assertEquals(PackLink.Bad(PackLinkProblem.NOT_A_PACK), PackLink.parse("https://modrinth.com/mod/sodium/version/x"))
        assertEquals(PackLink.Bad(PackLinkProblem.NOT_A_PACK), PackLink.parse("https://example.com/readme.txt"))
    }
}
