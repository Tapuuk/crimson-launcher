package com.phonelauncher.device

import com.phonelauncher.core.model.GpuVendor

object GpuParsing {
    private val GLES_VERSION = Regex("""OpenGL ES(?:-[A-Z]{2})?\s+(\d+)\.(\d+)""")

    /** Maps GL_VENDOR and GL_RENDERER (or a Vulkan device name) to a vendor. */
    fun vendor(vendorString: String, renderer: String): GpuVendor {
        val text = "$vendorString $renderer".lowercase()
        return when {
            "adreno" in text || "qualcomm" in text -> GpuVendor.QUALCOMM_ADRENO
            "mali" in text || "immortalis" in text || vendorString.trim().equals("ARM", ignoreCase = true) -> GpuVendor.ARM_MALI
            "powervr" in text || "imagination" in text -> GpuVendor.IMG_POWERVR
            "xclipse" in text -> GpuVendor.SAMSUNG_XCLIPSE
            "nvidia" in text || "tegra" in text || "geforce" in text -> GpuVendor.NVIDIA
            "intel" in text -> GpuVendor.INTEL
            else -> GpuVendor.OTHER
        }
    }

    /** Parses "OpenGL ES 3.2 V@0615.0 ..." into (3, 2); null when the string is not a GLES version. */
    fun glesVersion(glVersionString: String): Pair<Int, Int>? {
        val m = GLES_VERSION.find(glVersionString) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    fun extensions(glExtensions: String?): List<String> =
        glExtensions.orEmpty().split(' ').filter { it.isNotBlank() }.distinct()
}
