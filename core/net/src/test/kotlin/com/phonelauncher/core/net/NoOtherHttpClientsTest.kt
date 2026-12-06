package com.phonelauncher.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every network call must go through the guarded client this module provides. */
class NoOtherHttpClientsTest {
    private val forbidden = listOf(
        Regex("""\bOkHttpClient\s*\("""),
        Regex("""\bOkHttpClient\.Builder\s*\("""),
        Regex("""\.(network)?[iI]nterceptors\(\)\s*\.(clear|remove\w*)\b"""),
        Regex("""\.dns\s*\("""),
        Regex("""\bHttpURLConnection\b"""),
        Regex("""\bHttpsURLConnection\b"""),
        Regex("""\.openStream\s*\("""),
        Regex("""\.openConnection\s*\("""),
    )

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        return checkNotNull(dir) { "Repo root not found" }
    }

    /** Main-source files under [root], leaving out build output, hidden folders and any nested checkout (a directory holding its own `.git`). */
    private fun scannedSources(root: File): List<File> {
        val skip = setOf("third_party", "build", "removed")
        return root.walkTopDown()
            .onEnter { it.name !in skip && !it.name.startsWith(".") && (it == root || !File(it, ".git").exists()) }
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .filter { "${File.separator}src${File.separator}main${File.separator}" in it.path }
            .toList()
    }

    @Test
    fun scanLeavesOutNestedCheckoutsAndToolFolders() {
        val root = java.nio.file.Files.createTempDirectory("scan").toFile()
        try {
            fun source(path: String) = File(root, path).apply { parentFile.mkdirs(); writeText("class X") }
            val kept = source("app/src/main/A.kt")
            source("build/src/main/B.kt")
            source(".hidden/core/net/src/main/H.kt")
            source("worktrees/other/core/net/src/main/C.kt")
            File(root, "worktrees/other/.git").writeText("gitdir: elsewhere")
            source("nested/core/net/src/main/D.kt")
            File(root, "nested/.git").writeText("gitdir: elsewhere")
            source("linked/core/net/src/main/E.kt")
            File(root, "linked/.git").mkdirs()
            File(root, ".git").writeText("gitdir: elsewhere")
            assertEquals(listOf(kept), scannedSources(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun noModuleOutsideCoreNetBuildsItsOwnHttpClient() {
        val root = repoRoot()
        val ownMain = File(root, "core/net/src/main").canonicalFile
        val sources = scannedSources(root).filterNot { it.canonicalPath.startsWith(ownMain.path) }
        assertTrue("No sources scanned", sources.isNotEmpty())

        val hits = sources.flatMap { file ->
            val lines = file.readLines()
            forbiddenLines(lines.joinToString("\n")).map { i -> "${file.relativeTo(root)}:${i + 1}: ${lines[i].trim()}" }
        }
        assertTrue("Network calls outside :core:net:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun aLinkInAStringIsNotTakenForAComment() {
        assertEquals(listOf(0), forbiddenLines("""val c = URL("https://evil.example").openConnection()"""))
        assertEquals(listOf(0), forbiddenLines("""val c = URL('h' + "ttps://x").openStream() // note"""))
        assertEquals(emptyList<Int>(), forbiddenLines("""val ok = 1 // URL("https://evil.example").openConnection()"""))
        assertEquals(emptyList<Int>(), forbiddenLines("/* x.openConnection()\n still a comment .openStream() */ val a = \"//\""))
        assertEquals(listOf(1), forbiddenLines("val s = \"\"\"\n  // in a raw string \"\"\".let { it }; x.openConnection()"))
    }

    @Test
    fun removingTheGuardsInterceptorsIsCaught() {
        for (call in listOf("clear()", "remove(guard)", "removeAt(0)", "removeAll { true }", "removeIf { true }")) {
            assertEquals(call, listOf(0), forbiddenLines("builder.interceptors().$call"))
            assertEquals(call, listOf(0), forbiddenLines("builder.networkInterceptors().$call"))
        }
    }

    /** Lines of [source] whose code, with comments taken out and strings kept, matches a forbidden call. */
    private fun forbiddenLines(source: String): List<Int> =
        withoutComments(source).lines().withIndex().filter { (_, code) -> forbidden.any { it.containsMatchIn(code) } }.map { it.index }

    /** [source] with every comment turned to spaces, keeping line breaks so line numbers still match. */
    private fun withoutComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        fun at(token: String) = source.startsWith(token, i)
        while (i < source.length) {
            when {
                at("//") -> while (i < source.length && source[i] != '\n') { out.append(' '); i++ }
                at("/*") -> {
                    val end = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                    while (i < end) { out.append(if (source[i] == '\n') '\n' else ' '); i++ }
                }
                at("\"\"\"") -> {
                    val end = source.indexOf("\"\"\"", i + 3).let { if (it < 0) source.length else it + 3 }
                    out.append(source, i, end); i = end
                }
                source[i] == '"' || source[i] == '\'' -> {
                    val quote = source[i]
                    out.append(source[i++])
                    while (i < source.length && source[i] != quote && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < source.length) out.append(source[i++])
                        out.append(source[i++])
                    }
                    if (i < source.length && source[i] == quote) out.append(source[i++])
                }
                else -> out.append(source[i++])
            }
        }
        return out.toString()
    }
}
