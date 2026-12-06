package com.phonelauncher.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Screens are built from the bricks in ui/components only. */
class BricksOnlyTest {
    private val raw = listOf(
        "Button", "FilledTonalButton", "OutlinedButton", "ElevatedButton", "TextButton",
        "IconButton", "FilledIconButton", "FilledTonalIconButton", "OutlinedIconButton",
        "IconToggleButton", "FilledIconToggleButton", "FilledTonalIconToggleButton", "OutlinedIconToggleButton",
        "Card", "ElevatedCard", "OutlinedCard",
        "ListItem", "SegmentedListItem",
        "AlertDialog", "BasicAlertDialog", "ModalBottomSheet",
        "FilterChip", "AssistChip", "SuggestionChip", "InputChip", "ElevatedFilterChip", "ElevatedAssistChip", "ElevatedSuggestionChip",
        "TextField", "OutlinedTextField", "SecureTextField", "OutlinedSecureTextField",
        "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton", "ExtendedFloatingActionButton",
        "MediumExtendedFloatingActionButton", "LargeExtendedFloatingActionButton", "SmallExtendedFloatingActionButton",
    )
    private val importLine = Regex("""^import androidx\.compose\.material3\.(\w+|\*)(\s+as\s+\w+)?\s*$""")
    private val qualified = Regex("""androidx\.compose\.material3\.(\w+)\s*\(""")

    @Test
    fun screensUseOnlyBricks() {
        val roots = listOf(File("src/main/kotlin"), File("src/debug/kotlin"))
        val components = File("src/main/kotlin/com/phonelauncher/app/ui/components").absoluteFile
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue("no sources found from ${File(".").absolutePath}", files.size > 50)
        val offenders = files
            .filterNot { it.absoluteFile.startsWith(components) }
            .flatMap { file ->
                val text = file.readText()
                val imported = text.lines().mapNotNull { importLine.matchEntire(it.trim())?.groupValues?.get(1) }
                (imported + qualified.findAll(text).map { it.groupValues[1] })
                    .filter { it == "*" || it in raw }
                    .map { "${file.path}: $it" }
            }
        assertTrue("Use the bricks in ui/components instead of raw Material 3 components:\n${offenders.joinToString("\n")}", offenders.isEmpty())
    }

    private val sizeDefaults = Regex("""\b(ButtonDefaults|SplitButtonDefaults|IconButtonDefaults|FilterChipDefaults)\b""")
    private val control = Regex("""\b(MainButton|SecondaryButton|RowButton|DialogButton|MainSplitButton|MainFab|IconAction|EditableIconAction|IconToggle|InlineIcon|ToolbarIcon|InfoButton|BrickChip)\s*\(""")
    private val sizing = Regex("""\.(size|height|heightIn|width|widthIn|defaultMinSize|sizeIn|requiredSize|requiredHeight|requiredWidth|scale)\(""")

    /** A control has one size per role, set in ui/components (see [com.phonelauncher.app.ui.components.Scale]); screens never size it. */
    @Test
    fun screensDoNotSizeControls() {
        val roots = listOf(File("src/main/kotlin"), File("src/debug/kotlin"))
        val components = File("src/main/kotlin/com/phonelauncher/app/ui/components").absoluteFile
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
            .filterNot { it.absoluteFile.startsWith(components) }
        val offenders = files.flatMap { file ->
            val text = file.readText()
            val found = mutableListOf<String>()
            text.lines().forEachIndexed { i, line ->
                if (sizeDefaults.containsMatchIn(line)) found += "${file.path}:${i + 1}: size defaults belong in ui/components"
            }
            control.findAll(text).forEach { m ->
                if (text.substring(maxOf(0, m.range.first - 5), m.range.first).endsWith("fun ")) return@forEach
                val call = callArguments(text, m.range.last + 1)
                if (sizing.containsMatchIn(call)) found += "${file.path}:${text.take(m.range.first).count { it == '\n' } + 1}: ${m.groupValues[1]} sets its own size"
            }
            found
        }
        assertTrue("Screens must not size controls; use the bricks and Scale:\n${offenders.joinToString("\n")}", offenders.isEmpty())
    }

    /** The text between the parentheses of a call, without the bodies of its lambdas. */
    private fun callArguments(text: String, start: Int): String {
        val out = StringBuilder()
        var parens = 1
        var braces = 0
        var i = start
        while (i < text.length && parens > 0) {
            val c = text[i]
            when (c) {
                '(' -> parens++
                ')' -> parens--
                '{' -> braces++
                '}' -> braces--
            }
            if (braces == 0 && c != '{' && c != '}' && parens > 0) out.append(c)
            i++
        }
        return out.toString()
    }
}
