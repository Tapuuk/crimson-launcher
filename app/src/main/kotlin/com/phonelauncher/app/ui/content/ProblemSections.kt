package com.phonelauncher.app.ui.content

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.GroupGap
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.InfoButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.WhySheet
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.core.model.Level

/**
 * The sections a mod list splits into: what won't work first, then warnings, then controller mods, then the rest.
 * Controller mods come last of the problems because they only clash with the launcher's own controller support.
 */
enum class ProblemSection { WONT_WORK, WARNINGS, CONTROLLER, OTHER }

fun problemSectionOf(level: Level?, controller: Boolean = false): ProblemSection = when {
    controller -> ProblemSection.CONTROLLER
    level == Level.BROKEN -> ProblemSection.WONT_WORK
    level == Level.RISKY -> ProblemSection.WARNINGS
    else -> ProblemSection.OTHER
}

/** The non-empty sections in display order, each keeping the order [this] already has. */
fun <T> List<T>.byProblem(controller: (T) -> Boolean = { false }, level: (T) -> Level?): List<Pair<ProblemSection, List<T>>> {
    val grouped = groupBy { problemSectionOf(level(it), controller(it)) }
    return ProblemSection.entries.mapNotNull { s -> grouped[s]?.let { s to it } }
}

@Composable
fun problemSectionTitle(section: ProblemSection, count: Int): String = when (section) {
    ProblemSection.WONT_WORK -> stringResource(R.string.problem_section_broken, count)
    ProblemSection.WARNINGS -> stringResource(R.string.problem_section_risky, count)
    ProblemSection.CONTROLLER -> stringResource(R.string.problem_section_controller)
    ProblemSection.OTHER -> stringResource(R.string.problem_section_other, count)
}

/** A section's title; the controller section adds an info button that says why its mods start turned off. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProblemSectionHeader(section: ProblemSection, count: Int, first: Boolean = false) {
    val title = problemSectionTitle(section, count)
    if (section != ProblemSection.CONTROLLER) {
        GroupHeader(title, first = first)
        return
    }
    var why by rememberSaveable { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = if (first) Space.s else GroupGap),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = LauncherColors.accentText,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        InfoButton(onClick = { why = true })
    }
    if (why) WhySheet(title = title, reasons = listOf(stringResource(R.string.problem_section_controller_why)), onDismiss = { why = false })
}
