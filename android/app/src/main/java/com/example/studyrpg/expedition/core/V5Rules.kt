package com.example.studyrpg.expedition.core

object V5Rules {
    fun energyUnits(s: ExpeditionSnapshot) = s.v5?.energy?.balanceUnits ?: Math.multiplyExact(s.focus.reserveSeconds, 2)
    fun energySeconds(s: ExpeditionSnapshot) = energyUnits(s) / 2
    fun plantSlots(s: ExpeditionSnapshot) = when { (s.v5?.buildings?.get("greenhouse") ?: 0) >= 2 -> 3; "greenhouse" in s.base.facilities -> 2; else -> 1 }
    fun plantUses(id: String) = V5Content.plantUses(id)
    fun buildingCost(s: ExpeditionSnapshot, id: String): V5Cost { val def = V5Content.buildings.single { it.id == id }; return if ((s.v5?.buildings?.get(id) ?: 0) == 0) def.initialCost else def.upgradeCost }
    fun costAvailability(s: ExpeditionSnapshot, cost: V5Cost): ActionAvailability {
        if (!s.inventory.contains(cost.materials)) return ActionAvailability(false, "普通材料不足：合金${cost.materials.alloy}、铜线${cost.materials.wire}、透镜${cost.materials.lens}")
        if ((s.v5?.lockResources?.balance ?: 0) < cost.crystals) return ActionAvailability(false, "需要${cost.crystals}枚跃迁晶核；验证盒锁学习每25分钟一枚")
        cost.plants.forEach { (id, count) -> if ((s.base.consumables[id] ?: 0) < count) return ActionAvailability(false, "缺少${count}份${V4Content.plants.firstOrNull { it.itemId == id }?.name ?: id}产物") }
        return ActionAvailability(true)
    }
    fun buildAvailability(s: ExpeditionSnapshot, id: String): ActionAvailability {
        val v = s.v5 ?: return ActionAvailability(false, "需要V5档案")
        val def = V5Content.buildings.firstOrNull { it.id == id } ?: return ActionAvailability(false, "没有这座建筑")
        if (s.scene != ExpeditionScene.BASE) return ActionAvailability(false, "回基地开工")
        if (v.buildJobs.any { it.buildingId == id && !it.completed }) return ActionAvailability(false, "这座建筑正在施工，其他建筑可同时开工")
        val level = v.buildings[id] ?: 0
        if (level >= 2 || (level == 1 && def.upgradeSeconds == 0L)) return ActionAvailability(false, "已达到当前最高等级")
        if (id !in v.unlockedBuilds && level == 0) return ActionAvailability(false, "继续探索，取得建设资格")
        return costAvailability(s, buildingCost(s, id))
    }
    fun landingAvailability(s: ExpeditionSnapshot, id: Int): ActionAvailability {
        if (id !in 1..6) return ActionAvailability(false, "此测绘节点尚未配置可玩落点")
        if (s.active != null) return ActionAvailability(false, "先结束或继续保存的现场")
        if (id in s.regionAccess) return ActionAvailability(true, "永久导航，免费重访")
        if (id in 2..4 && id - 1 !in s.completedExpeditions) return ActionAvailability(false, "先完成前一个区域并返航")
        if (id >= 3 && (s.v5?.buildings?.get("warp") ?: 0) < 1) return ActionAvailability(false, "先建成跃迁台：需要2枚晶核及普通材料")
        if (id >= 5) {
            val quest = V5Content.sideQuests.single { it.regionId == id }
            if (s.v5?.chart?.discoveries?.containsKey(quest.id) != true) return ActionAvailability(false, "继续测绘，发现这处支线坐标")
            if ((s.v5?.lockResources?.balance ?: 0) < 1) return ActionAvailability(false, "1枚晶核建立永久导航许可，之后不重复收取")
        } else if (energyUnits(s) < 2400) return ActionAvailability(false, "需要20航能开放，选择任务可以继续积累")
        return ActionAvailability(true, if (id >= 5) "1枚晶核永久开放" else "20航能永久开放")
    }
    fun trainingCost(s: ExpeditionSnapshot, companionId: String): V5Cost {
        val stage = s.v5?.companions?.get(companionId)?.stage ?: 0
        val food = V5Content.companions.single { it.id == companionId }.food
        val amount = maxOf(1, stage + 1 - if ((s.v5?.buildings?.get("companions") ?: 0) >= 2) 1 else 0)
        return V5Cost(plants = mapOf(food to amount) + if (stage > 0) mapOf("pigment" to stage) else emptyMap())
    }
    fun trainingAvailability(s: ExpeditionSnapshot, id: String): ActionAvailability {
        val p = s.v5?.companions?.get(id) ?: return ActionAvailability(false, "先在探索中结识伙伴")
        if (s.scene != ExpeditionScene.BASE || s.active != null) return ActionAvailability(false, "结束探索后在基地培养伙伴")
        if (p.stage >= 3) return ActionAvailability(false, "已完成三个培养阶段")
        val required = listOf(3600L, 10800L, 21600L)[p.stage]
        if (p.collaborationSeconds < required) return ActionAvailability(false, "需要累计${required / 60}分钟同行学习，目前${p.collaborationSeconds / 60}分钟")
        return costAvailability(s, trainingCost(s, id))
    }
    fun chartNodes(s: ExpeditionSnapshot): List<ChartNodeSummary> = (1..6).map { id -> ChartNodeSummary(id, V5Content.landing(id).name,
        (s.v5?.chart?.completedCells ?: 0) >= id, id in s.v5?.visitedRegions.orEmpty() || s.history.any { it.expeditionId == id } || s.active?.expeditionId == id,
        id in s.completedExpeditions, landingAvailability(s, id),
        s.v5?.chart?.let { StarChartAccounting.planetIndexForCell(it, id - 1L) } ?: 0, id - 1L) }
    fun scanRange(s: ExpeditionSnapshot) = 3 + (if ((s.v5?.buildings?.get("signal") ?: 0) >= 2) 1 else 0) + (if ((s.v5?.companions?.get("lingling")?.stage ?: 0) >= 3 && s.v5?.selectedCompanionId == "lingling") 1 else 0)
    fun accelerationAvailability(s: ExpeditionSnapshot, jobId: String): ActionAvailability {
        val v = s.v5 ?: return ActionAvailability(false, "需要V5档案")
        val job = v.buildJobs.firstOrNull { it.id == jobId } ?: return ActionAvailability(false, "没有这项工程")
        if (job.completed || job.supplyUsed) return ActionAvailability(false, "已完成或本工程已经使用过补给")
        if (job.tutorial) return ActionAvailability(false, "教学工程可直接跳过揭幕，不需要补给")
        if (v.engineeringSupplies < 1) return ActionAvailability(false, "完成独立支线，或每完成三份有效委托获得1份工程补给")
        return ActionAvailability(true, "使用1份补给，减少最多10分钟；本工程仅一次")
    }
    private fun activeMap(s: ExpeditionSnapshot): MapDefinition? = s.active?.let { run -> when (run.kind) {
        RunKind.FREE -> V5Content.landing(run.expeditionId)
        RunKind.COMMISSION -> V4Content.commission(requireNotNull(run.commissionType), run.variant, run.expeditionId)
        else -> null
    } }
    private fun near(a: GridPoint, b: GridPoint) = kotlin.math.abs(a.x - b.x) + kotlin.math.abs(a.y - b.y) <= 1
    fun sideQuestAvailability(s: ExpeditionSnapshot, id: String): ActionAvailability {
        val v = s.v5 ?: return ActionAvailability(false, "需要V5档案")
        val q = V5Content.sideQuests.firstOrNull { it.id == id } ?: return ActionAvailability(false, "没有这条支线")
        if (id in v.sideQuestClaims) return ActionAvailability(false, "这份固定成果已经取得")
        if (id !in v.chart.discoveries) return ActionAvailability(false, "继续真实学习，测绘后会发现这条线索")
        val run = s.active ?: return ActionAvailability(false, "前往${V5Content.landing(q.regionId).name}，实际完成现场操作")
        if (run.kind != RunKind.FREE || run.expeditionId != q.regionId || run.contentVersion < 3) return ActionAvailability(false, "在V5对应探索落点完成支线；旧现场先正常结束")
        if (s.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT) || !near(run.position, V5Content.landing(q.regionId).find(q.site))) return ActionAvailability(false, "靠近${q.site}，查看独立支线")
        val m = run.mechanism
        val ready = when (id) {
            "lost_scout" -> "POWER" in s.milestones && ("tools" in m.poweredSystems || "emergency" in m.flags)
            "river_blueprint" -> "tracks_used" in m.flags && ("drained" in m.flags || "bridge" in m.flags) && (run.lockedEquipment == Equipment.SEARCHLIGHT || "glow" in m.usedItems)
            else -> "goal_complete" in m.flags
        }
        return ActionAvailability(ready, if (ready) "完成现场操作，领取${q.reward}" else q.objective)
    }
    fun remoteScanAvailability(s: ExpeditionSnapshot, target: String): ActionAvailability {
        val run = s.active ?: return ActionAvailability(false, "没有探索现场")
        if (run.v5ToolId != "long_scanner" || run.contentVersion < 3) return ActionAvailability(false, "出发前安装远距扫描器")
        if (s.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT)) return ActionAvailability(false, "回到现场再扫描")
        val map = activeMap(s) ?: return ActionAvailability(false, "此现场不使用远距扫描")
        if (target !in listOf("1", "2", "3") || map.rows.none { target.single() in it }) return ActionAvailability(false, "这里没有这个测量点")
        if ("ANTENNA" !in s.milestones && "antenna_installed" !in run.mechanism.flags) return ActionAvailability(false, "先安装天线")
        val p = map.find(target.single())
        if (kotlin.math.abs(p.x - run.position.x) + kotlin.math.abs(p.y - run.position.y) > scanRange(s)) return ActionAvailability(false, "超过${scanRange(s)}格扫描范围")
        return ActionAvailability(true, "在${scanRange(s)}格范围内测量，不必走到测量点")
    }
    fun trailerAvailability(s: ExpeditionSnapshot, target: String): ActionAvailability {
        val run = s.active ?: return ActionAvailability(false, "没有探索现场")
        if (run.contentVersion < 3 || s.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT)) return ActionAvailability(false, "在V5现场操作拖架")
        if (run.v5ToolId != "cargo_train" && !(run.kind == RunKind.FREE && run.expeditionId == 6 && "tools" in run.mechanism.poweredSystems)) return ActionAvailability(false, "安装双节牵引架；货港可先在p校准借用架")
        val m = run.mechanism
        val first = m.attachedCrate ?: return ActionAvailability(false, "先用普通牵引钩连接第一只货箱")
        if (target == first || target !in m.crates) return ActionAvailability(false, "请选择另一只货箱作为第二节")
        if (!near(run.position, m.crates.getValue(first)) || !near(m.crates.getValue(first), m.crates.getValue(target))) return ActionAvailability(false, "两只货箱需要相邻，车辆保持连接第一节")
        return ActionAvailability(true, if (m.secondCrate == target) "分开卸载，位置保留" else "第二节跟随第一节的真实轨迹")
    }
    fun assistanceAvailability(s: ExpeditionSnapshot): ActionAvailability {
        val run = s.active ?: return ActionAvailability(false, "没有探索现场")
        val v = s.v5 ?: return ActionAvailability(false, "需要V5档案")
        if (run.contentVersion < 3 || run.kind !in setOf(RunKind.FREE, RunKind.COMMISSION) || s.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT)) return ActionAvailability(false, "在V5正式现场使用协助")
        if ((v.companions[v.selectedCompanionId]?.stage ?: 0) < 3) return ActionAvailability(false, "伙伴第三培养阶段开放现场协助")
        if ("companion_assist" in run.mechanism.flags) return ActionAvailability(false, "本次现场已协助，暂停和重开不会刷新")
        return ActionAvailability(true, when (v.selectedCompanionId) { "lanlan" -> "提供一次生态范围提示"; "maintenance" -> "检查货箱邻近可通行方向"; "lingling" -> "扫描范围永久增加1格，并可检查当前目标"; else -> "指出当前机关下一步，不代替操作" })
    }
}
