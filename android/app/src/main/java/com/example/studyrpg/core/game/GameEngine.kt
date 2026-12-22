package com.example.studyrpg.core.game

import com.example.studyrpg.core.model.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Pure device-side reference reducer. Production UI must only submit commands through a gateway. */
class GameEngine(val rules: GameRules, val catalog: GameCatalog) {
    private val plants = catalog.plants.associateBy { it.id }
    private val buildings = catalog.buildings.associateBy { it.id }
    private val items = catalog.items.associateBy { it.id }

    fun newWorld(worldId: String, deviceId: String, controllerId: String, environment: WorldEnvironment = WorldEnvironment.REAL) =
        WorldSnapshot(worldId, deviceId, controllerId, environment = environment,
            rulesVersion = rules.rulesVersion, contentVersion = catalog.contentVersion, timezone = rules.defaultTimezone)

    fun applySession(original: WorldSnapshot, update: SessionUpdate): WorldTransition {
        val input = update.session.copy(segments = normalizedSegments(update.session))
        require(input.worldId == original.worldId && input.deviceId == original.deviceId) { "WORLD_IDENTITY_MISMATCH" }
        require(input.rulesVersion == rules.rulesVersion && original.rulesVersion == rules.rulesVersion) { "RULES_MISMATCH" }
        if (update.eventSeq <= original.lastEventSeq) return WorldTransition(original, null)
        require(update.eventSeq == original.lastEventSeq + 1) { "LOG_GAP" }
        val previous = original.sessions.find { it.sessionId == input.sessionId }
        if (previous?.settled == true) return WorldTransition(original, null)
        require(input.effectiveSeconds >= (previous?.committedEffectiveSeconds ?: 0)) { "NON_MONOTONIC_SESSION" }
        require(input.effectiveSeconds in 0..input.plannedSeconds && input.plannedSeconds in rules.minimumSessionSeconds..rules.maximumSessionSeconds) { "INVALID_DURATION" }
        require(input.segments.sumOf { it.effectiveSeconds } == input.effectiveSeconds) { "INVALID_SEGMENTS" }
        require(input.segments.all { it.effectiveSeconds >= 0 }) { "INVALID_SEGMENTS" }
        if (previous != null) require(previous.copy(effectiveSeconds = input.effectiveSeconds, committedEffectiveSeconds = input.committedEffectiveSeconds,
                lockFlowEligible = input.lockFlowEligible, endReason = input.endReason, segments = input.segments,
                baseStardust = input.baseStardust, lockBonusStardust = input.lockBonusStardust, settled = input.settled) == input) { "SESSION_SNAPSHOT_CHANGED" }
        if (previous != null) {
            require(previous.lockFlowEligible || !input.lockFlowEligible) { "LOCK_ELIGIBILITY_CANNOT_RECOVER" }
            require(input.segments.size >= previous.segments.size) { "COMMITTED_SEGMENT_CHANGED" }
            previous.segments.forEachIndexed { index, old ->
                val next = input.segments[index]
                require(old.segmentId == next.segmentId && old.sequence == next.sequence && old.startedAtUtc == next.startedAtUtc && old.monotonicStartMillis == next.monotonicStartMillis &&
                    next.effectiveSeconds >= old.effectiveSeconds && (index == previous.segments.lastIndex || next.effectiveSeconds == old.effectiveSeconds)) { "COMMITTED_SEGMENT_CHANGED" }
            }
        }
        require(!update.final || input.endReason != null) { "FINAL_REASON_REQUIRED" }
        val committed = previous?.committedEffectiveSeconds ?: 0L
        val delta = input.effectiveSeconds - committed
        val baseTotal = original.baseRemainderSeconds + delta
        val baseAward = baseTotal / rules.baseSecondsPerStardust
        var world = original.copy(baseRemainderSeconds = baseTotal % rules.baseSecondsPerStardust, stardust = original.stardust + baseAward)
        // Segment dates are device-frozen; the reducer splits UTC intervals at the world's midnight.
        var skipped = committed
        input.segments.forEach { segment ->
            val consumed = minOf(skipped, segment.effectiveSeconds)
            skipped -= consumed
            val seconds = segment.effectiveSeconds - consumed
            if (seconds > 0) {
                val start = segment.startedAtUtc?.plus(consumed * 1000)
                splitDates(start, seconds, input.timezone, input.clockQuality).forEach { (date, amount) ->
                    world = if (date == null) world.copy(unknownDateSeconds = world.unknownDateSeconds + amount)
                    else world.copy(dailyEffectiveSeconds = world.dailyEffectiveSeconds + (date to ((world.dailyEffectiveSeconds[date] ?: 0) + amount)))
                    world = advanceGrowth(world, amount, update.eventId)
                }
            }
        }
        val qualifies = update.final && input.endReason == SessionEndReason.TARGET_REACHED && input.effectiveSeconds == input.plannedSeconds && input.lockMode == LockMode.LOCKBOX && input.lockFlowEligible
        val lockTotal = original.lockRemainderSeconds + if (qualifies) input.effectiveSeconds else 0
        val bonus = if (qualifies) lockTotal / rules.lockSecondsPerStardust else 0
        world = world.copy(stardust = world.stardust + bonus,
            lockRemainderSeconds = if (qualifies) lockTotal % rules.lockSecondsPerStardust else original.lockRemainderSeconds)
        val session = input.copy(committedEffectiveSeconds = input.effectiveSeconds,
            baseStardust = (previous?.baseStardust ?: 0) + baseAward,
            lockBonusStardust = bonus, settled = update.final)
        world = world.copy(sessions = original.sessions.filterNot { it.sessionId == input.sessionId } + session)
        world = milestones(world, update.eventId).copy(revision = original.revision + 1, lastEventSeq = update.eventSeq)
        val event = DeviceEvent(update.eventId, update.eventSeq, world.worldId, world.worldEpoch, world.revision,
            if (update.final) "SESSION_SETTLED" else "SESSION_CHECKPOINT", input.sessionId, update.occurredAt,
            input.clockQuality, rules.rulesVersion, buildJsonObject {
                put("session", GameContent.json.encodeToJsonElement(session)); put("baseDelta", baseAward); put("lockBonusDelta", bonus)
                put("materialDelta", world.materials - original.materials)
                put("harvestDelta", world.harvestCount - original.harvestCount)
                put("buildDelta", world.buildCount - original.buildCount); put("craftDelta", world.craftCount - original.craftCount)
            })
        return WorldTransition(world, event)
    }

    private fun splitDates(start: Long?, seconds: Long, timezone: String, quality: ClockQuality): List<Pair<String?, Long>> {
        if (start == null || quality == ClockQuality.UNKNOWN) return listOf(null to seconds)
        var current = start
        var remaining = seconds
        val result = mutableListOf<Pair<String?, Long>>()
        val zone = ZoneId.of(timezone)
        while (remaining > 0) {
            val local = Instant.ofEpochMilli(current).atZone(zone)
            val midnight = local.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val part = minOf(remaining, ((midnight - current) / 1000).coerceAtLeast(1))
            result += local.toLocalDate().toString() to part
            current += part * 1000
            remaining -= part
        }
        return result
    }

    /** Persist actual day fragments, so Room and journal never attribute a whole interval to its start date. */
    private fun normalizedSegments(session: FocusSession): List<FocusSegment> {
        val result = mutableListOf<FocusSegment>()
        session.segments.forEach { source ->
            require(source.effectiveSeconds >= 0) { "INVALID_SEGMENTS" }
            if (source.effectiveSeconds == 0L) {
                val date = source.startedAtUtc?.takeIf { session.clockQuality != ClockQuality.UNKNOWN }
                    ?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of(session.timezone)).toLocalDate().toString() }
                result += source.copy(sequence = result.size, endedAtUtc = source.startedAtUtc, localDate = date)
            } else {
                var consumed = 0L
                splitDates(source.startedAtUtc, source.effectiveSeconds, session.timezone, session.clockQuality).forEachIndexed { index, (date, seconds) ->
                    val start = source.startedAtUtc?.plus(consumed * 1000)
                    result += source.copy(segmentId = if (index == 0) source.segmentId else stableId("${session.worldId}:${session.sessionId}:${source.segmentId}:$start"),
                        sequence = result.size, effectiveSeconds = seconds, startedAtUtc = start, endedAtUtc = start?.plus(seconds * 1000),
                        localDate = date, monotonicStartMillis = source.monotonicStartMillis + consumed * 1000)
                    consumed += seconds
                }
            }
        }
        return result
    }

    private fun advanceGrowth(initial: WorldSnapshot, seconds: Long, eventId: String): WorldSnapshot {
        var world = initial
        var remaining = seconds
        while (remaining > 0) {
            val boundary = (world.plants.mapNotNull { plot -> plants[plot.plantId]?.let { it.cycleSeconds - plot.progressSeconds } } +
                listOfNotNull(world.build?.let { buildings[it.targetId]?.durationSeconds?.minus(it.progressSeconds) },
                    world.craft?.let { items[it.targetId]?.durationSeconds?.minus(it.progressSeconds) }) +
                (rules.partnerStageSeconds + items.values.filter { it.acquisition == "MILESTONE" }.map { it.requiredSeconds })
                    .filter { it > world.totalEffectiveSeconds }.map { it - world.totalEffectiveSeconds }).minOrNull() ?: remaining
            val step = minOf(remaining, boundary.coerceAtLeast(1))
            world = world.copy(totalEffectiveSeconds = world.totalEffectiveSeconds + step,
                plants = world.plants.map { plot -> if (plants.containsKey(plot.plantId)) plot.copy(progressSeconds = plot.progressSeconds + step) else plot },
                build = world.build?.let { it.copy(progressSeconds = it.progressSeconds + step) },
                craft = world.craft?.let { it.copy(progressSeconds = it.progressSeconds + step) })
            // At the same instant: old plots harvest, building completes, craft completes, new plots open.
            var harvestedMaterials = 0L
            var harvestedCount = 0L
            var collection = world.collection
            val harvestedPlots = world.plants.map { plot ->
                val plant = plants[plot.plantId]
                if (plant != null && plot.progressSeconds >= plant.cycleSeconds) {
                    harvestedMaterials += plant.materials
                    harvestedCount++
                    collection = collection + plant.id
                    plot.copy(plantId = plot.nextPlantId ?: plot.plantId, nextPlantId = null, progressSeconds = 0, harvests = plot.harvests + 1)
                } else plot
            }
            world = world.copy(plants = harvestedPlots, materials = world.materials + harvestedMaterials,
                harvestCount = world.harvestCount + harvestedCount, collection = collection)
            var openedSlots = world.plants.size
            world.build?.let { project -> buildings[project.targetId]?.let { building ->
                if (project.progressSeconds >= building.durationSeconds) {
                    world = world.copy(buildings = world.buildings + (building.buildingId to building.level), build = null, buildCount = world.buildCount + 1)
                    openedSlots = maxOf(openedSlots, building.plantSlots)
                }
            } }
            world.craft?.let { project -> items[project.targetId]?.let { item ->
                if (project.progressSeconds >= item.durationSeconds) {
                    world = addInventory(world, item.id, eventId, "craft:${world.craftCount + 1}").copy(craft = null, craftCount = world.craftCount + 1)
                }
            } }
            if (openedSlots > world.plants.size) world = world.copy(plants = world.plants + (world.plants.size until openedSlots).map { PlantPlot("plot-${it + 1}") })
            world = milestones(world, eventId)
            remaining -= step
        }
        return world
    }

    fun executeCommand(original: WorldSnapshot, command: WorldCommand, busy: Boolean = false, clockQuality: ClockQuality? = null): CommandExecution {
        fun rejected(code: String, message: String = "") = CommandExecution(original, CommandResult(command.commandSeq, CommandStatus.REJECTED, code, original.revision, original.lastEventSeq, message))
        if (command.controllerId != original.controllerId || command.worldId != original.worldId || command.worldEpoch != original.worldEpoch) return rejected("UNPAIRED")
        val digest = digest(command)
        if (command.commandSeq <= original.commandHighWater) {
            val receipt = original.commandReceipts.find { it.commandSeq == command.commandSeq } ?: return rejected("RESULT_EXPIRED")
            if (receipt.payloadDigest != digest) return rejected("SEQ_PAYLOAD_MISMATCH")
            return CommandExecution(original, receipt.result.copy(status = if (receipt.result.status == CommandStatus.APPLIED) CommandStatus.DUPLICATE else receipt.result.status))
        }
        if (command.commandSeq != original.commandHighWater + 1) return rejected("COMMAND_SEQ_GAP")
        val eventId = stableId("${original.worldId}:${original.worldEpoch}:command:${command.controllerId}:${command.commandSeq}")
        val (candidate, code) = when {
            command.rulesVersion != rules.rulesVersion || original.rulesVersion != rules.rulesVersion -> original to "RULES_MISMATCH"
            busy -> original to "BUSY_SESSION"
            command.expectedRevision != original.revision -> original to "STALE_REVISION"
            else -> applyCommand(original, command, eventId, clockQuality)
        }
        val applied = code == "OK"
        var world = if (applied) milestones(candidate, eventId).copy(revision = original.revision + 1, lastEventSeq = original.lastEventSeq + 1) else original
        val result = CommandResult(command.commandSeq, if (applied) CommandStatus.APPLIED else CommandStatus.REJECTED, code, world.revision, world.lastEventSeq)
        val event = if (applied) DeviceEvent(eventId, world.lastEventSeq, world.worldId, world.worldEpoch, world.revision, "WORLD_COMMAND_APPLIED", rulesVersion = rules.rulesVersion,
            payload = buildJsonObject { put("commandId", command.commandId); put("kind", command.kind.name); put("result", GameContent.json.encodeToJsonElement(result)) }) else null
        world = world.copy(commandHighWater = command.commandSeq,
            commandReceipts = (original.commandReceipts + CommandReceipt(command.commandSeq, command.commandId, digest, result)).takeLast(rules.retainedCommandResults))
        return CommandExecution(world, result, event)
    }

    /** Consume the original sequence with a terminal receipt; never rewrite or execute its intent. */
    fun abandonCommand(original: WorldSnapshot, command: WorldCommand): CommandExecution {
        fun rejected(code: String) = CommandExecution(original, CommandResult(command.commandSeq, CommandStatus.REJECTED, code, original.revision, original.lastEventSeq))
        if (command.controllerId != original.controllerId || command.worldId != original.worldId || command.worldEpoch != original.worldEpoch) return rejected("UNPAIRED")
        val digest = digest(command)
        if (command.commandSeq <= original.commandHighWater) {
            val receipt = original.commandReceipts.find { it.commandSeq == command.commandSeq } ?: return rejected("RESULT_EXPIRED")
            if (receipt.commandId != command.commandId || receipt.payloadDigest != digest) return rejected("SEQ_PAYLOAD_MISMATCH")
            // An accepted purchase remains accepted. Abandoning cannot undo its result or charge again.
            return CommandExecution(original, receipt.result)
        }
        if (command.commandSeq != original.commandHighWater + 1) return rejected("COMMAND_SEQ_GAP")
        // No gameplay rule, revision, clock or session-state precondition applies to discarding intent.
        val result = CommandResult(command.commandSeq, CommandStatus.REJECTED, "USER_CANCELLED", original.revision, original.lastEventSeq)
        val world = original.copy(commandHighWater = command.commandSeq,
            commandReceipts = (original.commandReceipts + CommandReceipt(command.commandSeq, command.commandId, digest, result)).takeLast(rules.retainedCommandResults))
        return CommandExecution(world, result)
    }

    fun commandStatus(world: WorldSnapshot, controllerId: String, sequence: Long): CommandResult = when {
        controllerId != world.controllerId -> CommandResult(sequence, CommandStatus.REJECTED, "UNPAIRED", world.revision, world.lastEventSeq)
        sequence > world.commandHighWater -> CommandResult(sequence, CommandStatus.REJECTED, "COMMAND_NOT_FOUND", world.revision, world.lastEventSeq)
        else -> world.commandReceipts.find { it.commandSeq == sequence }?.result ?: CommandResult(sequence, CommandStatus.REJECTED, "RESULT_EXPIRED", world.revision, world.lastEventSeq)
    }

    private fun applyCommand(world: WorldSnapshot, command: WorldCommand, eventId: String, clockQuality: ClockQuality?): Pair<WorldSnapshot, String> {
        fun fail(code: String) = world to code
        fun canPay(dust: Long, material: Long) = world.stardust >= dust && world.materials >= material
        fun pay(dust: Long, material: Long) = world.copy(stardust = world.stardust - dust, materials = world.materials - material)
        return when (command.kind) {
            WorldCommandKind.START_BUILD -> {
                val target = buildings[command.targetId] ?: return fail("UNKNOWN_ASSET")
                if (world.build != null) return fail("PROJECT_BUSY")
                if (world.totalEffectiveSeconds < target.requiredSeconds || !hasBuilding(world, target.prerequisite) || (world.buildings[target.buildingId] ?: 0) != target.level - 1) return fail("TARGET_LOCKED")
                if (!canPay(target.stardust, target.materials)) return fail("INSUFFICIENT_RESOURCE")
                pay(target.stardust, target.materials).copy(build = ActiveProject(target.id)) to "OK"
            }
            WorldCommandKind.SET_NEXT_PLANT -> {
                val plant = plants[command.targetId] ?: return fail("UNKNOWN_ASSET")
                if (world.totalEffectiveSeconds < plant.requiredSeconds) return fail("TARGET_LOCKED")
                if (world.plants.none { it.plotId == command.plotId }) return fail("INVALID_PLOT")
                world.copy(plants = world.plants.map { if (it.plotId == command.plotId) it.copy(nextPlantId = plant.id) else it }) to "OK"
            }
            WorldCommandKind.START_CRAFT, WorldCommandKind.BUY_DECOR -> {
                val item = items[command.targetId] ?: return fail("UNKNOWN_ASSET")
                val craft = command.kind == WorldCommandKind.START_CRAFT
                if (item.acquisition != if (craft) "CRAFT" else "BUY") return fail("INVALID_TARGET")
                if (craft && world.craft != null) return fail("PROJECT_BUSY")
                if (!hasBuilding(world, item.prerequisite) || world.totalEffectiveSeconds < item.requiredSeconds) return fail("TARGET_LOCKED")
                if (item.unique && world.inventory.any { it.itemId == item.id }) return fail("ALREADY_OWNED")
                if (!canPay(item.stardust, item.materials)) return fail("INSUFFICIENT_RESOURCE")
                val paid = pay(item.stardust, item.materials)
                (if (craft) paid.copy(craft = ActiveProject(item.id)) else addInventory(paid, item.id, eventId, "purchase:${command.commandSeq}")) to "OK"
            }
            WorldCommandKind.APPLY_LAYOUT -> {
                if (!validLayout(world, command.placements)) return fail("INVALID_PLACEMENT")
                world.copy(placements = command.placements.toList(), layoutVersion = world.layoutVersion + 1) to "OK"
            }
            WorldCommandKind.EQUIP_PARTNER -> {
                if (command.targetId != null && (items[command.targetId]?.outfit != true || world.inventory.none { it.itemId == command.targetId })) return fail("NOT_OWNED")
                world.copy(partnerOutfit = command.targetId) to "OK"
            }
            WorldCommandKind.RENAME_PARTNER -> {
                val name = command.partnerName?.trim().orEmpty()
                if (name.codePointCount(0, name.length) !in 1..20) return fail("INVALID_NAME")
                world.copy(partnerName = name) to "OK"
            }
            WorldCommandKind.CLAIM_TASK_COMPLETION -> {
                val occurrence = command.occurrenceId ?: return fail("INVALID_TASK")
                if (!command.isLeaf || command.completionVersion < 1) return fail("INVALID_TASK")
                if (world.completionAwards.any { it.occurrenceId == occurrence }) return fail("ALREADY_AWARDED")
                if (occurrence in world.completedOccurrences) return fail("COMPLETION_ALREADY_PROCESSED")
                val study = world.sessions.filter { it.occurrenceId == occurrence }
                if (study.sumOf { it.committedEffectiveSeconds } < rules.taskMinimumSeconds) return world.copy(completedOccurrences = world.completedOccurrences + occurrence) to "OK"
                // The App owns completion declarations. Its frozen source date survives delayed sync;
                // fall back to the device's recorded study date, never the arrival date.
                val last = study.lastOrNull { it.clockQuality != ClockQuality.UNKNOWN && it.segments.lastOrNull()?.startedAtUtc != null }
                if (clockQuality == ClockQuality.UNKNOWN || (clockQuality == null && last == null)) return fail("CLOCK_UNCERTAIN")
                val date = if (command.sourceDate != null) runCatching { LocalDate.parse(command.sourceDate).toString() }.getOrNull() ?: return fail("INVALID_DATE")
                    else {
                        if (last == null) return fail("CLOCK_UNCERTAIN")
                        val segment = last.segments.last()
                        Instant.ofEpochMilli(segment.startedAtUtc!! + maxOf(0, segment.effectiveSeconds - 1) * 1000).atZone(ZoneId.of(last.timezone)).toLocalDate().toString()
                    }
                val completed = world.copy(completedOccurrences = world.completedOccurrences + occurrence)
                if (world.completionAwards.count { it.sourceDate == date } >= rules.taskDailyAwardLimit) return completed to "OK"
                completed.copy(stardust = world.stardust + rules.taskAwardStardust,
                    completionAwards = world.completionAwards + CompletionAward(occurrence, command.completionVersion, date, eventId)) to "OK"
            }
        }
    }

    fun validLayout(world: WorldSnapshot, layout: List<Placement>): Boolean {
        if (layout.map { it.instanceId }.distinct().size != layout.size) return false
        val occupied = mutableSetOf<Pair<Int, Int>>()
        for (placement in layout) {
            val inventory = world.inventory.find { it.instanceId == placement.instanceId } ?: return false
            val item = items[inventory.itemId] ?: return false
            if (item.outfit || placement.rotation !in listOf(0, 90, 180, 270)) return false
            val width = if (placement.rotation % 180 == 0) item.width else item.height
            val height = if (placement.rotation % 180 == 0) item.height else item.width
            if (placement.gridX < 0 || placement.gridY < 0 || placement.gridX + width > rules.gridColumns || placement.gridY + height > rules.gridRows) return false
            for (x in placement.gridX until placement.gridX + width) for (y in placement.gridY until placement.gridY + height) if (!occupied.add(x to y)) return false
        }
        return true
    }

    private fun hasBuilding(world: WorldSnapshot, id: String?): Boolean = id == null || buildings[id]?.let { (world.buildings[it.buildingId] ?: 0) >= it.level } == true
    private fun addInventory(world: WorldSnapshot, itemId: String, eventId: String, source: String): WorldSnapshot {
        if (items[itemId]?.unique == true && world.inventory.any { it.itemId == itemId }) return world
        return world.copy(inventory = world.inventory + InventoryItem(stableId("${world.worldId}:$itemId:$source"), itemId, eventId))
    }
    private fun milestones(initial: WorldSnapshot, eventId: String): WorldSnapshot {
        var world = initial.copy(partnerStage = rules.partnerStageSeconds.indexOfLast { initial.totalEffectiveSeconds >= it }.coerceAtLeast(0))
        items.values.filter { (it.acquisition == "MILESTONE" && world.totalEffectiveSeconds >= it.requiredSeconds) || (it.acquisition == "FIRST_CRAFT" && world.craftCount > 0) }
            .forEach { world = addInventory(world, it.id, eventId, "milestone") }
        world = world.copy(achievements = catalog.achievements.map { definition ->
            val previous = world.achievements.find { it.achievementId == definition.id }
            val progress = when (definition.metric) {
                "seconds" -> world.totalEffectiveSeconds; "tasks" -> world.completedOccurrences.size.toLong()
                "locks" -> world.sessions.count { it.settled && it.endReason == SessionEndReason.TARGET_REACHED && it.lockMode == LockMode.LOCKBOX && it.lockFlowEligible }.toLong()
                "harvests" -> world.harvestCount; "builds" -> world.buildCount; "crafts" -> world.craftCount; else -> 0
            }
            AchievementState(definition.id, progress, previous?.unlockedEventId ?: eventId.takeIf { progress >= definition.threshold })
        })
        return world
    }
    private fun digest(command: WorldCommand): String = MessageDigest.getInstance("SHA-256").digest(GameContent.json.encodeToString(command).toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun stableId(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).toString()
}
