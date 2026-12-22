package com.example.studyrpg.expedition.core

/** V6 mutations are pure. The device writes the returned snapshot and scene in one atomic commit. */
object V6Engine {
    fun migrate(snapshot: ExpeditionSnapshot, nowMillis: Long): ExpeditionSnapshot {
        if (snapshot.v6 != null) return snapshot
        val s = if (snapshot.v5 == null) ExpeditionV5Migration.toV5(snapshot) else snapshot
        val old = requireNotNull(s.v5)
        val mapped = buildSet { add("scanner"); if (Equipment.RACK in s.ownedEquipment || "cargo_train" in old.ownedTools) add("tractor"); if (Equipment.SEARCHLIGHT in s.ownedEquipment || "long_scanner" in old.ownedTools) add("scanner") }
        return s.copy(rulesVersion = 6, contentVersion = 4, snapshotSchemaVersion = 4, assetVersion = 6,
            revision = s.revision + 1, eventSeq = s.eventSeq + 1,
            scene = ExpeditionScene.BASE, v6 = V6State(migratedAt = nowMillis,
                universe = V6Universe.migrate(old.study, old.chart, nowMillis), legacyChart = old.chart,
                licenses = s.regionAccess.map { "ch$it" }.toSet(),
                ownedModules = mapped, installedModules = mapped,
                companions = old.companions.keys + s.base.companions,
                buildings = old.buildings + ("habitat" to maxOf(1, old.buildings["companions"] ?: 1))),
            message = "星芽基地已接入回声航路。历史航图与所有已获权益保留。")
    }

    fun credit(before: ExpeditionSnapshot, credited: ExpeditionSnapshot, cp: FocusCheckpoint): ExpeditionSnapshot {
        val v = before.v6 ?: return credited
        val previous = before.v5!!.study.watermarks[cp.sessionId]
        val delta = cp.committedEffectiveSeconds - (previous?.effectiveSeconds ?: 0)
        if (delta <= 0) return credited
        val locked = cp.cumulativeVerifiedLockSeconds - (previous?.verifiedLockSeconds ?: 0)
        val ordinary = Math.addExact(v.ordinarySeconds, delta - locked)
        val encounters = v.encounters.toMutableList()
        if (cp.rewardRulesVersion >= 6) for (slot in v.ordinarySeconds / 1500 until ordinary / 1500) {
            val draw = java.util.Random(stableSeed(before.worldId, slot)).nextInt(100)
            val kind = when { draw < 4 -> "CRYSTAL"; draw < 9 -> "STORY"; draw < 15 -> "MATERIAL"; draw < 20 -> "SAMPLE"; else -> "NONE" }
            encounters += V6Encounter(slot, kind, cp.sessionId, atMillis = cp.utcMillis)
        }
        val goal = V6Rules.goals.firstOrNull { it.id == cp.voyageGoalId }
        val goals = if (goal == null) v.goals else v.goals + (goal.id to Math.addExact(v.goals[goal.id] ?: 0, if (goal.lockOnly) locked else delta))
        val crystalDelta = credited.v5!!.lockResources.minted - before.v5.lockResources.minted
        val tx = V6Transaction("focus:${cp.sessionId}:${cp.committedEffectiveSeconds}", "FOCUS", delta * 2 + locked, crystalDelta, cp.sessionId, cp.utcMillis)
        val last = v.transactions.lastOrNull()
        val transactions = if (last?.kind == "FOCUS" && last.sourceId == cp.sessionId) v.transactions.dropLast(1) +
            last.copy(energyUnits = Math.addExact(last.energyUnits,tx.energyUnits), crystals = Math.addExact(last.crystals,tx.crystals), atMillis = cp.utcMillis)
            else v.transactions + tx
        return credited.copy(v6 = v.copy(universe = V6Universe.credit(v.universe, cp.source(), delta, cp.utcMillis),
            ordinarySeconds = ordinary, encounters = encounters, goals = goals, transactions = transactions))
    }

    private fun stableSeed(worldId: String, slot: Long): Long {
        var hash = 1125899906842597L
        worldId.forEach { hash = hash * 31 + it.code }
        return hash xor (slot * -7046029254386353131L)
    }

    fun advance(snapshot: ExpeditionSnapshot, nowMillis: Long): ExpeditionSnapshot {
        val v = snapshot.v6 ?: return snapshot
        val jobs = v.jobs.map { if (!it.completed && nowMillis >= it.startMillis + it.durationMillis) it.copy(completed = true) else it }
        val buildings = v.buildings.toMutableMap()
        snapshot.v5?.buildings.orEmpty().filterKeys { it in V6Rules.buildingNames }.forEach { (id, level) ->
            buildings[id] = maxOf(buildings[id] ?: 0, level)
        }
        jobs.filter { it.completed }.forEach { buildings[it.buildingId] = maxOf(buildings[it.buildingId] ?: 0, it.targetLevel) }
        return snapshot.copy(v5 = snapshot.v5!!.copy(buildings = snapshot.v5.buildings + buildings.filterKeys { it in setOf("greenhouse", "workshop", "signal") }.mapValues { minOf(2, it.value) }), v6 = v.copy(universe = V6Universe.advanceTime(v.universe, nowMillis), jobs = jobs, buildings = buildings))
    }

    fun routeAvailability(s: ExpeditionSnapshot, routeId: String): ActionAvailability {
        val v = s.v6 ?: return ActionAvailability(false, "先结束旧航行，回到基地升级")
        val route = V6Content.route(routeId) ?: return ActionAvailability(false, "没有可玩的航路")
        if (v.voyage != null || s.active != null) return ActionAvailability(false, "先继续或结束已保存的现场")
        if (route.requiredChapter > 0 && "ch${route.requiredChapter}" !in v.completedRoutes) return ActionAvailability(false, "先完成第${route.requiredChapter}章")
        if (route.requiredGoal != null && !V6Rules.goalReady(v, route.requiredGoal)) return ActionAvailability(false, "选择对应航行目标，完成真实专注以揭示线索")
        val cost = if (routeId in v.licenses) route.revisitCost else route.firstCost
        if (V5Rules.energyUnits(s) < cost.energy * 120L || s.v5!!.lockResources.balance < cost.crystals) return ActionAvailability(false, "补给不足：需要${cost.energy}航能、${cost.crystals}核晶")
        return ActionAvailability(true, "${cost.energy}航能 · ${cost.crystals}核晶")
    }

    internal fun apply(original: ExpeditionSnapshot, a: ExpeditionAction): V4Decision {
        var s = advance(original, a.utcMillis ?: 0)
        val v = requireNotNull(s.v6) { "V6_REQUIRED" }
        val now = a.utcMillis ?: 0
        when (a.optionId) {
            "depart" -> {
                val id = requireNotNull(a.targetId)
                val access = routeAvailability(s, id); require(access.enabled) { access.reason }
                val route = requireNotNull(V6Content.route(id))
                val cost = if (id in v.licenses) route.revisitCost else route.firstCost
                // Construct first; if anything fails no paid state can escape the reducer.
                val voyage = V6AdventureEngine.start(a.actionId, id, stableSeed(s.worldId, (v.routeVisits[id] ?: 0).toLong()),
                    v.installedModules, listOfNotNull(s.v5!!.selectedCompanionId).toSet().intersect(v.companions), v.hullLevel,
                    id in v.completedRoutes, v.routeFlags[id].orEmpty())
                s = spend(s, a.actionId, "DEPARTURE", cost.energy.toLong(), cost.crystals.toLong(), id, now)
                s = s.copy(v6 = s.v6!!.copy(voyage = voyage, licenses = v.licenses + id, recentReturn = null))
            }
            "adventure" -> {
                val voyage = requireNotNull(v.voyage) { "没有已保存航行" }
                val input = when (a.targetId) {
                    "up" -> V6AdventureInput.Move(0, -1); "down" -> V6AdventureInput.Move(0, 1)
                    "left" -> V6AdventureInput.Move(-1, 0); "right" -> V6AdventureInput.Move(1, 0)
                    "scan" -> V6AdventureInput.Scan; "interact" -> V6AdventureInput.Interact
                    "tow" -> V6AdventureInput.Tow; "dock" -> V6AdventureInput.Dock
                    "route" -> V6AdventureInput.ChooseRoute(a.slot ?: 0)
                    "event" -> V6AdventureInput.ChooseEvent(a.slot ?: 0)
                    "pause" -> V6AdventureInput.Pause; "resume" -> V6AdventureInput.Resume
                    "abandon" -> V6AdventureInput.Abandon
                    else -> throw IllegalArgumentException("UNKNOWN_INPUT")
                }
                val next = V6AdventureEngine.apply(voyage, input)
                s = s.copy(v6 = v.copy(voyage = next))
                val result = V6AdventureEngine.completion(next)
                if (result != null) s = settle(s, next, result, now)
                else if (a.targetId == "abandon") s = s.copy(v6 = v.copy(voyage = null, routeVisits = v.routeVisits + (voyage.routeId to ((v.routeVisits[voyage.routeId] ?: 0) + 1)), recentReturn = "本次航行已放弃，已消耗补给不退还。"))
            }
            "exchange" -> {
                s = spend(s, a.actionId, "EXCHANGE_DEBIT", 0, 1, "energy_exchange", now)
                val old = s.v5!!; val units = 15 * 120L
                val source = FocusSource("exchange:${a.actionId}", taskTitle = "核晶兑换")
                s = s.copy(v5 = old.copy(energy = old.energy.copy(totalCreditedUnits = Math.addExact(old.energy.totalCreditedUnits, units),
                    lots = old.energy.lots + EnergyLot("exchange:${a.actionId}", source, units, old.energy.nextOrder), nextOrder = old.energy.nextOrder + 1)),
                    v6 = s.v6!!.copy(transactions = s.v6!!.transactions + V6Transaction("exchange:${a.actionId}", "EXCHANGE_CREDIT", units, sourceId = "energy_exchange", atMillis = now)))
            }
            "encounter" -> {
                val slot = requireNotNull(a.targetId?.toLongOrNull())
                val event = v.encounters.single { it.slot == slot }
                require(event.kind != "NONE") { "此时间槽没有奇遇" }
                if (!event.claimed) {
                    val progress = minOf(3, event.progress + 1)
                    val claim = progress == 3
                    val crystals = if (claim && event.kind == "CRYSTAL") 1L else 0L
                    s = s.copy(v6 = v.copy(encounters = v.encounters.map { if (it.slot == slot) it.copy(progress = progress, claimed = claim) else it },
                        displays = if (claim) v.displays + V6Display("encounter:$slot:${event.kind}", "普通航行奇遇", now, 3) else v.displays,
                        transactions = if (claim) v.transactions + V6Transaction("encounter:$slot", "ENCOUNTER", crystals = crystals, sourceId = event.sessionId, atMillis = now) else v.transactions),
                        inventory = if (claim && event.kind == "MATERIAL") s.inventory + Materials(2, 1, 0) else s.inventory,
                        v5 = s.v5!!.copy(lockResources = s.v5.lockResources.copy(encounterMinted = s.v5.lockResources.encounterMinted + crystals)))
                }
            }
            "surveyUpgrade" -> {
                val upgrade = requireNotNull(V6Universe.nextUpgrade(v.universe)) { "测绘阵列已满级或施工中" }
                require(v.universe.totalRealSeconds >= upgrade.requiredRealSeconds) { "真实专注投入尚未达到升级门槛" }
                s = spend(s, a.actionId, "SURVEY_BUILD", upgrade.energyCost.toLong(), 0, "survey", now)
                s = s.copy(v6 = s.v6!!.copy(universe = V6Universe.startUpgrade(v.universe, now)))
            }
            "build" -> {
                val id = requireNotNull(a.targetId); require(id in V6Rules.buildingNames) { "未知建筑" }
                require(v.voyage == null) { "先返航开工" }
                require(v.jobs.none { it.buildingId == id && !it.completed }) { "工程已在施工" }
                val level = v.buildings[id] ?: 0; require(level < 3) { "已达到三个外观阶段" }
                val required = mapOf("dock" to "ch1", "workshop" to "ch2", "signal" to "ch3", "greenhouse" to "ch4", "water" to "ch4", "shipyard" to "ch5", "museum" to "ch6")[id]
                require(required == null || required in v.completedRoutes || level > 0) { "先完成对应主线取得建设资格" }
                s = spend(s, a.actionId, "BASE_BUILD", (level + 1) * 30L, 0, id, now)
                s = s.copy(v6 = s.v6!!.copy(jobs = v.jobs + V6BaseJob(a.actionId, id, level + 1, now, (level + 1) * 60_000L)))
            }
            "unveil" -> s = s.copy(v6 = v.copy(jobs = v.jobs.map { if (it.id == a.targetId && it.completed) it.copy(unveiled = true) else it }))
            "equip" -> { val id = requireNotNull(a.targetId); require(id in v.ownedModules && v.voyage == null) { "返航后安装已获得模块" }; s = s.copy(v6 = v.copy(installedModules = if (id in v.installedModules) v.installedModules - id else v.installedModules + id)) }
            "companion" -> { val id = requireNotNull(a.targetId); require(id in v.companions && v.voyage == null); s = s.copy(v5 = s.v5!!.copy(selectedCompanionId = id)) }
            "goal" -> { require(a.targetId == null || V6Rules.goals.any { it.id == a.targetId }); s = s.copy(v6 = v.copy(selectedGoalId = a.targetId)) }
            else -> throw IllegalArgumentException("UNKNOWN_V6_COMMAND")
        }
        return V4Decision(s.copy(message = when (a.optionId) { "depart" -> "航行现场已建立，许可与本次补给已一次确认"; "exchange" -> "1 枚核晶已兑换 15 航能"; "encounter" -> "奇遇调查进度已保存"; else -> s.v6?.recentReturn ?: "操作已保存" }))
    }

    private fun spend(s: ExpeditionSnapshot, id: String, kind: String, energy: Long, crystals: Long, target: String, now: Long): ExpeditionSnapshot {
        val old = requireNotNull(s.v5); val v = requireNotNull(s.v6)
        require(energy >= 0 && crystals >= 0 && old.lockResources.balance >= crystals) { "核晶不足" }
        val ledger = V5FocusAccounting.spend(old.energy, "v6:$id", Math.multiplyExact(energy, 120))
        val lock = if (crystals == 0L) old.lockResources else old.lockResources.copy(spent = old.lockResources.spent + LockSpend("v6:$id", target, crystals))
        return s.copy(v5 = old.copy(energy = ledger, lockResources = lock), v6 = v.copy(transactions = v.transactions + V6Transaction(id, kind, -energy * 120, -crystals, target, now)))
    }

    private fun settle(s: ExpeditionSnapshot, voyage: V6VoyageState, result: V6VoyageResult, now: Long): ExpeditionSnapshot {
        val v = s.v6!!
        if (voyage.id in v.settledVoyages) return s.copy(v6 = v.copy(voyage = null))
        val rewards = if (voyage.routeId in v.completedRoutes) emptySet() else result.fixedRewards
        val modules = rewards.filter { it.startsWith("module:") }.map { it.substringAfter(':') }.toSet()
        val partners = rewards.filter { it.startsWith("companion:") }.map { it.substringAfter(':') }.toSet()
        val hull = rewards.filter { it.startsWith("hull:") }.mapNotNull { it.substringAfter(':').toIntOrNull() }.maxOrNull() ?: v.hullLevel
        val displays = rewards.map { V6Display(it, voyage.routeId, now, V6Rules.unlockedBlocks(v).coerceAtMost(11)) }
        val builds = rewards.filter { it.startsWith("building:") }.associate { it.substringAfter(':') to 1 }
        val next = v.copy(voyage = null, completedRoutes = v.completedRoutes + voyage.routeId,
            routeFlags = v.routeFlags + (voyage.routeId to result.persistentFlags),
            routeVisits = v.routeVisits + (voyage.routeId to ((v.routeVisits[voyage.routeId] ?: 0) + 1)),
            ownedModules = v.ownedModules + modules, companions = v.companions + partners,
            hullLevel = maxOf(v.hullLevel, hull), displays = v.displays + displays,
            buildings = v.buildings + builds.mapValues { (id, level) -> maxOf(v.buildings[id] ?: 0, level) },
            settledVoyages = v.settledVoyages + voyage.id, samples = Math.addExact(v.samples,result.samples),
            returns = v.returns + V6ReturnRecord(voyage.id,voyage.routeId,now,result.summary,result.logs,result.materials,result.samples), recentReturn = result.summary)
        return s.copy(v6 = next, v5 = s.v5!!.copy(buildings = s.v5.buildings + next.buildings.filterKeys { it in setOf("greenhouse", "workshop", "signal") }.mapValues { minOf(2, it.value) }, companions = s.v5.companions + partners.associateWith { CompanionProgress(it) }),
            base = s.base.copy(companions = s.base.companions + partners), inventory = s.inventory + Materials(alloy = result.materials),
            scene = ExpeditionScene.BASE)
    }

    fun validate(s: ExpeditionSnapshot) {
        val v = s.v6 ?: return
        require(v.version == 6 && v.ordinarySeconds >= 0)
        V6Universe.validate(v.universe)
        require(v.universe.totalRealSeconds == s.v5!!.study.totalEffectiveSeconds) { "V6_REAL_TIME_IMBALANCE" }
        var previousSlot = -1L
        var claimedCrystals = 0L
        v.encounters.forEach { event ->
            require(event.slot > previousSlot) { "ENCOUNTER_SLOT_DUPLICATED_OR_REORDERED" }
            require(event.progress in 0..3 && (!event.claimed || event.progress == 3))
            if (event.kind == "CRYSTAL" && event.claimed) claimedCrystals++
            previousSlot = event.slot
        }
        require(v.transactions.map { it.id }.distinct().size == v.transactions.size) { "V6_TRANSACTION_DUPLICATED" }
        require(s.v5!!.lockResources.encounterMinted == claimedCrystals) { "ENCOUNTER_LEDGER_IMBALANCE" }
        require(v.hullLevel in 1..3 && v.installedModules.all { it in v.ownedModules })
    }
}
