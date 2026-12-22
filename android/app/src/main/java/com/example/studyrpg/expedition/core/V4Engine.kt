package com.example.studyrpg.expedition.core

internal data class V4Decision(val state: ExpeditionSnapshot, val code: String = "OK", val accepted: Boolean = true, val effects: List<String> = emptyList())

/** One transaction in, one immutable state out. UI never creates rewards or changes map objects. */
internal class V4Engine(private val content: ExpeditionContent) {
    private fun ok(s: ExpeditionSnapshot, message: String = s.message, vararg effects: String) = V4Decision(s.copy(message = message), effects = effects.toList())
    private fun fail(s: ExpeditionSnapshot, code: String, message: String) = V4Decision(s.copy(message = message), code, false)
    private val fieldScenes = setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT, ExpeditionScene.WIRING, ExpeditionScene.PAUSE)

    fun apply(s: ExpeditionSnapshot, a: ExpeditionAction, legacy: (ExpeditionSnapshot, ExpeditionAction) -> V4Decision): V4Decision {
        if (a.kind == ExpeditionActionKind.CREDIT_FOCUS) {
            val ledger = FocusAccounting.credit(s.focus, requireNotNull(a.checkpoint) { "CHECKPOINT_REQUIRED" })
            val delta = ledger.totalCreditedSeconds - s.focus.totalCreditedSeconds
            val slots = s.base.plantSlots.map { slot ->
                val required = V4Content.plants.single { it.id == slot.plantId }.requiredSeconds
                slot.copy(growthSeconds = minOf(required, Math.addExact(slot.growthSeconds, delta)))
            }
            return ok(s.copy(focus = ledger, base = s.base.copy(plantSlots = slots)))
        }
        if (a.kind == ExpeditionActionKind.SET_FOCUS_STATE) return legacy(s, a)
        if (a.kind == ExpeditionActionKind.SELECT_OPTION) return selectOption(s, requireNotNull(a.optionId) { "OPTION_REQUIRED" }, a, legacy)
        if (a.kind == ExpeditionActionKind.DEVICE_INPUT) return input(s, requireNotNull(a.deviceInput) { "INPUT_REQUIRED" }, a, legacy)
        if (a.kind == ExpeditionActionKind.INPUT) {
            // Retained physical three-key bridge; modern callers use semantic inputs.
            if (a.buttonPhase != ButtonPhase.UP) return ok(s)
            val semantic = when (a.button) { GameButton.K1 -> DeviceInput.LEFT; GameButton.K3 -> DeviceInput.RIGHT; else -> DeviceInput.INTERACT }
            return input(s, semantic, a, legacy)
        }
        if (s.active?.kind == RunKind.LEGACY && a.kind in setOf(ExpeditionActionKind.ENTER_MAP, ExpeditionActionKind.RETURN_BASE,
                ExpeditionActionKind.COLLECT, ExpeditionActionKind.START_WIRING, ExpeditionActionKind.ROTATE_WIRE,
                ExpeditionActionKind.PAUSE, ExpeditionActionKind.RESUME, ExpeditionActionKind.HINT)) {
            return legacy(s, a).let { result ->
                if (s.active != null && result.state.active == null) result.copy(state = syncLegacyCompletion(result.state, s.active)) else result
            }
        }
        return when (a.kind) {
            ExpeditionActionKind.SELECT_EXPEDITION -> selectRegion(s, requireNotNull(a.expeditionId))
            ExpeditionActionKind.OPEN_REGION -> openRegion(s, requireNotNull(a.expeditionId), a.actionId)
            ExpeditionActionKind.ENTER_MAP -> openRegion(s, s.selectedExpeditionId ?: return fail(s, "NO_SELECTION", "先选择一个探索区域。"), a.actionId)
            ExpeditionActionKind.CANCEL_PREPARATION -> ok(s.copy(selectedExpeditionId = null), "已取消选择，没有扣除航能。")
            ExpeditionActionKind.VISIT -> visit(s, requireNotNull(a.expeditionId), a.actionId)
            ExpeditionActionKind.START_COMMISSION -> startCommission(s, requireNotNull(a.commissionType), a.expeditionId ?: 1, a.actionId)
            ExpeditionActionKind.END_COMMISSION -> finish(s)
            ExpeditionActionKind.COLLECT -> collect(s)
            ExpeditionActionKind.MECHANISM -> mechanism(s, a.targetId ?: "interact")
            ExpeditionActionKind.RESET_MECHANISM -> reset(s)
            ExpeditionActionKind.START_WIRING -> mechanism(s, "goal")
            ExpeditionActionKind.ROTATE_WIRE -> fail(s, "NO_WIRING", "这里是环境机关，请选择屏幕上的操作。")
            ExpeditionActionKind.CRAFT -> craft(s, requireNotNull(a.equipment))
            ExpeditionActionKind.EQUIP -> equip(s, a.equipment)
            ExpeditionActionKind.PLANT -> plant(s, requireNotNull(a.slot), requireNotNull(a.itemId))
            ExpeditionActionKind.HARVEST -> harvest(s, requireNotNull(a.slot))
            ExpeditionActionKind.USE_ITEM -> useItem(s, requireNotNull(a.itemId))
            ExpeditionActionKind.APPLY_COSMETIC -> cosmetic(s, requireNotNull(a.itemId))
            ExpeditionActionKind.RETURN_BASE -> returnBase(s)
            ExpeditionActionKind.RESUME -> if (s.active == null) fail(s, "NO_SAVED_FIELD", "没有保存的现场。") else ok(s.copy(scene = ExpeditionScene.MAP, inspectionSite = null), "继续保存的现场，不扣航能。")
            ExpeditionActionKind.PAUSE -> if (s.scene !in fieldScenes) fail(s, "NOT_IN_FIELD", "当前不在探索现场。") else ok(s.copy(scene = ExpeditionScene.PAUSE, menuIndex = 0), "现场已保存。")
            ExpeditionActionKind.TUTORIAL -> startPrologue(s, a.actionId)
            ExpeditionActionKind.SKIP_TUTORIAL -> completePrologue(s, skipped = true)
            ExpeditionActionKind.HINT -> hint(s)
            else -> fail(s, "UNSUPPORTED_ACTION", "不支持的操作。")
        }
    }

    private fun syncLegacyCompletion(s: ExpeditionSnapshot, run: ExpeditionRun): ExpeditionSnapshot {
        val flags = s.regionFlags[run.expeditionId].orEmpty() + if (run.status == ExpeditionStatus.REPAIRED) setOf("legacy_goal_complete") else emptySet()
        return s.copy(regionFlags = s.regionFlags + (run.expeditionId to flags), permanentClaims = s.permanentClaims + run.claimedSites.map { claimKey(run.expeditionId, it) },
            regionContentVersions = s.regionContentVersions + (run.expeditionId to 2), base = baseForMilestones(s.base, s.milestones))
    }

    fun currentMap(s: ExpeditionSnapshot): MapDefinition? {
        val run = s.active ?: return null
        return when (run.kind) {
            RunKind.LEGACY -> content.map(run.expeditionId)
            RunKind.PROLOGUE -> V4Content.prologue
            RunKind.FREE -> V5Content.landing(run.expeditionId)
            RunKind.COMMISSION -> V4Content.commission(requireNotNull(run.commissionType), run.variant, run.expeditionId)
        }
    }

    private fun baseReady(s: ExpeditionSnapshot) = s.scene == ExpeditionScene.BASE && s.active == null && s.visit == null
    private fun reachable(s: ExpeditionSnapshot, id: Int) = id in 1..4 && (id == 1 || id - 1 in s.completedExpeditions || id in s.regionAccess)
    private fun selectRegion(s: ExpeditionSnapshot, id: Int): V4Decision {
        if (!baseReady(s)) return fail(s, "EXPEDITION_ACTIVE", "请先结束当前现场，再选择新区域。")
        if (!reachable(s, id)) return fail(s, "EXPEDITION_LOCKED", "先完成前一个区域的目标并返回基地。")
        return ok(s.copy(selectedExpeditionId = id, baseMenu = BaseMenu.EXPEDITION, menuIndex = 0), "${V5Content.landing(id).name}：确认后才扣航能，选择本身免费。")
    }
    private fun openRegion(s: ExpeditionSnapshot, id: Int, actionId: String): V4Decision {
        if (!baseReady(s)) return fail(s, "EXPEDITION_ACTIVE", "已有现场，请继续或先结束。")
        if (s.v5 != null) V5Rules.landingAvailability(s, id).let { if (!it.enabled) return fail(s, "LANDING_REQUIREMENTS", it.reason) }
        if (!reachable(s, id)) return fail(s, "EXPEDITION_LOCKED", "前一区域还没有完成。")
        if (id in s.regionAccess) return visit(s, id, actionId)
        if (V5Rules.energySeconds(s) < V4Content.REGION_SECONDS) return fail(s, "ENERGY_LOW", "开放需要20航能；前往设备内的学习页积累，已有余额会一直保留。")
        return enterFree(spendEnergy(s, "region:$id", V4Content.REGION_SECONDS).copy(regionAccess = s.regionAccess + id), id, actionId)
    }
    private fun visit(s: ExpeditionSnapshot, id: Int, actionId: String): V4Decision {
        if (!baseReady(s)) return fail(s, "EXPEDITION_ACTIVE", "已有现场，请先结束。")
        if (id !in s.regionAccess) return fail(s, "REGION_NOT_OPEN", "这个区域尚未开放。")
        return enterFree(s, id, actionId)
    }
    private fun enterFree(s: ExpeditionSnapshot, id: Int, actionId: String): V4Decision {
        val map = V5Content.landing(id)
        val flags = s.regionFlags[id].orEmpty()
        val run = ExpeditionRun("${s.worldId}:$actionId", id, if ("goal_complete" in flags) ExpeditionStatus.REPAIRED else ExpeditionStatus.EXPLORING,
            position = map.find('S'), collectionsRemaining = Int.MAX_VALUE, claimedSites = map.loot.keys.filter { claimKey(id, it) in s.permanentClaims }.toSet(),
            lockedEquipment = s.equipped, contentVersion = 2, kind = RunKind.FREE,
            mechanism = (s.regionMechanisms[id] ?: V4Content.initialMechanism(map).copy(flags = flags)).copy(attachedCrate = null, secondCrate = null, usedItems = emptySet()))
        return ok(s.copy(active = run, visit = null, selectedExpeditionId = null, scene = ExpeditionScene.MAP, inspectionSite = null, menuIndex = 0),
            "${map.story} 本区已永久开放，重访免费；固定物资不会刷新。${if ("legacy_goal_complete" in flags && "goal_complete" !in flags) "这是新版机关回顾，已有模块和成果不会重复发放。" else ""}", "ENTER_MAP")
    }
    private fun startCommission(s: ExpeditionSnapshot, type: CommissionType, id: Int, actionId: String): V4Decision {
        if (!baseReady(s)) return fail(s, "EXPEDITION_ACTIVE", "只能保留一个现场；暂停和重启会继续同一份委托。")
        if (id !in s.regionAccess) return fail(s, "REGION_NOT_OPEN", "请先开放委托所在区域。")
        if ("POWER" !in s.milestones) return fail(s, "TOOL_REQUIRED", "先在维修站装好动力与牵引模块。")
        if (V5Rules.energySeconds(s) < V4Content.COMMISSION_SECONDS) return fail(s, "ENERGY_LOW", "委托需要10航能，余额不足。")
        val count = s.commissionCounts[type] ?: 0
        val variant = count % 3
        val map = V4Content.commission(type, variant, id)
        val runId = "${s.worldId}:$actionId"
        val funded = spendEnergy(s, runId, V4Content.COMMISSION_SECONDS)
        val run = ExpeditionRun(runId, id, ExpeditionStatus.EXPLORING, allocatedSeconds = V4Content.COMMISSION_SECONDS,
            position = map.find('S'), collectionsRemaining = Int.MAX_VALUE, lockedEquipment = s.equipped,
            contentVersion = 2, kind = RunKind.COMMISSION, commissionType = type, variant = variant, mechanism = V4Content.initialMechanism(map))
        return ok(funded.copy(active = run, scene = ExpeditionScene.MAP, inspectionSite = null, menuIndex = 0,
            commissionCounts = s.commissionCounts + (type to count + 1)), "${map.story} 已消耗10航能，现场不限时，暂停后免费继续。", "ENTER_MAP")
    }

    private fun spendEnergy(s: ExpeditionSnapshot, target: String, seconds: Long): ExpeditionSnapshot = s.v5?.let {
        s.copy(v5 = it.copy(energy = V5FocusAccounting.spend(it.energy, target, Math.multiplyExact(seconds, 2))))
    } ?: s.copy(focus = FocusAccounting.allocate(s.focus, target, seconds))

    private fun startPrologue(s: ExpeditionSnapshot, actionId: String): V4Decision {
        if (s.active != null || s.visit != null) return fail(s, "EXPEDITION_ACTIVE", "先结束当前现场。")
        val replay = s.tutorial.completed
        val run = ExpeditionRun("${s.worldId}:$actionId", 0, ExpeditionStatus.EXPLORING, position = V4Content.prologue.find('S'),
            contentVersion = 2, kind = RunKind.PROLOGUE, mechanism = V4Content.initialMechanism(V4Content.prologue))
        return ok(s.copy(active = run, scene = ExpeditionScene.MAP, tutorial = TutorialState(replay = replay, completed = s.tutorial.completed),
            menuIndex = 0, inspectionSite = null), V4Content.prologue.story, "ENTER_MAP")
    }
    private fun completePrologue(s: ExpeditionSnapshot, skipped: Boolean = false): V4Decision {
        if (s.active != null && s.active.kind != RunKind.PROLOGUE) return fail(s, "EXPEDITION_ACTIVE", "不能用跳过教学结束正式探索。")
        val base = if (s.tutorial.replay) s.base else s.base.copy(facilities = s.base.facilities + "workshop_lights", companions = s.base.companions + "yaya", memories = s.base.memories + "prologue_rescue")
        return ok(s.copy(active = null, scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, tutorial = s.tutorial.copy(completed = true), base = base,
            menuIndex = 0, inspectionSite = null),
            if (skipped) "芽芽安全回到基地，工坊外灯恢复了。下一步：到维修站恢复动力。进入设备学习页积累20航能即可开放维修站。"
            else "芽芽得救了，工坊外灯重新亮起！下一步：到维修站恢复长途动力。学习获得航能，可以先积累再连续探索。", "TUTORIAL_COMPLETE")
    }

    private fun claimKey(region: Int, site: String) = "region:$region:$site"
    fun collectAvailability(s: ExpeditionSnapshot): ActionAvailability {
        val run = s.active ?: return ActionAvailability(false, "没有探索现场")
        val map = currentMap(s) ?: return ActionAvailability(false, "没有地图")
        val site = s.inspectionSite ?: return ActionAvailability(false, "先选择物资箱")
        val loot = map.loot[site] ?: return ActionAvailability(false, "这里没有可领取物资")
        if (site in run.claimedSites || (run.kind == RunKind.FREE && claimKey(run.expeditionId, site) in s.permanentClaims)) return ActionAvailability(false, "已回收的空箱")
        if (site == "D" && run.lockedEquipment != Equipment.SEARCHLIGHT && "glow" !in run.mechanism.usedItems) return ActionAvailability(false, "需要探照灯或辅助照明")
        if (run.cargo.units + loot.materials.units > capacity(run)) return ActionAvailability(false, "整包需要${loot.materials.units}格，剩余${capacity(run) - run.cargo.units}格")
        return ActionAvailability(true, "放入货仓，结束探索后入库")
    }
    private fun collect(s: ExpeditionSnapshot): V4Decision {
        if (s.scene != ExpeditionScene.INSPECT) return fail(s, "NOT_AT_SITE", "先靠近物资箱并选择交互。")
        val availability = collectAvailability(s)
        if (!availability.enabled) return fail(s, "COLLECTION_UNAVAILABLE", availability.reason)
        val run = requireNotNull(s.active)
        val map = requireNotNull(currentMap(s))
        val site = requireNotNull(s.inspectionSite)
        if (!near(run.position, map.find(site.single()))) return fail(s, "NOT_AT_SITE", "需要靠近物资箱。")
        val loot = requireNotNull(map.loot[site])
        return ok(s.copy(active = run.copy(cargo = run.cargo + loot.materials, claimedSites = run.claimedSites + site),
            permanentClaims = if (run.kind == RunKind.FREE) s.permanentClaims + claimKey(run.expeditionId, site) else s.permanentClaims,
            archives = s.archives + listOfNotNull(loot.archive), base = s.base.copy(memories = s.base.memories + listOfNotNull(loot.archive))),
            "物资已放入货仓。这只箱子以后保持为空，经过时不会打断行驶。", "COLLECTED")
    }
    private fun capacity(run: ExpeditionRun) = (if (run.lockedEquipment == Equipment.RACK) content.rackCapacity else content.baseCapacity) + run.v5CargoBonus
    private fun craft(s: ExpeditionSnapshot, equipment: Equipment): V4Decision {
        if (!baseReady(s)) return fail(s, "EQUIPMENT_LOCKED", "请结束现场后在基地改造。")
        if ("workshop" !in s.base.facilities) return fail(s, "WORKSHOP_REQUIRED", "先修复维修站，启用工坊。")
        if (equipment in s.ownedEquipment) return ok(s, "已经永久拥有，无需再次制作。")
        val recipe = content.recipes.single { it.equipment == equipment }
        if (!s.inventory.contains(recipe.cost)) return fail(s, "INSUFFICIENT_MATERIALS", "材料不足；可以回旧区域找尚未领取的箱子，或执行新委托。")
        return ok(s.copy(inventory = s.inventory - recipe.cost, ownedEquipment = s.ownedEquipment + equipment,
            base = s.base.copy(memories = s.base.memories + "crafted:${equipment.name}")), "${recipe.name}制作完成，现在可以安装，没有额外计时。", "CRAFTED")
    }
    private fun equip(s: ExpeditionSnapshot, equipment: Equipment?): V4Decision {
        if (!baseReady(s)) return fail(s, "EQUIPMENT_LOCKED", "现场保留原来的装备，结束后再切换。")
        if (equipment == Equipment.NAMEPLATE || (equipment != null && equipment !in s.ownedEquipment)) return fail(s, "NOT_EQUIPPABLE", "尚未拥有这件可选装备。")
        return ok(s.copy(equipped = equipment), if (equipment == null) "已卸下可选装备。" else "装备已安装，下次出发立即生效。", "EQUIPPED")
    }
    private fun plant(s: ExpeditionSnapshot, slot: Int, id: String): V4Decision {
        if (s.scene != ExpeditionScene.BASE) return fail(s, "BASE_REQUIRED", "请在基地温室种植。")
        val count = V5Rules.plantSlots(s)
        if (slot !in 0 until count || s.base.plantSlots.any { it.slot == slot }) return fail(s, "PLANT_SLOT_UNAVAILABLE", "这个培育位尚未开放或已经种植。")
        if (id !in s.base.unlockedPlants || V4Content.plants.none { it.id == id }) return fail(s, "PLANT_LOCKED", "还没有发现这种植物。")
        val plant = PlantSlot(slot, id, s.v5?.study?.totalEffectiveSeconds ?: s.focus.totalCreditedSeconds)
        return ok(s.copy(base = s.base.copy(plantSlots = s.base.plantSlots + plant)), "已种下${V4Content.plants.single { it.id == id }.name}，从此刻之后的新学习开始成长。", "PLANTED")
    }
    private fun harvest(s: ExpeditionSnapshot, slot: Int): V4Decision {
        if (s.scene != ExpeditionScene.BASE) return fail(s, "BASE_REQUIRED", "请在基地领取植物成果。")
        val plant = s.base.plantSlots.singleOrNull { it.slot == slot } ?: return fail(s, "NO_PLANT", "这里还没有植物。")
        val definition = V4Content.plants.single { it.id == plant.plantId }
        if (plant.growthSeconds < definition.requiredSeconds) return fail(s, "PLANT_GROWING", "植物仍在成长，不会枯萎，可以以后领取。")
        val quantity = Math.addExact(s.base.consumables[definition.itemId] ?: 0, 1)
        return ok(s.copy(base = s.base.copy(plantSlots = s.base.plantSlots.filterNot { it.slot == slot },
            consumables = s.base.consumables + (definition.itemId to quantity), memories = s.base.memories + "harvest:${plant.plantId}")), "${definition.name}的成果已领取，培育位空出；下一茬需要重新种下。", "HARVESTED")
    }
    private fun useItem(s: ExpeditionSnapshot, id: String): V4Decision {
        val run = s.active ?: return fail(s, "NO_EXPEDITION", "探索时使用辅助用品。")
        if (run.kind in setOf(RunKind.PROLOGUE, RunKind.LEGACY) || id !in setOf("glow", "echo")) return fail(s, "ITEM_UNAVAILABLE", "这件物品不能用于当前现场。")
        if (id in run.mechanism.usedItems) return ok(s, "本次现场已经启用，不会重复消耗。")
        val count = s.base.consumables[id] ?: 0
        if (count <= 0) return fail(s, "ITEM_EMPTY", "辅助用品已经用完；主线仍可正常完成。")
        val updated = run.copy(mechanism = run.mechanism.copy(usedItems = run.mechanism.usedItems + id))
        return ok(s.copy(active = updated, base = s.base.copy(consumables = s.base.consumables + (id to count - 1))),
            if (id == "glow") "辅助照明已开启，本次现场暗区可见；剩余${count - 1}份。" else "回声指向目标附近${currentMap(s)?.find('G')?.let { "(${it.x + 1}, ${it.y + 1})" }}，剩余${count - 1}份。", "ITEM_USED")
    }
    private fun cosmetic(s: ExpeditionSnapshot, id: String): V4Decision {
        if (s.scene != ExpeditionScene.BASE) return fail(s, "BASE_REQUIRED", "请在基地调整外观。")
        val item = V4Content.cosmetics.singleOrNull { it.id == id } ?: return fail(s, "COSMETIC_UNKNOWN", "没有这件外观。")
        if (item.milestone != null && item.milestone !in s.milestones) return fail(s, "COSMETIC_LOCKED", "继续旅程，获得对应纪念成果后开放。")
        val owned = id in s.base.ownedCosmetics
        val pigment = s.base.consumables["pigment"] ?: 0
        if (!owned && pigment < item.cost) return fail(s, "PIGMENT_LOW", "需要${item.cost}份星纹染料，可培养星纹花获得。")
        return ok(s.copy(base = s.base.copy(ownedCosmetics = s.base.ownedCosmetics + id,
            consumables = if (owned) s.base.consumables else s.base.consumables + ("pigment" to pigment - item.cost),
            equippedCosmetics = s.base.equippedCosmetics + (item.category to id))), "${item.name}已经安装，永久保留，重复更换不再消耗染料。", "EQUIPPED")
    }

    private fun returnBase(s: ExpeditionSnapshot): V4Decision {
        val run = s.active ?: return ok(s.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0))
        if (run.kind == RunKind.PROLOGUE) {
            if ("yaya_following" in run.mechanism.flags && currentMap(s)?.tile(run.position) == 'S') return completePrologue(s)
            return ok(s.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0), "序章现场已保存，随时免费继续。")
        }
        if (run.kind == RunKind.FREE && currentMap(s)?.tile(run.position) == 'S') return finish(s)
        return ok(s.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0, inspectionSite = null), "现场和货仓已暂存，没有卸货或刷新。继续现场不扣航能。")
    }
    private fun finish(s: ExpeditionSnapshot): V4Decision {
        val run = s.active ?: return ok(s, "现场已经结束，结算不会重复执行。")
        if (run.kind == RunKind.PROLOGUE) return fail(s, "FINISH_UNAVAILABLE", "请完成或跳过序章。")
        if (run.kind == RunKind.LEGACY) {
            val next = s.copy(active = null, scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, inspectionSite = null, menuIndex = 0,
                inventory = s.inventory + run.cargo, history = s.history + run.copy(status = ExpeditionStatus.COMPLETED),
                completedExpeditions = if (run.status == ExpeditionStatus.REPAIRED) s.completedExpeditions + run.expeditionId else s.completedExpeditions)
            return ok(syncLegacyCompletion(next, run), "旧行程已结束，货仓入库一次，已消耗航能不退还。以后免费进入新版布局，旧箱子不重复发奖。", "EXPEDITION_COMPLETED")
        }
        val completed = run.kind == RunKind.FREE && "goal_complete" in run.mechanism.flags
        val next = s.copy(active = null, scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, inspectionSite = null, menuIndex = 0,
            inventory = s.inventory + run.cargo, history = s.history + run.copy(status = ExpeditionStatus.COMPLETED),
            completedExpeditions = if (completed) s.completedExpeditions + run.expeditionId else s.completedExpeditions,
            chapterSouvenir = s.chapterSouvenir || (completed && run.expeditionId == 4))
        return ok(next, if (run.kind == RunKind.COMMISSION) "委托已结束，货仓入库一次；未取得的委托物品作废，不退航能。" else "返回基地，货仓入库。已探索区域免费重访，尚未找到的固定成果仍在原处。", "EXPEDITION_COMPLETED")
    }

    private fun near(a: GridPoint, b: GridPoint) = kotlin.math.abs(a.x - b.x) + kotlin.math.abs(a.y - b.y) <= 1
    private fun step(p: GridPoint, d: Direction) = when (d) { Direction.NORTH -> p.copy(y = p.y - 1); Direction.EAST -> p.copy(x = p.x + 1); Direction.SOUTH -> p.copy(y = p.y + 1); Direction.WEST -> p.copy(x = p.x - 1) }
    private fun opposite(d: Direction) = Direction.entries[(d.ordinal + 2) % 4]

    fun passable(s: ExpeditionSnapshot, map: MapDefinition, point: GridPoint): Boolean {
        val run = s.active ?: return false
        val m = run.mechanism
        return when (map.tile(point)) {
            '#' -> false
            'D' -> run.lockedEquipment == Equipment.SEARCHLIGHT || "glow" in m.usedItems
            'M' -> "TRACKS" in s.milestones
            'w' -> "drained" in m.flags && "TRACKS" in s.milestones
            'l' -> "lift" in m.poweredSystems || "bridge" in m.flags || "bridge_locked" in m.flags
            'g' -> "gate" in m.poweredSystems || "emergency" in m.flags || "gate_open" in m.flags
            else -> true
        }
    }
    private fun input(s: ExpeditionSnapshot, input: DeviceInput, a: ExpeditionAction, legacy: (ExpeditionSnapshot, ExpeditionAction) -> V4Decision): V4Decision {
        if (input == DeviceInput.PAUSE) return apply(s, a.copy(kind = ExpeditionActionKind.PAUSE), legacy)
        if (input == DeviceInput.BACK) return when (s.scene) {
            ExpeditionScene.INSPECT, ExpeditionScene.WIRING -> ok(s.copy(scene = ExpeditionScene.MAP, inspectionSite = null), "继续探索。")
            ExpeditionScene.MAP -> apply(s, a.copy(kind = ExpeditionActionKind.PAUSE), legacy)
            ExpeditionScene.PAUSE -> apply(s, a.copy(kind = ExpeditionActionKind.RESUME), legacy)
            else -> ok(s.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, selectedExpeditionId = null, menuIndex = 0))
        }
        if (s.scene == ExpeditionScene.WIRING && s.active?.kind == RunKind.LEGACY) {
            val wiring = s.active.wiring ?: return fail(s, "NO_WIRING", "没有接线板。")
            if (input in setOf(DeviceInput.INTERACT, DeviceInput.CONFIRM)) return legacy(s, a.copy(kind = ExpeditionActionKind.ROTATE_WIRE))
            val delta = if (input in setOf(DeviceInput.UP, DeviceInput.LEFT)) -1 else 1
            return ok(s.copy(active = s.active.copy(wiring = wiring.copy(selectedIndex = Math.floorMod(wiring.selectedIndex + delta, wiring.rotatableCells.size)))))
        }
        if (s.scene == ExpeditionScene.MAP) {
            if (input in setOf(DeviceInput.INTERACT, DeviceInput.CONFIRM)) return inspect(s, a.targetId)
            val direction = when (input) { DeviceInput.UP -> Direction.NORTH; DeviceInput.DOWN -> Direction.SOUTH; DeviceInput.LEFT -> Direction.WEST; else -> Direction.EAST }
            if (s.active?.kind == RunKind.LEGACY) return moveLegacy(s, direction)
            return move(s, direction)
        }
        val options = menuOptions(s)
        if (options.isEmpty()) return ok(s)
        if (input in setOf(DeviceInput.INTERACT, DeviceInput.CONFIRM)) return selectOption(s, options[s.menuIndex.coerceIn(options.indices)].id, a, legacy)
        val delta = if (input in setOf(DeviceInput.UP, DeviceInput.LEFT)) -1 else 1
        return ok(s.copy(menuIndex = Math.floorMod(s.menuIndex + delta, options.size)))
    }
    private fun moveLegacy(s: ExpeditionSnapshot, direction: Direction): V4Decision {
        val run = requireNotNull(s.active)
        val map = content.map(run.expeditionId)
        val destination = step(run.position, direction)
        val facing = s.copy(active = run.copy(facing = direction))
        if (map.tile(destination) == '#' || (map.tile(destination) == 'M' && "TRACKS" !in s.milestones) || (map.tile(destination) == 'D' && run.lockedEquipment != Equipment.SEARCHLIGHT)) return fail(facing, "PATH_BLOCKED", "前方道路暂时无法通过。")
        return ok(facing.copy(active = run.copy(position = destination, facing = direction)), "靠近地点后选择交互，不会自动弹出检查。", "MOVED")
    }
    private fun move(s: ExpeditionSnapshot, direction: Direction): V4Decision {
        val run = s.active ?: return fail(s, "NO_EXPEDITION", "没有探索现场。")
        val map = requireNotNull(currentMap(s))
        val destination = step(run.position, direction)
        val turned = s.copy(active = run.copy(facing = direction))
        if (!passable(s, map, destination)) return fail(turned, "PATH_BLOCKED", when (map.tile(destination)) {
            'M' -> "泥地需要履带；先到西岸寻找组件。"; 'w' -> "积水挡住道路，先操作水闸排水。";
            'l' -> "升降桥没有升起，去配电台供电或选择另一条路。"; 'g' -> "门锁着，寻找供电或应急旁路。"; 'D' -> "这是可选暗区，需要探照灯或辅助照明。"; else -> "前方是障碍，试试另一条路线。" })
        val crate = run.mechanism.crates.entries.firstOrNull { it.value == destination }
        var m = run.mechanism
        if (crate != null && crate.key != m.attachedCrate) return fail(turned, "CRATE_BLOCKED", "货箱挡住了道路，靠近后交互连接牵引钩，再向空处行驶。")
        if (crate != null) return fail(turned, "TOW_DIRECTION", "不能向挂接的货箱倒车，选择侧面或前方空地。")
        val attached = m.attachedCrate
        if (attached != null) {
            val oldFirst = requireNotNull(m.crates[attached])
            m = m.copy(crates = m.crates + (attached to run.position) + (m.secondCrate?.let { mapOf(it to oldFirst) } ?: emptyMap()),
                flags = m.flags + "towed" + if (m.secondCrate != null) setOf("train_used") else emptySet())
        }
        if (map.tile(destination) == 'M') m = m.copy(flags = m.flags + "tracks_used")
        if (map.tile(destination) == 'l') m = m.copy(flags = m.flags + "bridge_crossed")
        var next = s.copy(active = run.copy(position = destination, facing = direction, mechanism = m), scene = ExpeditionScene.MAP, inspectionSite = null)
        next = persistFlags(next)
        if (run.kind == RunKind.FREE && run.expeditionId == 1 && "POWER" in next.milestones && "towed" in m.flags) next = completeRegion(next)
        return ok(next, interactionLabel(next).ifBlank { "继续探索。" }, "MOVED")
    }
    fun interactionLabel(s: ExpeditionSnapshot): String = interaction(s)?.let { (id, _) ->
        if (id in "ABCD" && id.toString() in s.active?.claimedSites.orEmpty()) "空箱 · 已回收" else V4Content.objectLabel(id, s.active?.kind)
    }.orEmpty()
    private fun interaction(s: ExpeditionSnapshot): Pair<Char, GridPoint>? {
        val run = s.active ?: return null
        val map = currentMap(s) ?: return null
        val ahead = step(run.position, run.facing)
        run.mechanism.crates.entries.firstOrNull { it.value == ahead }?.let { return it.key.single() to ahead }
        val candidates = (listOf(ahead, run.position) + Direction.entries.map { step(run.position, it) }).distinct()
            .sortedBy { p -> val c = map.tile(p); if (c == 'S' || (c in "ABCD" && c.toString() in run.claimedSites)) 1 else 0 }
        for (p in candidates.distinct()) {
            val crate = run.mechanism.crates.entries.firstOrNull { it.value == p }
            if (crate != null) return crate.key.single() to p
            val tile = map.tile(p)
            if (tile in "XY" || (tile == 'G' && !V4Content.targetVisible(run))) continue // hidden receivers are ordinary ground until located
            if (tile in "SGABCDpevn123hfHro") return tile to p
        }
        return null
    }
    private fun inspect(s: ExpeditionSnapshot, requested: String? = null): V4Decision {
        val target = if (requested != null) {
            val c = requested.singleOrNull() ?: return fail(s, "INVALID_OBJECT", "没有这个对象。")
            val run = s.active ?: return fail(s, "NO_EXPEDITION", "没有现场。")
            val map = currentMap(s) ?: return fail(s, "NO_EXPEDITION", "没有地图。")
            if (c == 'G' && !V4Content.targetVisible(run)) return fail(s, "TARGET_UNLOCATED", if (run.kind == RunKind.COMMISSION) "先在两个不同测量点记录距离，接收器位置才会显现。" else "接收器仍藏在雾里；在测量台定位，或恢复定向中继。")
            val point = if (c in "XY") run.mechanism.crates[c.toString()] else map.rows.flatMapIndexed { y, row -> row.mapIndexedNotNull { x, tile -> if (tile == c) GridPoint(x, y) else null } }.firstOrNull()
            if (point == null || !near(run.position, point) || c !in "SGABCDpevn123hfHXYro") return fail(s, "OBJECT_TOO_FAR", "先靠近这个对象，再触摸交互。")
            c to point
        } else interaction(s) ?: return ok(s, "附近没有可以操作的对象。")
        return ok(s.copy(scene = ExpeditionScene.INSPECT, inspectionSite = target.first.toString(), menuIndex = 0), "${V4Content.objectLabel(target.first, s.active?.kind)}：选择操作。")
    }

    private fun mechanism(s: ExpeditionSnapshot, command: String): V4Decision {
        if (s.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT)) return fail(s, "NOT_IN_FIELD", "回到现场后才能操作机关。")
        val run = s.active ?: return fail(s, "NO_EXPEDITION", "没有探索现场。")
        val map = requireNotNull(currentMap(s))
        val site = s.inspectionSite?.singleOrNull() ?: interaction(s)?.first ?: return fail(s, "NOT_AT_MECHANISM", "先靠近机关。")
        val point = if (site in "XY") run.mechanism.crates[site.toString()] else map.rows.flatMapIndexed { y, row -> row.mapIndexedNotNull { x, c -> if (c == site) GridPoint(x, y) else null } }.firstOrNull()
        if (point == null || !near(run.position, point)) return fail(s, "NOT_AT_MECHANISM", "必须靠近这个机关才能操作。")
        var m = run.mechanism
        var next = s
        var message = "机关状态已保存。"
        when {
            command.startsWith("power:") && site == 'p' -> {
                val system = command.substringAfter(':')
                if (system !in systemsFor(run)) return fail(s, "INVALID_SYSTEM", "这个控制台没有该供电系统。")
                if (run.kind == RunKind.PROLOGUE && "battery_found" !in m.flags) return fail(s, "BATTERY_REQUIRED", "配电台没有电。南侧储物架有一枚备用电芯，先把它带回来。")
                val max = if (run.expeditionId == 4 || run.commissionType == CommissionType.POWER) 2 else 1
                val updated = if (system in m.poweredSystems) m.poweredSystems - system else m.poweredSystems + system
                if (updated.size > max) return fail(s, "POWER_CAPACITY", "电源只能同时带动${max}个系统，先关闭一项再切换。")
                m = m.copy(poweredSystems = updated)
                if ("receiver" in updated && "bridge_crossed" in m.flags) m = m.copy(flags = m.flags + "receiver_latched")
                if ("lights" in updated) m = m.copy(flags = m.flags + "optional_lights")
                if (run.kind == RunKind.PROLOGUE && "lights" in updated) m = m.copy(flags = m.flags + "gate_open")
                if (run.kind == RunKind.FREE && run.expeditionId == 3 && "receiver" in updated && "ANTENNA" in s.milestones && V4Content.relayDirection(m) == Direction.EAST)
                    m = m.copy(flags = m.flags + "target_located" + "signal_route:relay")
                message = "供电：${updated.joinToString { systemLabel(it) }.ifBlank { "全部关闭" }}。地图中的桥、门和灯会立即变化。"
            }
            command == "emergency" && site == 'e' && !(run.kind == RunKind.FREE && run.expeditionId == 4) -> {
                if (run.kind == RunKind.PROLOGUE && "handle_found" !in m.flags) return fail(s, "HANDLE_REQUIRED", "应急杆缺少手柄。东侧工具架上有备用手柄，找到后可以手动释放门锁。")
                m = if ("latch_released" !in m.flags) m.copy(flags = m.flags + "latch_released") else m.copy(flags = m.flags + "emergency" + "gate_open")
                message = if ("emergency" in m.flags) "应急门已打开，现在可以通过旁路。" else "固定销已松开，再操作一次扳动应急杆。"
            }
            command == "take_handle" && site == 'h' && run.kind == RunKind.PROLOGUE -> { m = m.copy(flags = m.flags + "handle_found"); message = "应急手柄挂在车侧了。回到北侧手动机构，安装手柄并释放门锁。" }
            command == "take_cell" && site == 'f' && run.kind == RunKind.PROLOGUE -> { m = m.copy(flags = m.flags + "battery_found"); message = "备用电芯已放入车上的教学工具栏。把它带到配电台，恢复照明和门控供电。" }
            command in setOf("drain", "bridge") && site == 'v' -> {
                m = m.copy(flags = (m.flags - setOf("drained", "bridge")) + if (command == "drain") "drained" else "bridge")
                message = if (command == "drain") "水位下降，河道露出泥地；履带可以直接穿过。" else "水位抬高，浮桥对接完成；沿桥梁绕到对岸。"
            }
            command == "antenna" && site == 'n' -> { m = m.copy(flags = m.flags + "antenna_installed"); next = if (run.kind == RunKind.FREE) s.copy(milestones = s.milestones + "ANTENNA") else s; message = "天线已经装上。去至少两个测量点记录距离，比较交叉线索。" }
            command.startsWith("locate:") && site == 'n' && run.kind == RunKind.FREE && run.expeditionId == 3 -> {
                if (m.measurements.size < 2) return fail(s, "MEASUREMENTS_REQUIRED", "至少记录两个不同测量点，才能比较候选位置。")
                val coordinates = command.split(':').drop(1).mapNotNull { it.toIntOrNull() }
                val candidate = coordinates.takeIf { it.size == 2 }?.let { GridPoint(it[0], it[1]) }
                if (candidate == null || candidate !in V4Content.signalCandidates(map)) return fail(s, "INVALID_CANDIDATE", "请选择测量台列出的候选位置。")
                val matches = m.measurements.all { (id, distance) -> val origin = map.find(id.single()); kotlin.math.abs(candidate.x - origin.x) + kotlin.math.abs(candidate.y - origin.y) == distance }
                if (!matches) return fail(s, "SIGNAL_MISMATCH", "这个位置与距离记录不符。比较两个测量点的范围再选择；不会扣航能或奖励。")
                m = m.copy(flags = m.flags + "target_located" + "signal_route:measure")
                message = "两条距离线索指向同一位置，接收器已在地图上标出。前往目标恢复中继。"
            }
            command.startsWith("align:") && site == 'r' && run.kind == RunKind.FREE && run.expeditionId == 3 -> {
                val direction = Direction.entries.firstOrNull { it.name == command.substringAfter(':') }
                    ?: return fail(s, "INVALID_DIRECTION", "请选择上、右、下或左的中继方向。")
                m = m.copy(flags = m.flags.filterNot { it.startsWith("relay:") }.toSet() + "relay:${direction.name}")
                if ("ANTENNA" in s.milestones && "receiver" in m.poweredSystems && direction == Direction.EAST) {
                    m = m.copy(flags = m.flags + "target_located" + "signal_route:relay")
                    message = "中继沿东侧通道发出探测束，接收器回应并显现在地图上。可以前往恢复。"
                } else message = when { "ANTENNA" !in s.milestones -> "方向已经调整；先在n安装天线。"; "receiver" !in m.poweredSystems -> "方向已经调整；到北侧配电台给接收器供电。"; else -> "探测束没有收到回应。台座箭头指向东侧通道，调整后再试。" }
            }
            command == "bypass" && site == 'e' && run.kind == RunKind.FREE && run.expeditionId == 4 -> {
                if (m.crates["X"] != map.find('o')) return fail(s, "PRESSURE_REQUIRED", "备用供电板还没有压住；把X货箱拖到o本格，再来合闸。")
                m = m.copy(flags = m.flags + "bypass_latched")
                message = "备用闸已合上，压力板为接收器供电。保持货箱压住o，再在配电台接通塔灯；这条路线不需要升降桥。"
            }
            command == "scan" && site in "123" -> {
                if ("ANTENNA" !in next.milestones && "antenna_installed" !in m.flags) return fail(s, "ANTENNA_REQUIRED", "先在测量台安装天线。")
                val goal = map.find('G')
                val distance = kotlin.math.abs(point.x - goal.x) + kotlin.math.abs(point.y - goal.y)
                m = m.copy(measurements = m.measurements + (site.toString() to distance), flags = m.flags + "scanned:$site")
                message = "测量点$site 距离$distance 格；已记录${m.measurements.size}个不同位置。${if (m.measurements.size >= 2) { if (run.kind == RunKind.FREE && run.expeditionId == 3) "回到n测量台，按距离选择候选位置。" else "交叉定位完成，可以前往目标。" } else "到另一处测量点比较距离。"}"
            }
            command == "attach" && site in "XY" -> {
                if ("POWER" !in s.milestones && run.kind != RunKind.COMMISSION) return fail(s, "TOW_REQUIRED", "先恢复动力，安装牵引模块。")
                m = m.copy(attachedCrate = if (m.attachedCrate == site.toString()) null else site.toString(), secondCrate = null)
                message = if (m.attachedCrate == null) "牵引钩已松开，货箱停留在当前位置。" else "已挂接货箱，向空地移动时货箱会跟随；再次交互可以松开。"
            }
            command == "plant_sample" && site == 'f' -> {
                if ("plant_sample" in m.flags) return ok(s, "这里的植物标本已经收入基地。")
                m = m.copy(flags = m.flags + "plant_sample")
                next = s.copy(base = s.base.copy(unlockedPlants = s.base.unlockedPlants + setOf("echo_fern", "star_flower"), memories = s.base.memories + "forest_plants"))
                message = "回声蕨和星纹花已经登记，回基地后可以免费种植。"
            }
            command == "rescue" && site == 'h' -> {
                if (run.expeditionId == 2 && run.kind == RunKind.FREE) {
                    if ("tracks_used" !in m.flags) return fail(s, "TRY_TRACKS", "维护机器人需要你先用履带通过一次泥地，确认安全路线。")
                    m = m.copy(flags = m.flags + "rescued")
                    next = s.copy(base = s.base.copy(companions = s.base.companions + "maintenance", memories = s.base.memories + "river_rescue"))
                    message = "机器人获救，温室的修复资料也找到了。回基地后它会开始照料植物。"
                } else {
                    m = m.copy(flags = m.flags + "side_story")
                    val souvenir = when (run.expeditionId) { 1 -> setOf("companion_goggles"); 4 -> setOf("base_beacon"); else -> emptySet() }
                    next = s.copy(base = s.base.copy(memories = s.base.memories + "story:${run.expeditionId}", ownedCosmetics = s.base.ownedCosmetics + souvenir))
                    message = when (run.expeditionId) { 1 -> "维修员留下了工具记录和一副护目镜。芽芽可以戴着它在工坊检查车辆，这份成果已保存。"; 4 -> "未发送的家书已经收入旅程。点亮信号塔后，可在基地摆放回声纪念碑。"; else -> "这段旅程记录已经保存，可以在基地再次回看。" }
                }
            }
            command == "goal" && site == 'G' -> return goal(s)
            command == "optional" && site in "Hh123" && run.kind == RunKind.COMMISSION -> return optionalCommission(s)
            else -> return fail(s, "ACTION_NOT_HERE", "这个操作不适用于当前对象。")
        }
        if (run.kind == RunKind.FREE && run.expeditionId == 3 && "ANTENNA" in next.milestones && "receiver" in m.poweredSystems && V4Content.relayDirection(m) == Direction.EAST)
            m = m.copy(flags = m.flags + "target_located" + "signal_route:relay")
        next = next.copy(active = run.copy(mechanism = m))
        next = persistFlags(next)
        if (run.kind == RunKind.FREE && run.expeditionId == 2 && "rescued" in m.flags && "TRACKS" in next.milestones) next = completeRegion(next)
        return ok(next, message, "MECHANISM_CHANGED")
    }

    private fun goal(s: ExpeditionSnapshot): V4Decision {
        val run = requireNotNull(s.active)
        val m = run.mechanism
        if (run.kind == RunKind.PROLOGUE) {
            if ("gate_open" !in m.flags) return fail(s, "GATE_CLOSED", "隔离门还锁着：找到手柄完成应急机构，或取电芯在配电台恢复供电。")
            if ("yaya_following" in m.flags) return ok(s, "芽芽已经跟在车后了，把它带回返航点S。")
            return ok(s.copy(active = run.copy(mechanism = m.copy(flags = m.flags + "yaya_following")), scene = ExpeditionScene.MAP, inspectionSite = null),
                "芽芽从隔离间出来了！它会跟着探索车，带它回到返航点S，点亮基地第一盏灯。", "COMPANION_RESCUED")
        }
        if (run.kind == RunKind.COMMISSION) return commissionGoal(s)
        if ("goal_complete" in m.flags) return ok(s, "这里已经恢复，不重复发放成果。可以回访支路或返回基地。")
        return when (run.expeditionId) {
            1 -> {
                if ("tools" !in m.poweredSystems && "emergency" !in m.flags) return fail(s, "TOOLS_UNPOWERED", "维修设备没有供电；给工具台供电，或完成应急旁路。")
                val next = s.copy(milestones = s.milestones + "POWER" + "TOW", active = run.copy(mechanism = m.copy(flags = m.flags + "module_installed")))
                ok(persistFlags(next), "动力和牵引模块装好了！去货箱旁挂上牵引钩，拖动一次打开近路，亲自试试新能力。", "MODULE_INSTALLED")
            }
            2 -> {
                val next = s.copy(milestones = s.milestones + "TRACKS", active = run.copy(mechanism = m.copy(flags = m.flags + "module_installed")))
                ok(persistFlags(next), "防滑履带装好了！操作水闸选择路线，穿过一次泥地，再救回维护机器人。", "MODULE_INSTALLED")
            }
            3 -> if (!V4Content.targetVisible(run)) fail(s, "TARGET_UNLOCATED", "先用距离记录选择位置，或为定向中继供电并校准方向。")
                else ok(completeRegion(s), V5Content.landing(3).completionText, "MODULE_INSTALLED")
            4 -> {
                val missing = buildList { if ("towed" !in m.flags) add("牵引障碍"); if ("tracks_used" !in m.flags) add("用履带通过泥地"); if (m.measurements.size < 2) add("两点测量"); if ("receiver_latched" !in m.flags && !V4Content.bypassPowered(run, requireNotNull(currentMap(s)))) add("过桥锁定接收器，或货箱压住o并在e合闸"); if ("tower" !in m.poweredSystems) add("给塔灯供电") }
                if (missing.isNotEmpty()) fail(s, "TOWER_INCOMPLETE", "还需要：${missing.joinToString("、")}。") else ok(completeRegion(s), V5Content.landing(4).completionText, "CHAPTER_COMPLETED")
            }
            else -> fail(s, "UNKNOWN_REGION", "未知区域。")
        }
    }
    private fun commissionGoal(s: ExpeditionSnapshot): V4Decision {
        val run = requireNotNull(s.active)
        if ("commission_main" in run.claimedSites) return ok(s, "主要奖励已经放入货仓，不会重复发放。")
        val map = requireNotNull(currentMap(s))
        val m = run.mechanism
        val availability = when (run.commissionType) {
            CommissionType.TRANSPORT -> near(m.crates["X"] ?: GridPoint(-9, -9), map.find('G'))
            CommissionType.POWER -> "bridge_crossed" in m.flags && "receiver_latched" in m.flags
            CommissionType.SIGNAL -> m.measurements.size >= 2
            null -> false
        }
        if (!availability) return fail(s, "COMMISSION_INCOMPLETE", when (run.commissionType) {
            CommissionType.TRANSPORT -> "把标记X的货箱牵引到卸货点旁。"; CommissionType.POWER -> "先给升降桥供电并通过，再返回控制台接通接收器。"; else -> "在至少两个不同测量点记录距离。" })
        val reward = V4Content.commissions.single { it.type == run.commissionType }.reward
        if (run.cargo.units + reward.units > capacity(run)) return fail(s, "CARGO_FULL", "主要奖励需要${reward.units}格货仓。")
        return ok(s.copy(active = run.copy(status = ExpeditionStatus.REPAIRED, cargo = run.cargo + reward, claimedSites = run.claimedSites + "commission_main")), "委托主要目标完成，${materials(reward)}已装入货仓。可以结束，或继续挑战可选目标。", "COLLECTED")
    }
    private fun optionalCommission(s: ExpeditionSnapshot): V4Decision {
        val run = requireNotNull(s.active)
        if ("commission_optional" in run.claimedSites) return ok(s, "可选目标已经记录。")
        val map = requireNotNull(currentMap(s))
        val satisfied = when (run.commissionType) {
            CommissionType.TRANSPORT -> near(run.mechanism.crates["Y"] ?: GridPoint(-9, -9), map.find('H'))
            CommissionType.POWER -> "optional_lights" in run.mechanism.flags
            CommissionType.SIGNAL -> run.mechanism.measurements.size == 3
            null -> false
        }
        if (!satisfied) return fail(s, "OPTIONAL_INCOMPLETE", "${V4Content.commissions.single { it.type == run.commissionType }.optionalGoal}尚未完成。")
        // Optional accomplishment is permanent narrative evidence, not an unbounded currency shortcut.
        return ok(s.copy(active = run.copy(claimedSites = run.claimedSites + "commission_optional"),
            base = s.base.copy(memories = s.base.memories + "commission:${run.commissionType}:${run.variant}")), "可选目标完成，调查纪念已存入旅程。", "ACHIEVEMENT")
    }
    private fun persistFlags(s: ExpeditionSnapshot): ExpeditionSnapshot {
        val run = s.active ?: return s
        return if (run.kind == RunKind.FREE) s.copy(regionFlags = s.regionFlags + (run.expeditionId to run.mechanism.flags),
            regionMechanisms = s.regionMechanisms + (run.expeditionId to run.mechanism.copy(attachedCrate = null, secondCrate = null, usedItems = emptySet()))) else s
    }
    private fun baseForMilestones(base: BaseState, milestones: Set<String>): BaseState = base.copy(
        facilities = base.facilities + buildSet { if ("POWER" in milestones) add("workshop"); if ("TRACKS" in milestones) add("greenhouse"); if ("ANTENNA" in milestones) add("signal"); if ("TOWER" in milestones) add("tower") },
        companions = base.companions + "yaya",
        memories = base.memories + if ("TOWER" in milestones) setOf("tower_reply") else emptySet())
    private fun completeRegion(s: ExpeditionSnapshot): ExpeditionSnapshot {
        val run = requireNotNull(s.active)
        val milestone = V5Content.landing(run.expeditionId).milestone
        val milestones = s.milestones + milestone
        return persistFlags(s.copy(milestones = milestones, active = run.copy(status = ExpeditionStatus.REPAIRED, mechanism = run.mechanism.copy(flags = run.mechanism.flags + "goal_complete")),
            base = baseForMilestones(s.base, milestones).copy(memories = baseForMilestones(s.base, milestones).memories + "region:${run.expeditionId}"),
            chapterSouvenir = s.chapterSouvenir || run.expeditionId == 4))
    }
    private fun reset(s: ExpeditionSnapshot): V4Decision {
        val run = s.active ?: return fail(s, "NO_EXPEDITION", "没有现场。")
        if (run.kind == RunKind.LEGACY) return fail(s, "LEGACY_FIELD", "旧行程继续使用原接线板。")
        val map = requireNotNull(currentMap(s))
        val durable = run.mechanism.flags.filter { it in setOf("goal_complete", "legacy_goal_complete", "module_installed", "rescued", "plant_sample", "side_story") }.toSet()
        val m = V4Content.initialMechanism(map).copy(flags = durable, usedItems = run.mechanism.usedItems)
        return ok(persistFlags(s.copy(active = run.copy(position = map.find('S'), mechanism = m), scene = ExpeditionScene.MAP, inspectionSite = null)),
            "机关和车辆回到起点，已经领取的物品与成果保留，航能没有扣除。")
    }
    fun objective(s: ExpeditionSnapshot): String {
        val run = s.active ?: return if (!s.tutorial.completed) "先救出芽芽，免费体验探索" else (1..4).firstOrNull { it !in s.completedExpeditions }?.let { "下一站：${V5Content.landing(it).name}" } ?: "信号已连通，选择委托或回访支路"
        if (run.kind == RunKind.PROLOGUE) return if ("yaya_following" in run.mechanism.flags) "带芽芽回返航点S，留下基地第一份成果" else "救出芽芽：寻找手柄或电芯，打开隔离门"
        if (run.kind == RunKind.COMMISSION) return if ("commission_main" in run.claimedSites) "主要奖励已取得，可以结束委托" else V4Content.commissions.single { it.type == run.commissionType }.constraint
        if (run.status == ExpeditionStatus.REPAIRED) return "成果已保存，回返航点结算或探索支路"
        return when (run.expeditionId) { 1 -> if ("POWER" in s.milestones) "挂接货箱并牵引一次，试用新模块" else "为维修台供电，或打开应急旁路"; 2 -> if ("TRACKS" in s.milestones) "穿过泥地，救回维护机器人" else "找到西岸组件并安装履带"; 3 -> if (V4Content.targetVisible(run)) "接收器已定位，前往标出的目标恢复中继" else "选择测距定位，或供电校准定向中继"; else -> "过桥锁定或货箱压板供电；结合履带与测量点亮塔体" }
    }
    private fun hint(s: ExpeditionSnapshot): V4Decision {
        val run = s.active ?: return ok(s, objective(s))
        val level = (run.mechanism.hintLevel + 1).coerceAtMost(3)
        val detail = when {
            level == 1 -> objective(s)
            level == 2 -> when {
                run.kind == RunKind.PROLOGUE -> "隔离门既有手动释放机构，也连着配电台。东侧工具架有手柄，南侧储物架有电芯；两种修复方式选一种即可。"
                run.commissionType == CommissionType.TRANSPORT -> "把车开到货箱另一侧，挂钩后向空处行驶。留意狭窄通道和备用卸货点。"
                run.commissionType == CommissionType.POWER -> "桥梁与接收器有先后关系；先通过升降桥，再回到控制台锁定接收信号。"
                run.commissionType == CommissionType.SIGNAL -> "同一测量点重复测量没有新信息。两条不同的距离线索可以缩小目标所在范围。"
                run.expeditionId == 3 -> "测量路线：比较两个范围后在测量台选位置。设施路线：北侧控制台供电，定向中继的台座箭头标明了方向。"
                run.expeditionId == 1 -> "工具台需要电源，升降台也需要电源；南边还有一条不依赖电力的应急路径。"
                run.expeditionId == 2 -> "排水后可走河床，架桥后可沿岸绕行。维护机器人需要先验证履带能安全通过泥地。"
                else -> "常规线路先过桥再锁定接收器。备用线路用货箱持续压住压力板，合闸后绕过升降桥；两条路线都要给塔灯供电。"
            }
            run.kind == RunKind.COMMISSION -> when (run.commissionType) {
                CommissionType.TRANSPORT -> "靠近X，挂接后把它拖到G旁。H是备用货箱Y的目的地。窄道走不通时可免费重置，已领奖励保留。"
                CommissionType.POWER -> "到p接通升降桥，经过l；返回p接通接收器，再到G领取主要奖励。接通照明后到h记录可选成果。"
                else -> "在n装上扫描仪，分别在1和2记录距离；交叉目标在${currentMap(s)?.find('G')?.let { "(${it.x + 1}, ${it.y + 1})" }}。第三个测量点是可选调查。"
            }
            run.kind == RunKind.PROLOGUE -> "h拿手柄后回e装上并扳动，或f取电芯后到p接通照明。经过g进入右上隔离间G，救出芽芽，再带它回S。"
            run.expeditionId == 1 -> "p控制台可以切换工具供电，南侧e是应急路线。G安装牵引模块后，靠近X挂接，再向空地移动。"
            run.expeditionId == 2 -> "G安装履带；v排水或架桥。经过M泥地，再靠近h救援。"
            run.expeditionId == 3 -> "在n装天线，到1、2测量后回n选择(7,4)；或p接通接收器后，在r向东校准。目标显现后修复，f有植物标本。坐标从1开始。"
            else -> "常规：p给桥供电→经过l→回p接通接收器。备用：从X东侧挂接，向右一格、向下两格使X压住o→松钩→e合闸。任选一条，再p给塔灯供电，经过M、在1和2测量，最后到G。"
        }
        return ok(s.copy(active = run.copy(mechanism = run.mechanism.copy(hintLevel = level))), detail)
    }

    private fun systemLabel(id: String) = when (id) { "lift" -> "升降桥"; "gate" -> "闸门"; "tools" -> "维修台"; "receiver" -> "接收器"; "tower" -> "塔灯"; else -> "照明" }
    private fun systemsFor(run: ExpeditionRun): List<String> = when { run.kind == RunKind.PROLOGUE -> listOf("lights"); run.kind == RunKind.FREE && run.expeditionId == 5 -> listOf("lights"); run.kind == RunKind.FREE && run.expeditionId == 6 -> listOf("tools"); run.commissionType == CommissionType.POWER || run.expeditionId == 4 -> listOf("lift", "receiver", "tower", "lights"); run.kind == RunKind.FREE && run.expeditionId == 3 -> listOf("receiver", "lights"); else -> listOf("lift", "gate", "tools") }
    private fun materials(m: Materials) = listOfNotNull("合金×${m.alloy}".takeIf { m.alloy > 0 }, "铜线×${m.wire}".takeIf { m.wire > 0 }, "透镜×${m.lens}".takeIf { m.lens > 0 }).joinToString("、")

    fun menuOptions(s: ExpeditionSnapshot): List<MenuOption> = when (s.scene) {
        ExpeditionScene.INTRO -> listOf(MenuOption("tutorial", "先救出芽芽 · 免费序章", "先体验移动、机关和基地变化，不要求计时"), MenuOption("skip", "跳过操作教学", "保留故事交代，直接认识基地与航能"))
        ExpeditionScene.BASE -> baseOptions(s)
        ExpeditionScene.INSPECT -> inspectOptions(s)
        ExpeditionScene.PAUSE -> listOf(MenuOption("resume", "继续现场 · 不扣航能"), MenuOption("hint", "查看下一步提示"), MenuOption("reset", "重置机关 · 保留已领取成果", enabled = s.active?.kind != RunKind.LEGACY), MenuOption("return", "暂存现场，回基地学习"), MenuOption("end_prompt", "结束本次探索", "结算当前货仓；委托未领取内容作废", s.active?.kind in setOf(RunKind.FREE, RunKind.COMMISSION, RunKind.LEGACY)))
        ExpeditionScene.ENDING -> listOf(MenuOption("return", "回基地查看回复"))
        else -> emptyList()
    }
    private fun baseOptions(s: ExpeditionSnapshot): List<MenuOption> = when (s.baseMenu) {
        BaseMenu.MAIN -> buildList {
            if (s.active != null) { add(MenuOption("resume", "继续保存的现场", "位置、货仓和掉落保留，不重复扣航能")); if (s.active.kind in setOf(RunKind.FREE, RunKind.COMMISSION, RunKind.LEGACY)) add(MenuOption("end_prompt", "结束并结算当前现场")) }
            else add(MenuOption("expedition", "探索区域", "开放20航能，之后永久免费重访"))
            add(MenuOption("commissions", "探索委托", "每次10航能，三类机关与九种布局", s.active == null && "POWER" in s.milestones))
            add(MenuOption("workshop", "工坊 · 车辆改造", "工具改变路线，外观直接呈现在车上"))
            add(MenuOption("greenhouse", "温室 · 学习培育", "新学习推进植物，成熟不枯萎"))
            add(MenuOption("companions", "伙伴与基地布置", "查看伙伴，安装永久外观"))
            add(MenuOption("archive", "旅程成果", "回看设施、伙伴与学习来源"))
            if (s.active == null) add(MenuOption("tutorial", "重玩免费序章", "练习不会重复获得奖励"))
        }
        BaseMenu.EXPEDITION -> buildList {
            val selected = s.selectedExpeditionId
            if (selected != null) {
                val cost = if (selected in s.regionAccess) 0 else 20
                add(MenuOption("open:$selected", if (cost == 0) "免费进入${V5Content.landing(selected).name}" else "确认开放 · 20航能",
                    "当前${V5Rules.energySeconds(s) / 60}航能 → 剩余${(V5Rules.energySeconds(s) / 60 - cost).coerceAtLeast(0)}；不限时", V5Rules.energySeconds(s) >= cost * 60L))
                add(MenuOption("cancel", "取消选择 · 不扣航能"))
            } else V4Content.regions.forEach { region -> add(MenuOption("select:${region.id}", region.name,
                if (region.id in s.regionAccess) "已开放，免费重访，未取得的固定成果保留" else if (reachable(s, region.id)) "永久开放20航能，选择后确认" else "先完成前一区域", reachable(s, region.id))) }
            add(MenuOption("base", "返回基地"))
        }
        BaseMenu.COMMISSIONS -> buildList {
            V4Content.commissions.forEach { c -> add(MenuOption("commission_preview:${c.type}", "${c.name} · 10航能", "${c.constraint}；奖励${materials(c.reward)}", s.active == null && "POWER" in s.milestones)) }
            add(MenuOption("base", "返回基地"))
        }
        BaseMenu.WORKSHOP -> buildList {
            content.recipes.forEach { recipe -> add(MenuOption("craft:${recipe.equipment}", if (recipe.equipment in s.ownedEquipment) "已拥有${recipe.name}" else "制作${recipe.name}", "${materials(recipe.cost)}；${recipe.description}", recipe.equipment !in s.ownedEquipment && s.inventory.contains(recipe.cost) && "workshop" in s.base.facilities && s.active == null)) }
            s.ownedEquipment.filter { it != Equipment.NAMEPLATE }.forEach { add(MenuOption("equip:$it", "安装${content.recipes.single { r -> r.equipment == it }.name}", if (s.equipped == it) "正在使用" else "与其他可选装备共用一个槽", s.active == null)) }
            if (s.equipped != null) add(MenuOption("unequip", "卸下可选装备", enabled = s.active == null))
            V4Content.cosmetics.filter { it.category == "vehicle" }.forEach { add(cosmeticOption(s, it)) }
            add(MenuOption("base", "返回基地"))
        }
        BaseMenu.GREENHOUSE -> buildList {
            val slots = V5Rules.plantSlots(s)
            repeat(slots) { index ->
                val planted = s.base.plantSlots.singleOrNull { it.slot == index }
                if (planted == null) V4Content.plants.filter { it.id in s.base.unlockedPlants }.forEach { plant -> add(MenuOption("plant:$index:${plant.id}", "培育位${index + 1} · 种下${plant.name}", "新增${plant.requiredSeconds / 60}分钟学习成熟；${plant.description}")) }
                else { val def = V4Content.plants.single { it.id == planted.plantId }; add(MenuOption("harvest:$index", "${def.name} · ${if (planted.growthSeconds >= def.requiredSeconds) "领取成果" else "成长中"}", "${planted.growthSeconds / 60}/${def.requiredSeconds / 60}分钟；成熟后一直保留", planted.growthSeconds >= def.requiredSeconds)) }
            }
            if (slots == 1) add(MenuOption("locked_bed", "第二培育位尚未修复", "救回河岸机器人后开放", false))
            add(MenuOption("base", "返回基地"))
        }
        BaseMenu.COMPANIONS -> buildList {
            add(MenuOption("memory:prologue_rescue", if ("yaya" in s.base.companions) "芽芽 · 基地伙伴" else "芽芽仍在等待救援", "一起恢复基地的第一盏灯", "yaya" in s.base.companions))
            if ("maintenance" in s.base.companions) add(MenuOption("memory:river_rescue", "维护机器人 · 温室照料员", "会在基地照料植物并检查设施"))
            V4Content.cosmetics.filter { it.category != "vehicle" }.forEach { add(cosmeticOption(s, it)) }
            add(MenuOption("base", "返回基地"))
        }
        BaseMenu.ARCHIVE -> buildList {
            s.base.memories.sorted().forEach { add(MenuOption("memory:$it", memoryLabel(it), "查看已经保存的旅程成果")) }
            s.regionAccess.sorted().forEach { id -> add(MenuOption("visit:$id", "免费重访${V5Content.landing(id).name}", "固定奖励不会刷新", s.active == null)) }
            if (s.base.memories.isEmpty()) add(MenuOption("empty", "先救出芽芽，留下第一个成果", enabled = false))
            add(MenuOption("base", "返回基地"))
        }
    }
    private fun cosmeticOption(s: ExpeditionSnapshot, item: CosmeticDefinition): MenuOption {
        val owned = item.id in s.base.ownedCosmetics
        val unlocked = item.milestone == null || item.milestone in s.milestones
        val affordable = owned || (s.base.consumables["pigment"] ?: 0) >= item.cost
        return MenuOption("cosmetic:${item.id}", "${if (s.base.equippedCosmetics[item.category] == item.id) "已安装" else "安装"}${item.name}",
            if (!unlocked) "完成对应区域后开放" else if (owned) "永久拥有，切换免费" else "${item.cost}份星纹染料解锁，永久保留", unlocked && affordable)
    }
    private fun inspectOptions(s: ExpeditionSnapshot): List<MenuOption> {
        val run = s.active
        val site = s.inspectionSite.orEmpty()
        if (site == "confirm_end") return listOf(MenuOption("end_confirm", "确认结束并结算", "已收集物资入库，委托剩余物品作废，不退航能"), MenuOption("close", "取消，继续探索"))
        if (site.startsWith("commission:")) {
            val type = CommissionType.valueOf(site.substringAfter(':'))
            val c = V4Content.commissions.single { it.type == type }
            return listOf(MenuOption("commission:$type", "确认出发 · 10航能", "余额${V5Rules.energySeconds(s) / 60} → ${(V5Rules.energySeconds(s) / 60 - 10).coerceAtLeast(0)}；${c.optionalGoal}", V5Rules.energySeconds(s) >= V4Content.COMMISSION_SECONDS), MenuOption("cancel_commission", "取消 · 不扣航能"))
        }
        if (run == null) return emptyList()
        val result = mutableListOf<MenuOption>()
        when {
            site == "S" -> result += MenuOption("return", if (run.kind == RunKind.FREE) "返航并结算货仓" else "保存现场，回基地")
            site in listOf("A", "B", "C", "D") -> {
                val available = collectAvailability(s)
                result += MenuOption("collect", if (available.enabled) "领取整包物资" else available.reason, currentMap(s)?.loot?.get(site)?.let { materials(it.materials) }.orEmpty(), available.enabled)
            }
            site == "p" -> {
                val systems = systemsFor(run)
                systems.forEach { system -> result += MenuOption("mechanism:power:$system", "${if (system in run.mechanism.poweredSystems) "关闭" else "接通"}${systemLabel(system)}", "电源同时可用${if (run.expeditionId == 4 || run.commissionType == CommissionType.POWER) 2 else 1}路") }
            }
            site == "e" -> result += if (run.kind == RunKind.FREE && run.expeditionId == 4) MenuOption("mechanism:bypass", "合上备用供电闸", "X必须压在o本格；这条线路不需要升降桥")
                else MenuOption("mechanism:emergency", if ("latch_released" in run.mechanism.flags) "扳动应急杆" else "松开固定销")
            site == "v" -> { result += MenuOption("mechanism:drain", "排水 · 泥地近路", "需要履带通过积水消退后的河床"); result += MenuOption("mechanism:bridge", "架桥 · 沿岸绕行", "浮桥对接后可以走桥梁") }
            site == "n" -> {
                result += MenuOption("mechanism:antenna", "安装并校准天线", if (run.kind == RunKind.FREE && run.expeditionId == 3) "选择测距定位，或给r定向中继供电" else "去不同测量点记录距离")
                if (run.kind == RunKind.FREE && run.expeditionId == 3) {
                    val records = run.mechanism.measurements.entries.joinToString(" · ") { "${it.key}点${it.value}格" }
                    if (run.mechanism.measurements.size < 2) result += MenuOption("missing_measurements", "候选位置尚未展开", "先在1、2两个测量点记录距离", false)
                    else V4Content.signalCandidates(requireNotNull(currentMap(s))).forEach { point -> result += MenuOption("mechanism:locate:${point.x}:${point.y}", "定位候选 (${point.x + 1}, ${point.y + 1})", "坐标从1开始；对照${records}") }
                }
            }
            site == "r" -> {
                result += MenuOption("relay_clue", "台座箭头指向东侧通道", "安装天线、接通接收器供电后，调整探测束方向", false)
                Direction.entries.forEach { direction -> result += MenuOption("mechanism:align:${direction.name}", "中继朝${when (direction) { Direction.NORTH -> "上（北）"; Direction.EAST -> "右（东）"; Direction.SOUTH -> "下（南）"; Direction.WEST -> "左（西）" }}", if (V4Content.relayDirection(run.mechanism) == direction) "当前朝向" else "调整后地图箭头会变化") }
            }
            site == "o" -> result += MenuOption("pressure_status", if (run.mechanism.crates["X"] == currentMap(s)?.find('o')) "压力板已压住" else "压力板尚未压住", "把X货箱拖到本格，再到e合闸；离开压力板会失去备用供电", false)
            site in listOf("1", "2", "3") -> { result += MenuOption("mechanism:scan", "测量当前位置", "已有${run.mechanism.measurements.size}个不同测量点"); if (run.commissionType == CommissionType.SIGNAL) result += MenuOption("mechanism:optional", "记录第三处测量成果", enabled = run.mechanism.measurements.size == 3) }
            site in listOf("X", "Y") -> result += MenuOption("mechanism:attach", if (run.mechanism.attachedCrate == site) "松开牵引钩" else "挂接牵引钩", "货箱跟随车辆移动，不能朝货箱倒车")
            site == "f" -> result += if (run.kind == RunKind.PROLOGUE) MenuOption("mechanism:take_cell", "取下备用电芯", "带到配电台恢复照明与门控") else MenuOption("mechanism:plant_sample", "采集植物标本", "在基地开放回声蕨与星纹花")
            site == "h" -> result += when (run.kind) { RunKind.PROLOGUE -> MenuOption("mechanism:take_handle", "拿起应急手柄", "带回手动机构释放隔离门"); RunKind.COMMISSION -> MenuOption("mechanism:optional", "确认旁路照明成果"); else -> MenuOption("mechanism:rescue", if (run.expeditionId == 2) "救回维护机器人" else "查看旅程记录") }
            site == "H" -> result += MenuOption("mechanism:optional", "确认备用货箱送达")
            site == "G" -> result += if (run.kind == RunKind.LEGACY) MenuOption("legacy_wiring", "打开接线板", "继续原行程，成果保持不变") else MenuOption("mechanism:goal", when (run.kind) { RunKind.PROLOGUE -> "帮助芽芽离开"; RunKind.COMMISSION -> "确认目标并收取主要奖励"; else -> if (run.status == ExpeditionStatus.REPAIRED) "查看已完成成果" else "操作目标设备" }, objective(s))
        }
        if ((s.base.consumables["glow"] ?: 0) > 0 && "glow" !in run.mechanism.usedItems) result += MenuOption("item:glow", "使用辅助照明 · 剩余${s.base.consumables["glow"]}")
        if ((s.base.consumables["echo"] ?: 0) > 0 && "echo" !in run.mechanism.usedItems) result += MenuOption("item:echo", "使用范围提示 · 剩余${s.base.consumables["echo"]}")
        result += MenuOption("close", "关闭面板，继续探索")
        return result
    }
    private fun selectOption(s: ExpeditionSnapshot, id: String, a: ExpeditionAction, legacy: (ExpeditionSnapshot, ExpeditionAction) -> V4Decision): V4Decision {
        val option = menuOptions(s).firstOrNull { it.id == id } ?: return fail(s, "OPTION_UNAVAILABLE", "这个选项不在当前画面。")
        if (!option.enabled) return fail(s, "OPTION_UNAVAILABLE", option.detail.ifBlank { option.label })
        fun dispatch(kind: ExpeditionActionKind, expeditionId: Int? = null, equipment: Equipment? = null, itemId: String? = null,
            slot: Int? = null, target: String? = null, type: CommissionType? = null) = apply(s, a.copy(kind = kind, expeditionId = expeditionId,
                equipment = equipment, itemId = itemId, slot = slot, targetId = target, commissionType = type), legacy)
        val menu = mapOf("base" to BaseMenu.MAIN, "expedition" to BaseMenu.EXPEDITION, "workshop" to BaseMenu.WORKSHOP,
            "greenhouse" to BaseMenu.GREENHOUSE, "companions" to BaseMenu.COMPANIONS, "archive" to BaseMenu.ARCHIVE, "commissions" to BaseMenu.COMMISSIONS)
        if (id in menu) return ok(s.copy(scene = ExpeditionScene.BASE, baseMenu = menu.getValue(id), menuIndex = 0, selectedExpeditionId = null))
        return when {
            id == "tutorial" -> dispatch(ExpeditionActionKind.TUTORIAL)
            id == "skip" -> dispatch(ExpeditionActionKind.SKIP_TUTORIAL)
            id == "cancel" -> dispatch(ExpeditionActionKind.CANCEL_PREPARATION)
            id.startsWith("select:") -> dispatch(ExpeditionActionKind.SELECT_EXPEDITION, expeditionId = id.substringAfter(':').toInt())
            id.startsWith("open:") -> dispatch(ExpeditionActionKind.OPEN_REGION, expeditionId = id.substringAfter(':').toInt())
            id.startsWith("visit:") -> dispatch(ExpeditionActionKind.VISIT, expeditionId = id.substringAfter(':').toInt())
            id.startsWith("commission_preview:") -> ok(s.copy(scene = ExpeditionScene.INSPECT, inspectionSite = "commission:${id.substringAfter(':')}", menuIndex = 0), "确认前不扣航能。")
            id.startsWith("commission:") -> dispatch(ExpeditionActionKind.START_COMMISSION, expeditionId = s.regionAccess.minOrNull() ?: 1, type = CommissionType.valueOf(id.substringAfter(':')))
            id == "cancel_commission" -> ok(s.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.COMMISSIONS, inspectionSite = null))
            id == "resume" -> dispatch(ExpeditionActionKind.RESUME)
            id == "return" -> dispatch(ExpeditionActionKind.RETURN_BASE)
            id == "collect" -> dispatch(ExpeditionActionKind.COLLECT)
            id == "legacy_wiring" -> dispatch(ExpeditionActionKind.START_WIRING)
            id == "hint" -> dispatch(ExpeditionActionKind.HINT)
            id == "reset" -> dispatch(ExpeditionActionKind.RESET_MECHANISM)
            id == "close" -> ok(s.copy(scene = ExpeditionScene.MAP, inspectionSite = null, menuIndex = 0))
            id == "end_prompt" -> ok(s.copy(scene = ExpeditionScene.INSPECT, inspectionSite = "confirm_end", menuIndex = 0))
            id == "end_confirm" -> dispatch(ExpeditionActionKind.END_COMMISSION)
            id.startsWith("craft:") -> dispatch(ExpeditionActionKind.CRAFT, equipment = Equipment.valueOf(id.substringAfter(':')))
            id.startsWith("equip:") -> dispatch(ExpeditionActionKind.EQUIP, equipment = Equipment.valueOf(id.substringAfter(':')))
            id == "unequip" -> dispatch(ExpeditionActionKind.EQUIP)
            id.startsWith("plant:") -> id.split(':').let { dispatch(ExpeditionActionKind.PLANT, slot = it[1].toInt(), itemId = it[2]) }
            id.startsWith("harvest:") -> dispatch(ExpeditionActionKind.HARVEST, slot = id.substringAfter(':').toInt())
            id.startsWith("item:") -> dispatch(ExpeditionActionKind.USE_ITEM, itemId = id.substringAfter(':'))
            id.startsWith("cosmetic:") -> dispatch(ExpeditionActionKind.APPLY_COSMETIC, itemId = id.substringAfter(':'))
            id.startsWith("mechanism:") -> dispatch(ExpeditionActionKind.MECHANISM, target = id.substringAfter(':'))
            id.startsWith("memory:") -> ok(s, memoryText(id.substringAfter(':')))
            else -> fail(s, "OPTION_UNAVAILABLE", "无法操作这个选项。")
        }
    }
    private fun memoryLabel(id: String): String = when (id) { "prologue_rescue" -> "救出芽芽 · 基地第一盏灯"; "river_rescue" -> "维护机器人回家"; "forest_plants" -> "雾林植物标本"; "tower_reply" -> "北方观测站的回复"; "story:1" -> "维修员的工具记录与护目镜"; "story:4" -> "信号塔未发送的家书"; else -> when { id.startsWith("region:") -> "${V5Content.landing(id.substringAfter(':').toInt()).name}的变化"; id.startsWith("commission:") -> "委托额外调查记录"; id.startsWith("harvest:") -> "温室第一次收获"; id.startsWith("crafted:") -> "工坊完成${content.recipes.firstOrNull { it.equipment.name == id.substringAfter(':') }?.name.orEmpty()}"; else -> id } }
    private fun memoryText(id: String): String = when (id) { "prologue_rescue" -> "隔离门打开，芽芽从暗处走出来。基地有了陪伴，工坊外的小灯一直亮着。"; "river_rescue" -> "维护机器人穿过安全路线，带着温室图纸回到基地。它开始照料幼苗，也常常检查探索车的履带。"; "forest_plants" -> "不同测量点把杂音变成了方向。雾林留下的回声蕨与星纹花，现在也能在基地生长。"; "塔基维护图" -> "塔底的维护图画出了两套电路：升降桥通往常规接收器，南侧压力板连接备用闸。维护员特地标注：备用线路必须持续压住压力板，调试后别忘了给塔灯供电。这张图和一枚备用透镜一起收入了旅程。"; "tower_reply" -> content.ending; "story:1" -> "记录最后一页写着：工具整理好，下一位旅人就能少走一点弯路。芽芽擦亮旧护目镜，把它带回基地。"; "story:4" -> content.archiveTexts["信号塔未发送的家书"].orEmpty(); else -> content.archiveTexts[id] ?: if (id.startsWith("region:")) V5Content.landing(id.substringAfter(':').toInt()).completionText else memoryLabel(id) }
}
