package com.example.studyrpg.feature.tasks

import com.example.studyrpg.core.database.TaskNodeEntity
import java.time.LocalDate

data class TaskChildProgress(val completed: Int, val total: Int)
data class TaskCompletionImpact(val affected: Int, val unchanged: Int)
data class TaskTreeRow(
    val node: TaskNodeEntity,
    val title: String,
    val depth: Int,
    val isParent: Boolean,
    val completed: Boolean,
    val expanded: Boolean,
    val childProgress: TaskChildProgress?,
    val breadcrumb: String?,
    val rootGroupStart: Boolean,
    val lastSibling: Boolean,
    val continuingAncestorLevels: List<Int>,
)

/** Reuse the expensive projection while expanding groups or paging through the visible rows. */
class PreparedTaskTree internal constructor(
    private val rows: List<TaskTreeRow>,
    workspace: TaskWorkspace,
    private val flat: Boolean,
) {
    private val ancestorIds: Map<String, List<String>> = if (flat) emptyMap() else {
        val nodes = workspace.nodes.associateBy { it.id }
        rows.associate { row ->
            val parents = mutableListOf<String>()
            val seen = mutableSetOf(row.node.id)
            var parent = row.node.parentId
            while (parent != null && seen.add(parent)) {
                parents.add(parent)
                parent = nodes[parent]?.parentId
            }
            row.node.id to parents
        }
    }
    fun visible(collapsed: Set<String>, limit: Int = Int.MAX_VALUE): List<TaskTreeRow> {
        require(limit >= 0)
        return rows.asSequence()
            .filter { flat || ancestorIds[it.node.id].orEmpty().none(collapsed::contains) }
            .take(limit)
            .map { if (it.isParent) it.copy(expanded = it.node.id !in collapsed) else it }
            .toList()
    }
}

/** Display projection only: filtering and collapsing never mutate tasks or completion state. */
object TaskTreePresentation {
    fun prepare(workspace: TaskWorkspace, filter: Int, query: String, listId: String?,
        manual: Boolean, trash: Boolean, date: LocalDate): PreparedTaskTree =
        PreparedTaskTree(rows(workspace, filter, query, listId, emptySet(), manual, trash, date),
            workspace, trash || query.trim().isNotEmpty())

    fun indentStepDp(widthDp: Float, fontScale: Float): Int = if(widthDp < 360f || fontScale >= 1.5f) 12 else 20

    fun completionImpact(workspace: TaskWorkspace, id: String, complete: Boolean, date: LocalDate): TaskCompletionImpact {
        val instances=workspace.leafOccurrences(id,date)
        val affected=instances.count { (it.status == "COMPLETED") != complete }
        return TaskCompletionImpact(affected,instances.size-affected)
    }

    fun rows(workspace: TaskWorkspace, filter: Int, query: String, listId: String?, collapsed: Set<String>,
        manual: Boolean, trash: Boolean, date: LocalDate): List<TaskTreeRow> {
        val nodes=if(trash) workspace.nodes.filter { it.deletedAt != null } else workspace.activeNodes
        val byId=nodes.associateBy { it.id }
        val sorted=if(manual) nodes.sortedWith(compareBy<TaskNodeEntity> { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id })
            else nodes.sortedWith(compareByDescending<TaskNodeEntity> { it.priority }.thenBy { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id })
        val byParent=sorted.groupBy { it.parentId }
        val complete = workspace.completionStates(date)
        val search=query.trim()
        val flat=trash || search.isNotEmpty()
        val selected: List<TaskNodeEntity> = when {
            trash -> sorted.filter { it.parentId == null || it.parentId !in byId }
            search.isNotEmpty() -> sorted.filter { node ->
                (listId == null || node.listId == listId) &&
                    (node.title.contains(search,true) || node.note.contains(search,true) || workspace.currentOccurrence(node.id,date)?.let { it.titleSnapshot.contains(search,true) || it.noteSnapshot.contains(search,true) } == true)
            }
            else -> {
                val matching=sorted.filter { node ->
                    (listId == null || node.listId == listId) && when(filter) {
                        2 -> complete[node.id] == true
                        1 -> true
                        else -> complete[node.id] != true && ((node.planDate != null && node.planDate <= date.toString()) || (node.dueDate != null && node.dueDate <= date.toString()) || workspace.currentOccurrence(node.id,date)?.scheduledDate == date.toString())
                    }
                }.map { it.id }.toMutableSet()
                matching.toList().forEach { id ->
                    var parent=byId[id]?.parentId
                    val seen=mutableSetOf(id)
                    while(parent != null && seen.add(parent)) { matching.add(parent);parent=byId[parent]?.parentId }
                }
                buildList {
                    fun append(parent: String?) {
                        byParent[parent].orEmpty().filter { it.id in matching }.forEach { node ->
                            add(node)
                            if(node.id !in collapsed) append(node.id)
                        }
                    }
                    append(null)
                }
            }
        }
        val visibleChildren=selected.groupBy { it.parentId }
        val lists=workspace.lists.associateBy { it.id }
        fun ancestorsOf(node: TaskNodeEntity): List<TaskNodeEntity> {
            val result=mutableListOf<TaskNodeEntity>();val seen=mutableSetOf(node.id)
            var parent=node.parentId
            while(parent != null && seen.add(parent)) {
                val ancestor=byId[parent] ?: break
                result.add(ancestor);parent=ancestor.parentId
            }
            return result.asReversed()
        }
        return selected.mapIndexed { index,node ->
            val children=workspace.children(node.id)
            val ancestors=if(flat) emptyList() else ancestorsOf(node)
            TaskTreeRow(node,
                if(children.isNotEmpty()) node.title else workspace.currentOccurrence(node.id,date)?.titleSnapshot ?: node.title,
                if(flat) 1 else ancestors.size+1,
                children.isNotEmpty(),complete[node.id] == true,node.id !in collapsed,
                children.takeIf { it.isNotEmpty() }?.let { TaskChildProgress(it.count { child -> complete[child.id] == true },it.size) },
                if(search.isNotEmpty()) listOfNotNull(lists[node.listId]?.name,workspace.path(node.id).ifBlank { null }).joinToString(" / ") else null,
                !flat && node.parentId == null && index>0,
                visibleChildren[node.parentId]?.lastOrNull()?.id == node.id,
                ancestors.drop(1).mapIndexedNotNull { level,ancestor -> if(visibleChildren[ancestor.parentId]?.lastOrNull()?.id != ancestor.id) level else null },
            )
        }
    }
}
