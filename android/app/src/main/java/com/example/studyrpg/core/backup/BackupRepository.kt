package com.example.studyrpg.core.backup

import androidx.room.withTransaction
import com.example.studyrpg.core.database.*
import com.example.studyrpg.feature.tasks.TaskEdit
import com.example.studyrpg.feature.tasks.TaskRules
import com.example.studyrpg.core.model.WorldEnvironment
import com.example.studyrpg.core.model.WorldSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID

@Serializable data class BackupManifest(val format: String = "studypal-v2", val schemaVersion: Int = 3,
    val profile: String, val createdAt: Long, val sha256: String, val payloadBytes: Int)
@Serializable private data class BackupEnvelope(val manifest: BackupManifest, val payload: String)
@Serializable data class BackupData(
    val lists: List<TaskListEntity>, val nodes: List<TaskNodeEntity>, val templates: List<RecurrenceTemplateEntity>,
    val occurrences: List<TaskOccurrenceEntity>, val drafts: List<TaskDraftEntity>, val queue: List<QueuedTaskEntity>,
    val metadata: List<MetadataEntity>, val bindings: List<DeviceBindingEntity>, val sessions: List<FocusSessionEntity>,
    val segments: List<FocusSegmentEntity>, val events: List<DeviceEventEntity>, val worlds: List<WorldSnapshotEntity>,
    val awards: List<CompletionAwardEntity>, val outbox: List<OutboxCommandEntity>,
    val previews: List<PendingPreviewEntity>, val cursors: List<SyncCursorEntity>,
)
data class BackupPreview(val sha256: String, val profile: String, val createdAt: Long, val taskCount: Int,
    val occurrenceCount: Int, val sessionCount: Int, val worldIds: List<String>, val pendingCommandCount: Int)
data class BackupImportResult(val currentBackup: ByteArray, val preview: BackupPreview, val safetyBackupPath: String)
data class SafetyBackupFile(val name: String, val createdAt: Long, val sizeBytes: Long)

/** Export logical rows from one read transaction; never copy an actively-written SQLite/WAL file. */
class BackupRepository(private val db: StudyDatabase, private val profile: String, private val safetyBackupDirectory: File? = null) {
    private val dao=db.dao()
    private val json=Json { encodeDefaults=true; ignoreUnknownKeys=false }
    init { require(validProfile(profile)) }
    suspend fun exportBytes(): ByteArray = withContext(Dispatchers.IO) { db.withTransaction { encode(readData()) } }
    suspend fun preview(bytes: ByteArray): BackupPreview = withContext(Dispatchers.IO) { val parsed=decode(bytes); summary(parsed.first,parsed.second,bytes) }
    /** Current-profile recovery files remain accessible after leaving the import screen or restarting. */
    suspend fun listSafetyBackups(): List<SafetyBackupFile> = withContext(Dispatchers.IO) {
        safetyDirectory().listFiles().orEmpty().mapNotNull { file ->
            if(!file.isFile || !safetyName.matches(file.name) || file.length() !in 1..100_000_000L) return@mapNotNull null
            val manifest=runCatching { json.decodeFromString<BackupEnvelope>(file.readText(Charsets.UTF_8)).manifest }.getOrNull() ?: return@mapNotNull null
            if(manifest.profile != profile || manifest.format != "studypal-v2") null else SafetyBackupFile(file.name,manifest.createdAt,file.length())
        }.sortedByDescending { it.createdAt }
    }
    suspend fun readSafetyBackup(name: String): ByteArray = withContext(Dispatchers.IO) {
        require(safetyName.matches(name)) { "安全副本名称无效" }
        val directory=safetyDirectory().canonicalFile
        val file=File(directory,name).canonicalFile
        require(file.parentFile == directory && file.isFile) { "安全副本不存在" }
        require(file.length() in 1..100_000_000L) { "安全副本为空或超过 100 MB 上限" }
        file.readBytes().also { decode(it) }
    }
    private fun safetyDirectory(): File = safetyBackupDirectory ?: File(requireNotNull(File(requireNotNull(db.openHelper.writableDatabase.path) { "无法确定安全备份路径" }).absoluteFile.parentFile),"studypal_recovery")
    /** expectedSha256 is the full file hash shown in the user's import preview, binding confirmation to that file. */
    suspend fun importBackup(bytes: ByteArray, expectedSha256: String): BackupImportResult = withContext(Dispatchers.IO) {
        val (manifest,data)=decode(bytes);require(hash(bytes) == expectedSha256) { "备份内容在确认后发生变化，请重新预览" }
        val preview=summary(manifest,data,bytes)
        db.withTransaction {
            val current=encode(readData())
            val directory=safetyDirectory()
            check(directory.isDirectory || directory.mkdirs()) { "无法创建导入前安全备份目录" }
            val target=File(directory,"before_import_${System.currentTimeMillis()}_${UUID.randomUUID()}.studypal")
            FileOutputStream(target).use { it.write(current);it.fd.sync() }
            // The safety file is fully flushed before the replacement transaction changes any row.
            clearRows()
            data.lists.forEach { dao.putList(it) };data.nodes.forEach { dao.putNode(it) };data.templates.forEach { dao.putTemplate(it) }
            data.occurrences.forEach { dao.putOccurrence(it) };data.drafts.forEach { dao.putDraft(it) };data.queue.forEach { dao.putQueue(it) }
            data.metadata.forEach { dao.putMeta(it) };data.bindings.forEach { dao.putBinding(it.copy(lastSyncAt=null)) }
            data.sessions.forEach { dao.putSession(it) };data.segments.forEach { dao.putSegment(it) };data.events.forEach { dao.insertEvent(it) }
            data.worlds.forEach { dao.putWorld(it) };data.awards.forEach { dao.insertAward(it) }
            data.outbox.forEach { dao.putCommand(it.copy(state="RECONFIRM",result="从备份恢复：需查询原设备高水位与命令结果，不自动重放")) }
            data.previews.forEach { dao.putPreview(it) };data.cursors.forEach { dao.putCursor(it.copy(taskRevision=0)) }
            dao.putMeta(MetadataEntity("restoredNeedsDeviceReconciliation","true"))
            BackupImportResult(current,preview,target.absolutePath)
        }
    }
    private suspend fun readData() = BackupData(dao.lists(),dao.nodes(),dao.templates(),dao.occurrences(),dao.drafts(),dao.queue(),dao.metadata(),dao.bindings(),dao.sessions(),dao.segments(),dao.events(),dao.worlds(),dao.awards(),dao.outbox(),dao.previews(),dao.cursors())
    private fun encode(data: BackupData): ByteArray {
        val payload=json.encodeToString(data);val raw=payload.toByteArray(Charsets.UTF_8)
        val manifest=BackupManifest(profile=profile,createdAt=System.currentTimeMillis(),sha256=hash(raw),payloadBytes=raw.size)
        return json.encodeToString(BackupEnvelope(manifest,payload)).toByteArray(Charsets.UTF_8)
    }
    private fun decode(bytes: ByteArray): Pair<BackupManifest,BackupData> {
        require(bytes.size in 1..100_000_000) { "备份为空或超过 100 MB 上限" }
        val envelope=json.decodeFromString<BackupEnvelope>(bytes.toString(Charsets.UTF_8));val m=envelope.manifest
        require(m.format == "studypal-v2" && m.schemaVersion in 1..3) { "不支持此备份版本" }
        require(validProfile(m.profile)) { "备份档案标记无效" }
        val raw=envelope.payload.toByteArray(Charsets.UTF_8)
        require(raw.size == m.payloadBytes && hash(raw) == m.sha256) { "备份校验失败，当前数据未改变" }
        val data=json.decodeFromString<BackupData>(envelope.payload)
        require(profile != "real" || (m.profile == "real" && data.worlds.none { it.simulation })) { "正式档案拒绝导入模拟或演示数据" }
        require(profile == "real" || m.profile == profile) { "请切换到备份对应的模拟/演示档案" }
        validate(data);return m to data
    }
    private fun validate(data: BackupData) {
        fun <T> unique(rows: List<T>, key: (T)->String) { require(rows.map(key).distinct().size == rows.size) { "备份存在重复主键" } }
        unique(data.lists) { it.id };unique(data.nodes) { it.id };unique(data.occurrences) { it.id };unique(data.templates) { it.id }
        unique(data.events) { it.eventId };unique(data.events) { "${it.worldId}:${it.worldEpoch}:${it.eventSeq}" }
        unique(data.sessions) { it.sessionId };unique(data.segments) { it.segmentId };unique(data.segments) { "${it.sessionId}:${it.sequence}" }
        unique(data.outbox) { it.commandId };unique(data.outbox) { "${it.controllerId}:${it.commandSeq}" };unique(data.awards) { it.occurrenceId }
        unique(data.worlds) { "${it.worldId}:${it.worldEpoch}" };unique(data.cursors) { "${it.worldId}:${it.worldEpoch}" }
        unique(data.metadata) { it.key };unique(data.bindings) { it.stableDeviceId };unique(data.queue) { it.occurrenceId };unique(data.drafts) { it.id };unique(data.previews) { it.id }
        require(data.bindings.size<=1) { "只支持一个主设备" }
        val lists=data.lists.map { it.id }.toSet();val nodes=data.nodes.map { it.id }.toSet();val occurrences=data.occurrences.map { it.id }.toSet();val sessions=data.sessions.map { it.sessionId }.toSet()
        data.lists.forEach { require(TaskRules.unicodeLength(it.name.trim()) in 1..30) }
        TaskRules.validateTree(data.nodes)
        data.nodes.forEach { require(it.listId in lists);TaskRules.validateEdit(TaskEdit(it.id,it.listId,it.parentId,it.title,it.note,it.priority,it.planDate,it.dueDate,lockRequired=it.lockRequired,projectId=it.projectId,companionId=it.companionId,voyageGoalId=it.voyageGoalId,plannedMinutes=it.plannedMinutes));require(it.revision>=0) }
        data.occurrences.forEach { require(it.nodeId in nodes && it.completionVersion>=0 && it.status in setOf("OPEN","COMPLETED"));it.scheduledDate?.let(LocalDate::parse) }
        unique(data.occurrences.filter { it.scheduledDate != null }) { "${it.nodeId}:${it.scheduledDate}" }
        data.templates.forEach { require(it.nodeId in nodes && it.ruleVersion>0 && it.frequency in setOf("DAILY","WEEKLY"));LocalDate.parse(it.startDate);LocalDate.parse(it.effectiveFrom);it.endDate?.let(LocalDate::parse) }
        data.queue.forEach { require(it.occurrenceId in occurrences) }
        data.sessions.forEach { require(it.effectiveSeconds>=0 && it.worldRevision>=0);json.parseToJsonElement(it.payload) }
        data.segments.forEach { require(it.sessionId in sessions && it.effectiveSeconds>=0 && it.sequence>=0) }
        data.events.forEach { require(it.eventSeq>0 && it.worldRevision>=0);json.parseToJsonElement(it.payload) }
        data.worlds.forEach { entity ->
            require(entity.revision>=0 && entity.lastEventSeq>=0)
            val world=json.decodeFromString<WorldSnapshot>(entity.payload)
            require(world.worldId == entity.worldId && world.worldEpoch == entity.worldEpoch && world.revision == entity.revision && world.lastEventSeq == entity.lastEventSeq) { "世界快照身份或版本不一致" }
            require(profile != "real" || world.environment == WorldEnvironment.REAL) { "正式档案拒绝导入模拟或演示世界" }
            require(world.stardust>=0 && world.materials>=0 && world.totalEffectiveSeconds>=0 && world.baseRemainderSeconds in 0..59 && world.lockRemainderSeconds in 0..299) { "世界资源或余数无效" }
        }
        data.outbox.forEach { require(it.commandSeq>0 && it.requestRevision>=0);json.parseToJsonElement(it.payload) }
        data.cursors.forEach { c -> require(c.contiguousEventSeq>=0 && c.snapshotRevision>=0);val seqs=data.events.filter { it.worldId == c.worldId && it.worldEpoch == c.worldEpoch && it.eventSeq<=c.contiguousEventSeq }.map { it.eventSeq }.sorted();require(c.historyIncomplete || (seqs.size.toLong() == c.contiguousEventSeq && seqs.withIndex().all { it.value == it.index.toLong()+1 })) { "备份同步游标缺少连续持久化事件" } }
    }
    private fun summary(m: BackupManifest,d: BackupData,bytes: ByteArray) = BackupPreview(hash(bytes),m.profile,m.createdAt,d.nodes.count { it.deletedAt == null },d.occurrences.size,d.sessions.size,d.worlds.map { "${it.worldId} / epoch ${it.worldEpoch}" },d.outbox.count { it.state !in setOf("CONFIRMED","REJECTED","RESULT_EXPIRED") })
    private fun clearRows() {
        // Fixed internal names only; one transaction rolls back completely if any insertion fails.
        listOf("task_lists","task_nodes","recurrence_templates","task_occurrences","task_drafts","queued_tasks","metadata","device_bindings","focus_sessions","focus_segments","device_events","world_snapshots","completion_awards","outbox_commands","pending_previews","sync_cursors").forEach { db.openHelper.writableDatabase.execSQL("DELETE FROM `$it`") }
    }
    companion object {
        private fun validProfile(value: String) = value in setOf("real", "simulator", "demo", "expedition-simulator", "expedition-first") ||
            (com.example.studyrpg.BuildConfig.DEBUG && value == "expedition-demo")
        private val safetyName=Regex("before_import_[A-Za-z0-9_-]+\\.studypal")
        fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
