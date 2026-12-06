package com.phonelauncher.autosetup

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MemoryShortfall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeapPolicyImplTest {
    private val policy = HeapPolicyImpl()

    private fun phone(totalMem: Long, is64Bit: Boolean = true) =
        Fixtures.device("ram$totalMem", totalMem, is64Bit = is64Bit, abis = if (is64Bit) listOf(Abi.ARM64_V8A) else listOf(Abi.ARMEABI_V7A))

    // totalMem as Android reports it: a bit under the nominal size.
    private val phones = listOf(
        Triple("2 GB", 1_876_000_000L, 640),
        Triple("3 GB", 2_801_000_000L, 960),
        Triple("4 GB", 3_735_000_000L, 1280),
        Triple("6 GB", 5_620_000_000L, 1920),
        Triple("8 GB", 7_520_000_000L, 2560),
        Triple("12 GB", 11_300_000_000L, 3840),
        Triple("16 GB", 15_050_000_000L, 5120),
    )

    @Test
    fun defaultIs36PercentFlooredTo64Mb() {
        phones.forEach { (label, totalMem, expected) ->
            assertEquals(label, expected, policy.defaultHeapMb(phone(totalMem)))
        }
    }

    @Test
    fun defaultIsAlwaysAMultipleOf64AndAtMost36Percent() {
        phones.forEach { (_, totalMem, _) ->
            val heap = policy.defaultHeapMb(phone(totalMem))
            assertEquals(0, heap % 64)
            assertTrue(heap <= totalMem / (1024.0 * 1024.0) * 0.36)
            assertTrue(heap + 64 > totalMem / (1024.0 * 1024.0) * 0.36)
        }
    }

    @Test
    fun exactBoundaryIsNotRoundedDown() {
        // 64 MB × 100 / 0.36 of RAM gives exactly 6400 MB.
        val totalMem = (6400 / 0.36 * 1024 * 1024).toLong() + 16
        assertEquals(6400, policy.defaultHeapMb(phone(totalMem)))
    }

    @Test
    fun thirtyTwoBitPhonesAreCappedAt696() {
        assertEquals(696, policy.defaultHeapMb(phone(3_735_000_000, is64Bit = false)))
        assertEquals(696, policy.defaultHeapMb(phone(7_520_000_000, is64Bit = false)))
        assertTrue(policy.isCappedBy32Bit(phone(3_735_000_000, is64Bit = false)))
        assertEquals(696, policy.maxHeapMb(phone(7_520_000_000, is64Bit = false)))
        assertEquals(640, policy.maxHeapMb(phone(1_876_000_000, is64Bit = false)))
    }

    @Test
    fun thirtyTwoBitMaxKeepsTheAndroidReserve() {
        val small = phone(1_500_000_000, is64Bit = false)
        assertEquals(512, policy.defaultHeapMb(small))
        assertEquals(512, policy.maxHeapMb(small))
    }

    @Test
    fun thirtyTwoBitPhoneBelowTheCapKeepsTheRule() {
        assertEquals(640, policy.defaultHeapMb(phone(1_876_000_000, is64Bit = false)))
        assertFalse(policy.isCappedBy32Bit(phone(1_876_000_000, is64Bit = false)))
    }

    @Test
    fun warnsUnder1024Mb() {
        assertTrue(policy.isTooLowForMods(policy.defaultHeapMb(phone(1_876_000_000))))
        assertTrue(policy.isTooLowForMods(policy.defaultHeapMb(phone(2_801_000_000))))
        assertFalse(policy.isTooLowForMods(policy.defaultHeapMb(phone(3_735_000_000))))
        assertTrue(policy.isTooLowForMods(1023))
        assertFalse(policy.isTooLowForMods(1024))
    }

    @Test
    fun maxLeavesRoomForAndroid() {
        val expected = mapOf(
            1_876_000_000L to 640,
            2_801_000_000L to 960,
            3_735_000_000L to 1728,
            7_520_000_000L to 5376,
            11_300_000_000L to 8064,
            15_050_000_000L to 10752,
        )
        expected.forEach { (totalMem, max) -> assertEquals("$totalMem", max, policy.maxHeapMb(phone(totalMem))) }
        phones.forEach { (_, totalMem, _) -> assertTrue(policy.maxHeapMb(phone(totalMem)) >= policy.defaultHeapMb(phone(totalMem))) }
    }

    @Test
    fun maxNeverFallsBelowDefaultOnTinyPhones() {
        val tiny = phone(1_000_000_000)
        assertEquals(policy.defaultHeapMb(tiny), policy.maxHeapMb(tiny))
        assertEquals(512, policy.minHeapMb())
    }

    private val devices = listOf("4 GB" to 3_735_000_000L, "8 GB" to 7_520_000_000L, "12 GB" to 11_300_000_000L, "16 GB" to 15_050_000_000L)
    private val modCounts = listOf(0, 50, 150, 300)

    private fun table(minecraft: String, loader: Loader) =
        devices.map { (label, ram) -> label to modCounts.map { policy.startHeapMb(phone(ram), minecraft, loader, it) } }

    @Test
    fun forgeOneTwelveStartHeapByDeviceAndModCount() {
        assertEquals(
            listOf(
                "4 GB" to listOf(1280, 1280, 1728, 1728),
                "8 GB" to listOf(2560, 2560, 2560, 4032),
                "12 GB" to listOf(3840, 3840, 3840, 4032),
                "16 GB" to listOf(5120, 5120, 5120, 5120),
            ),
            table("1.12.2", Loader.FORGE),
        )
    }

    @Test
    fun fabricModsAreLighterThanForgeOnes() {
        assertEquals(1968, policy.neededMb("1.20.1", Loader.FABRIC, 300))
        assertEquals(2868, policy.neededMb("1.20.1", Loader.FORGE, 300))
        assertEquals(2816, policy.startHeapMb(phone(7_520_000_000), "1.20.1", Loader.FORGE, 300))
        assertEquals(2560, policy.startHeapMb(phone(7_520_000_000), "1.20.1", Loader.FABRIC, 300))
    }

    @Test
    fun newlyNumberedVersionsAreNotTakenForOldOnes() {
        assertEquals(policy.neededMb("1.20.1", Loader.FORGE, 100), policy.neededMb("26.1", Loader.FORGE, 100))
        assertTrue(policy.neededMb("1.12.2", Loader.FORGE, 100) > policy.neededMb("26.1", Loader.FORGE, 100))
    }

    @Test
    fun startHeapNeverPassesTheMaxOrFallsBelowTheDefault() {
        devices.forEach { (_, ram) ->
            val d = phone(ram)
            modCounts.plus(1000).forEach { mods ->
                val heap = policy.startHeapMb(d, "1.12.2", Loader.FORGE, mods)
                assertTrue(heap >= policy.defaultHeapMb(d))
                assertTrue(heap <= policy.maxHeapMb(d))
                assertEquals(0, heap % 64)
            }
        }
    }

    @Test
    fun startHeapOnA32BitPhoneStaysUnderTheCap() {
        assertEquals(696, policy.startHeapMb(phone(7_520_000_000, is64Bit = false), "1.12.2", Loader.FORGE, 300))
    }

    @Test
    fun shortfallTableForForgeOneTwelveByDeviceAndModCount() {
        val table = devices.map { (label, ram) -> label to modCounts.map { policy.memoryShortfall(phone(ram), "1.12.2", Loader.FORGE, it) } }
        assertEquals(
            listOf(
                "4 GB" to listOf(null, null, MemoryShortfall(2418, 1728), MemoryShortfall(4068, 1728)),
                "8 GB" to listOf(null, null, null, null),
                "12 GB" to listOf(null, null, null, null),
                "16 GB" to listOf(null, null, null, null),
            ),
            table,
        )
    }

    @Test
    fun sevTechOnAFourGigabytePhoneFallsShort() {
        assertEquals(MemoryShortfall(3606, 1728), policy.memoryShortfall(phone(3_735_000_000), "1.12.2", Loader.FORGE, 258))
    }

    @Test
    fun shortfallStartsWhereTheNeedPassesTheMax() {
        val d = phone(3_735_000_000)
        assertEquals(1728, policy.maxHeapMb(d))
        assertEquals(1725, policy.neededMb("1.12.2", Loader.FORGE, 87))
        assertNull(policy.memoryShortfall(d, "1.12.2", Loader.FORGE, 87))
        assertEquals(MemoryShortfall(1736, 1728), policy.memoryShortfall(d, "1.12.2", Loader.FORGE, 88))
    }

    @Test
    fun aPackThatNeedsExactlyTheMaxFits() {
        val d = phone(3_735_000_000)
        val exact = (policy.maxHeapMb(d) - HeapPolicyImpl.BASE_MB) / HeapPolicyImpl.PER_MOD_MB
        assertTrue(policy.neededMb("1.20.1", Loader.FORGE, exact) <= policy.maxHeapMb(d))
        assertNull(policy.memoryShortfall(d, "1.20.1", Loader.FORGE, exact))
        assertEquals(MemoryShortfall(policy.neededMb("1.20.1", Loader.FORGE, exact + 1), 1728), policy.memoryShortfall(d, "1.20.1", Loader.FORGE, exact + 1))
    }

    @Test
    fun noModsNeverWarnsAndFabricWarnsLaterThanForge() {
        val d = phone(3_735_000_000)
        assertNull(policy.memoryShortfall(d, "1.12.2", Loader.FORGE, 0))
        assertNull(policy.memoryShortfall(d, "1.20.1", Loader.FABRIC, 200))
        assertEquals(MemoryShortfall(1968, 1728), policy.memoryShortfall(d, "1.20.1", Loader.FABRIC, 300))
    }

    @Test
    fun aThirtyTwoBitPhoneWarnsAgainstTheCap() {
        assertEquals(MemoryShortfall(1318, 696), policy.memoryShortfall(phone(7_520_000_000, is64Bit = false), "1.12.2", Loader.FORGE, 50))
    }
}
