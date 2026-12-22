package com.example.studyrpg.expedition.runtime

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

/** Opt-in two-process transaction test. It kills only its own isolated instrumentation process.
 * Run prepareDebitThenKillOwnProcess and verifyDebitAfterFreshProcess separately with the same UUID.
 * Synthetic study stays in this dedicated directory, never in either user profile or task database. */
@RunWith(AndroidJUnit4::class)
class ExpeditionV4TransactionProcessDeathTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun runId(): String {
        val value = InstrumentationRegistry.getArguments().getString("expeditionV4ProcessDeathId")
        assumeTrue("Explicit isolated fault-test UUID required", !value.isNullOrBlank())
        return UUID.fromString(requireNotNull(value)).toString().also { require(it == value.lowercase()) }
    }
    private fun directory(id: String) = File(context.filesDir, "qa-expedition-v4-debit-$id").canonicalFile.also {
        check(it.parentFile == context.filesDir.canonicalFile)
    }
    private fun content() = context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }
    private fun save(file: File, raw: String) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        FileOutputStream(file).use { it.write(raw.toByteArray(Charsets.UTF_8)); it.flush(); it.fd.sync() }
    }
    private fun report(id: String, directory: File, name: String, raw: String) {
        save(File(directory, "$name.json"), raw)
        save(File(context.getExternalFilesDir(null), "qa/v4-debit-$id-$name.json"), raw)
    }
    @Test fun prepareDebitThenKillOwnProcess() {
        val id = runId(); val directory = directory(id)
        check(!directory.exists() && directory.mkdirs()) { "Use a new UUID; prior evidence is retained" }
        try {
            val clock = ManualExpeditionClock()
            val device = ExpeditionDevice(content(), AtomicExpeditionStore(File(directory, "device")), clock, "expedition-simulator", "qa-$id")
            fun command(kind: ExpeditionActionKind): ExpeditionAction {
                val state = device.state.snapshot
                return ExpeditionAction("$id:${kind.name}", state.lastActionSeq + 1, state.worldId, state.worldEpoch, kind,
                    expeditionId = if (kind == ExpeditionActionKind.OPEN_REGION) 1 else null)
            }
            assertTrue(device.applyHardwareAction(command(ExpeditionActionKind.SKIP_TUTORIAL)).result.accepted)
            device.start(1261); clock.advance(1_261_000); device.poll(); device.idle()
            assertEquals(2522L, device.state.snapshot.v5!!.energy.balanceUnits)
            val action = command(ExpeditionActionKind.OPEN_REGION)
            val result = device.applyHardwareAction(action)
            assertTrue(result.result.accepted)
            val durable = device.durableState()
            assertEquals(122L, durable.snapshot.v5!!.energy.balanceUnits)
            assertEquals(2400L, durable.snapshot.v5!!.energy.netSpentUnits)
            assertTrue(1 in durable.snapshot.regionAccess)
            val expected = device.exportBackup()
            save(File(directory, "expected.json"), expected)
            save(File(directory, "action.json"), expeditionJson.encodeToString(action))
            report(id, directory, "armed", buildJsonObject {
                put("status", "armed"); put("oldPid", Process.myPid()); put("runId", id)
                put("sha256", expeditionSha(expected.toByteArray(Charsets.UTF_8)))
                put("actionId", action.actionId); put("syntheticStudySeconds", 1261)
                put("purpose", "V4 atomic region debit and permanent-access creation")
            }.toString())
            Process.killProcess(Process.myPid())
            error("Own instrumentation process did not terminate")
        } catch (error: Throwable) {
            report(id, directory, "failed", buildJsonObject { put("status", "failed"); put("error", error.toString()) }.toString())
            throw error
        }
    }
    @Test fun verifyDebitAfterFreshProcess() {
        val id = runId(); val directory = directory(id)
        check(directory.isDirectory && !File(directory, "failed.json").exists()) { "Valid armed preparation is required" }
        val marker = expeditionJson.parseToJsonElement(File(directory, "armed.json").readText()).jsonObject
        val oldPid = marker.getValue("oldPid").jsonPrimitive.int
        assertNotEquals(oldPid, Process.myPid())
        val raw = File(directory, "expected.json").readText()
        assertEquals(marker.getValue("sha256").jsonPrimitive.content, expeditionSha(raw.toByteArray(Charsets.UTF_8)))
        val expected = expeditionJson.decodeFromString<ExpeditionDeviceState>(raw)
        val device = ExpeditionDevice(content(), AtomicExpeditionStore(File(directory, "device")), ManualExpeditionClock(), "expedition-simulator", "qa-$id")
        assertEquals(expected, device.durableState())
        val action = expeditionJson.decodeFromString<ExpeditionAction>(File(directory, "action.json").readText())
        val retry = device.applyHardwareAction(action)
        assertTrue(retry.result.accepted); assertTrue(retry.effects.isEmpty())
        assertEquals(expected, device.durableState())
        assertEquals(122L, device.state.snapshot.v5!!.energy.balanceUnits)
        assertEquals(1, device.state.snapshot.regionAccess.size)
        report(id, directory, "verified", buildJsonObject {
            put("status", "passed"); put("oldPid", oldPid); put("newPid", Process.myPid())
            put("restoredStateMatches", true); put("repeatDidNotDebit", true); put("balanceSeconds", 61)
            put("rulesVersion", device.state.snapshot.rulesVersion); put("syntheticStudySeconds", 1261)
        }.toString())
    }
}
