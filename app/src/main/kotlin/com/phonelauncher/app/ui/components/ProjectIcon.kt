package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage

/** The app's guarded image loader; null (previews and tests) shows the fallback icon only. */
val LocalIconLoader = staticCompositionLocalOf<ImageLoader?> { null }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ProjectIconShape: Shape by lazy { MaterialShapes.Cookie4Sided.toCachedShape() }

/** A project's own icon, drawn over [fallback] in a Material 3 Expressive frame so the fallback shows while it loads or when it can't. */
@Composable
fun ProjectIcon(url: String?, fallback: ImageVector, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val loader = LocalIconLoader.current
    Box(modifier.size(size)) {
        IconBadge(fallback, shape = ProjectIconShape, size = size)
        if (url != null && loader != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                imageLoader = loader,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(ProjectIconShape),
            )
        }
    }
}
