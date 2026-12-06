package com.phonelauncher.app.ui.theme

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Typeface
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak

/** The device's configured font families, as SystemUI reads them; null means the platform default. */
data class SystemFonts(val headline: String?, val headlineMedium: String?, val body: String?) {
    companion object {
        // Pass an app or activity Resources: Resources.getSystem() is the zygote's copy and
        // misses runtime overlays, which is how Settings applies a font choice.
        fun read(res: Resources) = SystemFonts(
            headline = configured(res, "config_headlineFontFamily"),
            headlineMedium = configured(res, "config_headlineFontFamilyMedium"),
            body = configured(res, "config_bodyFontFamily"),
        )

        @SuppressLint("DiscouragedApi")
        private fun configured(res: Resources, key: String): String? {
            val id = res.getIdentifier(key, "string", "android")
            if (id == 0) return null
            return installed(runCatching { res.getString(id) }.getOrNull())
        }

        // An unknown family name resolves to the default face, so that counts as no override.
        internal fun installed(name: String?): String? =
            name?.trim()?.takeIf { it.isNotEmpty() && Typeface.create(it, Typeface.NORMAL) != Typeface.DEFAULT }
    }
}

// One entry per weight so Compose's matcher, and the user's font weight adjustment, pick the
// nearest one; a variable system font renders each weight exactly. Devices with a separate
// medium face (config_headlineFontFamilyMedium) get it for weight 500.
internal fun deviceFamily(name: String?, medium: String? = null): FontFamily = if (name == null) {
    FontFamily.Default
} else {
    FontFamily(
        (100..900 step 100).map { w ->
            Font(DeviceFontFamilyName(if (w == 500 && medium != null) medium else name), FontWeight(w))
        },
    )
}

// Long words (German compounds at large font sizes) break at hyphenation points instead of mid-word; headings
// keep whole words.
private fun TextStyle.with(family: FontFamily, emphasized: Boolean = false, lineBreak: LineBreak = this.lineBreak): TextStyle {
    val weight = (fontWeight ?: FontWeight.Normal).weight
    return copy(
        fontFamily = family,
        fontWeight = FontWeight(if (emphasized) (weight + 100).coerceAtMost(900) else weight),
        hyphens = if (lineBreak == LineBreak.Heading) Hyphens.None else Hyphens.Auto,
        lineBreak = lineBreak,
    )
}

internal fun launcherTypography(fonts: SystemFonts): Typography {
    val head = deviceFamily(fonts.headline, fonts.headlineMedium)
    val body = deviceFamily(fonts.body)
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.with(head, lineBreak = LineBreak.Heading),
        displayMedium = base.displayMedium.with(head, lineBreak = LineBreak.Heading),
        displaySmall = base.displaySmall.with(head, lineBreak = LineBreak.Heading),
        headlineLarge = base.headlineLarge.with(head, lineBreak = LineBreak.Heading),
        headlineMedium = base.headlineMedium.with(head, lineBreak = LineBreak.Heading),
        headlineSmall = base.headlineSmall.with(head, lineBreak = LineBreak.Heading),
        titleLarge = base.titleLarge.with(head, lineBreak = LineBreak.Heading),
        titleMedium = base.titleMedium.with(head, lineBreak = LineBreak.Paragraph),
        titleSmall = base.titleSmall.with(head, lineBreak = LineBreak.Paragraph),
        bodyLarge = base.bodyLarge.with(body, lineBreak = LineBreak.Paragraph),
        bodyMedium = base.bodyMedium.with(body, lineBreak = LineBreak.Paragraph),
        bodySmall = base.bodySmall.with(body, lineBreak = LineBreak.Paragraph),
        labelLarge = base.labelLarge.with(body),
        labelMedium = base.labelMedium.with(body),
        labelSmall = base.labelSmall.with(body),
        displayLargeEmphasized = base.displayLarge.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        displayMediumEmphasized = base.displayMedium.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        displaySmallEmphasized = base.displaySmall.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        headlineLargeEmphasized = base.headlineLarge.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        headlineMediumEmphasized = base.headlineMedium.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        headlineSmallEmphasized = base.headlineSmall.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        titleLargeEmphasized = base.titleLarge.with(head, emphasized = true, lineBreak = LineBreak.Heading),
        titleMediumEmphasized = base.titleMedium.with(head, emphasized = true, lineBreak = LineBreak.Paragraph),
        titleSmallEmphasized = base.titleSmall.with(head, emphasized = true, lineBreak = LineBreak.Paragraph),
        bodyLargeEmphasized = base.bodyLarge.with(body, emphasized = true, lineBreak = LineBreak.Paragraph),
        bodyMediumEmphasized = base.bodyMedium.with(body, emphasized = true, lineBreak = LineBreak.Paragraph),
        bodySmallEmphasized = base.bodySmall.with(body, emphasized = true, lineBreak = LineBreak.Paragraph),
        labelLargeEmphasized = base.labelLarge.with(body, emphasized = true),
        labelMediumEmphasized = base.labelMedium.with(body, emphasized = true),
        labelSmallEmphasized = base.labelSmall.with(body, emphasized = true),
    )
}
