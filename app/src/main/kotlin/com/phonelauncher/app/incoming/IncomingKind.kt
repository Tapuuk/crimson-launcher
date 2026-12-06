package com.phonelauncher.app.incoming

import com.phonelauncher.content.modpack.ModpackFiles
import java.io.File

/** What a file opened from another app is for. */
internal enum class IncomingKind {
    MODPACK,
    /** Named like a modpack, but not one that can be read. */
    DAMAGED_MODPACK,
    UNSUPPORTED;

    companion object {
        fun of(isModpack: Boolean, namedMrpack: Boolean = false, mayBeModpack: Boolean = false): IncomingKind = when {
            isModpack -> MODPACK
            namedMrpack || mayBeModpack -> DAMAGED_MODPACK
            else -> UNSUPPORTED
        }

        fun namedMrpack(displayName: String?, mimeType: String?): Boolean =
            displayName.orEmpty().lowercase().endsWith(".mrpack") || mimeType == MRPACK_MIME

        /** A name a modpack could have; .jar files never are. */
        fun mayBeModpack(displayName: String?, mimeType: String?): Boolean {
            val name = displayName.orEmpty().lowercase()
            return name.endsWith(".mrpack") || name.endsWith(".zip") || mimeType == MRPACK_MIME || mimeType == "application/zip" ||
                mimeType == "application/x-zip-compressed"
        }

        /** True for an .mrpack, a CurseForge zip, or a Prism/MultiMC instance zip. */
        fun looksLikeModpack(file: File): Boolean = ModpackFiles.looksLikeModpack(file)

        const val MRPACK_MIME = "application/x-modrinth-modpack+zip"
    }
}
