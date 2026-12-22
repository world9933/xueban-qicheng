package com.example.studyrpg.feature.tasks

import com.example.studyrpg.core.database.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Serializable
data class TaskEdit(val id: String? = null, val listId: String, val parentId: String? = null,
    val title: String, val note: String = "", val priority: Int = 0,
    val planDate: String? = null, val dueDate: String? = null,
    val sortOrder: Long = 0, val originalRevision: Long? = null,
    val lockRequired: Boolean = true, val projectId: String? = null, val companionId: String? = null,
    val sendToDevice: Boolean = true, val voyageGoalId: String? = null, val plannedMinutes: Int = 25)

/** Choices are projected from the current device world; the task editor has no dependency on debug game rules. */
data class TaskLearningContext(
    val projects: List<Pair<String, String>> = emptyList(),
    val companions: List<Pair<String, String>> = emptyList(),
    val currentProjectLabel: String = "当前基地目标", val currentCompanionLabel: String = "当前同行伙伴",
)

@Serializable data class TaskEditorDraft(val form: TaskEdit, val recurrence: String = "NONE",
    val weekdays: List<Int> = listOf(1,2,3,4,5), val recurrenceEnd: String = "",
    val occurrenceDate: String = "", val onlyThisOccurrence: Boolean = false)

/** Drafts predate V5 preferences. Reading one must not silently enable the new lock default. */
object TaskDraftCompatibility {
    fun restore(raw: String, nodes: List<TaskNodeEntity>): TaskEditorDraft? = runCatching {
        val json=com.example.studyrpg.core.game.GameContent.json
        val root=json.parseToJsonElement(raw).jsonObject
        val fields=(root["form"] ?: root).jsonObject
        val draft=if("form" in root) json.decodeFromJsonElement<TaskEditorDraft>(root)
            else TaskEditorDraft(json.decodeFromJsonElement<TaskEdit>(root))
        val previous=nodes.firstOrNull { it.id==draft.form.id }
        draft.copy(form=draft.form.copy(
            lockRequired=if("lockRequired" in fields) draft.form.lockRequired else previous?.lockRequired ?: false,
            projectId=if("projectId" in fields) draft.form.projectId else previous?.projectId,
            companionId=if("companionId" in fields) draft.form.companionId else previous?.companionId,
            sendToDevice=if("sendToDevice" in fields) draft.form.sendToDevice else previous?.sendToDevice ?: true,
            voyageGoalId=if("voyageGoalId" in fields) draft.form.voyageGoalId else previous?.voyageGoalId,
            plannedMinutes=if("plannedMinutes" in fields) draft.form.plannedMinutes else previous?.plannedMinutes ?: 25,
        ))
    }.getOrNull()
}

data class TaskWorkspace(val lists: List<TaskListEntity> = emptyList(), val nodes: List<TaskNodeEntity> = emptyList(),
    val occurrences: List<TaskOccurrenceEntity> = emptyList(), val templates: List<RecurrenceTemplateEntity> = emptyList(),
    val queue: List<QueuedTaskEntity> = emptyList()) {
    val activeLists get() = lists.filter { it.deletedAt == null }
    val activeNodes by lazy { nodes.filter { it.deletedAt == null } }
    private val activeChildren by lazy { activeNodes.groupBy { it.parentId } }
    private val byId by lazy { nodes.associateBy { it.id } }
    private val byNodeOccurrences by lazy { occurrences.filter { it.deletedAt == null }.groupBy { it.nodeId } }
    fun children(id: String?) = activeChildren[id].orEmpty()
    private fun parents(id:String):List<TaskNodeEntity> {
        val result=mutableListOf<TaskNodeEntity>();var parent=byId[id]?.parentId;val seen=mutableSetOf(id)
        while(parent!=null && seen.add(parent)) { val node=byId[parent] ?: break;result.add(node);parent=node.parentId };return result.asReversed()
    }
    fun depth(id: String): Int = parents(id).size + 1
    fun path(id: String): String = parents(id).joinToString(" / ") { it.title }
    fun leafOccurrences(id: String, date: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): List<TaskOccurrenceEntity> {
        val root=byId[id]?.takeIf { it.deletedAt == null } ?: return emptyList();val pending=ArrayDeque<TaskNodeEntity>();pending.add(root);val leaves=mutableListOf<String>()
        while(pending.isNotEmpty()) { val node=pending.removeFirst();val children=children(node.id);if(children.isEmpty()) leaves.add(node.id) else children.forEach(pending::addLast) }
        return leaves.flatMap { byNodeOccurrences[it].orEmpty() }.filter { it.scheduledDate == null || it.scheduledDate == date.toString() }
    }
    fun isCompleted(id: String, date: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): Boolean = leafOccurrences(id, date).let { it.isNotEmpty() && it.all { o -> o.status == "COMPLETED" } }
    /** Aggregate each subtree once; missing occurrences do not turn an empty group into completed. */
    fun completionStates(date: LocalDate): Map<String, Boolean> {
        val day = date.toString()
        val counts = mutableMapOf<String, Pair<Int, Int>>()
        val visiting = mutableSetOf<String>()
        fun summarize(id: String): Pair<Int, Int> {
            counts[id]?.let { return it }
            check(visiting.add(id)) { "任务树不能成环" }
            val children = children(id)
            val result = if (children.isEmpty()) {
                val relevant = byNodeOccurrences[id].orEmpty().filter { it.scheduledDate == null || it.scheduledDate == day }
                relevant.size to relevant.count { it.status == "COMPLETED" }
            } else {
                var total = 0; var completed = 0
                children.forEach { child -> val result = summarize(child.id); total += result.first; completed += result.second }
                total to completed
            }
            visiting.remove(id); counts[id] = result
            return result
        }
        return activeNodes.associate { node ->
            val summary = summarize(node.id)
            node.id to (summary.first > 0 && summary.first == summary.second)
        }
    }
    fun currentOccurrence(id: String, date: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): TaskOccurrenceEntity? = byNodeOccurrences[id].orEmpty().firstOrNull { it.scheduledDate == date.toString() } ?: byNodeOccurrences[id].orEmpty().firstOrNull { it.scheduledDate == null }
}

@Serializable data class DeviceTaskSummary(val occurrenceId: String, val nodeId: String, val title: String,
    val listName: String, val ancestorPath: String, val priority: Int, val completed: Boolean,
    val taskRevision: Long, val completionVersion: Long, val scheduledDate: String? = null,
    val lockRequired: Boolean = false, val projectId: String? = null, val companionId: String? = null,
    val voyageGoalId: String? = null, val plannedMinutes: Int = 25)
@Serializable data class TaskQueueSnapshot(val taskRevision: Long, val items: List<DeviceTaskSummary>, val selectedCount: Int, val capacity: Int)
data class TaskTimeSummary(val directSeconds: Long = 0, val descendantSeconds: Long = 0) {
    val totalSeconds: Long get() = Math.addExact(directSeconds,descendantSeconds)
}
class QueueCapacityException(val selectedCount: Int, val capacity: Int) : IllegalArgumentException("已选择 $selectedCount 项，设备最多可接收 $capacity 项；请减少固定项或今日安排")
class CompletionConfirmationRequired(val leafCount: Int) : IllegalStateException("请确认完成或重开其下 $leafCount 项")
class StaleTaskException : IllegalStateException("任务已更新，请重新打开后保存")

/** Pure invariants used by both repository mutations and backup validation. */
object TaskRules {
    fun unicodeLength(value: String) = value.codePointCount(0, value.length)
    fun validateEdit(edit: TaskEdit) {
        require(unicodeLength(edit.title.trim()) in 1..120) { "标题需要 1～120 个字符" }
        require(unicodeLength(edit.note) <= 5000) { "备注最多 5000 个字符" }
        require(edit.priority in 0..3) { "优先级无效" }
        edit.planDate?.let { LocalDate.parse(it) }; edit.dueDate?.let { LocalDate.parse(it) }
        require(edit.plannedMinutes in 1..120) { "专注时长需要 1～120 分钟" }
        listOfNotNull(edit.projectId, edit.companionId, edit.voyageGoalId).forEach {
            require(it.matches(Regex("[a-z][a-z0-9_-]{0,63}"))) { "建设目标或伙伴标识无效" }
        }
    }
    fun ancestors(nodes: List<TaskNodeEntity>, id: String): List<TaskNodeEntity> {
        val byId = nodes.associateBy { it.id }; val seen = mutableSetOf(id); val result = mutableListOf<TaskNodeEntity>()
        var parent = byId[id]?.parentId
        while (parent != null) {
            require(seen.add(parent)) { "任务树不能成环" }
            val node = requireNotNull(byId[parent]) { "父任务不存在" }; result.add(node); parent = node.parentId
        }
        return result.asReversed()
    }
    fun subtree(nodes: List<TaskNodeEntity>, id: String): List<TaskNodeEntity> {
        val byParent = nodes.groupBy { it.parentId }; val root = nodes.firstOrNull { it.id == id } ?: return emptyList()
        val result = mutableListOf<TaskNodeEntity>(); val seen = mutableSetOf<String>(); val pending = ArrayDeque<TaskNodeEntity>(); pending.add(root)
        while (pending.isNotEmpty()) { val node = pending.removeFirst(); require(seen.add(node.id)) { "任务树不能成环" }; result.add(node); byParent[node.id].orEmpty().forEach(pending::addLast) }
        return result
    }
    fun validateTree(nodes: List<TaskNodeEntity>) {
        val byId = nodes.associateBy { it.id }; require(byId.size == nodes.size) { "任务 ID 重复" }
        nodes.forEach { node ->
            val seen=mutableSetOf(node.id);var parentId=node.parentId;var depth=1
            while(parentId != null) {
                require(seen.add(parentId)) { "任务树不能成环" }
                val parent=requireNotNull(byId[parentId]) { "父任务不存在" }
                require(++depth<=5) { "任务最多支持 5 层" }
                require(parent.listId == node.listId) { "子树必须属于同一清单" }
                if(node.deletedAt == null) require(parent.deletedAt == null) { "请先恢复父任务" }
                parentId=parent.parentId
            }
        }
    }
    fun occurrenceId(nodeId: String, scheduledDate: String? = null): String = UUID.nameUUIDFromBytes("studypal:$nodeId:${scheduledDate ?: "once"}".toByteArray(Charsets.UTF_8)).toString()
    fun due(template: RecurrenceTemplateEntity, date: LocalDate): Boolean {
        val d = date.toString()
        return template.enabled && d >= template.startDate && d >= template.effectiveFrom &&
            (template.endDate == null || d <= template.endDate) && (template.effectiveUntil == null || d < template.effectiveUntil) &&
            (template.frequency == "DAILY" || date.dayOfWeek.value.toString() in template.weekdays.split(","))
    }
}
