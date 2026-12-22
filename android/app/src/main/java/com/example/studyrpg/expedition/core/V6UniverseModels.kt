package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

/** One unit is half of one base survey second. This preserves 1.5x without rounding. */
@Serializable data class V6UniverseState(
    val generatorVersion: Int = 1,
    val seed: Long = 6002026L,
    val timeZoneId: String = "Asia/Shanghai",
    val totalRealSeconds: Long = 0,
    val surveyUnits: Long = 0,
    val arrayLevel: Int = 0,
    val construction: V6SurveyConstruction? = null,
    val upgrades: List<V6SurveyUpgradeRecord> = emptyList(),
    val contributions: List<V6SurveyContribution> = emptyList(),
    val migrated: Boolean = false
) {
    val completedPlanets get() = surveyUnits / V6Universe.PLANET_UNITS
    val completedAsteroids get() = surveyUnits / V6Universe.ASTEROID_UNITS
    val planetProgress get() = (surveyUnits % V6Universe.PLANET_UNITS).toFloat() / V6Universe.PLANET_UNITS
    val multiplier get() = V6Universe.multiplierNumerator(arrayLevel) / 2.0
}

@Serializable data class V6SurveyConstruction(val targetLevel: Int, val startedAtMillis: Long, val completesAtMillis: Long)
@Serializable data class V6SurveyUpgradeRecord(val level: Int, val activatedAtMillis: Long)
@Serializable data class V6SurveyContribution(
    val id: String,
    val source: FocusSource,
    val startUnit: Long,
    val endUnit: Long,
    val realSeconds: Long,
    val arrayLevel: Int,
    val localDate: String?,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val historical: Boolean = false
) {
    val multiplier get() = V6Universe.multiplierNumerator(arrayLevel) / 2.0
}

data class V6SurveyUpgrade(val targetLevel: Int, val requiredRealSeconds: Long, val energyCost: Long, val durationMillis: Long, val multiplier: Double)
enum class V6BodyKind { GALAXY, SECTOR, SYSTEM, STAR, PLANET, MOON, ASTEROID }
data class V6UniverseAddress(val galaxy: Long = 0, val sector: Int = 0, val system: Int = 0, val planet: Int = 0)

/** Geometry is an immutable function of persisted generatorVersion + seed + id, never progress. */
data class V6CelestialBody(
    val id: String,
    val parentId: String?,
    val kind: V6BodyKind,
    val name: String,
    val visualSeed: Long,
    val address: V6UniverseAddress,
    val firstPlanetIndex: Long,
    val planetCount: Int,
    val startUnit: Long,
    val endUnit: Long,
    val orbitRadius: Float,
    val orbitAngle: Float,
    val size: Float,
    val colorIndex: Int,
    val hasRing: Boolean = false
) {
    fun progress(state: V6UniverseState): Float = when {
        kind == V6BodyKind.STAR && firstPlanetIndex == 0L -> 1f
        endUnit == startUnit -> if (state.surveyUnits >= endUnit) 1f else 0f
        else -> ((state.surveyUnits - startUnit).toDouble() / (endUnit - startUnit)).coerceIn(0.0, 1.0).toFloat()
    }
    fun isMapped(state: V6UniverseState) = progress(state) >= 1f
}

data class V6SourceShare(val contribution: V6SurveyContribution, val surveyUnits: Long, val realSeconds: Double)
data class V6UniversePosition(val address: V6UniverseAddress, val planetIndex: Long, val completedGalaxies: Long)
