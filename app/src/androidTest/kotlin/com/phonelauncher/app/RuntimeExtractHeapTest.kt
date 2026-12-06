package com.phonelauncher.app

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.engine.runtime.RuntimeManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RuntimeExtractHeapTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The hosted runtimes are packed with xz's 64 MiB dictionary, which the decoder allocates whole. */
    @Test
    fun aRuntimePackedWithA64MiBDictionaryExtracts() {
        val archive = Base64.decode(DICT_64_MIB_TAR_XZ, Base64.DEFAULT)
        val target = File(context.cacheDir, "dict64-extract").apply { deleteRecursively(); mkdirs() }
        try {
            RuntimeManager.extractTarXz(archive.inputStream(), target)
            assertEquals("java\n", File(target, "jre/release").readText())
        } finally {
            target.deleteRecursively()
        }
    }

    private companion object {
        const val DICT_64_MIB_TAR_XZ =
            "/Td6WFoAAATm1rRGBMCkAYBQIQEcAAAAAAAAAL2nUrLgJ/8AnF0ANRyIyg7klLNKuEuPoA2TH61i" +
                "ZPVrJEIiDCC/OEnVCiIDkfLnVN1mTPTgI323Wa0rhiaTlZy8PzUu817QcJMgJeTqfPTVKJiG9dGz" +
                "jlRhg29GnAfRQksweBW1EG1QTDdha9drU/ZbFFbdxNDqptx5aWEMU0cfCs7N4BZ0C8IrRHtIvrD1" +
                "+AgfxdewB9dxPkOvTKnj2m082uGbAKkAAHjwLdAqYSoOAAHAAYBQAABSezhuscRn+wIAAAAABFla"
    }
}
