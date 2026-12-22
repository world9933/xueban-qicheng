package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

val expeditionJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
fun expeditionSha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

@Serializable data class ExpeditionTask(val occurrenceId: String, val taskId: String, val title: String,
    val path: List<String> = emptyList(), val listName: String = "", val revision: Long = 0,
    val completionVersion: Long = 0, val scheduledDate: String? = null,
    val lockRequired: Boolean = false, val projectId: String? = null, val companionId: String? = null,
    val voyageGoalId: String? = null, val plannedMinutes: Int = 25)
@Serializable data class ExpeditionJournalEntry(val revision: Long, val actionId: String, val kind: String, val code: String)
@Serializable data class ExpeditionDeviceState(val snapshot: ExpeditionSnapshot,
    val phase: DeviceSessionPhase = DeviceSessionPhase.IDLE, val session: FocusSession? = null,
    val sessions: List<FocusSession> = emptyList(), val pausedMillis: Long = 0, val restMillis: Long = 0,
    val taskQueue: List<ExpeditionTask> = emptyList(), val queueRevision: Long = 0,
    val journal: List<ExpeditionJournalEntry> = emptyList(), val acknowledgedRevision: Long = 0,
    val restoreTransactionId: String? = null,
    val page: DevicePage = DevicePage.BASE, val selectedOccurrenceId: String? = null,
    val plannedSeconds: Long = 1500, val selectedLockMode: LockMode = LockMode.UNLOCKED,
    val sessionTask: ExpeditionTask? = null, val taskCompletions: List<TaskCompletionEvent> = emptyList(),
    val lowMotion: Boolean = false, val lastTaskRevision: Long = -1,
    val queueDate: String? = null, val queueSyncedAt: Long? = null,
    val proposalReceipts: List<BaseProposal> = emptyList(),
    val lockFlow: LockFlowState = LockFlowState(), val sensors: LockSensorSample = LockSensorSample(),
    val sensorCapabilities: LockSensorCapabilities = LockSensorCapabilities(),
    val lastQueueTransaction: QueueTransactionReceipt? = null,
    val constructionDemoOffsetMillis: Long = 0,
    val timedActions: List<ExpeditionAction> = emptyList(),
    val receipts: List<FocusVoyageReceipt> = emptyList())

/** Saved with the final checkpoint and REST phase; opening a receipt performs no reward operation. */
@Serializable data class FocusVoyageReceipt(
    val sessionId: String, val taskTitle: String, val endedAtUtc: Long,
    val effectiveSeconds: Long, val ordinarySeconds: Long, val verifiedLockSeconds: Long,
    val energyUnits: Long, val lockCrystals: Long, val endReason: SessionEndReason,
    val voyageGoalId: String? = null, val goalSeconds: Long = 0,
    val celestialIds: List<String> = emptyList(), val surveySeconds: Long = 0,
    val rewardRulesVersion: Int = 6)

interface ExpeditionStateStore {
    fun read(): ExpeditionDeviceState?
    fun write(state: ExpeditionDeviceState)
    fun archiveBeforeMigration(state: ExpeditionDeviceState) = Unit
}
class MemoryExpeditionStore : ExpeditionStateStore {
    var value: ExpeditionDeviceState? = null
    val migrationArchives = mutableListOf<ExpeditionDeviceState>()
    override fun archiveBeforeMigration(state: ExpeditionDeviceState) { if (state !in migrationArchives) migrationArchives += state }
    var failNextWrite: Boolean = false
    override fun read() = value
    override fun write(state: ExpeditionDeviceState) {
        if (failNextWrite) { failNextWrite = false; error("测试存储失败") }; value = state
    }
}

class UnsupportedExpeditionStoreVersion : IllegalStateException("探索存档版本不兼容，原文件保留；请使用支持该版本的应用")

/** Two fsynced generations. A bad committed slot is never silently rolled back to older economic state.
 * All instances in this process share a directory lock, including readers created for a single snapshot.
 * This is not a cross-process storage protocol. */
class AtomicExpeditionStore(private val directory: File) : ExpeditionStateStore {
    private companion object {
        val directoryLocks = ConcurrentHashMap<File, Any>()
    }
    private val directoryLock = directoryLocks.computeIfAbsent(directory.canonicalFile) { Any() }
    @Serializable private data class Record(val generation: Long, val sha256: String, val payload: String)
    private fun slot(index: Int) = File(directory, "expedition.slot$index.json")
    private fun record(file: File): Record {
        val record = expeditionJson.decodeFromString<Record>(file.readText(Charsets.UTF_8))
        require(record.generation > 0 && expeditionSha(record.payload.toByteArray(Charsets.UTF_8)) == record.sha256)
        return record
    }
    /** Inspect version primitives before decoding any enums from a checksum-valid future format. */
    private fun supportedPayload(record: Record) {
        val header = expeditionJson.parseToJsonElement(record.payload).jsonObject.getValue("snapshot").jsonObject
        fun number(name: String, fallback: Int) = header[name]?.jsonPrimitive?.intOrNull ?: fallback
        fun string(name: String, fallback: String) = header[name]?.jsonPrimitive?.content ?: fallback
        val versions = listOf(number("rulesVersion", 2), number("contentVersion", 1), number("snapshotSchemaVersion", 1), number("assetVersion", 2))
        if (versions !in listOf(listOf(2, 1, 1, 2), listOf(4, 2, 2, 4), listOf(5, 3, 3, 5), listOf(6, 4, 4, 6)) ||
            string("gameMode", "EXPEDITION") != "EXPEDITION" || string("protocolVersion", "1.1") != "1.1") {
            throw UnsupportedExpeditionStoreVersion()
        }
    }
    private fun records(allowDamaged: Boolean = false): List<Record> {
        var damaged = false
        val records = (0..1).mapNotNull { index ->
            val file = slot(index)
            if (!file.exists()) return@mapNotNull null
            val record = runCatching { record(file) }.getOrElse { damaged = true; return@mapNotNull null }
            // Never classify a checksum-valid unknown version as ordinary damage eligible for replacement.
            try { supportedPayload(record) } catch (error: UnsupportedExpeditionStoreVersion) { throw error }
            catch (_: Exception) { damaged = true; return@mapNotNull null }
            if (runCatching { expeditionJson.decodeFromString<ExpeditionDeviceState>(record.payload) }.isFailure) {
                damaged = true; null
            } else record
        }
        check(allowDamaged || !damaged) { "探索存档存在损坏的已提交版本，已保留原文件，请从完整备份恢复；不能退回旧成果" }
        return records
    }
    internal fun survivingStatesForRecovery(): List<ExpeditionDeviceState> = synchronized(directoryLock) {
        records(allowDamaged = true).map { expeditionJson.decodeFromString(it.payload) }
    }
    override fun read(): ExpeditionDeviceState? = synchronized(directoryLock) {
        val record = records().maxByOrNull { it.generation }
        check(record != null || (0..1).none { slot(it).exists() }) { "探索存档损坏，已保留原文件，请从完整备份恢复" }
        record?.let { expeditionJson.decodeFromString<ExpeditionDeviceState>(it.payload) }
    }
    override fun write(state: ExpeditionDeviceState) = synchronized(directoryLock) {
        check(directory.isDirectory || directory.mkdirs()) { "无法创建探索存档目录" }
        val generation = (records().maxOfOrNull { it.generation } ?: 0) + 1
        writeGeneration(state, generation)
    }
    private fun writeGeneration(state: ExpeditionDeviceState, generation: Long) {
        val payload = expeditionJson.encodeToString(state)
        val bytes = expeditionJson.encodeToString(Record(generation, expeditionSha(payload.toByteArray(Charsets.UTF_8)), payload)).toByteArray(Charsets.UTF_8)
        val temporary = File(directory, "expedition.pending")
        FileOutputStream(temporary).use { it.write(bytes); it.flush(); it.fd.sync() }
        val target = slot((generation % 2).toInt())
        check(!target.exists() || target.delete()) { "无法轮换探索存档" }
        check(temporary.renameTo(target)) { "无法提交探索存档" }
    }
    /** The sole damaged-store replacement path: a checked full restore intent and byte-exact original archive exist first.
     * A crash between slot writes is retried using the same restore identity, without accepting an older generation. */
    internal fun restoreArchived(state: ExpeditionDeviceState, archive: File) = synchronized(directoryLock) {
        require(!state.restoreTransactionId.isNullOrBlank())
        val marker = File(archive, "ARCHIVE_COMPLETE")
        require(marker.isFile) { "原文件尚未完整归档，停止恢复" }
        val names = marker.readLines(Charsets.UTF_8).filter(String::isNotBlank)
        require(names.all { it in setOf("expedition.slot0.json", "expedition.slot1.json", "expedition.pending") })
        names.forEach { name ->
            val saved = File(archive, name)
            require(saved.isFile && expeditionSha(saved.readBytes()) == File(archive, "$name.sha256").readText(Charsets.UTF_8)) { "原文件归档校验失败" }
        }
        val survivors = records(allowDamaged = true) // also rejects checksum-valid unknown versions
        (0..1).forEach { index ->
            val current = slot(index)
            if (current.exists()) {
                val unchangedOriginal = current.name in names && current.readBytes().contentEquals(File(archive, current.name).readBytes())
                val alreadySeeded = runCatching { expeditionJson.decodeFromString<ExpeditionDeviceState>(record(current).payload) == state }.getOrDefault(false)
                require(unchangedOriginal || alreadySeeded) { "恢复期间原文件发生变化，停止覆盖" }
            }
        }
        var generation = (survivors.maxOfOrNull { it.generation } ?: 0) + 1
        writeGeneration(state, generation++)
        writeGeneration(state, generation)
        check(read() == state) { "恢复后设备存档校验失败" }
    }
    /** Archive once before the first migration write; the original checksummed payload remains inspectable. */
    override fun archiveBeforeMigration(state: ExpeditionDeviceState) = synchronized(directoryLock) {
        check(directory.isDirectory || directory.mkdirs())
        val payload = expeditionJson.encodeToString(state)
        val record = Record(0, expeditionSha(payload.toByteArray(Charsets.UTF_8)), payload)
        val target = File(directory, "before-v${if (state.snapshot.rulesVersion < 5) 5 else 6}-${record.sha256}.json")
        if (target.exists()) {
            require(expeditionJson.decodeFromString<Record>(target.readText(Charsets.UTF_8)) == record) { "迁移前备份校验失败" }
            return@synchronized
        }
        val temporary = File(directory, "migration-backup.pending")
        FileOutputStream(temporary).use { it.write(expeditionJson.encodeToString(record).toByteArray(Charsets.UTF_8)); it.fd.sync() }
        check(temporary.renameTo(target)) { "无法保存迁移前备份，原档案未修改" }
    }
}
