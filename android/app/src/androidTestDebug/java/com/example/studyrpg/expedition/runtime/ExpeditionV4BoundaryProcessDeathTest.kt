package com.example.studyrpg.expedition.runtime

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.SessionEndReason
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Execute each phase with two separate instrumentation processes. Never reads or changes a user profile.
 * Args: expeditionV4ProcessDeathId=UUID, expeditionV4FaultPhase=focus|claim|settle.
 * Synthetic setup is explicitly recorded; these tests prove recovery, not normal-clock learning. */
@RunWith(AndroidJUnit4::class)
class ExpeditionV4BoundaryProcessDeathTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun parameters(): Pair<String, String> {
        val args = InstrumentationRegistry.getArguments()
        val supplied = args.getString("expeditionV4ProcessDeathId")
        val phase = args.getString("expeditionV4FaultPhase")
        assumeTrue("Explicit isolated UUID and phase required", !supplied.isNullOrBlank() && phase in setOf("focus", "claim", "settle"))
        val id = UUID.fromString(requireNotNull(supplied)).toString()
        require(id == supplied.lowercase())
        return id to requireNotNull(phase)
    }
    private fun directory(id: String, phase: String) = File(context.filesDir, "qa-v4-boundary-$phase-$id").canonicalFile.also {
        check(it.parentFile == context.filesDir.canonicalFile)
    }
    private fun content() = context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }
    private fun save(file: File, raw: String) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        FileOutputStream(file).use { it.write(raw.toByteArray(Charsets.UTF_8)); it.flush(); it.fd.sync() }
    }
    private fun report(id: String, phase: String, directory: File, name: String, raw: String) {
        save(File(directory, "$name.json"), raw)
        save(File(context.getExternalFilesDir(null), "qa/v4-boundary-$phase-$id-$name.json"), raw)
    }
    private fun command(device: ExpeditionDevice, kind: ExpeditionActionKind, direction: DeviceInput? = null,
        target: String? = null, region: Int? = null): ExpeditionAction {
        val state = device.state.snapshot
        return ExpeditionAction(UUID.randomUUID().toString(), state.lastActionSeq + 1, state.worldId, state.worldEpoch,
            kind, expeditionId = region, deviceInput = direction, targetId = target)
    }
    private fun send(device: ExpeditionDevice, kind: ExpeditionActionKind, direction: DeviceInput? = null,
        target: String? = null, region: Int? = null): ExpeditionAction {
        val action = command(device, kind, direction, target, region)
        val result = device.applyHardwareAction(action)
        check(result.result.accepted) { "Fixture action $kind failed: ${result.result.code} ${result.result.message}" }
        return action
    }
    private fun prepareAtFirstCrate(device: ExpeditionDevice, clock: ManualExpeditionClock) {
        send(device, ExpeditionActionKind.SKIP_TUTORIAL)
        device.start(1261); clock.advance(1_261_000); device.poll(); device.idle()
        send(device, ExpeditionActionKind.OPEN_REGION, region = 1)
        val map = requireNotNull(device.reducer.currentMap(device.state.snapshot))
        val origin = device.state.snapshot.active!!.position
        val target = map.find('A')
        val queue = ArrayDeque<GridPoint>(); queue.add(origin)
        val parent = mutableMapOf<GridPoint, GridPoint?>(); parent[origin] = null
        while (queue.isNotEmpty() && target !in parent) {
            val point = queue.removeFirst()
            listOf(GridPoint(point.x, point.y - 1), GridPoint(point.x + 1, point.y), GridPoint(point.x, point.y + 1), GridPoint(point.x - 1, point.y)).forEach { next ->
                if (next !in parent && map.tile(next) !in setOf('#', 'l', 'g', 'M', 'D', 'w', 'X', 'Y')) {
                    parent[next] = point; queue.add(next)
                }
            }
        }
        check(target in parent) { "No legal fixture route to A" }
        val route = mutableListOf<GridPoint>(); var cursor = target
        while (cursor != origin) { route += cursor; cursor = requireNotNull(parent[cursor]) }
        route.asReversed().forEach { next ->
            val at = device.state.snapshot.active!!.position
            val input = when { next.x > at.x -> DeviceInput.RIGHT; next.x < at.x -> DeviceInput.LEFT; next.y > at.y -> DeviceInput.DOWN; else -> DeviceInput.UP }
            send(device, ExpeditionActionKind.DEVICE_INPUT, input)
            check(device.state.snapshot.active!!.position == next)
        }
        send(device, ExpeditionActionKind.DEVICE_INPUT, DeviceInput.INTERACT, target = "A")
        check(device.state.snapshot.scene == ExpeditionScene.INSPECT && device.state.snapshot.inspectionSite == "A")
    }

    @Test fun prepareBoundaryThenKillOwnProcess() {
        val (id, phase) = parameters(); val directory = directory(id, phase)
        check(!directory.exists() && directory.mkdirs()) { "Use a new UUID; prior evidence is retained" }
        try {
            val clock = ManualExpeditionClock()
            val device = ExpeditionDevice(content(), AtomicExpeditionStore(File(directory, "device")), clock, "expedition-simulator", "qa-$id")
            var action: ExpeditionAction? = null
            when (phase) {
                "focus" -> {
                    device.start(600); clock.advance(60_000); device.poll()
                    assertEquals(60L, device.durableState().session!!.committedEffectiveSeconds)
                    clock.advance(29_000); device.poll()
                    assertEquals(89L, device.state.session!!.effectiveSeconds)
                    assertEquals(60L, device.durableState().session!!.effectiveSeconds)
                }
                "claim" -> {
                    prepareAtFirstCrate(device, clock)
                    save(File(directory, "before.json"), device.exportBackup())
                    action = send(device, ExpeditionActionKind.COLLECT)
                    assertEquals(Materials(alloy = 2), device.state.snapshot.active!!.cargo)
                    assertTrue("region:1:A" in device.state.snapshot.permanentClaims)
                }
                "settle" -> {
                    prepareAtFirstCrate(device, clock); send(device, ExpeditionActionKind.COLLECT)
                    save(File(directory, "before.json"), device.exportBackup())
                    action = send(device, ExpeditionActionKind.END_COMMISSION)
                    assertNull(device.state.snapshot.active)
                    assertEquals(Materials(alloy = 2), device.state.snapshot.inventory)
                }
            }
            val expected = device.exportBackup()
            save(File(directory, "expected.json"), expected)
            action?.let { save(File(directory, "action.json"), expeditionJson.encodeToString(it)) }
            report(id, phase, directory, "armed", buildJsonObject {
                put("status", "armed"); put("oldPid", Process.myPid()); put("phase", phase); put("runId", id)
                put("expectedSha", expeditionSha(expected.toByteArray(Charsets.UTF_8)))
                put("normalClockEvidence", false); put("syntheticStudySeconds", if (phase == "focus") 89 else 1261)
                put("persistedStudySeconds", if (phase == "focus") 60 else 1261)
                put("actionId", action?.actionId ?: "recover-focus")
            }.toString())
            Process.killProcess(Process.myPid())
            error("Own instrumentation process did not terminate")
        } catch (error: Throwable) {
            report(id, phase, directory, "failed", buildJsonObject { put("status", "failed"); put("error", error.toString()) }.toString())
            throw error
        }
    }

    @Test fun verifyBoundaryAfterFreshProcess() {
        val (id, phase) = parameters(); val directory = directory(id, phase)
        check(directory.isDirectory && !File(directory, "failed.json").exists()) { "A successful armed preparation is required" }
        val marker = expeditionJson.parseToJsonElement(File(directory, "armed.json").readText()).jsonObject
        val oldPid = marker.getValue("oldPid").jsonPrimitive.int
        assertNotEquals(oldPid, Process.myPid())
        val raw = File(directory, "expected.json").readText()
        assertEquals(marker.getValue("expectedSha").jsonPrimitive.content, expeditionSha(raw.toByteArray(Charsets.UTF_8)))
        val expected = expeditionJson.decodeFromString<ExpeditionDeviceState>(raw)
        // The fresh clock intentionally jumps a day; neither downtime nor the unsaved tail can become learning credit.
        val clock = ManualExpeditionClock(elapsed = 86_400_000, utc = 1_789_228_800_000)
        val device = ExpeditionDevice(content(), AtomicExpeditionStore(File(directory, "device")), clock, "expedition-simulator", "qa-$id")
        if (phase == "focus") {
            assertEquals(DeviceSessionPhase.RECOVERY, device.state.phase)
            assertEquals(60L, device.state.session!!.effectiveSeconds)
            assertEquals(expected.snapshot.v5!!.study, device.state.snapshot.v5!!.study)
            clock.advance(3_600_000); device.poll()
            assertEquals(120L, device.state.snapshot.v5!!.energy.balanceUnits)
            device.settleRecovery()
            assertEquals(SessionEndReason.POWER_LOSS, device.state.sessions.single().endReason)
            assertEquals(60L, device.state.sessions.single().effectiveSeconds)
            val settled = device.durableState()
            assertTrue(runCatching { device.settleRecovery() }.isFailure)
            device.reboot(); assertEquals(settled, device.durableState())
        } else {
            assertEquals(expected, device.durableState())
            val action = expeditionJson.decodeFromString<ExpeditionAction>(File(directory, "action.json").readText())
            val repeat = device.applyHardwareAction(action)
            assertTrue(repeat.result.accepted); assertTrue(repeat.effects.isEmpty())
            assertEquals(expected, device.durableState())
            val before = expeditionJson.decodeFromString<ExpeditionDeviceState>(File(directory, "before.json").readText())
            assertEquals(before.snapshot.v5!!.energy, device.state.snapshot.v5!!.energy)
            if (phase == "claim") {
                assertEquals(before.snapshot.inventory, device.state.snapshot.inventory)
                assertEquals(before.snapshot.active!!.cargo + Materials(alloy = 2), device.state.snapshot.active!!.cargo)
                assertTrue("region:1:A" in device.state.snapshot.permanentClaims)
            } else {
                assertNull(device.state.snapshot.active)
                assertEquals(before.snapshot.inventory + before.snapshot.active!!.cargo, device.state.snapshot.inventory)
                assertEquals(1, device.state.snapshot.history.count { it.runId == before.snapshot.active!!.runId })
            }
        }
        report(id, phase, directory, "verified", buildJsonObject {
            put("status", "passed"); put("phase", phase); put("oldPid", oldPid); put("newPid", Process.myPid())
            put("rulesVersion", device.state.snapshot.rulesVersion); put("normalClockEvidence", false)
            put("noDuplicateCreditOrReward", true); put("energyUnits", device.state.snapshot.v5!!.energy.balanceUnits)
            put("energyLedgerConserved", device.state.snapshot.v5!!.energy.totalCreditedUnits == device.state.snapshot.v5!!.energy.balanceUnits + device.state.snapshot.v5!!.energy.netSpentUnits)
        }.toString())
    }
}
