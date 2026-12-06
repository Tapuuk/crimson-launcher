package com.phonelauncher.engine.gameoptions

import com.phonelauncher.engine.launch.GameDefaults
import com.phonelauncher.engine.launch.OptionsTxt
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs

/** Global player options from Settings synced to instances unless an instance overrides them. */
data class PlayerDefaults(
    val fovDegrees: Int? = null,
    val brightnessPercent: Int? = null,
    val guiScale: Int? = null,
    val viewBobbing: Boolean? = null,
    val autoJump: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = fovDegrees == null && brightnessPercent == null && guiScale == null && viewBobbing == null && autoJump == null
}

/**
 * Keeps launcher-wide player defaults in sync with an instance's `options.txt`.
 * A per-instance marker tracks which options came from global defaults and which the player set per instance.
 */
object PlayerDefaultsSync {
    const val MARKER_FILE = "player-defaults"
    private const val OPTIONS = "options.txt"
    private val TRACKED = listOf(
        PlayerOption.FOV,
        PlayerOption.BRIGHTNESS,
        PlayerOption.GUI_SCALE,
        PlayerOption.VIEW_BOBBING,
        PlayerOption.AUTO_JUMP,
    )

    private sealed interface EntryState {
        data object Override : EntryState
        data class Managed(val written: String, val previous: String?) : EntryState
    }

    private data class Plan(
        val updates: LinkedHashMap<String, String>,
        val removals: LinkedHashSet<String>,
        val marker: LinkedHashMap<String, EntryState>,
    )

    /** Returns how [optionsText] reads with [defaults] applied, without touching disk. */
    fun preview(optionsText: String?, instanceDir: File, version: String, defaults: PlayerDefaults): String? {
        val markerFile = File(instanceDir, MARKER_FILE)
        if (defaults.isEmpty && !markerFile.isFile) return optionsText
        val marker = readMarker(markerFile)
        val plan = buildPlan(optionsText, version, defaults, marker)
        if (plan.updates.isEmpty() && plan.removals.isEmpty()) return optionsText
        return OptionsTxt.rewrite(optionsText, plan.updates, plan.removals)
    }

    /** Applies [defaults] to untouched or launcher-managed keys in [gameDir]'s `options.txt`. */
    fun apply(instanceDir: File, gameDir: File, version: String, defaults: PlayerDefaults) {
        val markerFile = File(instanceDir, MARKER_FILE)
        if (defaults.isEmpty && !markerFile.isFile) return
        val marker = readMarker(markerFile)
        val before = GameDefaults.current(gameDir, OPTIONS)?.readText()
        val plan = buildPlan(before, version, defaults, marker)
        writeOptionsIfChanged(gameDir, before, plan.updates, plan.removals)
        writeMarker(markerFile, plan.marker)
    }

    /** Writes every non-null field of [defaults] onto a new instance and marks each key as launcher-managed. */
    fun applyNewInstance(instanceDir: File, gameDir: File, version: String, defaults: PlayerDefaults) {
        if (defaults.isEmpty) return
        val markerFile = File(instanceDir, MARKER_FILE)
        val marker = readMarker(markerFile)
        val before = GameDefaults.current(gameDir, OPTIONS)?.readText()
        val v = GameVersion(version)
        val updates = LinkedHashMap<String, String>()
        for (option in TRACKED) {
            val wanted = wantedEntry(option, v, defaults) ?: continue
            val currentRaw = before?.let { OptionsTxt.valueOf(it, wanted.key) }
            val current = currentRaw?.removeSurrounding("\"")
            marker[wanted.key] = EntryState.Managed(wanted.value, current)
            if (current == null || !matches(current, wanted.value)) {
                updates[wanted.key] = formatValue(wanted.value, wanted.quoted, currentRaw)
            }
        }
        writeOptionsIfChanged(gameDir, before, updates, emptySet())
        writeMarker(markerFile, marker)
    }

    /** Marks [option] as customized on this instance so global defaults stop updating it. */
    fun markOverridden(instanceDir: File, option: PlayerOption, version: String) {
        if (option !in TRACKED) return
        val key = GameOptionKeys.key(option, GameVersion(version)) ?: return
        val markerFile = File(instanceDir, MARKER_FILE)
        val marker = readMarker(markerFile)
        if (marker[key] == EntryState.Override) return
        marker[key] = EntryState.Override
        writeMarker(markerFile, marker)
    }

    private fun buildPlan(
        before: String?,
        version: String,
        defaults: PlayerDefaults,
        initialMarker: Map<String, EntryState>,
    ): Plan {
        val v = GameVersion(version)
        val updates = LinkedHashMap<String, String>()
        val removals = LinkedHashSet<String>()
        val marker = LinkedHashMap(initialMarker)

        for (option in TRACKED) {
            val key = GameOptionKeys.key(option, v) ?: continue
            val currentRaw = before?.let { OptionsTxt.valueOf(it, key) }
            val current = currentRaw?.removeSurrounding("\"")
            val wanted = wantedEntry(option, v, defaults)
            val state = marker[key]

            when (state) {
                EntryState.Override -> Unit

                is EntryState.Managed -> {
                    if (wanted != null) {
                        if (current == null || matches(current, state.written)) {
                            marker[key] = EntryState.Managed(wanted.value, state.previous)
                            if (current == null || !matches(current, wanted.value)) {
                                updates[key] = formatValue(wanted.value, wanted.quoted, currentRaw)
                            }
                        } else {
                            // Player changed this option outside the launcher (e.g. in-game menu).
                            marker[key] = EntryState.Override
                        }
                    } else {
                        if (current == null) {
                            marker.remove(key)
                        } else if (matches(current, state.written)) {
                            marker.remove(key)
                            val prev = state.previous
                            if (prev == null) {
                                removals.add(key)
                            } else if (!matches(current, prev)) {
                                updates[key] = formatValue(prev, quoted = false, currentRaw = currentRaw)
                            }
                        } else {
                            marker[key] = EntryState.Override
                        }
                    }
                }

                null -> {
                    if (wanted != null) {
                        val untouched = current == null || matches(current, vanillaDefault(option, v))
                        if (untouched) {
                            marker[key] = EntryState.Managed(wanted.value, current)
                            if (current == null || !matches(current, wanted.value)) {
                                updates[key] = formatValue(wanted.value, wanted.quoted, currentRaw)
                            }
                        }
                    }
                }
            }
        }
        return Plan(updates, removals, marker)
    }

    private fun wantedEntry(option: PlayerOption, v: GameVersion, defaults: PlayerDefaults): OptionEntry? = when (option) {
        PlayerOption.FOV -> defaults.fovDegrees?.let(PlayerEntries::fov)
        PlayerOption.BRIGHTNESS -> defaults.brightnessPercent?.let { PlayerEntries.fraction(PlayerOption.BRIGHTNESS, v, it / 100.0) }
        PlayerOption.GUI_SCALE -> defaults.guiScale?.let(PlayerEntries::guiScale)
        PlayerOption.VIEW_BOBBING -> defaults.viewBobbing?.let { PlayerEntries.flag(PlayerOption.VIEW_BOBBING, v, it) }
        PlayerOption.AUTO_JUMP -> defaults.autoJump?.let { PlayerEntries.flag(PlayerOption.AUTO_JUMP, v, it) }
        PlayerOption.FOV_EFFECTS, PlayerOption.SCREEN_EFFECTS -> null
    }

    private fun vanillaDefault(option: PlayerOption, v: GameVersion): String = when (option) {
        PlayerOption.FOV -> "0.0"
        PlayerOption.BRIGHTNESS -> "0.5"
        PlayerOption.GUI_SCALE -> "0"
        PlayerOption.VIEW_BOBBING -> "true"
        // Auto-jump defaulted to true in 1.10 through 1.19.3 and became false in 1.19.4.
        PlayerOption.AUTO_JUMP -> if (v.before("1.19.4")) "true" else "false"
        PlayerOption.FOV_EFFECTS, PlayerOption.SCREEN_EFFECTS -> "1.0"
    }

    private fun formatValue(value: String, quoted: Boolean, currentRaw: String?): String {
        val useQuotes = if (currentRaw != null) currentRaw.startsWith("\"") else quoted
        return if (useQuotes) "\"$value\"" else value
    }

    private fun matches(actual: String, expected: String): Boolean {
        val a = actual.toDoubleOrNull()
        val b = expected.toDoubleOrNull()
        return if (a != null && b != null) abs(a - b) < 1e-6 else actual.equals(expected, ignoreCase = true)
    }

    private fun writeOptionsIfChanged(
        gameDir: File,
        before: String?,
        updates: Map<String, String>,
        removals: Set<String>,
    ) {
        if (updates.isEmpty() && removals.isEmpty()) return
        val after = OptionsTxt.rewrite(before, updates, removals)
        if (after == before) return
        val options = File(gameDir, OPTIONS)
        gameDir.mkdirs()
        atomicWrite(options, after)
    }

    private fun readMarker(file: File): LinkedHashMap<String, EntryState> {
        val out = LinkedHashMap<String, EntryState>()
        if (!file.isFile) return out
        for (line in file.readLines()) {
            if (line.isBlank()) continue
            val parts = line.split('|', limit = 4)
            val key = parts.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: continue
            when (parts.getOrNull(1)) {
                "override" -> out[key] = EntryState.Override
                "managed" -> {
                    val written = parts.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: continue
                    val prev = parts.getOrNull(3)?.takeIf { it.isNotEmpty() }
                    out[key] = EntryState.Managed(written, prev)
                }
            }
        }
        return out
    }

    private fun writeMarker(file: File, marker: Map<String, EntryState>) {
        if (marker.isEmpty()) {
            file.delete()
            return
        }
        val text = buildString {
            for ((key, state) in marker) {
                when (state) {
                    EntryState.Override -> append(key).append("|override\n")
                    is EntryState.Managed -> append(key).append("|managed|")
                        .append(state.written).append('|').append(state.previous.orEmpty()).append('\n')
                }
            }
        }
        if (file.isFile && file.readText() == text) return
        file.parentFile?.mkdirs()
        atomicWrite(file, text)
    }

    private fun atomicWrite(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(text)
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }
}
