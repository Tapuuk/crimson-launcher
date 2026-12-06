package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** An [IconAction] with a small dot at its top end while [dot] is on, such as "a controller is connected". */
@Composable
fun BadgedIconAction(icon: ImageVector, label: String, onClick: () -> Unit, dot: Boolean, dotLabel: String, modifier: Modifier = Modifier) {
    BadgedBox(
        badge = { if (dot) Badge(Modifier.offset(x = (-6).dp, y = 6.dp).semantics { contentDescription = dotLabel }) },
        modifier = modifier,
    ) {
        IconAction(icon, label, onClick)
    }
}
