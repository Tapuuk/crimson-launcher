package com.phonelauncher.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** Monochrome 24x24 marks for the game, its loaders and the modpack sites, drawn in-house and tinted like any Material icon. */
object BrandIcons {
    val Minecraft: ImageVector by lazy {
        icon("Minecraft") {
            facet(1f) {
                moveTo(12f, 2f); lineTo(21f, 7f); lineTo(12f, 12f); lineTo(3f, 7f); close()
            }
            facet(0.72f) {
                moveTo(3f, 8.6f); lineTo(11.2f, 13.2f); lineTo(11.2f, 22.4f); lineTo(3f, 17.6f); close()
            }
            facet(0.45f) {
                moveTo(12.8f, 13.2f); lineTo(21f, 8.6f); lineTo(21f, 17.6f); lineTo(12.8f, 22.4f); close()
            }
        }
    }

    val Fabric: ImageVector by lazy {
        icon("Fabric") {
            facet(1f, PathFillType.EvenOdd) {
                moveTo(3f, 10.5f); lineTo(10.5f, 3f); lineTo(16f, 3f); lineTo(21f, 8f)
                lineTo(21f, 13.5f); lineTo(13.5f, 21f); lineTo(8f, 21f); lineTo(3f, 16f); close()
                for (i in 0 until 4) {
                    val cx = 8.2f + i * 2.55f
                    val cy = 15.8f - i * 2.55f
                    moveTo(cx - 0.9f, cy); lineTo(cx, cy - 0.9f); lineTo(cx + 0.9f, cy); lineTo(cx, cy + 0.9f); close()
                }
            }
            facet(0.55f) {
                moveTo(16f, 3f); lineTo(21f, 8f); lineTo(16f, 8f); close()
            }
        }
    }

    val Quilt: ImageVector by lazy {
        icon("Quilt") {
            patch(12f, 6.5f, 1f)
            patch(6.5f, 12f, 0.6f)
            patch(17.5f, 12f, 0.6f)
            patch(12f, 17.5f, 1f)
        }
    }

    val Forge: ImageVector by lazy {
        icon("Forge") {
            facet(1f) {
                moveTo(2f, 5f); lineTo(22f, 5f); lineTo(22f, 10f); lineTo(16.5f, 10f)
                lineTo(15f, 12f); lineTo(15f, 15f); lineTo(18.5f, 18f); lineTo(18.5f, 20.5f)
                lineTo(5.5f, 20.5f); lineTo(5.5f, 18f); lineTo(9f, 15f); lineTo(9f, 12f)
                lineTo(7.5f, 10f); lineTo(6.5f, 10f)
                quadTo(3f, 9.5f, 2f, 6.5f); close()
            }
        }
    }

    val NeoForge: ImageVector by lazy {
        icon("NeoForge") {
            facet(1f, PathFillType.EvenOdd) {
                moveTo(3f, 2.5f); lineTo(9f, 7.5f); lineTo(15f, 7.5f); lineTo(21f, 2.5f)
                lineTo(20.5f, 12.5f); lineTo(12f, 21.5f); lineTo(3.5f, 12.5f); close()
                moveTo(7.2f, 11.5f); lineTo(10.6f, 12.8f); lineTo(8.8f, 14.6f); close()
                moveTo(16.8f, 11.5f); lineTo(15.2f, 14.6f); lineTo(13.4f, 12.8f); close()
            }
            facet(0.55f) {
                moveTo(4.6f, 5f); lineTo(8f, 7.9f); lineTo(5f, 10f); close()
                moveTo(19.4f, 5f); lineTo(19f, 10f); lineTo(16f, 7.9f); close()
            }
        }
    }

    val Modrinth: ImageVector by lazy {
        icon("Modrinth") {
            facet(1f) {
                ringArc(12f, 12f, 10f, 7.8f, -60f, 300f)
                ringArc(12f, 12f, 5.9f, 4.1f, 0f, 270f)
                val a = Math.toRadians(-45.0)
                val (dx, dy) = cos(a).toFloat() to sin(a).toFloat()
                val (nx, ny) = -dy * 0.85f to dx * 0.85f
                moveTo(12f - dx * 2.0f + nx, 12f - dy * 2.0f + ny)
                lineTo(12f + dx * 2.0f + nx, 12f + dy * 2.0f + ny)
                lineTo(12f + dx * 2.0f - nx, 12f + dy * 2.0f - ny)
                lineTo(12f - dx * 2.0f - nx, 12f - dy * 2.0f - ny)
                close()
            }
            facet(1f, PathFillType.EvenOdd) {
                circle(12f + 0.707f * 2.9f, 12f - 0.707f * 2.9f, 1.7f)
                circle(12f + 0.707f * 2.9f, 12f - 0.707f * 2.9f, 0.7f)
            }
        }
    }

    val ATLauncher: ImageVector by lazy {
        icon("ATLauncher") {
            facet(1f, PathFillType.EvenOdd) {
                moveTo(5f, 2f); lineTo(19f, 2f); quadTo(22f, 2f, 22f, 5f); lineTo(22f, 19f)
                quadTo(22f, 22f, 19f, 22f); lineTo(5f, 22f); quadTo(2f, 22f, 2f, 19f)
                lineTo(2f, 5f); quadTo(2f, 2f, 5f, 2f); close()
                moveTo(4.5f, 18f); lineTo(8f, 6f); lineTo(10f, 6f); lineTo(13.5f, 18f)
                lineTo(11.5f, 18f); lineTo(10.8f, 15.4f); lineTo(7.2f, 15.4f); lineTo(6.5f, 18f); close()
                moveTo(7.7f, 13.6f); lineTo(10.3f, 13.6f); lineTo(9f, 9.2f); close()
                moveTo(13.5f, 6f); lineTo(20f, 6f); lineTo(20f, 8f); lineTo(17.75f, 8f)
                lineTo(17.75f, 18f); lineTo(15.75f, 18f); lineTo(15.75f, 8f); lineTo(13.5f, 8f); close()
            }
        }
    }

    val Technic: ImageVector by lazy {
        icon("Technic") {
            facet(1f, PathFillType.EvenOdd) {
                polygon(12f, 12f, 10.5f, 6, 0f)
                polygon(12f, 12f, 7.4f, 6, 0f)
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0)
                    circle(12f + 8.9f * cos(a).toFloat(), 12f + 8.9f * sin(a).toFloat(), 0.8f)
                }
            }
            facet(1f, PathFillType.EvenOdd) {
                polygon(12f, 12f, 4.6f, 6, 30f)
                circle(12f, 12f, 2f)
            }
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name = "Brand.$name", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .apply(block)
            .build()

    private fun ImageVector.Builder.facet(alpha: Float, fill: PathFillType = PathFillType.NonZero, body: PathBuilder.() -> Unit) {
        path(fill = SolidColor(Color.Black), fillAlpha = alpha, pathFillType = fill, pathBuilder = body)
    }

    private fun ImageVector.Builder.patch(cx: Float, cy: Float, alpha: Float) = facet(alpha) {
        val r = 4.8f
        moveTo(cx, cy - r); lineTo(cx + r, cy); lineTo(cx, cy + r); lineTo(cx - r, cy); close()
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcToRelative(r, r, 0f, true, true, 2 * r, 0f)
        arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
        close()
    }

    private fun PathBuilder.polygon(cx: Float, cy: Float, r: Float, sides: Int, startDeg: Float) {
        for (i in 0 until sides) {
            val a = Math.toRadians((startDeg + i * 360.0 / sides))
            val x = cx + r * cos(a).toFloat()
            val y = cy + r * sin(a).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    private fun PathBuilder.ringArc(cx: Float, cy: Float, outer: Float, inner: Float, startDeg: Float, sweepDeg: Float) {
        fun pt(r: Float, deg: Float): Pair<Float, Float> {
            val a = Math.toRadians(deg.toDouble())
            return (cx + r * cos(a).toFloat()) to (cy + r * sin(a).toFloat())
        }
        val large = sweepDeg > 180f
        val (x0, y0) = pt(outer, startDeg)
        val (x1, y1) = pt(outer, startDeg + sweepDeg)
        val (x2, y2) = pt(inner, startDeg + sweepDeg)
        val (x3, y3) = pt(inner, startDeg)
        moveTo(x0, y0)
        arcTo(outer, outer, 0f, large, true, x1, y1)
        lineTo(x2, y2)
        arcTo(inner, inner, 0f, large, false, x3, y3)
        close()
    }
}
