package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.expedition.core.ExpeditionContent
import com.example.studyrpg.expedition.core.ExpeditionSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@Serializable data class ExpeditionProfileBackup(val format: String = "studypal-expedition-profile", val version: Int = 1,
    val profile: String, val device: String, val deviceSha256: String, val tasks: String, val tasksSha256: String)
@Serializable private data class PendingExpeditionRestore(val id: String, val bundle: ExpeditionProfileBackup)

/** One logical backup includes task rows and the authoritative device. A durable intent makes the two stores recoverable. */
class ExpeditionBackup(private val profile: String, private val directory: File, private val tasks: BackupRepository,
    private val device: ExpeditionDevice) {
    private val pendingFile = File(directory, "restore-intent.json")
    fun hasPendingRestore() = pendingFile.exists()
    suspend fun export(): String {
        val deviceData = device.exportBackup()
        val taskData = tasks.exportBytes().toString(Charsets.UTF_8)
        return expeditionJson.encodeToString(ExpeditionProfileBackup(profile = profile, device = deviceData,
            deviceSha256 = expeditionSha(deviceData.toByteArray(Charsets.UTF_8)), tasks = taskData,
            tasksSha256 = expeditionSha(taskData.toByteArray(Charsets.UTF_8))))
    }
    private suspend fun decode(raw: String): ExpeditionProfileBackup {
        require(raw.toByteArray(Charsets.UTF_8).size in 1..100_000_000)
        val bundle = expeditionJson.decodeFromString<ExpeditionProfileBackup>(raw)
        require(bundle.format == "studypal-expedition-profile" && bundle.version == 1 && bundle.profile == profile) { "完整备份类型或档案不匹配" }
        require(expeditionSha(bundle.device.toByteArray(Charsets.UTF_8)) == bundle.deviceSha256 &&
            expeditionSha(bundle.tasks.toByteArray(Charsets.UTF_8)) == bundle.tasksSha256) { "完整备份校验失败" }
        tasks.preview(bundle.tasks.toByteArray(Charsets.UTF_8))
        return bundle
    }
    suspend fun beginRestore(raw: String) {
        check(!pendingFile.exists()) { "上次恢复尚未完成，请先重新打开档案" }
        val bundle = decode(raw)
        device.validateBackup(bundle.device, bundle.deviceSha256)
        check(directory.isDirectory || directory.mkdirs())
        // Keep a complete pre-import safety copy, including the device, before touching either store.
        val safety = File(directory, "before-restore-${UUID.randomUUID()}.json")
        FileOutputStream(safety).use { it.write(export().toByteArray(Charsets.UTF_8)); it.fd.sync() }
        val intent = expeditionJson.encodeToString(PendingExpeditionRestore(UUID.randomUUID().toString(), bundle))
        val temp = File(directory, "restore-intent.pending")
        FileOutputStream(temp).use { it.write(intent.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        check(temp.renameTo(pendingFile)) { "无法提交恢复意图" }
        recoverPending()
    }
    suspend fun recoverPending(): Boolean {
        if (!pendingFile.exists()) return false
        val intent = expeditionJson.decodeFromString<PendingExpeditionRestore>(pendingFile.readText(Charsets.UTF_8))
        val bundle = decode(expeditionJson.encodeToString(intent.bundle))
        if (device.durableState().restoreTransactionId != intent.id) {
            device.validateBackup(bundle.device, bundle.deviceSha256)
            device.restoreBackup(bundle.device, bundle.deviceSha256, intent.id)
        }
        // If the process stops after the device commit, its transaction ID prevents replaying that commit.
        tasks.importBackup(bundle.tasks.toByteArray(Charsets.UTF_8), bundle.tasksSha256)
        return true
    }
    fun finishRestore() {
        if (pendingFile.exists()) check(pendingFile.delete()) { "恢复已完成，但恢复日志尚未清除" }
    }
    companion object {
        private fun validateKnownProgress(next: ExpeditionSnapshot, old: ExpeditionSnapshot) {
            require(next.worldId == old.worldId && next.worldEpoch == old.worldEpoch && next.controllerId == old.controllerId && next.profile == old.profile) { "备份不属于此前确认的探索世界" }
            require(next.revision >= old.revision) { "备份早于已确认或仍可校验的设备进度，不能覆盖较新的成果" }
            if (next.revision == old.revision) require(next == old) { "同修订号的世界内容冲突" }
        }
        /** Validate the complete user-selected bundle without needing to open a corrupt device store. */
        private suspend fun validateUnreadableBundle(raw: String, profile: String, tasks: BackupRepository,
            content: ExpeditionContent, confirmed: ExpeditionSnapshot? = null): ExpeditionProfileBackup {
            require(raw.toByteArray(Charsets.UTF_8).size in 1..100_000_000)
            val bundle = expeditionJson.decodeFromString<ExpeditionProfileBackup>(raw)
            require(bundle.format == "studypal-expedition-profile" && bundle.version == 1 && bundle.profile == profile) { "完整备份类型或档案不匹配" }
            require(expeditionSha(bundle.device.toByteArray(Charsets.UTF_8)) == bundle.deviceSha256 &&
                expeditionSha(bundle.tasks.toByteArray(Charsets.UTF_8)) == bundle.tasksSha256) { "完整备份校验失败，原文件未修改" }
            tasks.preview(bundle.tasks.toByteArray(Charsets.UTF_8))
            val restored = expeditionJson.decodeFromString<ExpeditionDeviceState>(bundle.device)
            val memory = MemoryExpeditionStore().apply { value = restored }
            // The normal validator checks versions, ledger and durable event identities. Deferral prevents any credit or migration.
            ExpeditionDevice(content, memory, ManualExpeditionClock(), profile, restored.snapshot.controllerId, deferBootRecovery = true)
            confirmed?.let { old -> validateKnownProgress(restored.snapshot, old) }
            return bundle
        }
        private fun writeDurable(file: File, bytes: ByteArray) {
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
        }
        private fun preserveRawDevice(directory: File, deviceDirectory: File, id: String) {
            val safety = File(directory, "unreadable-device-$id")
            check(safety.isDirectory || safety.mkdirs())
            val complete = File(safety, "ARCHIVE_COMPLETE")
            if (complete.exists()) {
                complete.readLines(Charsets.UTF_8).filter(String::isNotBlank).forEach { name ->
                    require(name in setOf("expedition.slot0.json", "expedition.slot1.json", "expedition.pending"))
                    val archived = File(safety, name)
                    require(archived.isFile && expeditionSha(archived.readBytes()) == File(safety, "$name.sha256").readText(Charsets.UTF_8)) { "损坏原文件归档校验失败" }
                }
                return
            }
            val names = mutableListOf<String>()
            listOf("expedition.slot0.json", "expedition.slot1.json", "expedition.pending").forEach { name ->
                val source = File(deviceDirectory, name).canonicalFile
                require(source.parentFile == deviceDirectory.canonicalFile)
                if (source.isFile) {
                    val bytes = source.readBytes()
                    val target = File(safety, name)
                    if (!target.exists()) writeDurable(target, bytes)
                    else require(target.readBytes().contentEquals(bytes)) { "损坏原文件归档内容冲突，停止恢复" }
                    writeDurable(File(safety, "$name.sha256"), expeditionSha(bytes).toByteArray(Charsets.UTF_8))
                    names += name
                }
            }
            writeDurable(complete, names.joinToString("\n").toByteArray(Charsets.UTF_8))
        }
        /** All checks and safety copies precede this durable intent; no device generation is replaced here. */
        suspend fun stageUnreadableRestore(raw: String, profile: String, directory: File, deviceDirectory: File,
            tasks: BackupRepository, content: ExpeditionContent, confirmed: ExpeditionSnapshot?) {
            val pending = File(directory, "restore-intent.json")
            check(!pending.exists()) { "已有恢复待完成，请使用重试恢复" }
            val store = AtomicExpeditionStore(deviceDirectory)
            // This scan explicitly refuses future-version payloads before enum deserialization.
            val survivors = store.survivingStatesForRecovery()
            val readable = runCatching { store.read() }
            require(readable.isFailure || readable.getOrNull() == null) { "当前设备存档仍可读取；请使用支持其版本的应用，不能覆盖未知版本" }
            val bundle = validateUnreadableBundle(raw, profile, tasks, content, confirmed)
            val restored = expeditionJson.decodeFromString<ExpeditionDeviceState>(bundle.device)
            survivors.forEach { validateKnownProgress(restored.snapshot, it.snapshot) }
            val id = UUID.randomUUID().toString()
            preserveRawDevice(directory, deviceDirectory, id)
            val taskSafety = tasks.exportBytes()
            writeDurable(File(directory, "before-unreadable-restore-$id.tasks.json"), taskSafety)
            writeDurable(File(directory, "before-unreadable-restore-$id.tasks.sha256"), expeditionSha(taskSafety).toByteArray(Charsets.UTF_8))
            val bytes = expeditionJson.encodeToString(PendingExpeditionRestore(id, bundle)).toByteArray(Charsets.UTF_8)
            val temporary = File(directory, "restore-intent.pending")
            writeDurable(temporary, bytes)
            check(temporary.renameTo(pending)) { "无法提交恢复意图，原存档未修改" }
        }
        /** Startup can resume even if the prior process stopped after staging but before the first valid slot write. */
        suspend fun seedUnreadableDeviceFromPending(profile: String, directory: File, deviceDirectory: File,
            tasks: BackupRepository, content: ExpeditionContent, store: ExpeditionStateStore) {
            val pending = File(directory, "restore-intent.json")
            if (!pending.exists()) return
            val existing = runCatching { store.read() }
            if (existing.isSuccess && existing.getOrNull() != null) return
            val intent = expeditionJson.decodeFromString<PendingExpeditionRestore>(pending.readText(Charsets.UTF_8))
            val bundle = validateUnreadableBundle(expeditionJson.encodeToString(intent.bundle), profile, tasks, content)
            val restored = expeditionJson.decodeFromString<ExpeditionDeviceState>(bundle.device)
            val atomic = store as? AtomicExpeditionStore ?: error("损坏存档恢复仅支持可验证归档的持久存储")
            atomic.survivingStatesForRecovery().forEach { validateKnownProgress(restored.snapshot, it.snapshot) }
            preserveRawDevice(directory, deviceDirectory, intent.id)
            atomic.restoreArchived(restored.copy(restoreTransactionId = intent.id), File(directory, "unreadable-device-${intent.id}"))
        }
    }
}
