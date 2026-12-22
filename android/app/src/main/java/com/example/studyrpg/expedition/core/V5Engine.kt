package com.example.studyrpg.expedition.core

/** V5 keeps the field reducer and its durable objects, while separating learning, spending and real construction. */
internal class V5Engine(private val content: ExpeditionContent) {
    private val field = V4Engine(content)
    private fun ok(s: ExpeditionSnapshot, message: String = s.message, vararg effects: String) = V4Decision(s.copy(message = message), effects = effects.toList())
    private fun fail(s: ExpeditionSnapshot, code: String, message: String) = V4Decision(s.copy(message = message), code, false)
    private fun near(a: GridPoint, b: GridPoint) = distance(a, b) <= 1
    private fun distance(a: GridPoint, b: GridPoint) = kotlin.math.abs(a.x - b.x) + kotlin.math.abs(a.y - b.y)
    private fun baseReady(s: ExpeditionSnapshot) = s.scene == ExpeditionScene.BASE && s.active == null && s.visit == null

    fun apply(s: ExpeditionSnapshot, a: ExpeditionAction, legacy: (ExpeditionSnapshot, ExpeditionAction) -> V4Decision): V4Decision {
        requireNotNull(s.v5) { "V5_STATE_REQUIRED" }
        val result = when (a.kind) {
            ExpeditionActionKind.CREDIT_FOCUS -> ok(V5FocusAccounting.credit(s, requireNotNull(a.checkpoint)))
            ExpeditionActionKind.ADVANCE_TIME -> advance(s, a)
            ExpeditionActionKind.BUILD -> build(s, a)
            ExpeditionActionKind.ACCELERATE_BUILD -> accelerate(s, a)
            ExpeditionActionKind.ACK_UNVEILING -> acknowledge(s, a)
            ExpeditionActionKind.SELECT_SUPPORT -> {
                val id = a.itemId ?: a.targetId
                if (id != null && V5Content.buildings.none { it.id == id }) fail(s, "UNKNOWN_PROJECT", "没有这个支持项目")
                else ok(s.copy(v5 = s.v5.copy(selectedProjectId = id)), "后续新学习将记录对这个项目的支持；正在进行的会话保持原来源。")
            }
            ExpeditionActionKind.SELECT_COMPANION -> {
                val id = a.itemId ?: a.targetId
                if (!baseReady(s) || id !in s.v5.companions) fail(s, "COMPANION_UNAVAILABLE", "在基地选择已经结识的伙伴")
                else ok(s.copy(v5 = s.v5.copy(selectedCompanionId = requireNotNull(id))), "下次学习与出发由这位伙伴同行；已有会话来源不变。")
            }
            ExpeditionActionKind.TRAIN_COMPANION -> train(s, a)
            ExpeditionActionKind.RESOLVE_SIDE_QUEST -> sideQuest(s, a.targetId ?: a.itemId.orEmpty())
            ExpeditionActionKind.UNLOCK_LANDING -> unlock(s, requireNotNull(a.expeditionId), a)
            ExpeditionActionKind.EQUIP_TOOL -> {
                val id = a.itemId ?: a.targetId
                if (!baseReady(s) || (id != null && id !in s.v5.ownedTools)) fail(s, "TOOL_UNAVAILABLE", "在基地安装已拥有的工具；现场工具保持不变")
                else ok(s.copy(v5 = s.v5.copy(equippedTool = id)), "工具已安装，下次出发冻结工具配置。")
            }
            ExpeditionActionKind.REMOTE_SCAN -> remoteScan(s, a.targetId ?: a.itemId.orEmpty())
            ExpeditionActionKind.LINK_TRAILER -> trailer(s, a.targetId ?: a.itemId.orEmpty())
            ExpeditionActionKind.COMPANION_ASSIST -> assist(s)
            ExpeditionActionKind.SELECT_OPTION -> select(s, requireNotNull(a.optionId), a, legacy)
            ExpeditionActionKind.DEVICE_INPUT, ExpeditionActionKind.INPUT -> input(s, a, legacy)
            ExpeditionActionKind.SELECT_EXPEDITION -> {
                val id = requireNotNull(a.expeditionId)
                if (!baseReady(s) || id !in 1..6) fail(s, "LANDING_UNAVAILABLE", "先结束当前现场，再选择可玩落点")
                else ok(s.copy(selectedExpeditionId = id, baseMenu = BaseMenu.EXPEDITION, menuIndex = 0), V5Rules.landingAvailability(s, id).reason)
            }
            ExpeditionActionKind.OPEN_REGION, ExpeditionActionKind.ENTER_MAP -> {
                val id = a.expeditionId ?: s.selectedExpeditionId
                if (id != null && id >= 5) {
                    if (!baseReady(s) || id !in s.regionAccess) fail(s, "PERMIT_REQUIRED", "先用1枚晶核建立永久导航许可，再免费进入")
                    else field.apply(s, a.copy(kind = ExpeditionActionKind.VISIT, expeditionId = id), legacy)
                } else field.apply(s, a, legacy)
            }
            ExpeditionActionKind.MECHANISM, ExpeditionActionKind.START_WIRING -> if (s.active?.kind == RunKind.FREE && s.active.expeditionId >= 5 && (a.targetId == "goal" || a.kind == ExpeditionActionKind.START_WIRING)) specialGoal(s) else field.apply(s, a, legacy)
            ExpeditionActionKind.HINT -> if (s.active?.kind == RunKind.FREE && s.active.expeditionId >= 5) ok(s, objective(s)) else field.apply(s, a, legacy)
            else -> field.apply(s, a, legacy)
        }
        return if (result.accepted) result.copy(state = reconcile(s, result.state)) else result
    }

    private fun reconcile(before: ExpeditionSnapshot, output: ExpeditionSnapshot): ExpeditionSnapshot {
        var s = output
        var v = requireNotNull(s.v5)
        var buildings = v.buildings
        var unlocked = v.unlockedBuilds
        val oldField = before.active?.let { it.contentVersion < 3 } == true
        val keys = mapOf("workshop_lights" to "base_lights", "workshop" to "workshop", "greenhouse" to "greenhouse", "signal" to "signal")
        keys.forEach { (flag, id) ->
            if (flag in s.base.facilities) {
                unlocked = unlocked + id
                if (oldField || id == "signal") buildings = buildings + (id to maxOf(1, buildings[id] ?: 0))
            }
        }
        if ("TRACKS" in s.milestones || 2 in s.completedExpeditions) unlocked = unlocked + "warp"
        if (s.base.companions.isNotEmpty()) { buildings = buildings + ("companions" to maxOf(1, buildings["companions"] ?: 0)); unlocked = unlocked + "companions" }
        val companions = v.companions + s.base.companions.filter { it !in v.companions }.associateWith { CompanionProgress(it) }
        // A newly recovered blueprint is a construction permission; it is not an already-operating building.
        val facilities = s.base.facilities.filterNot { flag -> keys[flag]?.let { (buildings[it] ?: 0) < 1 } == true }.toSet()
        v = v.copy(buildings = buildings, unlockedBuilds = unlocked, companions = companions)
        val entered = s.active
        if (before.active == null && entered != null && entered.kind != RunKind.LEGACY) {
            val run = entered
            s = s.copy(active = run.copy(contentVersion = 3, v5ToolId = v.equippedTool,
                v5CargoBonus = if ((buildings["workshop"] ?: 0) >= 2) 1 else 0))
            if (run.kind == RunKind.FREE) v = v.copy(visitedRegions = v.visitedRegions + run.expeditionId)
        }
        val finished = before.active
        if (finished != null && s.active == null && finished.kind == RunKind.COMMISSION && finished.contentVersion >= 3 && "commission_main" in finished.claimedSites && finished.runId !in v.validCommissionIds) {
            val ids = v.validCommissionIds + finished.runId
            val claims = ids.size / 3
            v = v.copy(validCommissionIds = ids, engineeringSupplies = v.engineeringSupplies + claims - v.commissionSupplyClaims, commissionSupplyClaims = claims)
        }
        val recoveredPlans = keys.values.filter { it in unlocked && it !in before.v5!!.unlockedBuilds && (buildings[it] ?: 0) == 0 }
        val message = when {
            !oldField && !before.tutorial.completed && s.tutorial.completed -> "芽芽安全回到基地。第一盏灯的线路已备好，回基地开工，8秒后亮起，也可跳过这次教学施工。"
            recoveredPlans.isNotEmpty() -> "现场成果已保存，取得${recoveredPlans.joinToString("、") { id -> V5Content.buildings.single { it.id == id }.name }}的建设资格。回基地准备材料并开工，建成后才投入运行。"
            else -> s.message
        }
        return s.copy(v5 = v, base = s.base.copy(facilities = facilities), message = message)
    }

    private fun pay(s: ExpeditionSnapshot, cost: V5Cost, id: String, target: String): ExpeditionSnapshot {
        require(V5Rules.costAvailability(s, cost).enabled) { "INSUFFICIENT_RESOURCES" }
        val v = requireNotNull(s.v5)
        return s.copy(inventory = s.inventory - cost.materials,
            base = s.base.copy(consumables = s.base.consumables + cost.plants.mapValues { (key, count) -> s.base.consumables.getValue(key) - count }),
            v5 = v.copy(lockResources = if (cost.crystals == 0L) v.lockResources else v.lockResources.copy(spent = v.lockResources.spent + LockSpend(id, target, cost.crystals))))
    }
    private fun build(s: ExpeditionSnapshot, a: ExpeditionAction): V4Decision {
        val id = a.itemId ?: a.targetId.orEmpty()
        val can = V5Rules.buildAvailability(s, id)
        if (!can.enabled) return fail(s, "BUILD_REQUIREMENTS", can.reason)
        val now = requireNotNull(a.utcMillis) { "CLOCK_REQUIRED" }; require(now >= 0)
        val cost = V5Rules.buildingCost(s, id)
        val paid = pay(s, cost, a.actionId, "build:$id")
        val v = requireNotNull(paid.v5)
        val def = V5Content.buildings.single { it.id == id }
        val level = (v.buildings[id] ?: 0) + 1
        val duration = Math.multiplyExact(if (level == 1) def.initialSeconds else def.upgradeSeconds, 1000)
        val job = BuildJob(a.actionId, id, level, duration, now, Math.addExact(now, duration), now, a.monotonicMillis, a.clockBootId, tutorial = id == "base_lights",
            paidMaterials = cost.materials, paidCrystals = cost.crystals, paidPlants = cost.plants)
        return ok(finishJobs(paid.copy(v5 = v.copy(buildJobs = v.buildJobs + job))), "${def.name}已开工；资源只扣一次，离线时也按现实时间施工。", "BUILD_STARTED")
    }
    private fun advance(s: ExpeditionSnapshot, a: ExpeditionAction): V4Decision {
        val now = requireNotNull(a.utcMillis) { "CLOCK_REQUIRED" }; require(now >= 0 && a.monotonicMillis >= 0)
        val v = requireNotNull(s.v5)
        val jobs = v.buildJobs.map { job ->
            if (job.completed) job else {
                val sameBoot = a.clockBootId != null && a.clockBootId == job.clockBootId
                val delta = if (sameBoot) (a.monotonicMillis - job.lastMonotonicMillis).coerceAtLeast(0) else (now - job.lastUtcMillis).coerceAtLeast(0)
                val elapsed = Math.addExact(job.elapsedMillis, minOf(delta, job.remainingMillis))
                job.copy(elapsedMillis = elapsed, deadlineUtcMillis = Math.addExact(maxOf(job.lastUtcMillis, now), (job.durationMillis - elapsed).coerceAtLeast(0)),
                    lastUtcMillis = maxOf(job.lastUtcMillis, now), lastMonotonicMillis = if (sameBoot) maxOf(job.lastMonotonicMillis, a.monotonicMillis) else a.monotonicMillis, clockBootId = a.clockBootId)
            }
        }
        val next = finishJobs(s.copy(v5 = v.copy(buildJobs = jobs)))
        return ok(next, if (next.v5!!.buildJobs.count { it.completed } > v.buildJobs.count { it.completed }) "工程已经建成并投入使用，可在基地观看揭幕。" else s.message)
    }
    private fun finishJobs(s: ExpeditionSnapshot): ExpeditionSnapshot {
        var v = requireNotNull(s.v5)
        var base = s.base
        val jobs = v.buildJobs.map { job ->
            if (!job.completed && job.remainingMillis == 0L) {
                v = v.copy(buildings = v.buildings + (job.buildingId to maxOf(v.buildings[job.buildingId] ?: 0, job.targetLevel)))
                base = base.copy(facilities = base.facilities + if (job.buildingId == "base_lights") "workshop_lights" else job.buildingId,
                    memories = base.memories + "building:${job.buildingId}:${job.targetLevel}")
                job.copy(completed = true)
            } else job
        }
        return s.copy(v5 = v.copy(buildJobs = jobs), base = base)
    }
    private fun accelerate(s: ExpeditionSnapshot, a: ExpeditionAction): V4Decision {
        val advanced = advance(s, a).state
        val can = V5Rules.accelerationAvailability(advanced, a.itemId ?: a.targetId.orEmpty())
        if (!can.enabled) return fail(advanced, "ACCELERATION_UNAVAILABLE", can.reason)
        val v = requireNotNull(advanced.v5)
        val jobs = v.buildJobs.map { job -> if (job.id == (a.itemId ?: a.targetId)) {
            val elapsed = minOf(job.durationMillis, job.elapsedMillis + 600_000)
            job.copy(elapsedMillis = elapsed, deadlineUtcMillis = Math.addExact(job.lastUtcMillis, job.durationMillis - elapsed), supplyUsed = true)
        } else job }
        return ok(finishJobs(advanced.copy(v5 = v.copy(buildJobs = jobs, engineeringSupplies = v.engineeringSupplies - 1))), "工程补给已使用，减少最多10分钟；这项工程不能重复使用。", "BUILD_ACCELERATED")
    }
    private fun acknowledge(s: ExpeditionSnapshot, a: ExpeditionAction): V4Decision {
        val advanced = advance(s, a).state
        val v = requireNotNull(advanced.v5)
        val id = a.itemId ?: a.targetId.orEmpty()
        val job = v.buildJobs.firstOrNull { it.id == id } ?: return fail(advanced, "JOB_NOT_FOUND", "没有这项工程")
        if (!job.completed && !job.tutorial) return fail(advanced, "BUILD_UNFINISHED", "施工尚未完成，可以稍后再看")
        return ok(finishJobs(advanced.copy(v5 = v.copy(buildJobs = v.buildJobs.map { if (it.id == id && it.tutorial) it.copy(elapsedMillis = it.durationMillis) else it }, unveilingSeen = v.unveilingSeen + id))), "建成效果已保存，建筑会持续运行。", "BUILD_REVEALED")
    }
    private fun train(s: ExpeditionSnapshot, a: ExpeditionAction): V4Decision {
        val id = a.itemId ?: a.targetId.orEmpty()
        val can = V5Rules.trainingAvailability(s, id)
        if (!can.enabled) return fail(s, "TRAINING_REQUIREMENTS", can.reason)
        val paid = pay(s, V5Rules.trainingCost(s, id), a.actionId, "training:$id")
        val v = requireNotNull(paid.v5); val p = v.companions.getValue(id)
        return ok(paid.copy(v5 = v.copy(companions = v.companions + (id to p.copy(stage = p.stage + 1))), base = paid.base.copy(memories = paid.base.memories + "companion:$id:${p.stage + 1}")),
            "${V5Content.companions.single { it.id == id }.name}进入培养阶段${p.stage + 1}；配件、动作与现场协助逐步开放。", "COMPANION_TRAINED")
    }
    private fun unlock(s: ExpeditionSnapshot, id: Int, a: ExpeditionAction): V4Decision {
        if (id !in 5..6 || !baseReady(s)) return fail(s, "LANDING_UNAVAILABLE", "在基地建立这处专属落点的永久导航")
        if (id in s.regionAccess) return ok(s, "已拥有永久许可，不重复扣晶核")
        val can = V5Rules.landingAvailability(s, id)
        if (!can.enabled) return fail(s, "LANDING_REQUIREMENTS", can.reason)
        return ok(pay(s, V5Cost(crystals = 1), a.actionId, "landing:$id").copy(regionAccess = s.regionAccess + id), "永久导航已建立。现在可以进入；地图尚未被实际探索。", "LANDING_UNLOCKED")
    }
    private fun persist(s: ExpeditionSnapshot): ExpeditionSnapshot {
        val run = s.active ?: return s
        return if (run.kind == RunKind.FREE) s.copy(regionFlags = s.regionFlags + (run.expeditionId to run.mechanism.flags), regionMechanisms = s.regionMechanisms + (run.expeditionId to run.mechanism.copy(attachedCrate = null, secondCrate = null, usedItems = emptySet()))) else s
    }
    private fun sideQuest(s: ExpeditionSnapshot, id: String): V4Decision {
        val can = V5Rules.sideQuestAvailability(s, id)
        if (!can.enabled) return fail(s, "SIDE_QUEST_REQUIREMENTS", can.reason)
        val v = requireNotNull(s.v5)
        val companion = when (id) { "lost_scout" -> "lingling"; "glass_garden" -> "lanlan"; else -> null }
        val tool = when (id) { "river_blueprint" -> "long_scanner"; "cargo_beacon" -> "cargo_train"; else -> null }
        val quest = V5Content.sideQuests.single { it.id == id }
        return ok(s.copy(v5 = v.copy(sideQuestClaims = v.sideQuestClaims + id, engineeringSupplies = v.engineeringSupplies + 1,
            ownedTools = v.ownedTools + listOfNotNull(tool), chart = v.chart.copy(discoveries = v.chart.discoveries.mapValues { (_, d) -> if (d.questId == id) d.copy(acknowledged = true) else d })),
            base = s.base.copy(companions = s.base.companions + listOfNotNull(companion), memories = s.base.memories + "sidequest:$id")),
            "${quest.title}完成：${quest.reward}。这处奖励永久只领一次。", "SIDE_QUEST_COMPLETED")
    }
    private fun specialGoal(s: ExpeditionSnapshot): V4Decision {
        val run = s.active ?: return fail(s, "NO_FIELD", "没有探索现场")
        val map = V5Content.landing(run.expeditionId)
        if (s.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT) || !near(run.position, map.find('G'))) return fail(s, "NOT_AT_GOAL", "先到目标设备旁")
        if ("goal_complete" in run.mechanism.flags) return ok(s, "目标已经恢复；固定奖励不会刷新")
        val m = run.mechanism
        val ready = if (run.expeditionId == 5) "drained" in m.flags && "tracks_used" in m.flags && "lights" in m.poweredSystems
            else "train_used" in m.flags && listOf("X", "Y").all { m.crates[it]?.let { p -> near(p, map.find('H')) } == true }
        if (!ready) return fail(s, "LANDING_GOAL_INCOMPLETE", objective(s))
        return ok(persist(s.copy(active = run.copy(status = ExpeditionStatus.REPAIRED, mechanism = m.copy(flags = m.flags + "goal_complete")), milestones = s.milestones + map.milestone,
            base = s.base.copy(memories = s.base.memories + "region:${run.expeditionId}"))), "${map.completionText} 去h完成独立支线并领取成果，再返回S。", "LANDING_REPAIRED")
    }
    private fun remoteScan(s: ExpeditionSnapshot, target: String): V4Decision {
        val can = V5Rules.remoteScanAvailability(s, target)
        if (!can.enabled) return fail(s, "REMOTE_SCAN_UNAVAILABLE", can.reason)
        val run = requireNotNull(s.active); val map = requireNotNull(field.currentMap(s))
        val d = distance(map.find(target.single()), map.find('G'))
        val m = run.mechanism.copy(measurements = run.mechanism.measurements + (target to d), flags = run.mechanism.flags + "scanned:$target")
        return ok(persist(s.copy(active = run.copy(mechanism = m))), "远距测量${target}点：目标距离${d}格。记录已保存，仍由你比较线索和操作目标。", "REMOTE_SCANNED")
    }
    private fun trailer(s: ExpeditionSnapshot, target: String): V4Decision {
        val can = V5Rules.trailerAvailability(s, target)
        if (!can.enabled) return fail(s, "TRAILER_UNAVAILABLE", can.reason)
        val run = requireNotNull(s.active)
        return ok(s.copy(active = run.copy(mechanism = run.mechanism.copy(secondCrate = if (run.mechanism.secondCrate == target) null else target))),
            if (run.mechanism.secondCrate == target) "后节挂钩已松开；两只货箱保持真实位置。" else "第二只货箱已连成拖车列，先找空地转弯再运输。", "TRAILER_LINKED")
    }
    private fun assist(s: ExpeditionSnapshot): V4Decision {
        val can = V5Rules.assistanceAvailability(s)
        if (!can.enabled) return fail(s, "ASSIST_UNAVAILABLE", can.reason)
        val run = requireNotNull(s.active)
        val m = run.mechanism.copy(flags = run.mechanism.flags + "companion_assist", hintLevel = maxOf(2, run.mechanism.hintLevel),
            usedItems = run.mechanism.usedItems + if (s.v5?.selectedCompanionId == "lanlan") setOf("echo") else emptySet())
        val guidance = when (s.v5?.selectedCompanionId) {
            "maintenance" -> {
                val p = run.position; val map = requireNotNull(field.currentMap(s))
                val exits = listOf("北" to GridPoint(p.x, p.y - 1), "东" to GridPoint(p.x + 1, p.y), "南" to GridPoint(p.x, p.y + 1), "西" to GridPoint(p.x - 1, p.y))
                    .filter { (_, point) -> field.passable(s, map, point) && point !in m.crates.values }.map { it.first }
                "维护机器人标出了可行驶方向：${exits.joinToString("、").ifBlank { "四面受阻，先调整机关或松开挂钩" }}；挂钩后的货箱会逐格跟随，向货箱倒车会碰撞。"
            }
            "lanlan" -> "澜澜感知到了目标附近的生态回声，范围已在现场标出。${objective(s)}"
            "lingling" -> "零零扩展了扫描器1格测距范围。${objective(s)}"
            else -> objective(s)
        }
        return ok(persist(s.copy(active = run.copy(mechanism = m))), "${guidance} 协助不代替操作，也不会多算学习。", "COMPANION_ASSISTED")
    }

    fun objective(s: ExpeditionSnapshot): String {
        val run = s.active
        return when {
            run?.kind == RunKind.FREE && run.expeditionId == 5 && run.status != ExpeditionStatus.REPAIRED -> "操作v排水，实际通过M验证履带；在p接通照明，再到G恢复生态舱"
            run?.kind == RunKind.FREE && run.expeditionId == 6 && run.status != ExpeditionStatus.REPAIRED -> "在p接通工具校准借用拖架；依次挂接X与Y，实际把两箱停在H本格或邻格，再操作G"
            else -> field.objective(s)
        }
    }
    fun menuOptions(s: ExpeditionSnapshot): List<MenuOption> {
        if (s.scene == ExpeditionScene.BASE && s.baseMenu == BaseMenu.EXPEDITION) return buildList {
            val selected = s.selectedExpeditionId
            if (selected != null) {
                val can = V5Rules.landingAvailability(s, selected)
                val locked = selected >= 5 && selected !in s.regionAccess
                add(MenuOption(if (locked) "v5:unlock:$selected" else "open:$selected", if (locked) "建立永久导航 · 1晶核" else if (selected in s.regionAccess) "免费进入${V5Content.landing(selected).name}" else "永久开放 · 20航能", can.reason, can.enabled))
                add(MenuOption("cancel", "取消选择 · 不扣资源"))
            } else (1..6).forEach { id -> add(MenuOption("select:$id", V5Content.landing(id).name, V5Rules.landingAvailability(s, id).reason, s.active == null)) }
            add(MenuOption("base", "返回基地"))
        }
        val options = field.menuOptions(s).toMutableList()
        if (s.scene == ExpeditionScene.BASE) {
            val ids = when (s.baseMenu) { BaseMenu.MAIN -> listOf("base_lights", "warp", "signal"); BaseMenu.WORKSHOP -> listOf("workshop"); BaseMenu.GREENHOUSE -> listOf("greenhouse"); BaseMenu.COMPANIONS -> listOf("companions"); else -> emptyList() }
            ids.forEach { id -> val can = V5Rules.buildAvailability(s, id); options.add(0, MenuOption("v5:build:$id", "建设 / 升级${V5Content.buildings.single { it.id == id }.name}", can.reason, can.enabled)) }
            if (s.baseMenu == BaseMenu.WORKSHOP) s.v5?.ownedTools.orEmpty().forEach { id -> options.add(0, MenuOption("v5:equip:$id", "安装${V5Content.tools.single { it.id == id }.name}", enabled = baseReady(s))) }
            if (s.baseMenu == BaseMenu.COMPANIONS) s.v5?.companions.orEmpty().forEach { (id, _) ->
                val def = V5Content.companions.firstOrNull { it.id == id } ?: return@forEach
                val can = V5Rules.trainingAvailability(s, id)
                options.add(0, MenuOption("v5:train:$id", "培养${def.name}", can.reason, can.enabled)); options.add(0, MenuOption("v5:companion:$id", "与${def.name}同行", enabled = baseReady(s)))
            }
        }
        val run = s.active
        if (s.scene == ExpeditionScene.INSPECT && run != null && run.contentVersion >= 3) {
            if (run.kind == RunKind.FREE && run.expeditionId >= 5 && s.inspectionSite == "h") options.removeAll { it.id == "mechanism:rescue" }
            if (run.kind == RunKind.FREE && run.expeditionId == 6 && s.inspectionSite == "H") {
                options.removeAll { it.id == "mechanism:optional" }
                val dock = V5Content.landing(6).find('H')
                val parked = run.mechanism.crates.values.count { near(it, dock) }
                options.add(0, MenuOption("v5:dock_status", "货箱送达 $parked / 2", "X与Y都停在H本格或邻格，实际双节运输后去G确认", false))
            }
            V5Content.sideQuests.filter { it.regionId == run.expeditionId && it.site.toString() == s.inspectionSite && run.kind == RunKind.FREE }.forEach { q ->
                val can = V5Rules.sideQuestAvailability(s, q.id); options.add(0, MenuOption("v5:quest:${q.id}", q.title, can.reason, can.enabled))
            }
            if (s.inspectionSite in setOf("X", "Y")) run.mechanism.crates.keys.filter { it != run.mechanism.attachedCrate }.forEach { target ->
                val can = V5Rules.trailerAvailability(s, target)
                options.add(0, MenuOption("v5:trailer:$target", if (run.mechanism.secondCrate == target) "松开${target}后节挂钩" else "连接${target}为第二节拖车", can.reason, can.enabled))
            }
            listOf("1", "2", "3").forEach { target -> val can = V5Rules.remoteScanAvailability(s, target); if (can.enabled) options.add(0, MenuOption("v5:scan:$target", "远距测量${target}点", can.reason)) }
            val assist = V5Rules.assistanceAvailability(s); if (assist.enabled) options.add(0, MenuOption("v5:assist", "请伙伴检查现场", assist.reason))
            if (run.expeditionId >= 5 && run.kind == RunKind.FREE && s.inspectionSite == "G") return options.map { if (it.id == "mechanism:goal") it.copy(detail = objective(s)) else it }
        }
        return options
    }
    private fun select(s: ExpeditionSnapshot, id: String, a: ExpeditionAction, legacy: (ExpeditionSnapshot, ExpeditionAction) -> V4Decision): V4Decision {
        val option = menuOptions(s).firstOrNull { it.id == id } ?: return fail(s, "OPTION_UNAVAILABLE", "此选项不在当前画面")
        if (!option.enabled) return fail(s, "OPTION_UNAVAILABLE", option.detail.ifBlank { option.label })
        if (id.startsWith("v5:")) {
            val parts = id.split(':'); val target = parts.getOrNull(2)
            val kind = when (parts[1]) { "unlock" -> ExpeditionActionKind.UNLOCK_LANDING; "build" -> ExpeditionActionKind.BUILD; "train" -> ExpeditionActionKind.TRAIN_COMPANION; "companion" -> ExpeditionActionKind.SELECT_COMPANION; "equip" -> ExpeditionActionKind.EQUIP_TOOL; "quest" -> ExpeditionActionKind.RESOLVE_SIDE_QUEST; "trailer" -> ExpeditionActionKind.LINK_TRAILER; "scan" -> ExpeditionActionKind.REMOTE_SCAN; else -> ExpeditionActionKind.COMPANION_ASSIST }
            return apply(s, a.copy(kind = kind, targetId = target, itemId = target, expeditionId = target?.toIntOrNull()), legacy)
        }
        if (id.startsWith("select:") || id.startsWith("open:")) return apply(s, a.copy(kind = if (id.startsWith("select:")) ExpeditionActionKind.SELECT_EXPEDITION else ExpeditionActionKind.OPEN_REGION, expeditionId = id.substringAfter(':').toInt()), legacy)
        if (id == "mechanism:goal" && s.active?.kind == RunKind.FREE && s.active.expeditionId >= 5) return specialGoal(s)
        return field.apply(s, a.copy(kind = ExpeditionActionKind.SELECT_OPTION, optionId = id), legacy)
    }
    private fun input(s: ExpeditionSnapshot, a: ExpeditionAction, legacy: (ExpeditionSnapshot, ExpeditionAction) -> V4Decision): V4Decision {
        if (a.kind == ExpeditionActionKind.INPUT && a.buttonPhase != ButtonPhase.UP) return ok(s)
        val input = a.deviceInput ?: when (a.button) { GameButton.K1 -> DeviceInput.LEFT; GameButton.K3 -> DeviceInput.RIGHT; else -> DeviceInput.INTERACT }
        if (s.scene in setOf(ExpeditionScene.MAP, ExpeditionScene.WIRING) || input in setOf(DeviceInput.BACK, DeviceInput.PAUSE)) return field.apply(s, a.copy(kind = ExpeditionActionKind.DEVICE_INPUT, deviceInput = input), legacy)
        val options = menuOptions(s)
        if (options.isEmpty()) return ok(s)
        return if (input in setOf(DeviceInput.INTERACT, DeviceInput.CONFIRM)) select(s, options[s.menuIndex.coerceIn(options.indices)].id, a, legacy)
        else ok(s.copy(menuIndex = Math.floorMod(s.menuIndex + if (input in setOf(DeviceInput.UP, DeviceInput.LEFT)) -1 else 1, options.size)))
    }
}
