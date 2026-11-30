package org.sleeptone.android.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一夜监测的落库结果。
 *
 * 设计原则：**事实层与解读层分开存**。
 * - 事件事实（时间点、时长、强度）在 [reportJson] 里，是不可变的
 * - 解读结果（BI、等级、置信度）单独存成一列，算法升级后可以重算而不改事实
 */
@Entity(tableName = "nights")
data class NightEntity(
    @PrimaryKey val id: String,
    val startAt: Long,
    val endAt: Long,
    val durationMs: Long,
    val sleepDurationMs: Long,
    val snoreCount: Int,
    val snoreDurationMs: Long,
    val snoreRatio: Double,
    val snoreSnrMedianDb: Double,
    val pauseCount: Int,
    val pauseDurationMs: Long,
    val breathDetectionRate: Double,
    val completeness: Double,
    val bi: Int?,
    val biLevel: String?,
    val biConfidence: String,
    @ColumnInfo(defaultValue = "null") val blockedReason: String?,
    val suggestions: String,
    val algorithmVersion: String,
    /** 产生这条记录的 App 版本，例如 `0.2.0 (2)` */
    @ColumnInfo(defaultValue = "") val appVersion: String,
    val configHash: String,
    val reportJson: String
)
