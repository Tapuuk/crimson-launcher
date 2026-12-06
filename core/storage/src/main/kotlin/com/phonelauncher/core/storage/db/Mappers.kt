package com.phonelauncher.core.storage.db

import android.util.Log
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.RendererId
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

internal val StorageJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Maps rows one by one and skips (and logs) any row with an unknown enum or unreadable JSON. */
internal inline fun <E, M> List<E>.mapValid(what: String, transform: (E) -> M): List<M> = mapNotNull { row ->
    try {
        transform(row)
    } catch (e: IllegalArgumentException) {
        Log.w("Storage", "Skipped unreadable $what row: ${e.message}")
        null
    }
}

private val undoDataSerializer = MapSerializer(String.serializer(), String.serializer())

internal fun Fix.toJson(): String = StorageJson.encodeToString(Fix.serializer(), this)

internal fun fixFromJson(json: String): Fix = StorageJson.decodeFromString(Fix.serializer(), json)

internal fun Instance.toEntity() = InstanceEntity(
    id = id,
    name = name,
    minecraftVersion = minecraftVersion,
    loader = loader.name,
    loaderVersion = loaderVersion,
    javaMajorVersion = javaMajorVersion,
    installed = installed,
    createdAtEpochMs = createdAtEpochMs,
    lastPlayedEpochMs = lastPlayedEpochMs,
    settingsJson = StorageJson.encodeToString(InstanceSettings.serializer(), settings),
    modpackSource = modpackSource,
    icon = icon,
    iconFrame = iconFrame?.name,
    playTimeMs = playTimeMs,
)

internal fun InstanceEntity.toModel() = Instance(
    id = id,
    name = name,
    minecraftVersion = minecraftVersion,
    loader = Loader.valueOf(loader),
    loaderVersion = loaderVersion,
    javaMajorVersion = javaMajorVersion,
    installed = installed,
    createdAtEpochMs = createdAtEpochMs,
    lastPlayedEpochMs = lastPlayedEpochMs,
    settings = StorageJson.decodeFromString(InstanceSettings.serializer(), settingsJson),
    modpackSource = modpackSource,
    icon = icon,
    iconFrame = iconFrame?.let { runCatching { IconFrame.valueOf(it) }.getOrNull() },
    playTimeMs = playTimeMs,
)

internal fun LaunchOutcome.toEntity() = LaunchOutcomeEntity(
    deviceKey = deviceKey,
    minecraftVersion = minecraftVersion,
    loader = loader.name,
    renderer = renderer.id,
    graphicsApi = graphicsApi.name,
    firstFrameReached = firstFrameReached,
    minutesPlayed = minutesPlayed,
    crashed = crashed,
    atEpochMs = atEpochMs,
    rendererFault = rendererFault,
    driverEnv = driverEnv,
)

internal fun LaunchOutcomeEntity.toModel() = LaunchOutcome(
    deviceKey = deviceKey,
    minecraftVersion = minecraftVersion,
    loader = Loader.valueOf(loader),
    renderer = RendererId(renderer),
    graphicsApi = GraphicsApi.valueOf(graphicsApi),
    firstFrameReached = firstFrameReached,
    minutesPlayed = minutesPlayed,
    crashed = crashed,
    atEpochMs = atEpochMs,
    rendererFault = rendererFault,
    driverEnv = driverEnv,
)

internal fun FixRecord.toEntity() = FixRecordEntity(
    id = id,
    instanceId = instanceId,
    fixJson = fix.toJson(),
    appliedAtEpochMs = appliedAtEpochMs,
    undoDataJson = StorageJson.encodeToString(undoDataSerializer, undoData),
    undoneAtEpochMs = undoneAtEpochMs,
    origin = origin,
)

internal fun FixRecordEntity.toModel() = FixRecord(
    id = id,
    instanceId = instanceId,
    fix = fixFromJson(fixJson),
    appliedAtEpochMs = appliedAtEpochMs,
    undoData = StorageJson.decodeFromString(undoDataSerializer, undoDataJson),
    undoneAtEpochMs = undoneAtEpochMs,
    origin = origin,
)

internal fun PhoneSafeEntry.toEntity() = PhoneSafeEntity(
    instanceId = instanceId,
    kind = kind.name,
    key = key,
    atEpochMs = atEpochMs,
    fileName = fileName,
    name = name,
    recordId = recordId,
    cause = cause?.name,
    reasonCode = reasonCode,
    reasonText = reasonText,
    reasonArgs = reasonArgs.takeIf { it.isNotEmpty() }?.let { StorageJson.encodeToString(undoDataSerializer, it) },
    line = line,
    needs = needs,
    seen = seen,
)

internal fun PhoneSafeEntity.toModel() = PhoneSafeEntry(
    instanceId = instanceId,
    kind = PhoneSafeKind.valueOf(kind),
    key = key,
    atEpochMs = atEpochMs,
    fileName = fileName,
    name = name,
    recordId = recordId,
    cause = cause?.let { PhoneSafeCause.valueOf(it) },
    reasonCode = reasonCode,
    reasonText = reasonText,
    reasonArgs = reasonArgs?.let { StorageJson.decodeFromString(undoDataSerializer, it) }.orEmpty(),
    line = line,
    needs = needs,
    seen = seen,
)
