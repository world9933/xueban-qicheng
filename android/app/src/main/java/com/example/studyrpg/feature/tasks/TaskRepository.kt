package com.example.studyrpg.feature.tasks

import androidx.room.withTransaction
import com.example.studyrpg.core.database.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class TaskRepository(private val db: StudyDatabase, private val queueCompletionRewards: Boolean = true,
    private val now: () -> Long = System::currentTimeMillis) {
    private val dao = db.dao()
    val state: Flow<TaskWorkspace> = combine(dao.observeLists(), dao.observeNodes(), dao.observeOccurrences(), dao.observeTemplates(), dao.observeQueue()) { l,n,o,t,q -> TaskWorkspace(l,n,o,t,q).also { workspace -> workspace.activeNodes;workspace.children(null) } }.flowOn(Dispatchers.Default)
    /** Direct historical effort stays at the former leaf; descendants are added once, never copied. */
    fun observeTaskTime(): Flow<Map<String,TaskTimeSummary>> = combine(dao.observeNodes(),dao.observeTaskEffort()) { nodes,sessions ->
        val byId=nodes.associateBy { it.id };val direct=mutableMapOf<String,Long>();val descendant=mutableMapOf<String,Long>()
        sessions.forEach { session ->
            session.nodeId?.let { id ->
                direct[id]=Math.addExact(direct[id] ?: 0,session.seconds)
                var parent=byId[id]?.parentId;val seen=mutableSetOf(id)
                while(parent != null && seen.add(parent)) {
                    descendant[parent]=Math.addExact(descendant[parent] ?: 0,session.seconds);parent=byId[parent]?.parentId
                }
            }
        }
        (direct.keys+descendant.keys).associateWith { TaskTimeSummary(direct[it] ?: 0,descendant[it] ?: 0) }
    }.flowOn(Dispatchers.Default)
    fun observeDraft(id: String) = dao.observeDraft(id)
    suspend fun initialize(today: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))) {
        db.withTransaction { if (dao.lists().isEmpty()) dao.putList(TaskListEntity(UUID.randomUUID().toString(), "学习收件箱")) }
        generateOccurrences(today)
    }
    suspend fun createList(name: String, color: Long = 0xFF67958A): String = db.withTransaction {
        validateListName(name); val id = UUID.randomUUID().toString()
        dao.putList(TaskListEntity(id, name.trim(), color, dao.lists().maxOfOrNull { it.sortOrder }?.plus(1) ?: 0)); bumpRevision(); id
    }
    suspend fun editList(id: String, name: String, color: Long) = db.withTransaction {
        validateListName(name); val list = requireNotNull(dao.lists().find { it.id == id }); dao.putList(list.copy(name=name.trim(),color=color)); bumpRevision()
    }
    private fun validateListName(name: String) { require(TaskRules.unicodeLength(name.trim()) in 1..30) { "清单名称需要 1～30 个字符" } }
    suspend fun saveTask(edit: TaskEdit): String = db.withTransaction {
        TaskRules.validateEdit(edit)
        require(dao.lists().any { it.id == edit.listId && it.deletedAt == null }) { "请选择可用清单" }
        val nodes = dao.nodes(); val old = edit.id?.let { requireNotNull(nodes.find { n -> n.id == it }) { "任务不存在" } }
        if (old != null && edit.originalRevision != null && old.revision != edit.originalRevision) throw StaleTaskException()
        require(old?.deletedAt == null) { "请先恢复任务" }
        edit.parentId?.let { p -> require(dao.templates().none { it.nodeId == p && it.enabled && it.effectiveUntil == null }) { "请先停止父任务的未来重复" } }
        val id = old?.id ?: UUID.randomUUID().toString(); val revision = bumpRevision()
        val updated = TaskNodeEntity(id,edit.listId,edit.parentId,edit.title.trim(),edit.note,edit.priority,edit.planDate,edit.dueDate,edit.sortOrder,revision,old?.createdAt ?: now(),
            lockRequired=edit.lockRequired,projectId=edit.projectId,companionId=edit.companionId,sendToDevice=edit.sendToDevice,voyageGoalId=edit.voyageGoalId,plannedMinutes=edit.plannedMinutes)
        val movedIds = old?.let { TaskRules.subtree(nodes,it.id).map { n -> n.id }.toSet() }.orEmpty()
        val result = nodes.filterNot { it.id == id }.map { if (it.id in movedIds) it.copy(listId=edit.listId,revision=revision) else it } + updated
        TaskRules.validateTree(result)
        result.filter { it.revision == revision }.forEach { dao.putNode(it) }
        if (dao.templates().none { it.nodeId == id && it.enabled }) ensureOrdinaryOccurrence(updated, result)
        if (!updated.sendToDevice) dao.occurrences().filter { it.nodeId == id }.forEach { dao.removeQueue(it.id) }
        // A former leaf becomes a container; its historic occurrence remains for earlier records only.
        edit.parentId?.let { parent -> dao.occurrences().filter { it.nodeId == parent }.forEach { dao.removeQueue(it.id) } }
        id
    }
    /** One editor save has one commit: a malformed recurrence cannot leave a half-saved task. */
    suspend fun saveTaskWithRecurrence(edit: TaskEdit, frequency: String, weekdays: Set<Int>, endDate: String?, effectiveFrom: String): String = db.withTransaction {
        val id=saveTask(edit)
        if(frequency == "NONE") {
            if(dao.templates().any { it.nodeId == id && it.enabled }) stopRecurrence(id,effectiveFrom)
        } else setRecurrence(id,frequency,weekdays,edit.planDate ?: effectiveFrom,endDate,effectiveFrom)
        id
    }
    suspend fun moveTask(nodeId: String, parentId: String?, listId: String, sortOrder: Long = 0) {
        val n = requireNotNull(dao.node(nodeId))
        saveTask(TaskEdit(n.id,listId,parentId,n.title,n.note,n.priority,n.planDate,n.dueDate,sortOrder,n.revision,n.lockRequired,n.projectId,n.companionId,n.sendToDevice,n.voyageGoalId,n.plannedMinutes))
    }
    suspend fun reorder(nodeId: String, sortOrder: Long) = db.withTransaction {
        val n = requireNotNull(dao.node(nodeId)); dao.putNode(n.copy(sortOrder=sortOrder,revision=bumpRevision()))
    }
    suspend fun shiftSibling(nodeId: String, delta: Int) = db.withTransaction {
        require(delta == -1 || delta == 1)
        val n=requireNotNull(dao.node(nodeId));val siblings=dao.nodes().filter { it.parentId == n.parentId && it.listId == n.listId && it.deletedAt == null }.sortedWith(compareBy<TaskNodeEntity> { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id }).toMutableList()
        val index=siblings.indexOfFirst { it.id == nodeId };val destination=index+delta
        if(destination !in siblings.indices) return@withTransaction
        val other=siblings[destination];siblings[destination]=n;siblings[index]=other
        val revision=bumpRevision();siblings.forEachIndexed { order,node -> dao.putNode(node.copy(sortOrder=order.toLong(),revision=revision)) }
    }
    suspend fun copyTask(nodeId: String, subtree: Boolean = true): String = db.withTransaction {
        val all = dao.nodes(); val source = requireNotNull(all.find { it.id == nodeId && it.deletedAt == null })
        val copied = if (subtree) TaskRules.subtree(all.filter { it.deletedAt == null },nodeId) else listOf(source)
        val ids = copied.associate { it.id to UUID.randomUUID().toString() }; val revision = bumpRevision()
        val newNodes = copied.map { n -> n.copy(id=ids.getValue(n.id),parentId=ids[n.parentId] ?: n.parentId,revision=revision,createdAt=now(),deletedAt=null,deletionBatch=null) }
        TaskRules.validateTree(all+newNodes); newNodes.forEach { dao.putNode(it) }
        val today=LocalDate.now(ZoneId.of("Asia/Shanghai"));val recurringIds=mutableSetOf<String>()
        dao.templates().filter { it.nodeId in ids && it.enabled && (it.effectiveUntil == null || it.effectiveUntil>today.toString()) }.forEach { rule ->
            val copiedId=ids.getValue(rule.nodeId)
            if(newNodes.none { it.parentId == copiedId }) {
                recurringIds.add(copiedId);dao.putTemplate(rule.copy(id=UUID.randomUUID().toString(),nodeId=copiedId))
            }
        }
        newNodes.filter { n -> n.id !in recurringIds && newNodes.none { it.parentId == n.id } }.forEach { ensureOrdinaryOccurrence(it,all+newNodes) }
        if(recurringIds.isNotEmpty()) generateOccurrencesLocked(today)
        ids.getValue(nodeId)
    }
    suspend fun setCompleted(nodeId: String, complete: Boolean, confirmed: Boolean = false, date: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): Int = db.withTransaction {
        val nodes=dao.nodes().filter { it.deletedAt == null }; val descendants=TaskRules.subtree(nodes,nodeId)
        require(descendants.isNotEmpty()) { "任务不存在或已删除" }
        val leaves=descendants.filter { n -> nodes.none { it.parentId == n.id } }.map { it.id }.toSet()
        if (descendants.size>1 && !confirmed) throw CompletionConfirmationRequired(leaves.size)
        val targets=dao.occurrences().filter { it.nodeId in leaves && it.deletedAt == null && (it.scheduledDate == null || it.scheduledDate == date.toString()) }
        targets.forEach { changeCompletion(it,complete) }; if (targets.isNotEmpty()) bumpRevision(); targets.size
    }
    suspend fun completeOccurrence(occurrenceId: String, complete: Boolean, expectedVersion: Long? = null) = db.withTransaction {
        val occurrence=requireNotNull(dao.occurrence(occurrenceId)); val node=requireNotNull(dao.node(occurrence.nodeId))
        require(node.deletedAt == null && occurrence.deletedAt == null) { "任务已删除，保留学习记录" }
        require(dao.nodes().none { it.parentId == node.id && it.deletedAt == null }) { "只能完成可执行实例" }
        if (expectedVersion != null && occurrence.completionVersion != expectedVersion) throw StaleTaskException()
        changeCompletion(occurrence,complete); bumpRevision()
    }
    private suspend fun changeCompletion(o: TaskOccurrenceEntity, complete: Boolean) {
        val status=if(complete) "COMPLETED" else "OPEN"; if(o.status == status) return
        dao.putOccurrence(o.copy(status=status,completedAt=if(complete) now() else null,completionVersion=o.completionVersion+1,
            rewardState=if(o.rewardState == "AWARDED") "AWARDED" else if(complete && queueCompletionRewards) "PENDING_DEVICE" else "NONE"))
        if(complete) dao.removeQueue(o.id)
    }
    suspend fun softDelete(nodeId: String) = db.withTransaction { deleteSubtree(nodeId, UUID.randomUUID().toString()); bumpRevision() }
    private suspend fun deleteSubtree(nodeId: String, batch: String) {
        val nodes=dao.nodes(); val t=now(); val subtree=TaskRules.subtree(nodes.filter { it.deletedAt == null },nodeId); val ids=subtree.map { it.id }.toSet()
        subtree.forEach { dao.putNode(it.copy(deletedAt=t,deletionBatch=batch)) }
        dao.occurrences().filter { it.nodeId in ids }.forEach { dao.removeQueue(it.id) }
    }
    suspend fun restore(nodeId: String) = db.withTransaction {
        val nodes=dao.nodes(); val node=requireNotNull(nodes.find { it.id == nodeId }); val batch=node.deletionBatch ?: return@withTransaction
        require(now() - requireNotNull(node.deletedAt) <= 30L*24*60*60*1000) { "已超过 30 天回收期限" }
        val revision=bumpRevision(); val restored=nodes.map { if(it.deletionBatch == batch) it.copy(deletedAt=null,deletionBatch=null,revision=revision) else it }
        TaskRules.validateTree(restored)
        require(dao.lists().any { it.id == node.listId && it.deletedAt == null }) { "请先恢复清单" }
        restored.filter { it.revision == revision }.forEach { dao.putNode(it) }
    }
    suspend fun deleteList(id: String) = db.withTransaction {
        val list=requireNotNull(dao.lists().find { it.id == id }); val batch="list:$id:${UUID.randomUUID()}"
        dao.nodes().filter { it.listId == id && it.parentId == null && it.deletedAt == null }.forEach { deleteSubtree(it.id,batch) }
        dao.putList(list.copy(deletedAt=now())); bumpRevision()
    }
    suspend fun restoreList(id: String) = db.withTransaction {
        val list=requireNotNull(dao.lists().find { it.id == id }); require(list.deletedAt != null && now()-list.deletedAt <= 30L*24*60*60*1000)
        dao.putList(list.copy(deletedAt=null)); val revision=bumpRevision()
        dao.nodes().filter { it.listId == id && it.deletionBatch?.startsWith("list:$id:")==true }.forEach { dao.putNode(it.copy(deletedAt=null,deletionBatch=null,revision=revision)) }
    }
    suspend fun purgeExpiredTrash() = db.withTransaction {
        val threshold=now()-30L*24*60*60*1000
        dao.nodes().filter { it.deletedAt != null && it.deletedAt < threshold }.forEach { n ->
            dao.occurrences().filter { it.nodeId == n.id }.forEach { dao.removeQueue(it.id) }
            dao.removeNodeOccurrences(n.id); dao.removeNodeTemplates(n.id); dao.removeNode(n.id)
        } // FocusSession snapshots deliberately have no cascading task foreign key.
    }
    suspend fun saveDraft(draft: TaskDraftEntity) = dao.putDraft(draft)
    suspend fun clearDraft(id: String) = dao.removeDraft(id)
    suspend fun setRecurrence(nodeId: String, frequency: String, weekdays: Set<Int> = emptySet(), startDate: String,
        endDate: String? = null, effectiveFrom: String = startDate, timezone: String = "Asia/Shanghai") = db.withTransaction {
        require(frequency in setOf("DAILY","WEEKLY")); require(frequency != "WEEKLY" || weekdays.isNotEmpty()); require(weekdays.all { it in 1..7 })
        LocalDate.parse(startDate); LocalDate.parse(effectiveFrom); endDate?.let { require(LocalDate.parse(it) >= LocalDate.parse(startDate)) }; ZoneId.of(timezone)
        val nodes=dao.nodes(); val node=requireNotNull(nodes.find { it.id == nodeId && it.deletedAt == null })
        require(nodes.none { it.parentId == nodeId && it.deletedAt == null }) { "只有叶任务可以重复" }
        val old=dao.templates().filter { it.nodeId == nodeId }; val version=(old.maxOfOrNull { it.ruleVersion } ?: 0)+1
        old.filter { it.enabled && (it.effectiveUntil == null || it.effectiveUntil > effectiveFrom) }.forEach { dao.putTemplate(it.copy(effectiveUntil=effectiveFrom)) }
        dao.putTemplate(RecurrenceTemplateEntity(UUID.randomUUID().toString(),nodeId,version,frequency,weekdays.sorted().joinToString(","),startDate,endDate,effectiveFrom,timezone=timezone))
        dao.occurrences().filter { it.nodeId == node.id && it.status != "COMPLETED" && !it.hasHistory && it.syncedAt == null && (it.scheduledDate == null || it.scheduledDate >= effectiveFrom) }.forEach { dao.putOccurrence(it.copy(deletedAt=now())); dao.removeQueue(it.id) }
        bumpRevision(); generateOccurrencesLocked(LocalDate.now(ZoneId.of(timezone)))
    }
    suspend fun stopRecurrence(nodeId: String, fromDate: String = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()) = db.withTransaction {
        LocalDate.parse(fromDate)
        dao.templates().filter { it.nodeId == nodeId && it.enabled }.forEach { dao.putTemplate(it.copy(effectiveUntil=fromDate,enabled=false)) }
        dao.occurrences().filter { it.nodeId == nodeId && it.scheduledDate != null && it.scheduledDate >= fromDate && it.status != "COMPLETED" && !it.hasHistory && it.syncedAt == null }.forEach { dao.putOccurrence(it.copy(deletedAt=now()));dao.removeQueue(it.id) }
        val n=requireNotNull(dao.node(nodeId)); ensureOrdinaryOccurrence(n,dao.nodes()); bumpRevision()
    }
    suspend fun editOccurrence(occurrenceId: String, title: String, note: String, expectedNodeRevision: Long? = null, expectedCompletionVersion: Long? = null) = db.withTransaction {
        require(TaskRules.unicodeLength(title.trim()) in 1..120 && TaskRules.unicodeLength(note)<=5000)
        val o=requireNotNull(dao.occurrence(occurrenceId)); require(o.deletedAt == null)
        val node=requireNotNull(dao.node(o.nodeId));require(node.deletedAt == null)
        if((expectedNodeRevision != null && node.revision != expectedNodeRevision) || (expectedCompletionVersion != null && o.completionVersion != expectedCompletionVersion)) throw StaleTaskException()
        dao.putOccurrence(o.copy(titleSnapshot=title.trim(),noteSnapshot=note)); dao.putNode(node.copy(revision=bumpRevision()))
    }
    suspend fun generateOccurrences(today: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))) = db.withTransaction { generateOccurrencesLocked(today) }
    private suspend fun generateOccurrencesLocked(today: LocalDate) {
        val nodes=dao.nodes(); val lists=dao.lists().associateBy { it.id }; val templates=dao.templates().groupBy { it.nodeId }; val existing=dao.occurrences().associateBy { it.id }
        val parents=nodes.filter { it.deletedAt == null }.mapNotNull { it.parentId }.toSet();var changed=false
        nodes.filter { it.deletedAt == null && it.id !in parents }.forEach { node ->
            val rules=templates[node.id].orEmpty().filter { it.enabled }
            if(rules.isEmpty()) { if(existing[TaskRules.occurrenceId(node.id)] == null) changed=ensureOrdinaryOccurrence(node,nodes) || changed;return@forEach }
            repeat(14) { offset ->
                val date=today.plusDays(offset.toLong()); val rule=rules.filter { TaskRules.due(it,date) }.maxByOrNull { it.ruleVersion } ?: return@repeat
                val id=TaskRules.occurrenceId(node.id,date.toString()); val old=existing[id]
                if(old == null || (old.deletedAt != null && !old.hasHistory && old.syncedAt == null && old.status != "COMPLETED")) {
                    dao.putOccurrence(TaskOccurrenceEntity(id,node.id,rule.id,rule.ruleVersion,date.toString(),titleSnapshot=node.title,noteSnapshot=node.note,listNameSnapshot=lists[node.listId]?.name.orEmpty(),ancestorPathSnapshot=TaskRules.ancestors(nodes,node.id).joinToString(" / ") { it.title }))
                    changed=true
                }
            }
        }
        if(changed) bumpRevision()
    }
    private suspend fun ensureOrdinaryOccurrence(node: TaskNodeEntity, nodes: List<TaskNodeEntity>): Boolean {
        if(nodes.any { it.parentId == node.id && it.deletedAt == null }) return false
        val id=TaskRules.occurrenceId(node.id); val old=dao.occurrence(id)
        val value=old?.copy(deletedAt=null,titleSnapshot=if(old.hasHistory || old.status == "COMPLETED") old.titleSnapshot else node.title,noteSnapshot=if(old.hasHistory || old.status == "COMPLETED") old.noteSnapshot else node.note)
            ?: TaskOccurrenceEntity(id,node.id,titleSnapshot=node.title,noteSnapshot=node.note,listNameSnapshot=dao.lists().find { it.id == node.listId }?.name.orEmpty(),ancestorPathSnapshot=TaskRules.ancestors(nodes,node.id).joinToString(" / ") { it.title })
        if(value == old) return false
        dao.putOccurrence(value);return true
    }
    suspend fun setQueued(occurrenceId: String, selected: Boolean) = db.withTransaction {
        val o=requireNotNull(dao.occurrence(occurrenceId)); val n=requireNotNull(dao.node(o.nodeId))
        require(n.deletedAt == null && o.deletedAt == null && o.status == "OPEN") { "请选择未完成任务" }
        require(dao.nodes().none { it.parentId == n.id && it.deletedAt == null }) { "只能发送叶任务" }
        val revision=bumpRevision()
        if(selected) {
            dao.putQueue(QueuedTaskEntity(occurrenceId,dao.queue().maxOfOrNull { it.sortOrder }?.plus(1) ?: 0))
            if(!n.sendToDevice) dao.putNode(n.copy(sendToDevice=true,revision=revision))
        } else dao.removeQueue(occurrenceId)
    }
    suspend fun reorderQueue(ids: List<String>) = db.withTransaction {
        require(ids.size == ids.distinct().size && ids.toSet() == dao.queue().map { it.occurrenceId }.toSet())
        ids.forEachIndexed { index,id -> dao.putQueue(QueuedTaskEntity(id,index.toLong())) }; bumpRevision()
    }
    suspend fun deviceQueue(capacity: Int = 50, today: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): TaskQueueSnapshot = db.withTransaction {
        require(capacity in 0..50); generateOccurrencesLocked(today)
        val nodes=dao.nodes().filter { it.deletedAt == null }; val byId=nodes.associateBy { it.id }; val lists=dao.lists().associateBy { it.id }; val queue=dao.queue(); val pinned=queue.map { it.occurrenceId }.toSet()
        val parents = nodes.mapNotNull { it.parentId }.toSet()
        val queueOrder = queue.mapIndexed { index, item -> item.occurrenceId to index }.toMap()
        val todayKey = today.toString()
        val selected=dao.occurrences().filter { o ->
            val n=byId[o.nodeId]
            n != null && n.sendToDevice && o.deletedAt == null && o.status == "OPEN" && n.id !in parents &&
                (o.id in pinned || (o.scheduledDate != null && o.scheduledDate <= todayKey) ||
                    (o.scheduledDate == null && ((n.planDate != null && n.planDate <= todayKey) || (n.dueDate != null && n.dueDate <= todayKey))))
        }.sortedWith(compareBy<TaskOccurrenceEntity> { queueOrder[it.id] ?: Int.MAX_VALUE }.thenByDescending { byId[it.nodeId]?.priority }.thenBy { byId[it.nodeId]?.sortOrder }.thenBy { byId[it.nodeId]?.createdAt })
        if(selected.size>capacity) throw QueueCapacityException(selected.size,capacity)
        fun path(id: String): String {
            val ancestors = mutableListOf<String>()
            var parent = byId[id]?.parentId
            val seen = mutableSetOf(id)
            while (parent != null && seen.add(parent)) {
                val node = byId[parent] ?: break
                ancestors.add(node.title); parent = node.parentId
            }
            return ancestors.asReversed().joinToString(" / ")
        }
        val rev=taskRevision(); TaskQueueSnapshot(rev,selected.map { o -> val n=byId.getValue(o.nodeId); DeviceTaskSummary(o.id,n.id,o.titleSnapshot,lists[n.listId]?.name.orEmpty(),path(n.id),n.priority,false,n.revision,o.completionVersion,o.scheduledDate,n.lockRequired,n.projectId,n.companionId,n.voyageGoalId,n.plannedMinutes) },selected.size,capacity)
    }
    suspend fun markQueueSynced(snapshot: TaskQueueSnapshot) = db.withTransaction {
        snapshot.items.forEach { item -> val o=dao.occurrence(item.occurrenceId); if(o != null && o.completionVersion == item.completionVersion) dao.putOccurrence(o.copy(syncedAt=now())) }
    }
    suspend fun taskRevision(): Long = dao.meta("taskRevision")?.toLong() ?: 0
    private suspend fun bumpRevision(): Long { val next=Math.addExact(taskRevision(),1);dao.putMeta(MetadataEntity("taskRevision",next.toString()));return next }
}
