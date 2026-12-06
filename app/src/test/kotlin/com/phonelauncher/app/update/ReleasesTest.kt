package com.phonelauncher.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    private val sha = "a".repeat(64)

    private fun asset(name: String, digest: String? = "sha256:$sha", url: String = "https://github.com/o/r/releases/download/t/$name") =
        """{"name":"$name","browser_download_url":"$url","size":10${digest?.let { ""","digest":"$it"""" } ?: ""}}"""

    private fun release(tag: String, vararg assets: String, prerelease: Boolean = true, draft: Boolean = false) =
        """{"tag_name":"$tag","prerelease":$prerelease,"draft":$draft,"assets":[${assets.joinToString(",")}]}"""

    @Test
    fun takesOnlyWellNamedApkAssets() {
        val body = "[" + listOf(
            release("test-aaa", asset("crimson-launcher-1300.apk"), asset("crimson-launcher-1300.apk.sha256"), asset("notes.txt")),
            release("test-bbb", asset("Crimson-Launcher-1400.apk"), asset("crimson-launcher-.apk"), asset("crimson-launcher-x1.apk"), asset("crimson-launcher-99999999999.apk")),
            release("v1", asset("crimson-launcher-1250.apk", digest = null), prerelease = false),
            release("old", asset("app-release.apk")),
            release("empty"),
            """{"tag_name":"noassets"}""",
            """{"assets":[${asset("crimson-launcher-5000.apk")}]}""",
            release("draft", asset("crimson-launcher-9000.apk"), draft = true),
            release("http", asset("crimson-launcher-8000.apk", url = "http://github.com/x.apk")),
        ).joinToString(",") + "]"
        val found = Releases.parse(body)!!
        assertEquals(listOf(1300, 1250), found.map { it.versionCode })
        assertEquals("test-aaa", found[0].tag)
        assertEquals(sha, found[0].sha256)
        assertNull(found[1].sha256)
        assertEquals("1.0.1299", found[0].versionName)
        assertEquals("1.0.1249", found[1].versionName)
    }

    @Test
    fun aVersionTagNamesTheVersion() {
        fun name(tag: String) = AppUpdate(1400, tag, "https://github.com/x.apk", null, 0).versionName
        assertEquals("1.0.0", name("v1.0.0"))
        assertEquals("1.0.1", name("v1.0.1"))
        assertEquals("1.2", name("1.2"))
        assertEquals("1.0.1399", name("v1"))
        assertEquals("1.0.1399", name("test-abc123"))
        assertEquals("1.0.1-beta", name("v1.0.1-beta"))
        assertEquals("1.2.0-beta.1", name("v1.2.0-beta.1"))
        assertEquals("1.0.1399", name("v1.2.0-"))
        assertEquals("1.0.1399", name("v1.2.0-beta 1"))
        assertEquals("1.0.0", AppUpdate(1, "test-abc", "https://github.com/x.apk", null, 0).versionName)
        assertEquals("1.0.0", AppUpdate(0, "test-abc", "https://github.com/x.apk", null, 0).versionName)
    }

    @Test
    fun malformedBodiesGiveNothing() {
        listOf("", "{}", "not json", """{"message":"Not Found"}""", "<html>").forEach {
            assertNull(it, Releases.parse(it))
        }
        assertTrue(Releases.parse("[1, \"x\", null]")!!.isEmpty())
    }

    @Test
    fun picksTheHighestAboveInstalled() {
        val list = listOf(1300, 1500, 1400).map { AppUpdate(it, "t$it", "https://x/$it", null, 0) }
        assertEquals(1500, Releases.pick(list, installed = 1296)?.versionCode)
        assertEquals(1500, Releases.pick(list, installed = 1499)?.versionCode)
        assertNull(Releases.pick(list, installed = 1500))
        assertNull(Releases.pick(list, installed = 2000))
        assertNull(Releases.pick(emptyList(), installed = 1))
    }

    @Test
    fun digestNeedsSha256AndFullHex() {
        assertEquals(sha, Releases.sha256Of("sha256:$sha"))
        assertEquals(sha, Releases.sha256Of("SHA256:${sha.uppercase()}"))
        assertNull(Releases.sha256Of("sha512:$sha"))
        assertNull(Releases.sha256Of("sha256:abc"))
        assertNull(Releases.sha256Of("sha256:${"g".repeat(64)}"))
        assertNull(Releases.sha256Of(sha))
        assertNull(Releases.sha256Of(null))
    }

    @Test
    fun throttleAllowsOneCheckEverySixHours() {
        val h = 60 * 60 * 1000L
        val last = 1_000_000_000_000L
        assertTrue(UpdateThrottle.due(0, last))
        assertFalse(UpdateThrottle.due(last, last))
        assertFalse(UpdateThrottle.due(last, last + 6 * h - 1))
        assertTrue(UpdateThrottle.due(last, last + 6 * h))
        assertTrue("a clock set back counts as due", UpdateThrottle.due(last, last - h))
    }
}
