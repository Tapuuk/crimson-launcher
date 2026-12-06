package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeHeapPolicy
import com.phonelauncher.app.ui.modpack.fitToPhone
import com.phonelauncher.core.model.InstanceSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class PackSettingsTest {
    @Test
    fun aPacksMemoryIsKeptOnlyWhenThePhoneCanGiveIt() {
        val heap = FakeHeapPolicy()
        val args = InstanceSettings(extraJvmArgs = listOf("-Dx=1"), jvmArgsOverride = true)
        val fits = args.copy(heapMbOverride = 3072, minHeapMbOverride = 1024)
        assertEquals(fits, fitToPhone(fits, heap, FakeData.device))
        assertEquals(args.copy(minHeapMbOverride = 1024), fitToPhone(fits.copy(heapMbOverride = 16_384), heap, FakeData.device))
        assertEquals(args, fitToPhone(fits.copy(heapMbOverride = 256, minHeapMbOverride = 128), heap, FakeData.device))
    }
}
