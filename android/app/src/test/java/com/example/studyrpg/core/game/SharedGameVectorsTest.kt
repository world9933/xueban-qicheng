package com.example.studyrpg.core.game

import com.example.studyrpg.core.model.*
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedGameVectorsTest {
    @Serializable data class Vectors(val vectors: List<Vector>)
    @Serializable data class Vector(val id: String, val steps: List<Step>, val expected: Expected, val plants: List<PlantPlot>? = null, val buildTargetId: String? = null)
    @Serializable data class Step(val seconds: Long, val sessionId: String? = null, val plannedSeconds: Long? = null, val locked: Boolean = false, val targetReached: Boolean = false, val final: Boolean = true)
    @Serializable data class Expected(val stardust: Long, val totalEffectiveSeconds: Long, val materials: Long, val baseRemainderSeconds: Long? = null,
                                     val plotProgressSeconds: List<Long>? = null, val plotHarvests: List<Long>? = null, val plotIds: List<String>? = null, val buildCount: Long? = null)
    @Test fun sharedMachineReadableVectorsMatchReferenceReducer() {
        val resources = javaClass.classLoader!!
        val content = GameContent.parse(resources.getResource("game_rules.v1.json")!!.readText(), resources.getResource("game_catalog.v1.json")!!.readText())
        val engine = GameEngine(content.rules, content.catalog)
        val vectors = GameContent.json.decodeFromString<Vectors>(resources.getResource("fixtures/game_vectors.v1.json")!!.readText())
        for (vector in vectors.vectors) {
            var world = engine.newWorld("world", "device", "controller", WorldEnvironment.SIMULATION)
            world = world.copy(plants = vector.plants ?: world.plants, build = vector.buildTargetId?.let { ActiveProject(it) })
            vector.steps.forEachIndexed { index, step ->
                val id = step.sessionId ?: "session-$index"
                val session = FocusSession(id, world.deviceId, world.worldId, plannedSeconds = step.plannedSeconds ?: maxOf(60, step.seconds),
                    effectiveSeconds = step.seconds, lockMode = if (step.locked) LockMode.LOCKBOX else LockMode.UNLOCKED,
                    lockFlowEligible = step.locked, endReason = if (step.targetReached) SessionEndReason.TARGET_REACHED else SessionEndReason.EARLY_END,
                    clockQuality = ClockQuality.UNKNOWN, segments = listOf(FocusSegment("$id-segment", 0, step.seconds)))
                world = engine.applySession(world, SessionUpdate("event-$index", world.lastEventSeq + 1, session, step.final)).world
            }
            val expected = vector.expected
            assertEquals(vector.id, expected.stardust, world.stardust)
            assertEquals(vector.id, expected.totalEffectiveSeconds, world.totalEffectiveSeconds)
            assertEquals(vector.id, expected.materials, world.materials)
            expected.baseRemainderSeconds?.let { assertEquals(vector.id, it, world.baseRemainderSeconds) }
            expected.plotProgressSeconds?.let { assertEquals(vector.id, it, world.plants.map { plot -> plot.progressSeconds }) }
            expected.plotHarvests?.let { assertEquals(vector.id, it, world.plants.map { plot -> plot.harvests }) }
            expected.plotIds?.let { assertEquals(vector.id, it, world.plants.map { plot -> plot.plantId }) }
            expected.buildCount?.let { assertEquals(vector.id, it, world.buildCount) }
        }
    }
}
