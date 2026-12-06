package com.phonelauncher.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule

/**
 * What TalkBack needs from a screen: every action has a name and a 48dp target, and checkboxes and switches say whether they're on.
 * Text clipping at large fonts isn't checked here because Robolectric doesn't measure text.
 */
object A11yAudit {
    private const val MIN_TARGET_DP = 48f
    private val STATEFUL = setOf(Role.Checkbox, Role.Switch)

    fun issues(compose: ComposeContentTestRule): List<String> {
        compose.waitForIdle()
        val merged = compose.onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes(atLeastOneRootRequired = false)
        return targets(merged).distinct()
    }

    private fun SemanticsNode.hidden() =
        config.contains(SemanticsProperties.InvisibleToUser) || config.contains(SemanticsProperties.HideFromAccessibility) || boundsInRoot.isEmpty

    private fun SemanticsNode.label(): String? {
        val parts = listOfNotNull(
            config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
            config.getOrNull(SemanticsProperties.EditableText)?.text,
        ).filter { it.isNotBlank() }
        return parts.joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun SemanticsNode.describe() = "${config.getOrNull(SemanticsProperties.Role) ?: "node"} '${label() ?: ""}'"

    private fun targets(nodes: List<SemanticsNode>): List<String> = nodes.filter {
        !it.hidden() && (it.config.contains(SemanticsActions.OnClick) || it.config.contains(SemanticsActions.OnLongClick))
    }.flatMap { node ->
        val density = node.layoutInfo.density.density
        val touch = node.touchBoundsInRoot
        val w = maxOf(node.size.width.toFloat(), touch.width) / density
        val h = maxOf(node.size.height.toFloat(), touch.height) / density
        listOfNotNull(
            if (node.label() == null) "unlabeled ${node.describe()} at ${node.boundsInRoot.dp(density)}" else null,
            if (node.config.getOrNull(SemanticsProperties.Role) in STATEFUL && !node.config.contains(SemanticsProperties.ToggleableState) && !node.config.contains(SemanticsProperties.Selected)) "no checked state on ${node.describe()}" else null,
            if (w < MIN_TARGET_DP - 0.5f || h < MIN_TARGET_DP - 0.5f) "small ${node.describe()} ${w.toInt()}x${h.toInt()}dp" else null,
        )
    }


    private fun Rect.dp(density: Float) = "(${(left / density).toInt()},${(top / density).toInt()} ${(width / density).toInt()}x${(height / density).toInt()}dp)"
}
