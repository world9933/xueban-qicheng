package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

@Serializable enum class DeviceInput { UP, DOWN, LEFT, RIGHT, INTERACT, BACK, PAUSE, CONFIRM }
@Serializable enum class RunKind { LEGACY, FREE, COMMISSION, PROLOGUE }
@Serializable enum class CommissionType { TRANSPORT, POWER, SIGNAL }

/** All object changes belong to the saved instance, never to a renderer or screen. */
@Serializable data class MechanismState(
    val flags: Set<String> = emptySet(),
    val poweredSystems: Set<String> = emptySet(),
    val crates: Map<String, GridPoint> = emptyMap(),
    val attachedCrate: String? = null,
    val measurements: Map<String, Int> = emptyMap(),
    val hintLevel: Int = 0,
    val usedItems: Set<String> = emptySet(), val secondCrate: String? = null
)

@Serializable data class PlantSlot(val slot: Int, val plantId: String, val plantedAtEffectiveSeconds: Long,
    val growthSeconds: Long = 0)

@Serializable data class BaseState(
    val facilities: Set<String> = emptySet(),
    val companions: Set<String> = emptySet(),
    val unlockedPlants: Set<String> = setOf("glow_moss"),
    val plantSlots: List<PlantSlot> = emptyList(),
    val consumables: Map<String, Int> = emptyMap(),
    val ownedCosmetics: Set<String> = setOf("vehicle_teal", "companion_scarf", "base_lantern"),
    val equippedCosmetics: Map<String, String> = mapOf("vehicle" to "vehicle_teal", "companion" to "companion_scarf", "base" to "base_lantern"),
    val memories: Set<String> = emptySet()
)

data class PlantDefinition(val id: String, val name: String, val requiredSeconds: Long, val itemId: String, val description: String)
data class CosmeticDefinition(val id: String, val name: String, val category: String, val cost: Int = 0, val milestone: String? = null)
data class ActionAvailability(val enabled: Boolean, val reason: String = "")

data class CommissionDefinition(val type: CommissionType, val name: String, val constraint: String,
    val optionalGoal: String, val reward: Materials)
