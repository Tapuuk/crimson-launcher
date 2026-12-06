package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.Grass
import androidx.compose.material.icons.filled.Hardware
import androidx.compose.material.icons.filled.Texture
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Loader

/** An icon in a tinted shape, used as the leading art of rows and tiles. */
@Composable
fun IconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    shape: Shape = CircleShape,
    size: Dp = 40.dp,
) {
    Surface(color = container, contentColor = content, shape = shape, modifier = modifier.size(size)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(size * 0.5f))
        }
    }
}

class LoaderStyle(val icon: ImageVector, val polygon: RoundedPolygon, val container: Color, val content: Color)

/** Each loader gets its own shape, icon and color pair, so games tell apart at a glance without cover art. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun loaderStyle(loader: Loader): LoaderStyle {
    val c = MaterialTheme.colorScheme
    return when (loader) {
        Loader.VANILLA -> LoaderStyle(Icons.Filled.Grass, MaterialShapes.Clover4Leaf, c.primaryContainer, c.onPrimaryContainer)
        Loader.FABRIC -> LoaderStyle(Icons.Filled.Texture, MaterialShapes.Cookie9Sided, c.tertiaryContainer, c.onTertiaryContainer)
        Loader.QUILT -> LoaderStyle(Icons.Filled.ViewQuilt, MaterialShapes.Cookie4Sided, c.secondaryContainer, c.onSecondaryContainer)
        Loader.FORGE -> LoaderStyle(Icons.Filled.Hardware, MaterialShapes.Cookie7Sided, c.secondaryContainer, c.onSecondaryContainer)
        Loader.NEOFORGE -> LoaderStyle(Icons.Filled.Construction, MaterialShapes.Sunny, c.primaryContainer, c.onPrimaryContainer)
    }
}

/** Converts a normalized [0, 1] Material 3 [RoundedPolygon] into a reusable [Shape] allocated once. */
internal fun RoundedPolygon.toCachedShape(): Shape {
    val basePath = toPath()
    return object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            val path = android.graphics.Path(basePath)
            val matrix = android.graphics.Matrix()
            matrix.setScale(size.width, size.height)
            path.transform(matrix)
            return Outline.Generic(path.asComposePath())
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeClover4: Shape by lazy { MaterialShapes.Clover4Leaf.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCookie4: Shape by lazy { MaterialShapes.Cookie4Sided.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCookie6: Shape by lazy { MaterialShapes.Cookie6Sided.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCookie7: Shape by lazy { MaterialShapes.Cookie7Sided.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCookie9: Shape by lazy { MaterialShapes.Cookie9Sided.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCookie12: Shape by lazy { MaterialShapes.Cookie12Sided.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeSunny: Shape by lazy { MaterialShapes.Sunny.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCircle: Shape by lazy { MaterialShapes.Circle.toCachedShape() }

private fun loaderFrameShape(loader: Loader): Shape = when (loader) {
    Loader.VANILLA -> ShapeClover4
    Loader.FABRIC -> ShapeCookie9
    Loader.QUILT -> ShapeCookie4
    Loader.FORGE -> ShapeCookie7
    Loader.NEOFORGE -> ShapeSunny
}

/** Resolves the Material 3 Expressive frame shape for an instance icon; null uses its loader's signature shape. */
@Composable
fun instanceFrameShape(frame: IconFrame?, loader: Loader, size: Dp = 56.dp): Shape = when (frame) {
    null -> loaderFrameShape(loader)
    IconFrame.CLOVER_4 -> ShapeClover4
    IconFrame.COOKIE_4 -> ShapeCookie4
    IconFrame.COOKIE_6 -> ShapeCookie6
    IconFrame.COOKIE_7 -> ShapeCookie7
    IconFrame.COOKIE_9 -> ShapeCookie9
    IconFrame.COOKIE_12 -> ShapeCookie12
    IconFrame.SUNNY -> ShapeSunny
    IconFrame.CIRCLE -> ShapeCircle
    IconFrame.ROUNDED_SQUARE -> remember(size) { RoundedCornerShape(size * 0.28f) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoaderArt(loader: Loader, modifier: Modifier = Modifier, size: Dp = 56.dp, inverted: Boolean = false, frame: IconFrame? = null) {
    val s = loaderStyle(loader)
    IconBadge(
        icon = s.icon,
        container = if (inverted) s.content else s.container,
        content = if (inverted) s.container else s.content,
        shape = instanceFrameShape(frame, loader, size),
        size = size,
        modifier = modifier,
    )
}
