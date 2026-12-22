package com.example.studyrpg.core.game

import com.example.studyrpg.core.model.*
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedCommandVectorsTest {
    @Serializable data class Vectors(val vectors: List<Vector>)
    @Serializable data class Vector(val id: String, val stardust: Long, val totalEffectiveSeconds: Long = 0, val steps: List<Step>)
    @Serializable data class Step(val seq: Long, val revision: Long, val kind: WorldCommandKind, val targetId: String? = null, val partnerName: String? = null,
        val placements: List<Placement> = emptyList(), val compactReceipts: Boolean = false, val abandon: Boolean = false,
        val status: CommandStatus? = null, val worldRevision: Long? = null, val eventSeq: Long? = null,
        val code: String, val balance: Long, val highWater: Long, val inventoryCount: Int)
    @Test fun sharedCommandVectorsMatchDeviceHighWaterRules() {
        val resources = javaClass.classLoader!!
        val content = GameContent.parse(resources.getResource("game_rules.v1.json")!!.readText(), resources.getResource("game_catalog.v1.json")!!.readText())
        val engine = GameEngine(content.rules, content.catalog)
        val vectors = GameContent.json.decodeFromString<Vectors>(resources.getResource("fixtures/command_vectors.v1.json")!!.readText())
        for (vector in vectors.vectors) {
            var world = engine.newWorld("world", "device", "controller", WorldEnvironment.SIMULATION).copy(stardust = vector.stardust, totalEffectiveSeconds = vector.totalEffectiveSeconds)
            for (step in vector.steps) {
                if (step.compactReceipts) world = world.copy(commandReceipts = emptyList())
                val command = WorldCommand("command-${step.seq}", step.seq, "controller", "world", expectedRevision = step.revision, kind = step.kind,
                    targetId = step.targetId, partnerName = step.partnerName, placements = step.placements)
                val result = if (step.abandon) engine.abandonCommand(world, command) else engine.executeCommand(world, command)
                world = result.world
                assertEquals(vector.id, step.code, result.result.code)
                assertEquals(vector.id, step.balance, world.stardust)
                assertEquals(vector.id, step.highWater, world.commandHighWater)
                assertEquals(vector.id, step.inventoryCount, world.inventory.size)
                step.status?.let { assertEquals(vector.id, it, result.result.status) }
                step.worldRevision?.let { assertEquals(vector.id, it, world.revision) }
                step.eventSeq?.let { assertEquals(vector.id, it, world.lastEventSeq) }
            }
        }
    }
}
