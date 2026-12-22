package com.example.studyrpg.expedition.ui

import com.example.studyrpg.expedition.core.*
import kotlin.math.*

/** Display-only navigation. Never serializes into the learning ledger. */
internal sealed interface V6ChartView {
    data class System(val address: V6UniverseAddress) : V6ChartView
    data class Overview(val anchorId: String) : V6ChartView
}
internal data class V6ChartSystem(val body: V6CelestialBody, val ordinal: Int)
internal data class V6ChartPoint(val x: Float, val y: Float)
internal object V6ChartNavigation {
    fun current(state: V6UniverseState): V6CelestialBody {
        val address = V6Universe.locate(state, (state.surveyUnits - 1).coerceAtLeast(0) / V6Universe.PLANET_UNITS).address
        return V6Universe.system(state, address.galaxy, address.sector, address.system)
    }
    fun appeared(state: V6UniverseState): List<V6ChartSystem> {
        val systems = mutableListOf<V6ChartSystem>()
        var planet = 0L
        do {
            val a = V6Universe.locate(state, planet).address
            val body = V6Universe.system(state, a.galaxy, a.sector, a.system)
            if (body.startUnit >= state.surveyUnits && systems.isNotEmpty()) break
            systems += V6ChartSystem(body, systems.size)
            planet = body.firstPlanetIndex + body.planetCount
        } while (planet <= (state.surveyUnits - 1).coerceAtLeast(0) / V6Universe.PLANET_UNITS)
        return systems
    }
    // Fixed global spiral: append-only positions, independent of viewport and earned progress.
    fun position(ordinal: Int): V6ChartPoint {
        require(ordinal >= 0)
        val radius = 150.0 * sqrt(ordinal.toDouble())
        val angle = ordinal * PI * (3 - sqrt(5.0))
        return V6ChartPoint((cos(angle) * radius).toFloat(), (sin(angle) * radius).toFloat())
    }
}
