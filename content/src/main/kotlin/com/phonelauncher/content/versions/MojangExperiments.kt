package com.phonelauncher.content.versions

import com.phonelauncher.content.minecraft.VersionManifest

/**
 * Mojang's experimental snapshots: combat tests, the 1.18 and 1.19 experimental snapshots and the unobfuscated
 * builds. They are missing from the version manifest and ship as a zip holding one version JSON. The list is
 * Prism's (PrismLauncher/meta `mojang-minecraft-experiments.json`) without the three combat tests only archive.org
 * hosts; the hashes are of the zips.
 */
object MojangExperiments {
    const val TYPE = "experiment"

    private fun e(id: String, releaseTime: String, url: String, sha1: String) = VersionManifest.Entry(id, TYPE, url, releaseTime, sha1)

    val versions: List<VersionManifest.Entry> = listOf(
        e("1.21.11_unobfuscated", "2025-12-09T12:43:15+00:00", "https://piston-data.mojang.com/v1/objects/82332dfb17146de34cb7a36d2b910e3b2009191a/1_21_11_unobfuscated.zip", "82332dfb17146de34cb7a36d2b910e3b2009191a"),
        e("1.21.11-rc3_unobfuscated", "2025-12-08T13:59:34+00:00", "https://piston-data.mojang.com/v1/objects/7abe399a1b3c07754c5dc3ec4e5c6f50ee03c10e/1_21_11-rc3_unobfuscated.zip", "7abe399a1b3c07754c5dc3ec4e5c6f50ee03c10e"),
        e("1.21.11-rc2_unobfuscated", "2025-12-05T11:57:45+00:00", "https://piston-data.mojang.com/v1/objects/fb70de3ae3e19825622b7687d2fd783d78c4b05f/1_21_11-rc2_unobfuscated.zip", "fb70de3ae3e19825622b7687d2fd783d78c4b05f"),
        e("1.21.11-rc1_unobfuscated", "2025-12-04T15:56:55+00:00", "https://piston-data.mojang.com/v1/objects/38712002b9d02061e662b69c44753a47d24da516/1_21_11-rc1_unobfuscated.zip", "38712002b9d02061e662b69c44753a47d24da516"),
        e("1.21.11-pre5_unobfuscated", "2025-12-03T13:34:06+00:00", "https://piston-data.mojang.com/v1/objects/931df659128f913ce356d6036c318c5d9a039e85/1_21_11-pre5_unobfuscated.zip", "931df659128f913ce356d6036c318c5d9a039e85"),
        e("1.21.11-pre4_unobfuscated", "2025-12-01T13:40:12+00:00", "https://piston-data.mojang.com/v1/objects/834666571f1e1374923b73f4baec4203d44e9c0d/1_21_11-pre4_unobfuscated.zip", "834666571f1e1374923b73f4baec4203d44e9c0d"),
        e("1.21.11-pre3_unobfuscated", "2025-11-25T14:14:30+00:00", "https://piston-data.mojang.com/v1/objects/7717a481468cc33d2414d82ee9c0450f56264db0/1_21_11-pre3_unobfuscated.zip", "7717a481468cc33d2414d82ee9c0450f56264db0"),
        e("1.21.11-pre2_unobfuscated", "2025-11-21T12:07:21+00:00", "https://piston-data.mojang.com/v1/objects/528731e05b7be26c90fedf8f2ef6470abb0d1994/1_21_11-pre2_unobfuscated.zip", "528731e05b7be26c90fedf8f2ef6470abb0d1994"),
        e("1.21.11-pre1_unobfuscated", "2025-11-19T08:30:46+00:00", "https://piston-data.mojang.com/v1/objects/f98a0c053a8246cce12f8f29f2ba4ce00872fd53/1_21_11-pre1_unobfuscated.zip", "f98a0c053a8246cce12f8f29f2ba4ce00872fd53"),
        e("25w46a_unobfuscated", "2025-11-11T13:20:54+00:00", "https://piston-data.mojang.com/v1/objects/f9c5e4f9c1469296299635b498438e94d312f0c6/25w46a_unobfuscated.zip", "f9c5e4f9c1469296299635b498438e94d312f0c6"),
        e("25w45a_unobfuscated", "2025-11-04T14:07:08+00:00", "https://piston-data.mojang.com/v1/objects/de334d80d9ddc5abb94c611b8ad10f9125c4c421/25w45a_unobfuscated.zip", "de334d80d9ddc5abb94c611b8ad10f9125c4c421"),
        e("1.19_deep_dark_experimental_snapshot-1", "2022-02-17T13:55:59+00:00", "https://piston-data.mojang.com/v1/objects/b1e589c1d6ed73519797214bc796e53f5429ac46/1_19_deep_dark_experimental_snapshot-1.zip", "b1e589c1d6ed73519797214bc796e53f5429ac46"),
        e("1.18_experimental-snapshot-7", "2021-09-08T12:33:23+00:00", "https://piston-data.mojang.com/v1/objects/ab4ecebb133f56dd4c4c4c3257f030a947ddea84/1_18_experimental-snapshot-7.zip", "ab4ecebb133f56dd4c4c4c3257f030a947ddea84"),
        e("1.18_experimental-snapshot-6", "2021-09-01T12:53:14+00:00", "https://piston-data.mojang.com/v1/objects/4697c84c6a347d0b8766759d5b00bc5a00b1b858/1_18_experimental-snapshot-6.zip", "4697c84c6a347d0b8766759d5b00bc5a00b1b858"),
        e("1.18_experimental-snapshot-5", "2021-08-25T14:41:57+00:00", "https://piston-data.mojang.com/v1/objects/d9cb7f6fb4e440862adfb40a385d83e3f8d154db/1_18_experimental-snapshot-5.zip", "d9cb7f6fb4e440862adfb40a385d83e3f8d154db"),
        e("1.18_experimental-snapshot-4", "2021-08-17T16:10:25+00:00", "https://piston-data.mojang.com/v1/objects/b92a360cbae2eb896a62964ad8c06c3493b6c390/1_18_experimental-snapshot-4.zip", "b92a360cbae2eb896a62964ad8c06c3493b6c390"),
        e("1.18_experimental-snapshot-3", "2021-08-10T12:42:45+00:00", "https://piston-data.mojang.com/v1/objects/846648ff9fe60310d584061261de43010e5c722b/1_18_experimental-snapshot-3.zip", "846648ff9fe60310d584061261de43010e5c722b"),
        e("1.18_experimental-snapshot-2", "2021-07-20T13:35:08+00:00", "https://piston-data.mojang.com/v1/objects/0adfe4f321aa45248fc88ac888bed5556633e7fb/1_18_experimental-snapshot-2.zip", "0adfe4f321aa45248fc88ac888bed5556633e7fb"),
        e("1.18_experimental-snapshot-1", "2021-07-13T12:54:19+00:00", "https://piston-data.mojang.com/v1/objects/231bba2a21e18b8c60976e1f6110c053b7b93226/1_18_experimental-snapshot-1.zip", "231bba2a21e18b8c60976e1f6110c053b7b93226"),
        e("1.16_combat-6", "2020-08-26T06:24:28+00:00", "https://piston-data.mojang.com/experiments/combat/ea08f7eb1f96cdc82464e27c0f95d23965083cfb/1_16_combat-6.zip", "ea08f7eb1f96cdc82464e27c0f95d23965083cfb"),
        e("1.16_combat-5", "2020-08-21T09:23:13+00:00", "https://piston-data.mojang.com/experiments/combat/9b2b984d635d373564b50803807225c75d7fd447/1_16_combat-5.zip", "9b2b984d635d373564b50803807225c75d7fd447"),
        e("1.16_combat-3", "2020-08-14T09:02:15+00:00", "https://piston-data.mojang.com/experiments/combat/2557b99d95588505e988886220779087d7d6b1e9/1_16_combat-3.zip", "2557b99d95588505e988886220779087d7d6b1e9"),
        e("1.16_combat-0", "2020-08-07T10:44:47+00:00", "https://piston-data.mojang.com/experiments/combat/5a8ceec8681ed96ab6ecb9607fb5d19c8a755559/1_16_combat-0.zip", "5a8ceec8681ed96ab6ecb9607fb5d19c8a755559"),
        e("1.15_combat-6", "2020-01-15T09:46:35+00:00", "https://piston-data.mojang.com/experiments/combat/52263d42a626b40c947e523128f7a195ec5af76a/1_15_combat-6.zip", "52263d42a626b40c947e523128f7a195ec5af76a"),
        e("1.15_combat-1", "2019-11-29T15:41:39+00:00", "https://piston-data.mojang.com/experiments/combat/ac11ea96f3bb2fa2b9b76ab1d20cacb1b1f7ef60/1_15_combat-1.zip", "ac11ea96f3bb2fa2b9b76ab1d20cacb1b1f7ef60"),
        e("1.14_combat-3", "2019-10-31T14:31:38+00:00", "https://piston-data.mojang.com/experiments/combat/0f209c9c84b81c7d4c88b4632155b9ae550beb89/1_14_combat-3.zip", "0f209c9c84b81c7d4c88b4632155b9ae550beb89"),
        e("1.14_combat-0", "2019-08-13T07:33:42+00:00", "https://piston-data.mojang.com/experiments/combat/d164bb6ecc5fca9ac02878c85f11befae61ac1ca/1_14_combat-0.zip", "d164bb6ecc5fca9ac02878c85f11befae61ac1ca"),
        e("1.14_combat-212796", "2019-06-20T13:23:44+00:00", "https://piston-data.mojang.com/experiments/combat/610f5c9874ba8926d5ae1bcce647e5f0e6e7c889/1_14_combat-212796.zip", "610f5c9874ba8926d5ae1bcce647e5f0e6e7c889"),
    )
}
