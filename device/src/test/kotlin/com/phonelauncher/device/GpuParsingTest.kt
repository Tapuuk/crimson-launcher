package com.phonelauncher.device

import com.phonelauncher.core.model.GpuVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpuParsingTest {
    @Test
    fun vendorFromRealRendererStrings() {
        assertEquals(GpuVendor.QUALCOMM_ADRENO, GpuParsing.vendor("Qualcomm", "Adreno (TM) 740"))
        assertEquals(GpuVendor.ARM_MALI, GpuParsing.vendor("ARM", "Mali-G57 MC2"))
        assertEquals(GpuVendor.ARM_MALI, GpuParsing.vendor("ARM", "Immortalis-G720 MC12"))
        assertEquals(GpuVendor.IMG_POWERVR, GpuParsing.vendor("Imagination Technologies", "PowerVR Rogue GE8320"))
        assertEquals(GpuVendor.SAMSUNG_XCLIPSE, GpuParsing.vendor("Samsung Electronics Co., Ltd.", "ANGLE (Samsung Xclipse 940) on Vulkan 1.3.279"))
        assertEquals(GpuVendor.NVIDIA, GpuParsing.vendor("NVIDIA Corporation", "NVIDIA Tegra"))
        assertEquals(GpuVendor.INTEL, GpuParsing.vendor("Intel", "Mesa Intel(R) UHD Graphics 620"))
        assertEquals(GpuVendor.QUALCOMM_ADRENO, GpuParsing.vendor("Google Inc. (Qualcomm)", "ANGLE (Qualcomm, Adreno (TM) 650, OpenGL ES 3.2)"))
        assertEquals(GpuVendor.OTHER, GpuParsing.vendor("Google Inc.", "Android Emulator OpenGL ES Translator"))
        assertEquals(GpuVendor.OTHER, GpuParsing.vendor("HUAWEI", "Maleoon 910"))
    }

    @Test
    fun glesVersionFromVersionString() {
        assertEquals(3 to 2, GpuParsing.glesVersion("OpenGL ES 3.2 V@0615.0 (GIT@1d1f9ad, I3e7cc3e0bb, 1667920000) (Date:11/08/22)"))
        assertEquals(3 to 1, GpuParsing.glesVersion("OpenGL ES 3.1 v1.r26p0-01rel0"))
        assertEquals(2 to 0, GpuParsing.glesVersion("OpenGL ES 2.0 build 1.9@4850647"))
        assertEquals(1 to 1, GpuParsing.glesVersion("OpenGL ES-CM 1.1"))
        assertNull(GpuParsing.glesVersion("4.6.0 NVIDIA 535.54"))
    }

    @Test
    fun extensionsAreSplitAndDeduplicated() {
        assertEquals(listOf("GL_OES_EGL_image", "GL_EXT_debug_marker"), GpuParsing.extensions(" GL_OES_EGL_image  GL_EXT_debug_marker GL_OES_EGL_image "))
        assertEquals(emptyList<String>(), GpuParsing.extensions(null))
    }
}
