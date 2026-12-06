package com.phonelauncher.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Guardrails keeping spatial springs from feeding unclamped negative Dp into Compose layout modifiers. */
class MotionSafetyTest {
    private val rawDpAnim = Regex("""\banimateDpAsState\b""")

    @Test
    fun screensAndComponentsUseNonNegativeDpAnimation() {
        val roots = listOf(File("src/main/kotlin"), File("src/debug/kotlin"))
        val allowed = File("src/main/kotlin/com/phonelauncher/app/ui/motion/AppMotion.kt").canonicalFile
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue("no sources found from ${File(".").absolutePath}", files.size > 50)
        val offenders = files
            .filterNot { it.canonicalFile == allowed }
            .filter { rawDpAnim.containsMatchIn(it.readText()) }
            .map { it.path }
        assertTrue(
            "Use AppMotion.animateNonNegativeDpAsState instead of raw animateDpAsState:\n${offenders.joinToString("\n")}",
            offenders.isEmpty(),
        )
    }

    @Test
    fun appMotionClampsAnimatedDp() {
        val text = File("src/main/kotlin/com/phonelauncher/app/ui/motion/AppMotion.kt").readText()
        assertTrue("AppMotion must expose animateNonNegativeDpAsState", "fun animateNonNegativeDpAsState(" in text)
        assertTrue("AppMotion.animateNonNegativeDpAsState must clamp to min", "coerceAtLeast(min)" in text)
    }
}
