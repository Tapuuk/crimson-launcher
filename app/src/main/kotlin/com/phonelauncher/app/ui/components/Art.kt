package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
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
import com.phonelauncher.core.model.ModSource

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
        Loader.VANILLA -> LoaderStyle(loaderIcon(loader), MaterialShapes.Clover4Leaf, c.primaryContainer, c.onPrimaryContainer)
        Loader.FABRIC -> LoaderStyle(loaderIcon(loader), MaterialShapes.Cookie9Sided, c.tertiaryContainer, c.onTertiaryContainer)
        Loader.QUILT -> LoaderStyle(loaderIcon(loader), MaterialShapes.Cookie4Sided, c.secondaryContainer, c.onSecondaryContainer)
        Loader.FORGE -> LoaderStyle(loaderIcon(loader), MaterialShapes.Cookie7Sided, c.secondaryContainer, c.onSecondaryContainer)
        Loader.NEOFORGE -> LoaderStyle(loaderIcon(loader), MaterialShapes.Sunny, c.primaryContainer, c.onPrimaryContainer)
    }
}

fun loaderIcon(loader: Loader): ImageVector = when (loader) {
    Loader.VANILLA -> BrandIcons.Minecraft
    Loader.FABRIC -> BrandIcons.Fabric
    Loader.QUILT -> BrandIcons.Quilt
    Loader.FORGE -> BrandIcons.Forge
    Loader.NEOFORGE -> BrandIcons.NeoForge
}

/** The mark of a site modpacks come from; sites without one share the generic package icon. */
fun sourceIcon(source: ModSource): ImageVector = when (source) {
    ModSource.MODRINTH -> BrandIcons.Modrinth
    ModSource.ATLAUNCHER -> BrandIcons.ATLauncher
    ModSource.TECHNIC -> BrandIcons.Technic
    else -> Icons.Filled.Inventory2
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

/** The frame an instance icon gets when it stores none. */
fun defaultIconFrame(loader: Loader): IconFrame = when (loader) {
    Loader.VANILLA -> IconFrame.CLOVER_4
    Loader.FABRIC -> IconFrame.COOKIE_9
    Loader.QUILT -> IconFrame.COOKIE_4
    Loader.FORGE -> IconFrame.COOKIE_7
    Loader.NEOFORGE -> IconFrame.SUNNY
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun framePolygon(frame: IconFrame): RoundedPolygon? = when (frame) {
    IconFrame.CLOVER_4 -> MaterialShapes.Clover4Leaf
    IconFrame.COOKIE_4 -> MaterialShapes.Cookie4Sided
    IconFrame.COOKIE_6 -> MaterialShapes.Cookie6Sided
    IconFrame.COOKIE_7 -> MaterialShapes.Cookie7Sided
    IconFrame.COOKIE_9 -> MaterialShapes.Cookie9Sided
    IconFrame.COOKIE_12 -> MaterialShapes.Cookie12Sided
    IconFrame.SUNNY -> MaterialShapes.Sunny
    IconFrame.CIRCLE -> MaterialShapes.Circle
    IconFrame.ROUNDED_SQUARE -> null
}

/** Android [android.graphics.Path] for [frame] (or [loader]'s default) sized to [sizePx] square. */
internal fun frameAndroidPath(frame: IconFrame?, loader: Loader, sizePx: Float): android.graphics.Path {
    val poly = framePolygon(frame ?: defaultIconFrame(loader))
    if (poly != null) {
        val path = poly.toPath()
        val matrix = android.graphics.Matrix()
        matrix.setScale(sizePx, sizePx)
        path.transform(matrix)
        return path
    }
    val corner = sizePx * 0.28f
    return android.graphics.Path().apply {
        addRoundRect(0f, 0f, sizePx, sizePx, corner, corner, android.graphics.Path.Direction.CW)
    }
}

/** Resolves the Material 3 Expressive frame shape for an instance icon; null uses its loader's signature shape. */
@Composable
fun instanceFrameShape(frame: IconFrame?, loader: Loader, size: Dp = 56.dp): Shape = when (frame ?: defaultIconFrame(loader)) {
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
