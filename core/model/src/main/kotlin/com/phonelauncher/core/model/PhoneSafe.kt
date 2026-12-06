package com.phonelauncher.core.model

import kotlinx.coroutines.flow.Flow

enum class PhoneSafeKind {
    /** A mod disabled because it stopped the game, or because it needs such a mod. */
    OFF,
    /** The player undid a disable; this mod is never disabled on its own again in this instance. */
    KEEP,
    /** A mod the log points at that was left on, because the proof is weak or disabling it would take too much. */
    SUGGESTED,
    /** A mod replaced by a newer build of itself, on the same loader, before it was disabled; the entry's file is the new one. */
    UPDATED,
}

enum class PhoneSafeCause {
    /** The game log blamed the mod; [PhoneSafeEntry.line] holds the line. */
    CRASH,
    /** The mod needs the mod keyed [PhoneSafeEntry.needs], which was turned off. */
    NEEDS,
    /** The mod needs the mod id [PhoneSafeEntry.needs], which is not installed and is not on Modrinth. */
    UNOBTAINABLE,
}

/** [key] is the mod id when known, else the file name, so it stays the same across updates of the mod. */
data class PhoneSafeEntry(
    val instanceId: String,
    val kind: PhoneSafeKind,
    val key: String,
    val atEpochMs: Long,
    val fileName: String? = null,
    val name: String? = null,
    val recordId: String? = null,
    val cause: PhoneSafeCause? = null,
    val reasonCode: String? = null,
    val reasonText: String? = null,
    /** Fills the placeholders in the reason, such as {mod} and {lib}. */
    val reasonArgs: Map<String, String> = emptyMap(),
    val line: String? = null,
    val needs: String? = null,
    /** The player has seen the notice for this entry. */
    val seen: Boolean = false,
)

interface PhoneSafeStore {
    fun observe(instanceId: String): Flow<List<PhoneSafeEntry>>
    suspend fun forInstance(instanceId: String): List<PhoneSafeEntry>
    suspend fun save(entry: PhoneSafeEntry)
    suspend fun delete(instanceId: String, kind: PhoneSafeKind, key: String)
    suspend fun markSeen(instanceId: String)
}
