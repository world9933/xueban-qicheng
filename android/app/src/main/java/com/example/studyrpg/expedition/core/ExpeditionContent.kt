package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable data class SiteLoot(val materials: Materials, val archive: String? = null)
@Serializable data class EquipmentRecipe(val equipment: Equipment, val name: String, val cost: Materials, val description: String)
@Serializable data class WireTemplate(val id: String, val solution: List<Int>, val pathCells: List<Int>, val inputCell: Int, val outputCell: Int)
@Serializable data class MapDefinition(val id: Int, val name: String, val rows: List<String>, val goalPart: String, val milestone: String,
    val story: String, val completionText: String, val loot: Map<String, SiteLoot>, val wiringTemplate: String, val rotatablePathIndices: List<Int>) {
    fun tile(point: GridPoint): Char = rows.getOrNull(point.y)?.getOrNull(point.x) ?: '#'
    fun find(tile: Char): GridPoint = rows.flatMapIndexed { y, row -> row.mapIndexedNotNull { x, value -> if (value == tile) GridPoint(x, y) else null } }.single()
}
@Serializable data class ExpeditionContent(val rulesVersion: Int, val contentVersion: Int, val assetVersion: Int,
    val chapterName: String, val preparationSeconds: Long, val baseCapacity: Int, val rackCapacity: Int,
    val collectionsPerRun: Int, val longPressMillis: Long, val retainedActions: Int, val wireOffsets: List<Int>,
    val maps: List<MapDefinition>, val recipes: List<EquipmentRecipe>, val templates: List<WireTemplate>,
    val ending: String, val nextChapter: String, val signalStrongDistance: Int = 4, val signalMediumDistance: Int = 8,
    val archiveTexts: Map<String, String> = emptyMap()) {
    fun map(id: Int) = maps.single { it.id == id }
    fun template(id: String) = templates.single { it.id == id }
    fun initialWiring(mapId: Int): WiringState {
        val map = map(mapId)
        val template = template(map.wiringTemplate)
        val cells = map.rotatablePathIndices.map { template.pathCells[it] }
        val orientations = template.solution.toMutableList()
        cells.forEachIndexed { index, cell -> orientations[cell] = (orientations[cell] + wireOffsets[index]) % 4 }
        return WiringState(template.id, orientations.toList(), cells)
    }
    companion object {
        const val ASSET_PATH = "expedition/content.v1.json"
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        fun parse(text: String): ExpeditionContent = json.decodeFromString<ExpeditionContent>(text).also { content ->
            require(content.rulesVersion == 2 && content.contentVersion == 1 && content.assetVersion == 2) { "UNSUPPORTED_CONTENT" }
            require(content.preparationSeconds > 0 && content.collectionsPerRun > 0 && content.longPressMillis > 0 && content.retainedActions > 0)
            require(content.baseCapacity > 0 && content.rackCapacity >= content.baseCapacity)
            require(content.signalStrongDistance >= 0 && content.signalMediumDistance >= content.signalStrongDistance)
            require(content.maps.map { it.id } == listOf(1, 2, 3, 4))
            require(content.recipes.map { it.equipment }.toSet() == Equipment.entries.toSet())
            content.templates.forEach { require(it.solution.size == 6 && it.solution.all { direction -> direction in 0..3 } && it.pathCells.toSet() == (0..5).toSet()) }
            content.maps.forEach { map ->
                require(map.rows.size == 7 && map.rows.all { it.length == 9 && it.all { tile -> tile in "#.SGABCDM" } })
                map.find('S'); map.find('G')
                require(map.rotatablePathIndices.distinct().size == map.rotatablePathIndices.size && map.rotatablePathIndices.all { it in 0..5 })
                require(map.rotatablePathIndices.size <= content.wireOffsets.size)
                map.loot.forEach { (site, loot) -> require(site.length == 1 && site[0] in "ABCD" && loot.materials.units > 0 && loot.materials.contains(Materials())) }
            }
        }
    }
}
