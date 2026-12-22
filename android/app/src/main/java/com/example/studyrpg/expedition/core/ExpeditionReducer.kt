package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

/** Pure authority: callers persist the entire returned snapshot before presenting effects. */
class ExpeditionReducer(val content: ExpeditionContent) {
    private val v4 = V4Engine(content)
    private val v5 = V5Engine(content)
    fun newWorld(worldId: String, deviceId: String, controllerId: String, profile: String): ExpeditionSnapshot {
        require(profile in setOf("expedition-simulator", "expedition-demo", "expedition-first"))
        return ExpeditionSnapshot(worldId, deviceId, controllerId, profile, rulesVersion = ExpeditionMigration.RULES,
            contentVersion = ExpeditionMigration.CONTENT, snapshotSchemaVersion = ExpeditionMigration.SCHEMA, assetVersion = ExpeditionMigration.ASSETS,
            message = V4Content.prologue.story)
    }
    fun newWorldV5(worldId: String, deviceId: String, controllerId: String, profile: String): ExpeditionSnapshot =
        ExpeditionV5Migration.toV5(newWorld(worldId, deviceId, controllerId, profile)).copy(revision = 0, eventSeq = 0, message = V4Content.prologue.story)
    private data class Decision(val state: ExpeditionSnapshot, val code: String = "OK", val accepted: Boolean = true, val effects: List<String> = emptyList())
    private fun fail(state: ExpeditionSnapshot, code: String, message: String = code) = Decision(state.copy(message = message), code, false)
    private fun ok(state: ExpeditionSnapshot, message: String, vararg effects: String) = Decision(state.copy(message = message), effects = effects.toList())

    fun reduce(original: ExpeditionSnapshot, action: ExpeditionAction): ExpeditionReduction {
        fun rejected(code: String) = ExpeditionReduction(original, LocalActionResult(action.actionId, action.localActionSeq, false, code, original.revision, original.eventSeq))
        if (!compatible(original)) return rejected("INCOMPATIBLE_VERSION")
        if (action.worldId != original.worldId || action.worldEpoch != original.worldEpoch) return rejected("WORLD_IDENTITY_MISMATCH")
        val digest = digest(action)
        val receipt = original.receipts.find { it.localActionSeq == action.localActionSeq || it.actionId == action.actionId }
        if (receipt != null) return if (receipt.digest == digest || (receipt.digestVersion == 1 && receipt.digest == legacyDigest(action)) || (receipt.digestVersion == 4 && receipt.digest == v4Digest(action)) || (receipt.digestVersion == 5 && receipt.digest == v5Digest(action))) ExpeditionReduction(original, receipt.result) else rejected("ACTION_PAYLOAD_MISMATCH")
        if (action.localActionSeq <= original.lastActionSeq) return rejected("ACTION_RESULT_EXPIRED")
        if (action.localActionSeq != original.lastActionSeq + 1) return rejected("ACTION_SEQ_GAP")
        val decision = try {
            if (action.kind !in setOf(ExpeditionActionKind.CREDIT_FOCUS, ExpeditionActionKind.SET_FOCUS_STATE, ExpeditionActionKind.ADVANCE_TIME) &&
                original.focusState !in setOf(ExpeditionFocusState.IDLE, ExpeditionFocusState.REST)) fail(original, "FOCUS_BLOCKED", "专注、暂停与恢复期间不能操作游戏；请先结束并完成结算。")
            else apply(original, action)
        } catch (error: IllegalArgumentException) { fail(original, error.message ?: "INVALID_ACTION") }
          catch (error: ArithmeticException) { fail(original, "FOCUS_OVERFLOW") }
        FocusAccounting.validate(decision.state.focus)
        V5FocusAccounting.validate(decision.state)
        // Every newly consumed action is one authoritative journal revision, including terminal refusal.
        val next = decision.state.copy(revision = original.revision + 1,
            eventSeq = original.eventSeq + 1, lastActionSeq = action.localActionSeq)
        val result = LocalActionResult(action.actionId, action.localActionSeq, decision.accepted, decision.code, next.revision, next.eventSeq, next.message)
        return ExpeditionReduction(next.copy(receipts = (original.receipts + LocalActionReceipt(action.actionId, action.localActionSeq, digest, result, digestVersion = 6)).takeLast(content.retainedActions)), result, decision.effects)
    }
    fun compatible(state: ExpeditionSnapshot) = state.gameMode == "EXPEDITION" &&
        ((state.rulesVersion == content.rulesVersion && state.contentVersion == content.contentVersion && state.snapshotSchemaVersion == 1 && state.assetVersion == content.assetVersion) ||
        (state.rulesVersion == ExpeditionMigration.RULES && state.contentVersion == ExpeditionMigration.CONTENT && state.snapshotSchemaVersion == ExpeditionMigration.SCHEMA && state.assetVersion == ExpeditionMigration.ASSETS) ||
        (state.rulesVersion == 5 && state.contentVersion == 3 && state.snapshotSchemaVersion == 3 && state.assetVersion == 5 && state.v5 != null) ||
        (state.rulesVersion == 6 && state.contentVersion == 4 && state.snapshotSchemaVersion == 4 && state.assetVersion == 6 && state.v5 != null && state.v6 != null)) &&
        state.protocolVersion == "1.1" && state.profile in setOf("expedition-simulator", "expedition-demo", "expedition-first")
    private fun v5Digest(action: ExpeditionAction): String? {
        if (action.kind == ExpeditionActionKind.V6_COMMAND || action.checkpoint?.voyageGoalId != null || (action.checkpoint?.utcMillis ?: 0) != 0L) return null
        val fields = ExpeditionContent.json.encodeToJsonElement(action).jsonObject.toMutableMap()
        fields["checkpoint"]?.takeUnless { it == JsonNull }?.let { fields["checkpoint"] = JsonObject(it.jsonObject.filterKeys { key -> key !in setOf("voyageGoalId", "utcMillis") }) }
        return MessageDigest.getInstance("SHA-256").digest(JsonObject(fields).toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
    private fun digest(action: ExpeditionAction) = MessageDigest.getInstance("SHA-256").digest(ExpeditionContent.json.encodeToString(action).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    /** Old action receipts hashed the old wire shape. Null additive V4 fields must not invalidate an interrupted V3 retry. */
    private fun legacyDigest(action: ExpeditionAction): String? {
        if (action.deviceInput != null || action.optionId != null || action.commissionType != null || action.slot != null || action.itemId != null || action.targetId != null || action.checkpoint?.occurrenceId != null) return null
        val fields = oldV4Fields(action) ?: return null
        listOf("deviceInput", "optionId", "commissionType", "slot", "itemId", "targetId").forEach(fields::remove)
        fields["checkpoint"]?.takeUnless { it == JsonNull }?.let { fields["checkpoint"] = JsonObject(it.jsonObject.filterKeys { key -> key != "occurrenceId" }) }
        return MessageDigest.getInstance("SHA-256").digest(JsonObject(fields).toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
    private fun oldV4Fields(action: ExpeditionAction): MutableMap<String, kotlinx.serialization.json.JsonElement>? {
        val cp = action.checkpoint
        if (action.utcMillis != null || action.clockBootId != null || cp?.projectId != null || cp?.companionId != null ||
            (cp?.cumulativeVerifiedLockSeconds ?: 0) != 0L || cp?.effectiveDateSeconds?.isNotEmpty() == true || (cp != null && cp.rewardRulesVersion !in setOf(2, 4, 5))) return null
        val fields = ExpeditionContent.json.encodeToJsonElement(action).jsonObject.toMutableMap()
        fields.remove("utcMillis"); fields.remove("clockBootId")
        fields["checkpoint"]?.takeUnless { it == JsonNull }?.let { fields["checkpoint"] = JsonObject(it.jsonObject.filterKeys { key -> key !in setOf("cumulativeVerifiedLockSeconds", "projectId", "companionId", "rewardRulesVersion", "effectiveDateSeconds", "voyageGoalId", "utcMillis") }) }
        return fields
    }
    private fun v4Digest(action: ExpeditionAction): String? = oldV4Fields(action)?.let { fields -> MessageDigest.getInstance("SHA-256").digest(JsonObject(fields).toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) } }

    private fun apply(state: ExpeditionSnapshot, action: ExpeditionAction): Decision {
        if (state.rulesVersion >= 5) {
            if (action.kind == ExpeditionActionKind.V6_COMMAND) {
                val v6Result = V6Engine.apply(state, action)
                return Decision(v6Result.state, v6Result.code, v6Result.accepted, v6Result.effects)
            }
            val result = v5.apply(state, action) { old, command -> legacyApply(old, command).let { V4Decision(it.state, it.code, it.accepted, it.effects) } }
            return Decision(if (action.kind == ExpeditionActionKind.ADVANCE_TIME) V6Engine.advance(result.state, action.utcMillis ?: 0) else result.state, result.code, result.accepted, result.effects)
        }
        if (state.rulesVersion == ExpeditionMigration.RULES) {
            val result = v4.apply(state, action) { old, command -> legacyApply(old, command).let { V4Decision(it.state, it.code, it.accepted, it.effects) } }
            return Decision(result.state, result.code, result.accepted, result.effects)
        }
        return legacyApply(state, action)
    }
    private fun legacyApply(state: ExpeditionSnapshot, action: ExpeditionAction): Decision = when (action.kind) {
        ExpeditionActionKind.INPUT -> input(state, action)
        ExpeditionActionKind.CREDIT_FOCUS -> {
            val checkpoint = requireNotNull(action.checkpoint) { "CHECKPOINT_REQUIRED" }
            val credited = FocusAccounting.credit(state.focus, checkpoint)
            val run = state.active
            if (run?.status == ExpeditionStatus.PREPARING) {
                val ledger = FocusAccounting.allocate(credited, run.runId, content.preparationSeconds - run.allocatedSeconds)
                val allocated = FocusAccounting.allocated(ledger, run.runId)
                Decision(state.copy(focus = ledger, active = run.copy(allocatedSeconds = allocated,
                    status = if (allocated >= content.preparationSeconds) ExpeditionStatus.READY else ExpeditionStatus.PREPARING)))
            } else Decision(state.copy(focus = credited))
        }
        ExpeditionActionKind.SET_FOCUS_STATE -> {
            val phase = requireNotNull(action.focusState) { "FOCUS_STATE_REQUIRED" }
            Decision(state.copy(focusState = phase, input = state.input.copy(hold = null)))
        }
        ExpeditionActionKind.SELECT_EXPEDITION -> select(state, requireNotNull(action.expeditionId) { "EXPEDITION_REQUIRED" }, action.actionId)
        ExpeditionActionKind.ENTER_MAP -> enter(state)
        ExpeditionActionKind.CANCEL_PREPARATION -> cancel(state)
        ExpeditionActionKind.COLLECT -> collect(state)
        ExpeditionActionKind.START_WIRING -> startWiring(state)
        ExpeditionActionKind.ROTATE_WIRE -> {
            val target = action.targetId?.toIntOrNull()
            val wiring = state.active?.wiring
            if (target != null && wiring != null) {
                val index = wiring.rotatableCells.indexOf(target)
                if (index < 0) fail(state, "WIRE_NOT_ROTATABLE", "这块零件不能旋转。")
                else rotate(state.copy(active = state.active!!.copy(wiring = wiring.copy(selectedIndex = index))))
            } else rotate(state)
        }
        ExpeditionActionKind.CRAFT -> craft(state, requireNotNull(action.equipment) { "EQUIPMENT_REQUIRED" })
        ExpeditionActionKind.EQUIP -> equip(state, action.equipment)
        ExpeditionActionKind.RETURN_BASE -> returnBase(state)
        ExpeditionActionKind.PAUSE -> pause(state)
        ExpeditionActionKind.RESUME -> resume(state)
        ExpeditionActionKind.VISIT -> visit(state, requireNotNull(action.expeditionId) { "EXPEDITION_REQUIRED" })
        ExpeditionActionKind.TUTORIAL -> ok(state.copy(scene = ExpeditionScene.TUTORIAL, tutorial = TutorialState(replay = state.tutorial.completed)), "先用K1/K3转向，K2向前移动。教学不消耗专注，也不发放物资。")
        ExpeditionActionKind.SKIP_TUTORIAL -> ok(state.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, tutorial = state.tutorial.copy(completed = true), menuIndex = 0), "选择第一段远征，再选择学习任务。")
        ExpeditionActionKind.HINT -> hint(state)
        else -> fail(state, "V4_ACTION_REQUIRES_MIGRATION", "升级存档后才能使用新的操作。")
    }

    private fun select(state: ExpeditionSnapshot, id: Int, actionId: String): Decision {
        if (state.scene != ExpeditionScene.BASE || state.active != null || state.visit != null) return fail(state, "EXPEDITION_ACTIVE", "请先结束当前远征，或回到基地。")
        if (id !in 1..content.maps.size || id in state.completedExpeditions || (id > 1 && id - 1 !in state.completedExpeditions)) return fail(state, "EXPEDITION_LOCKED", "请先完成并返回上一段远征。")
        val runId = "${state.worldId}:$actionId"
        val ledger = FocusAccounting.allocate(state.focus, runId, content.preparationSeconds)
        val allocated = FocusAccounting.allocated(ledger, runId)
        return ok(state.copy(focus = ledger, active = ExpeditionRun(runId, id,
            if (allocated >= content.preparationSeconds) ExpeditionStatus.READY else ExpeditionStatus.PREPARING, allocated,
            position = content.map(id).find('S'), collectionsRemaining = content.collectionsPerRun), menuIndex = 0), content.map(id).story)
    }
    private fun enter(state: ExpeditionSnapshot): Decision {
        val run = state.active ?: return fail(state, "NO_EXPEDITION")
        if (run.status != ExpeditionStatus.READY || state.visit != null) return fail(state, "NOT_READY", "还需要有效专注准备远征。")
        return ok(state.copy(active = run.copy(status = ExpeditionStatus.EXPLORING, lockedEquipment = state.equipped), scene = ExpeditionScene.MAP,
            resumeScene = ExpeditionScene.MAP, menuIndex = 0, inspectionSite = null), content.map(run.expeditionId).story, "ENTER_MAP")
    }
    private fun cancel(state: ExpeditionSnapshot): Decision {
        val run = state.active ?: return fail(state, "NO_EXPEDITION")
        if (run.status !in setOf(ExpeditionStatus.PREPARING, ExpeditionStatus.READY)) return fail(state, "ALREADY_ENTERED", "已进入现场，进度会保留，不能退款或刷新奖励。")
        return ok(state.copy(focus = FocusAccounting.refund(state.focus, run.runId), active = null, scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0), "已分配专注时间完整退回储备。", "REFUNDED")
    }
    fun capacity(run: ExpeditionRun) = (if (run.lockedEquipment == Equipment.RACK) content.rackCapacity else content.baseCapacity) + run.v5CargoBonus
    private fun collect(state: ExpeditionSnapshot): Decision {
        if (state.visit != null) return fail(state, "READ_ONLY_VISIT", "观光不会刷新奖励。")
        val run = state.active ?: return fail(state, "NO_EXPEDITION")
        if (state.scene != ExpeditionScene.INSPECT || run.status !in setOf(ExpeditionStatus.EXPLORING, ExpeditionStatus.REPAIRED)) return fail(state, "NOT_AT_SITE")
        val map = content.map(run.expeditionId)
        val site = if (state.rulesVersion >= ExpeditionMigration.RULES) state.inspectionSite.orEmpty() else map.tile(run.position).toString()
        if (site.length != 1 || map.loot[site] == null) return fail(state, "NOT_AT_SITE")
        val point = map.find(site.single())
        if (kotlin.math.abs(point.x - run.position.x) + kotlin.math.abs(point.y - run.position.y) > 1) return fail(state, "NOT_AT_SITE")
        val loot = map.loot[site] ?: return fail(state, "NOT_AT_SITE")
        if (site in run.claimedSites) return fail(state, "ALREADY_COLLECTED", "这里已经回收完毕。")
        if (site == "D" && run.lockedEquipment != Equipment.SEARCHLIGHT) return fail(state, "SEARCHLIGHT_REQUIRED", "需要探照灯。")
        if (state.rulesVersion < ExpeditionMigration.RULES && run.collectionsRemaining <= 0) return fail(state, "COLLECTION_LIMIT", "本次两次普通回收机会已经用完。")
        if (run.cargo.units + loot.materials.units > capacity(run)) return fail(state, "CARGO_FULL", "整包需要${loot.materials.units}格，剩余${capacity(run) - run.cargo.units}格；没有扣回收次数。")
        return ok(state.copy(active = run.copy(cargo = run.cargo + loot.materials, collectionsRemaining = (run.collectionsRemaining - 1).coerceAtLeast(0),
            claimedSites = run.claimedSites + site), archives = state.archives + listOfNotNull(loot.archive), menuIndex = 0), "整包物资已装入货仓，返回基地后入库。", "COLLECTED")
    }
    private fun craft(state: ExpeditionSnapshot, equipment: Equipment): Decision {
        if (state.scene != ExpeditionScene.BASE || state.active?.status in setOf(ExpeditionStatus.EXPLORING, ExpeditionStatus.REPAIRED) || state.visit != null) return fail(state, "EQUIPMENT_LOCKED", "现场装备已经锁定，请完成本次远征后再改造。")
        if (equipment in state.ownedEquipment) return fail(state, "ALREADY_OWNED", "这件装备已经永久拥有。")
        val recipe = content.recipes.single { it.equipment == equipment }
        if (!state.inventory.contains(recipe.cost)) return fail(state, "INSUFFICIENT_MATERIALS", "基地物资不足；普通物资不会阻断主线。")
        return ok(state.copy(inventory = state.inventory - recipe.cost, ownedEquipment = state.ownedEquipment + equipment), "${recipe.name}已制作。", "CRAFTED")
    }
    private fun equip(state: ExpeditionSnapshot, equipment: Equipment?): Decision {
        if (state.scene != ExpeditionScene.BASE || state.active?.status in setOf(ExpeditionStatus.EXPLORING, ExpeditionStatus.REPAIRED) || state.visit != null) return fail(state, "EQUIPMENT_LOCKED", "进入现场时锁定装备，暂停与重连都不会改变。")
        if (equipment == Equipment.NAMEPLATE || (equipment != null && equipment !in state.ownedEquipment)) return fail(state, "NOT_EQUIPPABLE")
        return ok(state.copy(equipped = equipment), if (equipment == null) "可选装备已卸下。" else "装备已切换；进入现场时锁定。", "EQUIPPED")
    }
    private fun startWiring(state: ExpeditionSnapshot): Decision {
        if (state.visit != null) return fail(state, "READ_ONLY_VISIT")
        val run = state.active ?: return fail(state, "NO_EXPEDITION")
        val goal = content.map(run.expeditionId).find('G')
        val atGoal = if (state.rulesVersion >= ExpeditionMigration.RULES) kotlin.math.abs(goal.x - run.position.x) + kotlin.math.abs(goal.y - run.position.y) <= 1 else run.position == goal
        if (!atGoal || state.scene !in setOf(ExpeditionScene.INSPECT, ExpeditionScene.MAP)) return fail(state, "NOT_AT_GOAL")
        if (run.status == ExpeditionStatus.REPAIRED) return ok(state.copy(scene = ExpeditionScene.WIRING), "接线已完成，可以查看，不能再次领取成果。")
        if (run.status != ExpeditionStatus.EXPLORING) return fail(state, "NOT_EXPLORING")
        return ok(state.copy(active = run.copy(keyPartAcquired = true, wiring = run.wiring ?: content.initialWiring(run.expeditionId)), scene = ExpeditionScene.WIRING,
            resumeScene = ExpeditionScene.WIRING), "${content.map(run.expeditionId).goalPart}已放入独立零件栏，不占货仓。请连接输入与输出。")
    }
    private fun rotate(state: ExpeditionSnapshot): Decision {
        if (state.scene == ExpeditionScene.TUTORIAL) return tutorialRotate(state)
        val run = state.active ?: return fail(state, "NO_EXPEDITION")
        val wiring = run.wiring ?: return fail(state, "NO_WIRING")
        if (state.scene != ExpeditionScene.WIRING || state.visit != null) return fail(state, "NOT_WIRING")
        if (wiring.completed) return fail(state, "ALREADY_REPAIRED", "接线已完成，不会重复安装。")
        val rotated = rotateWire(wiring)
        val solved = connected(rotated)
        val nextRun = run.copy(wiring = rotated.copy(completed = solved), keyPartAcquired = !solved,
            status = if (solved) ExpeditionStatus.REPAIRED else run.status)
        if (!solved) return ok(state.copy(active = nextRun), "导线已旋转，只有相邻接口匹配才会通电。", "WIRE_ROTATED")
        val map = content.map(run.expeditionId)
        return ok(state.copy(active = nextRun, milestones = state.milestones + map.milestone),
            map.completionText + "可继续有限回收，再回到S返回基地。", "WIRES_POWERED", "MODULE_INSTALLED")
    }
    private fun returnBase(state: ExpeditionSnapshot): Decision {
        if (state.visit != null) return ok(state.copy(visit = null, scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0, inspectionSite = null), "观光结束，物资和奖励没有刷新。")
        val run = state.active ?: return ok(state.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0), "基地不会消耗专注时间。")
        if (run.status == ExpeditionStatus.REPAIRED && content.map(run.expeditionId).tile(run.position) == 'S') {
            val completed = run.copy(status = ExpeditionStatus.COMPLETED)
            val isFinal = run.expeditionId == content.maps.size
            return ok(state.copy(active = null, history = state.history + completed, completedExpeditions = state.completedExpeditions + run.expeditionId,
                inventory = state.inventory + run.cargo, chapterSouvenir = state.chapterSouvenir || isFinal,
                scene = if (isFinal) ExpeditionScene.ENDING else ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0, inspectionSite = null),
                if (isFinal) content.ending else "${content.map(run.expeditionId).name}完成，货仓物资已入库。下一段远征已解锁。", if (isFinal) "CHAPTER_COMPLETED" else "EXPEDITION_COMPLETED")
        }
        return ok(state.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0, resumeScene = if (state.scene == ExpeditionScene.WIRING) ExpeditionScene.WIRING else state.resumeScene), "现场已保存，可继续专注；货仓保留、不退款、不刷新奖励。")
    }
    private fun pause(state: ExpeditionSnapshot): Decision {
        if (state.scene !in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT, ExpeditionScene.WIRING)) return fail(state, "NOT_IN_FIELD")
        return ok(state.copy(scene = ExpeditionScene.PAUSE, resumeScene = state.scene, menuIndex = 0), "现场已保存。可以继续探索或先回基地学习。")
    }
    private fun resume(state: ExpeditionSnapshot): Decision {
        val run = state.active
        if (state.visit == null && run?.status !in setOf(ExpeditionStatus.EXPLORING, ExpeditionStatus.REPAIRED)) return fail(state, "NO_SAVED_FIELD")
        val scene = state.resumeScene.takeIf { it in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT, ExpeditionScene.WIRING) } ?: ExpeditionScene.MAP
        return ok(state.copy(scene = scene), "继续上次现场，位置和装备保持不变。")
    }
    private fun visit(state: ExpeditionSnapshot, id: Int): Decision {
        if (state.scene != ExpeditionScene.BASE || state.active != null || id !in state.completedExpeditions) return fail(state, "VISIT_UNAVAILABLE")
        return ok(state.copy(visit = VisitState(id, content.map(id).find('S')), scene = ExpeditionScene.MAP, resumeScene = ExpeditionScene.MAP), "只读观光：地点和主线成果保留，不刷新物资与回收机会。")
    }

    fun currentMap(state: ExpeditionSnapshot): MapDefinition? = if (state.rulesVersion >= ExpeditionMigration.RULES && state.visit == null) v4.currentMap(state) else when {
        state.scene == ExpeditionScene.TUTORIAL -> content.map(1).copy(name = "免费操作教学", rows = listOf("#########", "#S.G....#", "#.......#", "#.......#", "#.......#", "#.......#", "#########"), loot = emptyMap())
        state.visit != null -> content.map(state.visit.expeditionId)
        state.active != null -> content.map(state.active.expeditionId)
        else -> null
    }
    fun currentWiring(state: ExpeditionSnapshot): WiringState? = when {
        state.scene == ExpeditionScene.TUTORIAL -> state.tutorial.wiring
        state.visit != null -> state.history.find { it.expeditionId == state.visit.expeditionId }?.wiring
        else -> state.active?.wiring
    }
    fun menuOptions(state: ExpeditionSnapshot): List<MenuOption> = if (state.rulesVersion == 5) v5.menuOptions(state) else if (state.rulesVersion == ExpeditionMigration.RULES) v4.menuOptions(state) else when (state.scene) {
        ExpeditionScene.INTRO -> listOf(MenuOption("tutorial", "开始免费教学", "移动、检查与接线；无经济奖励"), MenuOption("skip", "跳过教学，前往基地"))
        ExpeditionScene.BASE -> when (state.baseMenu) {
            BaseMenu.MAIN -> listOf(MenuOption("expedition", if (state.active == null) "出发：选择远征" else "继续远征", "选择目标、查看准备与继续现场"),
                MenuOption("workshop", "改造", "制作与切换可选装备"), MenuOption("archive", "旅程档案", "回顾成果与只读观光"),
                MenuOption("tutorial", "帮助：重看免费教学"))
            BaseMenu.EXPEDITION -> buildList {
            val run = state.active
            when (run?.status) {
                ExpeditionStatus.PREPARING -> {
                    add(MenuOption("progress", "远征准备 ${run.allocatedSeconds}/${content.preparationSeconds}秒", "请在App选择任务并开始专注", false))
                    add(MenuOption("cancel", "取消准备并退回时间"))
                }
                ExpeditionStatus.READY -> { add(MenuOption("enter", "进入${content.map(run.expeditionId).name}")); add(MenuOption("cancel", "取消准备并退回时间")) }
                ExpeditionStatus.EXPLORING, ExpeditionStatus.REPAIRED -> add(MenuOption("resume", "继续保存的现场", "装备与回收次数保持不变"))
                else -> {
                    val next = (1..content.maps.size).firstOrNull { it !in state.completedExpeditions }
                    if (next != null) add(MenuOption("select:$next", "选择远征 $next ${content.map(next).name}", "需要${content.preparationSeconds / 60}分钟，储备按来源先后分配"))
                    else add(MenuOption("next", content.nextChapter, "第一章已完成", false))
                }
            }
            add(MenuOption("base", "返回基地"))
            }
            BaseMenu.WORKSHOP -> buildList {
            content.recipes.forEach { recipe -> add(MenuOption("craft:${recipe.equipment}", "制作${recipe.name}", materialsLabel(recipe.cost), recipe.equipment !in state.ownedEquipment)) }
            state.ownedEquipment.filter { it != Equipment.NAMEPLATE }.forEach { equipment ->
                add(MenuOption("equip:$equipment", "装备${content.recipes.single { it.equipment == equipment }.name}", if (state.equipped == equipment) "当前已装备" else "共享一个可选槽；切换免费"))
            }
            if (state.equipped != null) add(MenuOption("unequip", "卸下可选装备"))
            add(MenuOption("base", "返回基地"))
            }
            BaseMenu.ARCHIVE -> buildList {
            state.completedExpeditions.sorted().forEach { id -> add(MenuOption("visit:$id", "观光：${content.map(id).name}", "只读回访，无新增奖励", state.active == null)) }
            state.archives.sorted().forEach { archive -> add(MenuOption("read:$archive", archive, "阅读已发现的旅程档案")) }
            if (state.chapterSouvenir) add(MenuOption("souvenir", "第一章旅程纪念物", content.ending, false))
            if (state.completedExpeditions.isEmpty() && state.archives.isEmpty()) add(MenuOption("empty", "还没有完成的远征", "现场成果会随返航保存在这里", false))
            add(MenuOption("base", "返回基地"))
            }
            else -> listOf(MenuOption("base", "返回基地"))
        }
        ExpeditionScene.INSPECT -> {
            val map = currentMap(state)
            val site = state.inspectionSite
            when (site) {
                "G" -> listOf(MenuOption("wiring", if (state.visit != null || state.active?.status == ExpeditionStatus.REPAIRED) "查看已完成接线" else "检查零件并开始接线", map?.goalPart.orEmpty()), MenuOption("close", "关闭检查，继续移动"))
                "S" -> listOf(MenuOption("return", if (state.active?.status == ExpeditionStatus.REPAIRED) "返回基地并完成远征" else "保存现场并返回基地"), MenuOption("close", "继续探索"))
                else -> {
                    val loot = map?.loot?.get(site)
                    val collected = site in (state.active?.claimedSites ?: state.history.find { it.expeditionId == state.visit?.expeditionId }?.claimedSites.orEmpty())
                    listOf(MenuOption("collect", if (collected) "已回收的空箱" else "确认整包回收", loot?.let { materialsLabel(it.materials) + (it.archive?.let { archive -> "；档案：$archive" } ?: "") }.orEmpty(), !collected && state.visit == null), MenuOption("close", "关闭检查，继续移动"))
                }
            }
        }
        ExpeditionScene.PAUSE -> listOf(MenuOption("resume", "继续现场"), MenuOption("hint", "接线提示", "先指出断路，再高亮需要调整的零件", currentWiring(state) != null && state.visit == null), MenuOption("return", "保存现场，先回基地学习"))
        ExpeditionScene.ENDING -> listOf(MenuOption("return", "回基地查看旅程成果"), MenuOption("next", content.nextChapter, enabled = false))
        else -> emptyList()
    }
    fun materialsLabel(materials: Materials) = listOfNotNull("合金片×${materials.alloy}".takeIf { materials.alloy > 0 }, "铜线×${materials.wire}".takeIf { materials.wire > 0 }, "透镜×${materials.lens}".takeIf { materials.lens > 0 }).joinToString("、")
    fun objective(state: ExpeditionSnapshot): String = if (state.rulesVersion == 5) v5.objective(state) else if (state.rulesVersion == ExpeditionMigration.RULES) v4.objective(state) else state.message
    fun interactionLabel(state: ExpeditionSnapshot): String = if (state.rulesVersion >= ExpeditionMigration.RULES) v4.interactionLabel(state) else ""
    fun collectAvailability(state: ExpeditionSnapshot): ActionAvailability = v4.collectAvailability(state)

    private fun activate(state: ExpeditionSnapshot, option: MenuOption, actionId: String): Decision {
        if (!option.enabled) return fail(state, "OPTION_UNAVAILABLE", option.detail.ifBlank { option.label })
        val id = option.id
        return when {
            id == "expedition" -> Decision(state.copy(baseMenu = BaseMenu.EXPEDITION, menuIndex = 0))
            id == "workshop" -> Decision(state.copy(baseMenu = BaseMenu.WORKSHOP, menuIndex = 0))
            id == "archive" -> Decision(state.copy(baseMenu = BaseMenu.ARCHIVE, menuIndex = 0))
            id == "base" -> Decision(state.copy(baseMenu = BaseMenu.MAIN, menuIndex = 0))
            id.startsWith("read:") -> ok(state, content.archiveTexts[id.substringAfter(':')] ?: id.substringAfter(':'))
            id == "tutorial" -> apply(state, ExpeditionAction(actionId, 0, state.worldId, kind = ExpeditionActionKind.TUTORIAL))
            id == "skip" -> apply(state, ExpeditionAction(actionId, 0, state.worldId, kind = ExpeditionActionKind.SKIP_TUTORIAL))
            id.startsWith("select:") -> select(state, id.substringAfter(':').toInt(), actionId)
            id.startsWith("craft:") -> craft(state, Equipment.valueOf(id.substringAfter(':')))
            id.startsWith("equip:") -> equip(state, Equipment.valueOf(id.substringAfter(':')))
            id.startsWith("visit:") -> visit(state, id.substringAfter(':').toInt())
            id == "unequip" -> equip(state, null)
            id == "enter" -> enter(state)
            id == "cancel" -> cancel(state)
            id == "collect" -> collect(state)
            id == "wiring" -> if (state.visit != null) ok(state.copy(scene = ExpeditionScene.WIRING), "已完成的接线板只读展示。") else startWiring(state)
            id == "close" -> ok(state.copy(scene = ExpeditionScene.MAP, inspectionSite = null, menuIndex = 0), "继续探索。")
            id == "resume" -> resume(state)
            id == "return" -> returnBase(state)
            id == "hint" -> hint(state)
            else -> fail(state, "OPTION_UNAVAILABLE")
        }
    }

    private fun input(state: ExpeditionSnapshot, action: ExpeditionAction): Decision {
        val button = requireNotNull(action.button) { "BUTTON_REQUIRED" }
        val phase = requireNotNull(action.buttonPhase) { "BUTTON_PHASE_REQUIRED" }
        require(action.monotonicMillis >= 0) { "INVALID_MONOTONIC_TIME" }
        val hold = state.input.hold
        // A fresh down event resets the monotonic anchor after an actual device reboot.
        if (phase != ButtonPhase.DOWN && action.monotonicMillis < state.input.lastMonotonicMillis) return fail(state.copy(input = ButtonInputState()), "INPUT_CLOCK_RESET", "按键时钟已重置，请重新按下。")
        val clocked = state.copy(input = state.input.copy(lastMonotonicMillis = action.monotonicMillis))
        if (phase == ButtonPhase.DOWN) {
            if (hold != null && action.monotonicMillis >= hold.downAtMillis) return Decision(clocked)
            return Decision(clocked.copy(input = ButtonInputState(ButtonHold(button, action.monotonicMillis), action.monotonicMillis)))
        }
        if (hold == null || hold.button != button) return Decision(clocked)
        val duration = action.monotonicMillis - hold.downAtMillis
        if (!hold.longTriggered && duration >= content.longPressMillis) {
            val held = clocked.copy(input = clocked.input.copy(hold = if (phase == ButtonPhase.UP) null else hold.copy(longTriggered = true)))
            return key(held, button, true, action.actionId)
        }
        if (phase == ButtonPhase.UP) {
            val released = clocked.copy(input = clocked.input.copy(hold = null))
            return if (hold.longTriggered) Decision(released) else key(released, button, false, action.actionId)
        }
        return Decision(clocked)
    }
    private fun key(state: ExpeditionSnapshot, button: GameButton, long: Boolean, actionId: String): Decision {
        if (state.scene == ExpeditionScene.TUTORIAL) return tutorialKey(state, button, long)
        if (long) {
            if (button == GameButton.K2 && state.scene in setOf(ExpeditionScene.MAP, ExpeditionScene.WIRING)) return pause(state)
            if (button == GameButton.K1) return when (state.scene) {
                ExpeditionScene.INSPECT, ExpeditionScene.WIRING -> ok(state.copy(scene = ExpeditionScene.MAP, inspectionSite = null), "继续探索。")
                ExpeditionScene.PAUSE -> resume(state)
                ExpeditionScene.ENDING -> returnBase(state)
                ExpeditionScene.BASE -> Decision(state.copy(baseMenu = BaseMenu.MAIN, menuIndex = 0))
                else -> Decision(state)
            }
            return Decision(state)
        }
        if (state.scene == ExpeditionScene.MAP) return when (button) {
            GameButton.K1 -> turn(state, -1)
            GameButton.K3 -> turn(state, 1)
            GameButton.K2 -> move(state)
        }
        if (state.scene == ExpeditionScene.WIRING) {
            if (state.visit != null) return ok(state, "只读接线展示；长按K1返回地图。")
            if (button == GameButton.K2) return rotate(state)
            val run = state.active ?: return fail(state, "NO_EXPEDITION")
            val wiring = run.wiring ?: return fail(state, "NO_WIRING")
            val selected = Math.floorMod(wiring.selectedIndex + if (button == GameButton.K1) -1 else 1, wiring.rotatableCells.size)
            return Decision(state.copy(active = run.copy(wiring = wiring.copy(selectedIndex = selected))))
        }
        val options = menuOptions(state)
        if (options.isEmpty()) return Decision(state)
        return if (button == GameButton.K2) activate(state, options[state.menuIndex.coerceIn(options.indices)], actionId)
        else Decision(state.copy(menuIndex = Math.floorMod(state.menuIndex + if (button == GameButton.K1) -1 else 1, options.size)))
    }
    private fun turn(state: ExpeditionSnapshot, delta: Int): Decision {
        val facing = state.visit?.facing ?: state.active?.facing ?: return fail(state, "NO_EXPEDITION")
        val direction = Direction.entries[Math.floorMod(facing.ordinal + delta, 4)]
        return Decision(if (state.visit != null) state.copy(visit = state.visit.copy(facing = direction)) else state.copy(active = state.active!!.copy(facing = direction)))
    }
    private fun step(point: GridPoint, direction: Direction) = when (direction) {
        Direction.NORTH -> point.copy(y = point.y - 1); Direction.EAST -> point.copy(x = point.x + 1)
        Direction.SOUTH -> point.copy(y = point.y + 1); Direction.WEST -> point.copy(x = point.x - 1)
    }
    fun passable(state: ExpeditionSnapshot, map: MapDefinition, point: GridPoint): Boolean {
        if (state.rulesVersion >= ExpeditionMigration.RULES && state.active?.kind != RunKind.LEGACY) return v4.passable(state, map, point)
        val equipment = if (state.visit != null) state.equipped else state.active?.lockedEquipment
        return when (map.tile(point)) { '#' -> false; 'M' -> "TRACKS" in state.milestones; 'D' -> equipment == Equipment.SEARCHLIGHT; else -> true }
    }
    private fun move(state: ExpeditionSnapshot): Decision {
        val map = currentMap(state) ?: return fail(state, "NO_EXPEDITION")
        val point = state.visit?.position ?: state.active?.position ?: return fail(state, "NO_EXPEDITION")
        val facing = state.visit?.facing ?: state.active!!.facing
        val destination = step(point, facing)
        if (!passable(state, map, destination)) return when (map.tile(destination)) {
            'M' -> fail(state, "TRACKS_REQUIRED", "需要防滑履带；河岸西侧可到达G取得组件。")
            'D' -> fail(state, "SEARCHLIGHT_REQUIRED", "需要探照灯；这是可选档案区域，可以离开继续主线。")
            else -> Decision(state.copy(message = "前方是障碍。"), "WALL_BLOCKED", false, listOf("BUMP"))
        }
        val tile = map.tile(destination)
        val inspect = state.rulesVersion < ExpeditionMigration.RULES && tile in "SGABCD"
        val moved = if (state.visit != null) state.copy(visit = state.visit.copy(position = destination)) else state.copy(active = state.active!!.copy(position = destination))
        return ok(moved.copy(scene = if (inspect) ExpeditionScene.INSPECT else ExpeditionScene.MAP, menuIndex = 0,
            inspectionSite = tile.toString().takeIf { inspect }, resumeScene = ExpeditionScene.MAP), if (inspect) "检查地点 $tile；关闭检查后可继续通过。" else "继续前进。", "MOVED")
    }
    fun signalDistance(state: ExpeditionSnapshot): Int? {
        val map = currentMap(state) ?: return null
        if (map.id != 4 || "ANTENNA" !in state.milestones) return null
        val start = state.visit?.position ?: state.active?.position ?: return null
        val target = map.find('G')
        val queue = ArrayDeque<Pair<GridPoint, Int>>()
        val seen = mutableSetOf(start)
        queue.add(start to 0)
        while (queue.isNotEmpty()) {
            val (point, distance) = queue.removeFirst()
            if (point == target) return distance
            Direction.entries.forEach { direction ->
                val neighbor = step(point, direction)
                if (neighbor !in seen && passable(state, map, neighbor)) { seen += neighbor; queue.add(neighbor to distance + 1) }
            }
        }
        return null
    }
    fun signal(state: ExpeditionSnapshot): String = signalDistance(state)?.let { if (it <= content.signalStrongDistance) "强" else if (it <= content.signalMediumDistance) "中" else "弱" } ?: "无可用信号"

    private fun connections(orientation: Int) = setOf(orientation % 4, (orientation + 1) % 4)
    /** Row-major cell indices (0..5); direction indices are north/east/south/west. */
    fun poweredCells(wiring: WiringState): Set<Int> {
        if (wiring.orientations.size != 6) return emptySet()
        val template = content.template(wiring.template)
        if (3 !in connections(wiring.orientations[template.inputCell])) return emptySet()
        val powered = mutableSetOf(template.inputCell)
        val queue = ArrayDeque<Int>(); queue.add(template.inputCell)
        while (queue.isNotEmpty()) {
            val cell = queue.removeFirst()
            val point = GridPoint(cell % 3, cell / 3)
            connections(wiring.orientations[cell]).forEach { direction ->
                val neighbor = step(point, Direction.entries[direction])
                if (neighbor.x in 0..2 && neighbor.y in 0..1) {
                    val adjacent = neighbor.y * 3 + neighbor.x
                    if ((direction + 2) % 4 in connections(wiring.orientations[adjacent]) && powered.add(adjacent)) queue.add(adjacent)
                }
            }
        }
        return powered
    }
    fun connected(wiring: WiringState): Boolean {
        val template = content.template(wiring.template)
        return template.outputCell in poweredCells(wiring) && 1 in connections(wiring.orientations[template.outputCell])
    }
    private fun rotateWire(wiring: WiringState): WiringState {
        val cell = wiring.rotatableCells[wiring.selectedIndex]
        return wiring.copy(orientations = wiring.orientations.mapIndexed { index, value -> if (index == cell) (value + 1) % 4 else value }, highlightedCell = null)
    }
    private fun hint(state: ExpeditionSnapshot): Decision {
        val run = state.active ?: return fail(state, "NO_WIRING")
        val wiring = run.wiring ?: return fail(state, "NO_WIRING")
        if (wiring.completed) return ok(state, "电路已经接通。")
        val template = content.template(wiring.template)
        val broken = template.pathCells.firstOrNull { it !in poweredCells(wiring) } ?: template.outputCell
        val highlight = wiring.rotatableCells.firstOrNull { wiring.orientations[it] != template.solution[it] }
        val next = wiring.copy(hintLevel = wiring.hintLevel + 1, highlightedCell = highlight.takeIf { wiring.hintLevel >= 1 })
        return ok(state.copy(active = run.copy(wiring = next)), if (wiring.hintLevel == 0) "断路靠近第${broken + 1}格；再次查看提示可高亮一个需要调整的零件。" else "已高亮一个需要调整的零件，不会自动旋转。")
    }
    private fun tutorialKey(state: ExpeditionSnapshot, button: GameButton, long: Boolean): Decision {
        if (long) return if (button == GameButton.K1) apply(state, ExpeditionAction("tutorial-exit", 0, state.worldId, kind = ExpeditionActionKind.SKIP_TUTORIAL)) else Decision(state)
        val tutorial = state.tutorial
        if (tutorial.wiring != null) {
            if (button == GameButton.K2) return tutorialRotate(state)
            val wiring = tutorial.wiring
            return Decision(state.copy(tutorial = tutorial.copy(wiring = wiring.copy(selectedIndex = Math.floorMod(wiring.selectedIndex + if (button == GameButton.K1) -1 else 1, wiring.rotatableCells.size)))))
        }
        if (button != GameButton.K2) return Decision(state.copy(tutorial = tutorial.copy(facing = Direction.entries[Math.floorMod(tutorial.facing.ordinal + if (button == GameButton.K1) -1 else 1, 4)])))
        if (tutorial.step == 1) return ok(state.copy(tutorial = tutorial.copy(step = 2, wiring = content.initialWiring(1))), "教学接线：K1/K3选择零件，K2顺时针旋转；长按K1随时退出。")
        val point = step(tutorial.position, tutorial.facing)
        val map = currentMap(state)!!
        if (map.tile(point) == '#') return ok(state, "前方是障碍，先转向再前进。")
        val inspect = map.tile(point) == 'G'
        return ok(state.copy(tutorial = tutorial.copy(position = point, step = if (inspect) 1 else 0)), if (inspect) "已检查教学零件，按K2试着连接电路。不领取真实物资。" else "走向G练习检查；长按K1可以跳过。")
    }
    private fun tutorialRotate(state: ExpeditionSnapshot): Decision {
        val wiring = state.tutorial.wiring ?: return fail(state, "NO_WIRING")
        val rotated = rotateWire(wiring)
        val solved = connected(rotated)
        return if (solved) ok(state.copy(scene = ExpeditionScene.BASE, baseMenu = BaseMenu.MAIN, menuIndex = 0, tutorial = state.tutorial.copy(wiring = rotated.copy(completed = true), completed = true)),
            "教学完成，没有增加物资或远征次数。现在选择第一段远征，再开始专注。", "TUTORIAL_COMPLETE")
        else ok(state.copy(tutorial = state.tutorial.copy(wiring = rotated)), "相邻接口匹配时才会通电。", "WIRE_ROTATED")
    }
}
