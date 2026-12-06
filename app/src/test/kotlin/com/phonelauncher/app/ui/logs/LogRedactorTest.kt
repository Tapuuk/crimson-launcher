package com.phonelauncher.app.ui.logs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogRedactorTest {
    private val token = "eyJhbGciOiJIUzI1NiJ9.eyJ4dWlkIjoiMjUzNTQxMjM0NTY3ODkwMSJ9.c2lnbmF0dXJlX3BhcnQ"
    private val uuid = "069a79f444e94726a5befca90e38aaf5"
    private val dashed = "069a79f4-44e9-4726-a5be-fca90e38aaf5"
    private val xuid = "2535412345678901"
    private val secrets = mapOf(
        token to "<access token>",
        uuid to "<uuid>",
        dashed to "<uuid>",
        xuid to "<xuid>",
        "M1cr0s0ftAcct" to "<account id>",
        "Steve_99" to LogRedactor.PLAYER,
    )
    private val pkg = "com.phonelauncher.g"

    private fun redact(text: String, keepName: Boolean = false) = LogRedactor(secrets, pkg, keepName).redact(text)

    @Test
    fun tokensAndSessionIdsAreTakenOut() {
        assertEquals("--accessToken <access token> --version 1.20.1", redact("--accessToken $token --version 1.20.1"))
        assertEquals("(Session ID is token:<access token>:<uuid>)", redact("(Session ID is token:$token:$uuid)"))
        // Another account's token, which only the JWT shape and the session pattern give away.
        val other = "eyJraWQiOiJhYmMifQ.eyJzdWIiOiJvdGhlciJ9.b3RoZXJzaWduYXR1cmU"
        assertEquals("Session ID is token:<access token>:<uuid>", redact("Session ID is token:xyz123:abc"))
        assertEquals("token <access token>", redact("token $other"))
    }

    private fun unknown(text: String) = LogRedactor(emptyMap(), pkg, keepPlayerName = false).redact(text)

    @Test
    fun anAccessTokenArgumentGoesWithoutKnowingTheToken() {
        assertEquals("--username <player> --accessToken <access token> --version 1.8.9", unknown("--username Alex --accessToken 4f2c9d0e7b --version 1.8.9"))
        assertEquals("[--accessToken, <access token>, --userType, msa]", unknown("[--accessToken, 4f2c9d0e7b, --userType, msa]"))
        assertEquals("--accessToken \${auth_access_token}", unknown("--accessToken \${auth_access_token}"))
    }

    @Test
    fun anyJwtGoesWithoutKnowingTheToken() {
        assertEquals("Bearer <access token>, then <access token>.", unknown("Bearer eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2ln, then eyJ0.eyJ1.c."))
    }

    @Test
    fun aMicrosoftSignInCodeAndTokensGoWithoutKnowingThem() {
        assertEquals(
            "GET https://login.live.com/oauth20_desktop.srf?code=<access token>",
            unknown("GET https://login.live.com/oauth20_desktop.srf?code=M.C507_BAY.2.U.1a2b3c4d-5e6f-7a8b-9c0d-1e2f3a4b5c6d"),
        )
        assertEquals("https://x/?a=1&refresh_token=<access token>&b=2", unknown("https://x/?a=1&refresh_token=M.R3_BAY.-CabcDEF123456789&b=2"))
        assertEquals(
            """{"token_type":"bearer","access_token":"<access token>","refresh_token":"<access token>"}""",
            unknown("""{"token_type":"bearer","access_token":"EwBYA+l3BAAU","refresh_token":"M.R3_BAY.-Cabc"}"""),
        )
        assertEquals("kept <access token> here", unknown("kept M.C507_BAY.2.U.1a2b3c4d-5e6f-7a8b-9c0d here"))
        assertEquals("exit code: 1, code=2 and ?code is fine", unknown("exit code: 1, code=2 and ?code is fine"))
    }

    @Test
    fun aSessionIdLineGoesWholeWithoutKnowingTheAccount() {
        assertEquals(
            "[Client thread/INFO]: (Session ID is token:<access token>:<uuid>)",
            unknown("[Client thread/INFO]: (Session ID is token:0a1b2c3d4e5f6a7b:853c80ef3c3749fdaa49938b674adae6)"),
        )
    }

    @Test
    fun anXboxLiveHeaderGoesWithoutKnowingTheAccount() {
        assertEquals(
            "Authorization: XBL3.0 x=<uhs>;<access token>",
            unknown("Authorization: XBL3.0 x=12345678901234567890;eyJlbmMiOiJBMTI4Q0JDLUhTMjU2In0.c29tZQ.dG9rZW4"),
        )
        assertEquals("\"XBL3.0 x=<uhs>;<access token>\"", unknown("\"XBL3.0 x=abc;opaqueXstsToken\""))
    }

    @Test
    fun accountIdsAreTakenOut() {
        assertEquals("uuid <uuid>, <uuid>, xuid <xuid>, msa <account id>", redact("uuid $uuid, $dashed, xuid $xuid, msa M1cr0s0ftAcct"))
        assertEquals(
            "--uuid <uuid> --xuid <xuid> --clientId <client id> --userType msa",
            redact("--uuid 0123456789abcdef0123456789abcdef --xuid 2535999999999999 --clientId Y2xpZW50aWQ= --userType msa"),
        )
        assertEquals("--xuid 0 --uuid \${auth_uuid}", redact("--xuid 0 --uuid \${auth_uuid}"))
    }

    @Test
    fun emailsAreTakenOut() {
        assertEquals("Signed in as <email> (<email>)", redact("Signed in as steve.99+mc@outlook.com (a_b@mail.example.co.uk)"))
        val notMail = "net.minecraft.client.Minecraft@5f3a1b2c sodium@0.5.3 x@y"
        assertEquals(notMail, redact(notMail))
    }

    @Test
    fun theAppsFoldersAndTheUsersStorageBecomePlaceholders() {
        assertEquals(
            "Loading <app data>/files/instances/a/mods/sodium.jar from <app data>/cache and <app data>/x",
            redact("Loading /data/user/0/$pkg/files/instances/a/mods/sodium.jar from /data/data/$pkg/cache and /data/user_de/10/$pkg/x"),
        )
        assertEquals(
            "Screenshot saved to <storage>/Pictures/a.png, <storage>/Download, <storage>/x, <storage>",
            redact("Screenshot saved to /storage/emulated/0/Pictures/a.png, /sdcard/Download, /storage/self/primary/x, /storage/emulated/10"),
        )
        assertEquals("/data/user/0/$pkg.debug/files", redact("/data/user/0/$pkg.debug/files"))
    }

    @Test
    fun thePlayerNameGoesUnlessTheSettingKeepsIt() {
        val line = "[12:00:00] [Server thread/INFO]: Steve_99 joined the game --username Steve_99"
        assertEquals("[12:00:00] [Server thread/INFO]: <player> joined the game --username <player>", redact(line))
        assertEquals(line, redact(line, keepName = true))
        assertEquals("<access token> Steve_99", redact("$token Steve_99", keepName = true))
        assertEquals("--username <player>", redact("--username Alex_Other"))
    }

    @Test
    fun aRedactedLineKeepsNothingSecret() {
        val line = "Setting user: Steve_99 /data/user/0/$pkg/files $token $uuid $xuid me@example.com /storage/emulated/0"
        val out = redact(line)
        for (s in listOf("Steve_99", pkg, token, uuid, xuid, "me@example.com", "/storage/emulated/0")) assertFalse(s, s in out)
    }
}
