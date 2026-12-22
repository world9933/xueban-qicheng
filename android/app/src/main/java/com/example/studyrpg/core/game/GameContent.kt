package com.example.studyrpg.core.game

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable data class GameRules(
    val rulesVersion: Int, val baseSecondsPerStardust: Long, val lockSecondsPerStardust: Long,
    val taskMinimumSeconds: Long, val taskDailyAwardLimit: Int, val taskAwardStardust: Long,
    val minimumSessionSeconds: Long, val maximumSessionSeconds: Long, val defaultSessionSeconds: Long,
    val quickSessionSeconds: List<Long>, val checkpointSeconds: Long, val maximumPauseSeconds: Long,
    val restSeconds: Long, val partnerStageSeconds: List<Long>, val plantStagePercentages: List<Int>,
    val gridColumns: Int, val gridRows: Int, val gridLeft: Int, val gridTop: Int,
    val gridCellWidth: Int, val gridCellHeight: Int, val retainedCommandResults: Int,
    val defaultTimezone: String
)
@Serializable data class BuildingDefinition(val id: String, val buildingId: String, val name: String, val level: Int, val requiredSeconds: Long, val stardust: Long, val materials: Long, val durationSeconds: Long, val prerequisite: String? = null, val plantSlots: Int = 0)
@Serializable data class PlantDefinition(val id: String, val name: String, val requiredSeconds: Long, val cycleSeconds: Long, val materials: Long)
@Serializable data class ItemDefinition(val id: String, val name: String, val acquisition: String, val stardust: Long = 0, val materials: Long = 0, val durationSeconds: Long = 0, val prerequisite: String? = null, val requiredSeconds: Long = 0, val unique: Boolean = false, val width: Int = 1, val height: Int = 1, val outfit: Boolean = false)
@Serializable data class AchievementDefinition(val id: String, val name: String, val metric: String, val threshold: Long)
@Serializable data class GameCatalog(val contentVersion: Int, val buildings: List<BuildingDefinition>, val plants: List<PlantDefinition>, val items: List<ItemDefinition>, val achievements: List<AchievementDefinition>)
data class GameContent(val rules: GameRules, val catalog: GameCatalog) {
    companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun parse(rulesJson: String, catalogJson: String) = GameContent(json.decodeFromString<GameRules>(rulesJson), json.decodeFromString<GameCatalog>(catalogJson)).also { content ->
            require(content.rules.baseSecondsPerStardust > 0 && content.rules.lockSecondsPerStardust > 0)
            require(content.catalog.plants.all { it.cycleSeconds > 0 && it.materials >= 0 })
            require(content.catalog.items.map { it.id }.distinct().size == content.catalog.items.size)
        }
    }
}
