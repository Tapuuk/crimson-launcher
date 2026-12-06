package com.phonelauncher.core.storage.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "instances")
data class InstanceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val minecraftVersion: String,
    val loader: String,
    val loaderVersion: String?,
    val javaMajorVersion: Int?,
    val installed: Boolean,
    val createdAtEpochMs: Long,
    val lastPlayedEpochMs: Long?,
    val settingsJson: String,
    val modpackSource: String?,
    @ColumnInfo(defaultValue = "default") val icon: String,
    @ColumnInfo(defaultValue = "NULL") val iconFrame: String? = null,
    @ColumnInfo(defaultValue = "0") val playTimeMs: Long,
)

@Entity(
    tableName = "launch_outcomes",
    indices = [Index("deviceKey", "minecraftVersion", "loader")],
)
data class LaunchOutcomeEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val deviceKey: String,
    val minecraftVersion: String,
    val loader: String,
    val renderer: String,
    val graphicsApi: String,
    val firstFrameReached: Boolean,
    val minutesPlayed: Double,
    val crashed: Boolean,
    val atEpochMs: Long,
    @ColumnInfo(defaultValue = "1") val rendererFault: Boolean = true,
    @ColumnInfo(defaultValue = "0") val driverEnv: Boolean = false,
)

@Entity(tableName = "fix_records", indices = [Index("instanceId")])
data class FixRecordEntity(
    @PrimaryKey val id: String,
    val instanceId: String,
    val fixJson: String,
    val appliedAtEpochMs: Long,
    val undoDataJson: String,
    val undoneAtEpochMs: Long?,
    val origin: String,
)

/** Sessions already added to their instance's play time, so a session is never counted twice. */
@Entity(tableName = "play_time_sessions", primaryKeys = ["instanceId", "sessionId"])
data class PlayTimeSessionEntity(
    val instanceId: String,
    val sessionId: String,
)

@Entity(tableName = "phone_safe", primaryKeys = ["instanceId", "kind", "key"])
data class PhoneSafeEntity(
    val instanceId: String,
    val kind: String,
    val key: String,
    val atEpochMs: Long,
    val fileName: String?,
    val name: String?,
    val recordId: String?,
    val cause: String?,
    val reasonCode: String?,
    val reasonText: String?,
    val reasonArgs: String?,
    val line: String?,
    val needs: String?,
    val seen: Boolean,
)
