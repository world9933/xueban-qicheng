package com.example.studyrpg.expedition.core

/** Pure, idempotent upgrade. The store must save a verified backup before committing this result. */
object ExpeditionMigration {
    const val RULES = 4
    const val CONTENT = 2
    const val SCHEMA = 2
    const val ASSETS = 4

    fun toV4(state: ExpeditionSnapshot): ExpeditionSnapshot {
        if (state.rulesVersion == RULES && state.snapshotSchemaVersion == SCHEMA) return state
        require(state.rulesVersion == 2 && state.contentVersion == 1 && state.snapshotSchemaVersion == 1) { "UNSUPPORTED_MIGRATION" }
        FocusAccounting.validate(state.focus)
        val preparing = state.active?.takeIf { it.status in setOf(ExpeditionStatus.PREPARING, ExpeditionStatus.READY) }
        val existingVisit = state.visit?.let { visit ->
            val old = state.history.lastOrNull { it.expeditionId == visit.expeditionId }
            (old ?: ExpeditionRun("migration-visit:${state.worldId}:${visit.expeditionId}", visit.expeditionId, ExpeditionStatus.REPAIRED)).copy(
                runId = "migration-visit:${state.worldId}:${visit.expeditionId}", status = ExpeditionStatus.REPAIRED, cargo = Materials(),
                position = visit.position, facing = visit.facing, contentVersion = 1, kind = RunKind.LEGACY)
        }
        val active = state.active?.takeUnless { it === preparing }?.copy(contentVersion = 1, kind = RunKind.LEGACY) ?: existingVisit
        val entered = state.completedExpeditions + state.history.map { it.expeditionId } + listOfNotNull(active?.expeditionId, state.visit?.expeditionId)
        val claims = (state.history + listOfNotNull(active)).flatMap { run -> run.claimedSites.map { "region:${run.expeditionId}:$it" } }.toSet()
        val facilities = buildSet { if ("POWER" in state.milestones) add("workshop"); if ("TRACKS" in state.milestones) add("greenhouse"); if ("ANTENNA" in state.milestones) add("signal"); if ("TOWER" in state.milestones) add("tower") }
        val companions = buildSet { if (state.tutorial.completed || entered.isNotEmpty()) add("yaya"); if ("TRACKS" in state.milestones) add("maintenance") }
        val flags = entered.associateWith { id -> if (id in state.completedExpeditions || active?.takeIf { it.expeditionId == id }?.status == ExpeditionStatus.REPAIRED) setOf("legacy_goal_complete") else emptySet() }
        return state.copy(rulesVersion = RULES, contentVersion = CONTENT, snapshotSchemaVersion = SCHEMA, assetVersion = ASSETS,
            revision = Math.addExact(state.revision, 1), eventSeq = Math.addExact(state.eventSeq, 1),
            focus = if (preparing != null) FocusAccounting.refund(state.focus, preparing.runId) else state.focus,
            active = active, visit = null, regionAccess = entered.toSet(), permanentClaims = claims, regionFlags = flags,
            // Only the already entered live run retains its map; completed regions use V4 on their next free visit.
            regionContentVersions = entered.associateWith { if (it == active?.expeditionId) 1 else 2 }, selectedExpeditionId = preparing?.expeditionId,
            scene = if (preparing != null) ExpeditionScene.BASE else state.scene,
            base = state.base.copy(facilities = state.base.facilities + facilities, companions = state.base.companions + companions,
                unlockedPlants = state.base.unlockedPlants + if ("ANTENNA" in state.milestones) setOf("echo_fern", "star_flower") else emptySet(),
                memories = state.base.memories + state.archives + if (state.chapterSouvenir) setOf("tower_reply") else emptySet()),
            input = ButtonInputState(), message = "存档已升级：未消耗的学习完整保留为航能，已有区域免费进入。")
    }
}
