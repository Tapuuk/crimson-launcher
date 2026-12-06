package com.phonelauncher.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun apk() = tmp.newFile("a.apk").apply { writeText("apk bytes") }

    @Test
    fun matchingDigestAndSignerPasses() {
        val f = apk()
        assertNull(ApkCheck.refusal(f, ApkCheck.fileSha256(f), FakeSigners()))
        assertNull("no digest on the release skips only the digest check", ApkCheck.refusal(f, null, FakeSigners()))
    }

    @Test
    fun digestMismatchIsRefused() {
        assertEquals(Refusal.DIGEST_MISMATCH, ApkCheck.refusal(apk(), "0".repeat(64), FakeSigners()))
    }

    @Test
    fun otherSignerIsRefused() {
        val f = apk()
        assertEquals(Refusal.OTHER_SIGNER, ApkCheck.refusal(f, null, FakeSigners(archive = "com.phonelauncher" to setOf("other"))))
        assertEquals(Refusal.OTHER_SIGNER, ApkCheck.refusal(f, null, FakeSigners(archive = "com.phonelauncher" to emptySet())))
        assertEquals(Refusal.OTHER_SIGNER, ApkCheck.refusal(f, null, FakeSigners(installed = emptySet())))
    }

    @Test
    fun otherPackageOrUnreadableApkIsRefused() {
        val f = apk()
        assertEquals(Refusal.OTHER_APP, ApkCheck.refusal(f, null, FakeSigners(archive = "com.evil" to setOf("key"))))
        assertEquals(Refusal.UNREADABLE, ApkCheck.refusal(f, null, FakeSigners(archive = null)))
        assertEquals(Refusal.UNREADABLE, ApkCheck.refusal(f, null, FakeSigners(archiveVersionCode = null)))
    }

    @Test
    fun downgradeOrMisnamedVersionCodeIsRefused() {
        val f = apk()
        assertEquals(Refusal.WRONG_VERSION, ApkCheck.refusal(f, null, FakeSigners(archiveVersionCode = 1296L, installedVersionCode = 1296L)))
        assertEquals(Refusal.WRONG_VERSION, ApkCheck.refusal(f, null, FakeSigners(archiveVersionCode = 1200L, installedVersionCode = 1296L)))
        assertEquals(
            Refusal.WRONG_VERSION,
            ApkCheck.refusal(f, null, FakeSigners(archiveVersionCode = 1300L, installedVersionCode = 1296L), expectedVersionCode = 1310L),
        )
        assertNull(
            ApkCheck.refusal(f, null, FakeSigners(archiveVersionCode = 1310L, installedVersionCode = 1296L), expectedVersionCode = 1310L),
        )
    }

    @Test
    fun sha256OfAKnownFile() {
        val f = tmp.newFile("abc").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ApkCheck.fileSha256(f))
    }
}
