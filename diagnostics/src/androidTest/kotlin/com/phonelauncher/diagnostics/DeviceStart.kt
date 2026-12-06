package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart

fun sessionStart(instanceId: String = "inst1", javaMajor: Int? = 21) = SessionStart(
    instance = Instance(
        id = instanceId,
        name = "Test",
        minecraftVersion = "1.21.1",
        loader = Loader.FABRIC,
        javaMajorVersion = javaMajor,
        createdAtEpochMs = 0,
    ),
    device = DeviceProfile(
        manufacturer = "Acme",
        model = "Phone",
        socModel = "SM8550",
        hardware = "qcom",
        androidSdk = 34,
        androidRelease = "14",
        buildFingerprint = "acme/phone/1",
        abis = listOf(com.phonelauncher.core.model.Abi.ARM64_V8A),
        is64Bit = true,
        cpuCores = 8,
        cpuMaxFreqKhz = List(8) { null },
        totalMemBytes = 8L shl 30,
        gpu = null,
        vulkan = null,
        thermalHeadroomAvailable = true,
        scannedAtEpochMs = 0,
    ),
    config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2880, emptyList(), emptyMap(), emptyList()),
    mods = listOf(InstalledMod("sodium.jar", true, "abc123", 1000, verdict = CompatVerdict(Level.WORKS, emptyList(), emptyList()))),
    appVersion = "0.1.0",
)
