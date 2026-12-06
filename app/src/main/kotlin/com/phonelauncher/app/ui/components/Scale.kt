package com.phonelauncher.app.ui.components

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The size of every control, by role. A role has one height on every screen; only the icon and the color change.
 * Screens never set these: the bricks do, and `BricksOnlyTest` fails when a screen sizes a button itself.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object Scale {
    /** [MainButton], [SecondaryButton], [MainSplitButton] and a [MainFab]: M3 medium, 56 dp. */
    val Button: Dp = ButtonDefaults.MediumContainerHeight

    /** A tonal text button at the end of a row ([RowButton]) and a [DialogButton]: M3 small, 40 dp. */
    val RowButton: Dp = ButtonDefaults.MinHeight

    /** Every round icon button ([IconAction], [IconToggle], [InlineIcon], [InfoButton]): M3 small, 40 dp, with a 48 dp touch target. */
    val IconButton: Dp = 40.dp

    /** An icon button inside a floating toolbar ([ToolbarIcon]): 48 dp. */
    val ToolbarIcon: Dp = 48.dp

    /** A filter chip ([BrickChip]): 32 dp. */
    val Chip: Dp = FilterChipDefaults.Height

    /** The widest a chip grows before its label is cut. */
    val ChipMaxWidth: Dp = 200.dp

    /** A [BottomActionBar] holding one row of buttons. */
    val BottomBar: Dp = Button + Space.m * 2

    /** The logo beside the brand name in the home top bar. */
    val Logo: Dp = 32.dp

    /** Standard minimum touch target for interactive elements: 48 dp. */
    val TouchTarget: Dp = 48.dp

    /** Leading badge, icon, or row progress indicator in a list row: 40 dp. */
    val RowIcon: Dp = 40.dp

    /** Header icon or thumbnail in a detail bottom sheet: 64 dp. */
    val SheetIcon: Dp = 64.dp

    /** Compact progress indicator inside a top bar or trailing row slot: 24 dp. */
    val InlineLoading: Dp = 24.dp

    /** Bottom snackbar offset above a floating action button: 72 dp. */
    val FabSnackbarOffset: Dp = Button + PageMargin

    /** Bottom list clearance below the last row on screens with a floating action button: 112 dp. */
    val FabClearance: Dp = Button + PageMargin * 2 + Space.xl

    /** Maximum content width for focused forms, wizards, and centered progress cards: 560 dp. */
    val NarrowPageMaxWidth: Dp = 560.dp

    /** Maximum content width for standard grouped lists and detail pages: 720 dp. */
    val PageMaxWidth: Dp = 720.dp

    /** Maximum content width for wide settings, licenses, and session pages: 840 dp. */
    val WidePageMaxWidth: Dp = 840.dp

    /** A key of the controller keyboard ([PadKeyboard]): 44 dp, 36 dp over the game. */
    val Key: Dp = 44.dp
    val KeyCompact: Dp = 36.dp

    /** An icon on a controller keyboard key. */
    val KeyIcon: Dp = 20.dp

    /** The widest the controller keyboard grows. */
    val KeyboardMaxWidth: Dp = 720.dp
}
