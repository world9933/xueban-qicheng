package com.example.studyrpg.feature.tasks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.studyrpg.app.*
import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.core.database.TaskDraftEntity
import com.example.studyrpg.core.game.GameContent
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TasksScreen(
    controller: AppController,
    queueStatus: String? = null,
    deviceTaskIds: Set<String> = emptySet(),
    onOpenDevice: (() -> Unit)? = null,
    learningContext: TaskLearningContext? = null,
    simpleTaskEditor: Boolean = controller.profile == "expedition-first",
) {
    val workspace = controller.state.tasks
    var filter by rememberSaveable { mutableIntStateOf(if(simpleTaskEditor) 1 else 0) }
    var query by rememberSaveable { mutableStateOf("") }
    var listId by rememberSaveable { mutableStateOf<String?>(null) }
    var collapsed by rememberSaveable { mutableStateOf(listOf<String>()) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var editorGeneration by rememberSaveable { mutableIntStateOf(0) }
    var childParent by rememberSaveable { mutableStateOf<String?>(null) }
    var details by rememberSaveable { mutableStateOf<String?>(null) }
    var manage by rememberSaveable { mutableStateOf(false) }
    var trash by rememberSaveable { mutableStateOf(false) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var completion by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var historyOccurrenceId by rememberSaveable { mutableStateOf<String?>(null) }
    var justSaved by rememberSaveable { mutableStateOf(false) }
    val today = AppController.today()
    val expedition = controller.profile.startsWith("expedition-")
    val plannedIds = remember(workspace, today) {
        val pinned = workspace.queue.map { it.occurrenceId }.toSet()
        val leaves = workspace.activeNodes.filter { workspace.children(it.id).isEmpty() }.associateBy { it.id }
        workspace.occurrences.asSequence().filter { occurrence ->
            val node = leaves[occurrence.nodeId]
            node != null && node.sendToDevice && occurrence.deletedAt == null && occurrence.status == "OPEN" &&
                (occurrence.id in pinned || occurrence.scheduledDate?.let { it <= today } == true ||
                    (occurrence.scheduledDate == null && (node.planDate?.let { it <= today } == true ||
                        node.dueDate?.let { it <= today } == true)))
        }.map { it.nodeId }.toSet()
    }
    val savedDraft by controller.tasks.observeDraft("editor").collectAsState(initial = null)
    LaunchedEffect(Unit) { controller.tasks.generateOccurrences() }
    LaunchedEffect(workspace.activeLists.map { it.id }) { if(listId != null && workspace.activeLists.none { it.id == listId }) listId=null }
    var rowLimit by rememberSaveable(filter, query, listId, manual, trash) { mutableIntStateOf(50) }
    val projection by produceState<PreparedTaskTree?>(null, workspace, filter, query, listId, manual, trash, today) {
        value = withContext(Dispatchers.Default) {
            TaskTreePresentation.prepare(workspace,filter,query,listId,manual,trash,LocalDate.parse(today))
        }
    }
    val page = remember(projection, collapsed, rowLimit) { projection?.visible(collapsed.toSet(), rowLimit + 1).orEmpty() }
    val visible = if (page.size > rowLimit) page.take(rowLimit) else page
    val hasMoreRows = page.size > rowLimit
    val historicOccurrences=remember(workspace,filter,query,listId,trash,today) {
        if(filter!=2 || trash) emptyList() else {
            val nodes=workspace.activeNodes.associateBy { it.id }
            workspace.occurrences.filter { o->o.status=="COMPLETED" && o.deletedAt==null && o.scheduledDate!=null && o.scheduledDate!=today && nodes[o.nodeId]?.let { listId==null || it.listId==listId }==true && (query.isBlank() || o.titleSnapshot.contains(query,true) || o.noteSnapshot.contains(query,true)) }.sortedByDescending { it.scheduledDate }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide=maxWidth>=840.dp
    val indentStep=TaskTreePresentation.indentStepDp(maxWidth.value,LocalDensity.current.fontScale).dp
    Row(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 20.dp).testTag("task-workspace"), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        item(key="task-heading") {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (trash) "回收站" else if(simpleTaskEditor) "学习任务" else "学习计划", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if(!simpleTaskEditor || trash) Text(if (trash) "删除后保留 30 天，学习历史始终保留。" else "把下一次投入，安排成能开始的一步。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { manage = true }) { Icon(Icons.Outlined.FolderOpen, "管理清单") }
        }
        }
        if (!trash) {
            if (expedition) item(key = "device-study-queue") {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().testTag("task-device-queue")) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.DeveloperBoard, null, Modifier.size(20.dp))
                            Text("${if(simpleTaskEditor) "设备任务" else "今日待学"} · ${plannedIds.size} 项", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        }
                        Text(queueStatus ?: "任务安排保存在手机，连接设备后自动同步。", style = MaterialTheme.typography.bodySmall)
                        if(!simpleTaskEditor) Text(if(controller.profile == "expedition-first") "在终端屏幕选择任务并开始专注，结束后回传学习记录。" else if(learningContext!=null) "在设备选择任务、检测放机并开始。每段投入留下航迹，也为基地和伙伴带来改变。" else "在设备的「学习」中选择任务并开始。学习积累航能，探索由你安排。",
                            style = MaterialTheme.typography.bodySmall)
                        if(justSaved) Text("任务已保存 · 是否已到设备请看上方同步状态",style=MaterialTheme.typography.labelMedium)
                        if (onOpenDevice != null) TextButton(onClick = onOpenDevice, contentPadding = PaddingValues(horizontal = 0.dp)) {
                            Text("查看设备学习列表")
                            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.padding(start = 6.dp).size(18.dp))
                        }
                    }
                }
            }
            item(key="task-filters") {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (if(simpleTaskEditor) listOf(1 to "待办",2 to "已完成") else listOf(0 to "今日",1 to "全部",2 to "已完成")).forEach { (i,label) -> FilterChip(filter == i, onClick = { filter = i }, label = { Text(label) }) }
                IconButton(onClick = { manual = !manual }) { Icon(Icons.Outlined.Sort, if (manual) "改为优先级排序" else "改为人工排序") }
            }
            }
            item(key="task-search") {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("搜索标题和备注") }, leadingIcon = { Icon(Icons.Outlined.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "清空搜索") } })
            }
            item(key="task-lists") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                FilterChip(listId == null, onClick = { listId = null }, label = { Text("所有清单") })
                workspace.activeLists.forEach { list -> FilterChip(listId == list.id, onClick = { listId = list.id }, label = { Text(list.name) }) }
            }
            }
            item(key="task-actions") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${if (hasMoreRows) "已显示 " else ""}${visible.size} 项 · ${if (manual) "人工排序" else "优先级排序"}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton(onClick = { editor = "new"; childParent = null }, enabled = workspace.activeLists.isNotEmpty()) { Icon(Icons.Outlined.Add, null); Text("添加任务") }
            }
            }
            if (savedDraft != null && editor == null) item(key="task-draft") { TextButton(onClick = { editor = "draft" }) { Text("继续上次未保存的草稿") } }
        } else item(key="task-back") { TextButton(onClick = { trash = false }) { Text("返回任务") } }
            if (visible.isEmpty() && historicOccurrences.isEmpty()) item { EmptyPanel(if (query.isNotEmpty()) "没有找到匹配的任务" else if (trash) "回收站是空的" else if (filter == 2) "完成的事会留在这里" else "安排第一项学习", if (trash) "删除任务后可在这里恢复整个子树。" else if (expedition) "只写标题就能添加，连接设备后同步到学习列表。" else "只写标题就能添加；需要时再补充日期、备注和子任务。", Icons.Outlined.Checklist) }
            items(visible, key = { it.node.id }) { row ->
                val node=row.node
                val auxiliary=listOfNotNull(if(node.priority>0) listOf("","低优先级","中优先级","高优先级")[node.priority] else null,
                    node.dueDate?.let { "截止 $it" },if(workspace.templates.any { it.nodeId == node.id && it.enabled }) "重复" else null,
                    if (expedition && !row.isParent && node.id in plannedIds) {
                        if (node.id in deviceTaskIds) "已到设备" else "待同步到设备"
                    } else null,
                    if(learningContext!=null && !row.isParent) {
                        (if(node.lockRequired) "盒锁学习" else "普通学习") + if(!node.sendToDevice) " · 仅保存" else ""
                    } else null).joinToString(" · ")
                TaskTreeItem(row,indentStep,query.isNotBlank(),trash,controller.state.busy,auxiliary,
                    !controller.profile.startsWith("expedition-") && workspace.currentOccurrence(node.id)?.rewardState == "PENDING_DEVICE",
                    onToggle={collapsed=if(node.id in collapsed) collapsed-node.id else collapsed+node.id},
                    onOpen={details=node.id},onComplete={controller.complete(node.id,it)},
                    onBatchComplete={completion=node.id to it},
                    onRestore={controller.action("已恢复任务及子项") { controller.tasks.restore(node.id) }})
            }
            if (hasMoreRows) item(key = "task-load-next-page") {
                OutlinedButton(onClick = { rowLimit += 50 }, modifier = Modifier.fillMaxWidth().testTag("task-load-more")) { Text("显示接下来的 50 项") }
            }
            if(historicOccurrences.isNotEmpty()) item { Text("过去完成的重复实例",Modifier.padding(top=18.dp,bottom=8.dp),style=MaterialTheme.typography.titleMedium) }
            items(historicOccurrences,key={"history-${it.id}"}) { occurrence -> ListItem(modifier=Modifier.clickable { historyOccurrenceId=occurrence.id },headlineContent={Text(occurrence.titleSnapshot)},supportingContent={Text("${occurrence.scheduledDate} · ${occurrence.listNameSnapshot}")},leadingContent={Icon(Icons.Outlined.CheckCircle,null)}) }
    }
    if(wide) {
        VerticalDivider()
        Box(Modifier.width(360.dp).fillMaxHeight()) {
            val selected=workspace.activeNodes.firstOrNull { it.id == details }
            if(selected == null) EmptyPanel("留一点空间给细节","选择左侧任务，查看备注、累计投入，或继续拆成小步。",Icons.Outlined.MenuBook)
            else TaskDetails(controller,selected,onDismiss={details=null},onEdit={editor=selected.id;childParent=null},onChild={childParent=selected.id;editor="new"},embedded=true)
        }
    }
    }
    completion?.let { (id, checked) ->
        val impact=TaskTreePresentation.completionImpact(workspace,id,checked,LocalDate.parse(today))
        AlertDialog(onDismissRequest={completion=null},title={Text(if(checked) "完成整个任务组？" else "重新打开任务组？")},
            text={Text("${workspace.nodes.firstOrNull { it.id == id }?.title.orEmpty()}\n将${if(checked) "完成" else "重新打开"} ${impact.affected} 项子任务。${if(impact.unchanged>0) "另有 ${impact.unchanged} 项状态不变。" else ""}\n范围包含全部层级中当前可执行的实例，保留已有学习记录和奖励状态。")},
            confirmButton={TextButton(onClick={controller.complete(id,checked,true);completion=null},enabled=!controller.state.busy && impact.affected>0) { Text("确认") }},
            dismissButton={TextButton(onClick={completion=null}) { Text("取消") }})
    }
    if (manage) ListManager(controller, onTrash = { trash = true; manage = false }, onDismiss = { manage = false })
    workspace.occurrences.firstOrNull { it.id == historyOccurrenceId }?.let { occurrence -> AlertDialog(onDismissRequest={historyOccurrenceId=null},title={Text(occurrence.titleSnapshot)},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) { Text("${occurrence.scheduledDate} · ${occurrence.listNameSnapshot}\n${occurrence.ancestorPathSnapshot}");Text(occurrence.noteSnapshot.ifBlank { "没有备注" });Text(if(occurrence.rewardState=="AWARDED") "完成奖励已领取，重开不会重复发放。" else "历史实例与学习记录已保留。") }},confirmButton={TextButton(onClick={historyOccurrenceId=null}) { Text("关闭") }},dismissButton={TextButton(onClick={controller.action { controller.tasks.completeOccurrence(occurrence.id,false,occurrence.completionVersion);historyOccurrenceId=null }}) { Text("重开此实例") }}) }
    if(!wide) details?.let { id -> workspace.nodes.firstOrNull { it.id == id }?.let { node -> TaskDetails(controller, node, onDismiss = { details = null }, onEdit = { editor = node.id; childParent = null; details = null }, onChild = { childParent = node.id; editor = "new"; details = null }) } }
    editor?.let { key ->
        val existing = workspace.nodes.firstOrNull { it.id == key }
        val restoredDraft = if(key == "draft") savedDraft?.let { TaskDraftCompatibility.restore(it.payload,workspace.nodes) } else null
        val restored = restoredDraft?.form
        val initial = restored ?: existing?.let { TaskEdit(it.id, it.listId, it.parentId, it.title, it.note, it.priority, it.planDate, it.dueDate, it.sortOrder, it.revision,it.lockRequired,it.projectId,it.companionId,it.sendToDevice,it.voyageGoalId,it.plannedMinutes) }
            ?: TaskEdit(listId = childParent?.let { p -> workspace.nodes.firstOrNull { it.id == p }?.listId } ?: listId ?: workspace.activeLists.firstOrNull()?.id.orEmpty(), parentId = childParent, title = "", planDate = today, lockRequired = true)
        androidx.compose.runtime.key(key,editorGeneration) { TaskEditor(controller, initial, restoredDraft, simple=simpleTaskEditor, learningContext=learningContext, canOpenDevice=onOpenDevice!=null, onDismiss = { editor = null }, onSaved = { more, saved, openDevice ->
            justSaved=true
            if(learningContext!=null && (!saved.sendToDevice || saved.planDate?.let{it>today}==true)) filter=1
            if(more) { editor="new";editorGeneration++ } else editor=null
            if(openDevice) onOpenDevice?.invoke()
        }) }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable private fun TaskDetails(controller: AppController, node: TaskNodeEntity, onDismiss: () -> Unit, onEdit: () -> Unit, onChild: () -> Unit, embedded: Boolean = false) {
    val ws = controller.state.tasks
    val times by remember(controller) { controller.tasks.observeTaskTime() }.collectAsState(initial = emptyMap())
    val occurrence = ws.currentOccurrence(node.id)
    val queued = ws.queue.any { it.occurrenceId == occurrence?.id }
    @Composable fun content() {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if(embedded) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) { IconButton(onClick=onDismiss) { Icon(Icons.Outlined.Close,"关闭任务详情") } }
            Text(ws.path(node.id), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
            Text(if(ws.children(node.id).isEmpty()) occurrence?.titleSnapshot ?: node.title else node.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text((if(ws.children(node.id).isEmpty()) occurrence?.noteSnapshot ?: node.note else node.note).ifBlank { "还没有备注。" })
            times[node.id]?.let { summary -> Text("累计设备投入 ${formatDuration(summary.totalSeconds)}"); if (ws.children(node.id).isNotEmpty() && summary.directSeconds > 0) Text("拆解前投入 ${formatDuration(summary.directSeconds)}", style = MaterialTheme.typography.bodySmall) }
                ?: Text("设备投入 0 分钟", color = MaterialTheme.colorScheme.onSurfaceVariant)
            node.planDate?.let { Text("计划日期 $it") }; node.dueDate?.let { Text("截止日期 $it") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onEdit) { Text("编辑任务") }
                OutlinedButton(onClick = onChild, enabled = ws.depth(node.id) < 5 && ws.templates.none { it.nodeId == node.id && it.enabled }) { Text("添加子任务") }
                if (occurrence != null && ws.children(node.id).isEmpty()) OutlinedButton(onClick = { controller.action(if (queued) "已移出待学" else "已加入待学，下次同步发送到设备") { controller.tasks.setQueued(occurrence.id, !queued) } }, enabled = occurrence.status != "COMPLETED") { Text(if (queued) "移出待学" else "加入待学") }
            }
            ws.children(node.id).forEach { child -> ListItem(headlineContent = { Text(child.title) }, leadingContent = { Icon(Icons.Outlined.SubdirectoryArrowRight, null) }) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                TextButton(onClick = { controller.action("已复制为新任务") { controller.tasks.copyTask(node.id, false); onDismiss() } }) { Text("复制此项") }
                TextButton(onClick = { controller.action("已复制任务及子树") { controller.tasks.copyTask(node.id, true); onDismiss() } }) { Text("复制整个子树") }
                TextButton(onClick = { controller.action("人工排序已更新") { controller.tasks.shiftSibling(node.id, -1) } }) { Text("向前排序") }
                TextButton(onClick = { controller.action("人工排序已更新") { controller.tasks.shiftSibling(node.id, 1) } }) { Text("向后排序") }
                TextButton(onClick = { controller.action("已移入回收站，可在 30 天内恢复") { controller.tasks.softDelete(node.id); onDismiss() } }) { Text("删除任务") }
            }
        }
    }
    if(embedded) Surface { content() } else ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun TaskEditor(controller: AppController, initial: TaskEdit, restored: TaskEditorDraft?, simple:Boolean, learningContext:TaskLearningContext?, canOpenDevice:Boolean, onDismiss: () -> Unit, onSaved: (Boolean,TaskEdit,Boolean) -> Unit) {
    val workspace=controller.state.tasks
    val rule=workspace.templates.filter { it.nodeId == initial.id && it.enabled }.maxByOrNull { it.ruleVersion }
    val baseline=remember { restored ?: TaskEditorDraft(initial,rule?.frequency ?: "NONE",rule?.weekdays?.split(",")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.isNotEmpty() } ?: listOf(1,2,3,4,5),rule?.endDate.orEmpty(),AppController.today()) }
    var title by rememberSaveable { mutableStateOf(initial.title) };var note by rememberSaveable { mutableStateOf(initial.note) }
    var listId by rememberSaveable { mutableStateOf(initial.listId) };var parentId by rememberSaveable { mutableStateOf(initial.parentId) }
    var priority by rememberSaveable { mutableIntStateOf(initial.priority) };var plan by rememberSaveable { mutableStateOf(initial.planDate.orEmpty()) };var due by rememberSaveable { mutableStateOf(initial.dueDate.orEmpty()) }
    var more by rememberSaveable { mutableStateOf(!simple && initial.id != null) };var discard by rememberSaveable { mutableStateOf(false) };var saving by remember { mutableStateOf(false) }
    var recurrence by rememberSaveable { mutableStateOf(baseline.recurrence) };var days by rememberSaveable { mutableStateOf(baseline.weekdays) };var end by rememberSaveable { mutableStateOf(baseline.recurrenceEnd) }
    var occurrenceDate by rememberSaveable { mutableStateOf(baseline.occurrenceDate.ifBlank { AppController.today() }) };var onlyThis by rememberSaveable { mutableStateOf(baseline.onlyThisOccurrence) }
    var lockRequired by rememberSaveable { mutableStateOf(initial.lockRequired) }
    var projectId by rememberSaveable { mutableStateOf(initial.projectId) }
    var companionId by rememberSaveable { mutableStateOf(initial.companionId) }
    var voyageGoalId by rememberSaveable { mutableStateOf(initial.voyageGoalId) }
    var plannedMinutes by rememberSaveable { mutableStateOf(initial.plannedMinutes.toString()) }
    var sendToDevice by rememberSaveable { mutableStateOf(initial.sendToDevice) }
    val form=TaskEdit(initial.id,listId,parentId,title,note,priority,plan.ifBlank { null },due.ifBlank { null },initial.sortOrder,initial.originalRevision,lockRequired,projectId,companionId,sendToDevice,voyageGoalId,if(simple) initial.plannedMinutes.coerceIn(1,120) else plannedMinutes.toIntOrNull() ?: 0)
    val draft=TaskEditorDraft(form,recurrence,days,end,occurrenceDate,onlyThis)
    val occurrence=workspace.occurrences.firstOrNull { it.nodeId == initial.id && it.scheduledDate == occurrenceDate && it.deletedAt == null }
    var occurrenceVersion by rememberSaveable(occurrenceDate) { mutableStateOf(occurrence?.completionVersion) }
    val hasRule=rule != null && initial.id != null
    suspend fun persistDraft() { controller.tasks.saveDraft(TaskDraftEntity("editor",initial.id,initial.originalRevision,GameContent.json.encodeToString(draft),System.currentTimeMillis())) }
    LaunchedEffect(draft,saving) { if(!saving && draft!=baseline) { delay(350);try { persistDraft() } catch(e:Exception) { controller.report("草稿尚未保存：${e.message}") } } }
    fun close() { if(draft != baseline) discard=true else onDismiss() }
    fun save(addAnother:Boolean,openDevice:Boolean=false) {
        if (saving || controller.state.busy) return
        controller.action {
            saving=true
            try {
                if(onlyThis && hasRule) {
                    val selected=requireNotNull(occurrence) { "此日期没有可编辑的发生实例，请选择已有日期" }
                    controller.tasks.editOccurrence(selected.id,title,note,initial.originalRevision,occurrenceVersion)
                } else controller.tasks.saveTaskWithRecurrence(form,recurrence,days.toSet(),end.ifBlank { null },if(hasRule) occurrenceDate else plan.ifBlank { AppController.today() })
                controller.tasks.clearDraft("editor");onSaved(addAnother,form,openDevice)
            } finally { saving=false }
        }
    }
    val valid=TaskRules.unicodeLength(title.trim()) in 1..120 && TaskRules.unicodeLength(note)<=5000 && !controller.state.busy && !saving
    Dialog(onDismissRequest={close()},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal=8.dp,vertical=4.dp),contentAlignment=Alignment.Center) {
        val compact=maxHeight<480.dp || maxWidth<360.dp
        Surface(Modifier.widthIn(max=760.dp).fillMaxWidth().fillMaxHeight(if(compact) 1f else .94f),shape=MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(horizontal=if(compact) 12.dp else 20.dp,vertical=if(compact) 8.dp else 20.dp),verticalArrangement=Arrangement.spacedBy(if(compact) 8.dp else 12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) { Text(if(initial.id == null) "写下一件小事" else "编辑任务",Modifier.weight(1f),style=if(compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge);IconButton(onClick={close()}) { Icon(Icons.Outlined.Close,"关闭编辑") } }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(hasRule) {
                        Selector("修改范围",if(onlyThis) "ONCE" else "FUTURE",listOf("ONCE" to "仅本次","FUTURE" to "本次及以后")) { selected ->
                            onlyThis=selected == "ONCE"
                            if(onlyThis) occurrence?.let { title=it.titleSnapshot;note=it.noteSnapshot;occurrenceVersion=it.completionVersion }
                        }
                        if(onlyThis) Selector("发生日期",occurrenceDate,workspace.occurrences.filter { it.nodeId == initial.id && it.scheduledDate != null && it.deletedAt == null }.sortedByDescending { it.scheduledDate }.map { it.scheduledDate!! to (it.scheduledDate+if(it.status == "COMPLETED") " · 已完成" else "") }) { date ->
                            occurrenceDate=date;workspace.occurrences.firstOrNull { it.nodeId == initial.id && it.scheduledDate == date }?.let { title=it.titleSnapshot;note=it.noteSnapshot }
                        } else OutlinedTextField(occurrenceDate,{occurrenceDate=it},label={Text("从此日期生效（YYYY-MM-DD）")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        Text(if(onlyThis) "只修改所选实例的标题和备注，既有学习记录快照保留。" else "从所选日期建立新规则版本；已完成、已同步及已有学习记录的实例保留。",style=MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(title,{title=it},label={Text("任务标题")},modifier=Modifier.fillMaxWidth(),minLines=if(simple) 1 else 2,singleLine=simple,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),keyboardActions=KeyboardActions(onDone={if(valid) save(false)}),supportingText={Text("${TaskRules.unicodeLength(title)} / 120")},isError=TaskRules.unicodeLength(title)>120)
                    if(learningContext!=null && !onlyThis && !simple) {
                        Text("学习安排",style=MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            FilterChip(sendToDevice && plan==AppController.today(),{sendToDevice=true;plan=AppController.today()},label={Text("今天学习")})
                            FilterChip(sendToDevice && plan>AppController.today(),{sendToDevice=true;plan=LocalDate.parse(AppController.today()).plusDays(1).toString();more=true},label={Text("以后学习")})
                            FilterChip(!sendToDevice,{sendToDevice=false;plan=""},label={Text("仅保存")},modifier=Modifier.testTag("task-save-only"))
                        }
                        if(!sendToDevice) Text("保留任务，暂不发送到设备。",style=MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Icon(if(lockRequired)Icons.Outlined.Lock else Icons.Outlined.LockOpen,null)
                            Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                                Text("使用盒锁",fontWeight=FontWeight.SemiBold)
                                Text(if(lockRequired)"验证放入与锁定后，获得1.5倍航能及晶核进度。"else"普通专注保留真实航迹，结束后有概率发现核晶奇遇线索。",style=MaterialTheme.typography.bodySmall)
                            }
                            Switch(lockRequired,{lockRequired=it},modifier=Modifier.testTag("task-lock-required"))
                        }
                        OutlinedTextField(plannedMinutes,{if(it.length<=3&&it.all(Char::isDigit))plannedMinutes=it},label={Text("专注时长（1～120分钟）")},singleLine=true,modifier=Modifier.testTag("task-planned-minutes"))
                        Selector("航行目标",voyageGoalId.orEmpty(),listOf("" to "自由测绘","beacon_calibration" to "航标校准 · 25分钟","sample_restoration" to "样本复原 · 60分钟","signal_analysis" to "信号解析 · 90分钟","deep_echo" to "深空回声 · 150分钟验证盒锁")){voyageGoalId=it.ifBlank{null}}
                        Selector("支持项目",projectId.orEmpty(),listOf("" to "跟随${learningContext.currentProjectLabel}")+learningContext.projects) { projectId=it.ifBlank { null } }
                        Selector("同行伙伴",companionId.orEmpty(),listOf("" to "跟随${learningContext.currentCompanionLabel}")+learningContext.companions) { companionId=it.ifBlank { null } }
                        Text("目标与伙伴在设备开始专注航行时固定；修改任务不会改写已产生的投入。",style=MaterialTheme.typography.bodySmall)
                    }
                    if(simple && !onlyThis) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("使用盒锁", Modifier.weight(1f), fontWeight=FontWeight.SemiBold)
                        Switch(lockRequired,{lockRequired=it},modifier=Modifier.testTag("task-lock-required"))
                    }
                    if(!more) TextButton(onClick={more=true}) { Text(if(simple) "更多：备注与任务设置" else "更多：备注、日期、清单与重复") }
                    if(more || onlyThis) OutlinedTextField(note,{note=it},label={Text("备注")},modifier=Modifier.fillMaxWidth(),minLines=3,supportingText={Text("${TaskRules.unicodeLength(note)} / 5000")},isError=TaskRules.unicodeLength(note)>5000)
                    if(more && !onlyThis) {
                        Selector("清单",listId,workspace.activeLists.map { it.id to it.name }) { listId=it;parentId=null }
                        if(workspace.activeLists.none { it.id == listId }) Text("原清单已删除，请选择可用清单。",color=MaterialTheme.colorScheme.error)
                        val excluded=initial.id?.let { TaskRules.subtree(workspace.activeNodes,it).map { n->n.id }.toSet() }.orEmpty()
                        Selector("父任务",parentId ?: "",listOf("" to "无父任务")+workspace.activeNodes.filter { it.listId == listId && it.id !in excluded && workspace.depth(it.id)<5 && workspace.templates.none { t->t.nodeId == it.id && t.enabled } }.map { it.id to (workspace.path(it.id).let { p->if(p.isBlank()) "" else "$p / " }+it.title) }) { parentId=it.ifBlank { null } }
                        Text("优先级",style=MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("无","低","中","高").forEachIndexed { i,label->FilterChip(priority==i,onClick={priority=i},label={Text(label)}) } }
                        if(!simple || hasRule) {
                        OutlinedTextField(plan,{plan=it},label={Text("计划日期（YYYY-MM-DD，可留空）")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        FlowRow { TextButton(onClick={plan=AppController.today()}) { Text("安排今天") };TextButton(onClick={plan=""}) { Text("暂不安排日期") } }
                        }
                        OutlinedTextField(due,{due=it},label={Text("截止日期（YYYY-MM-DD，可留空）")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        if((!simple || hasRule) && workspace.children(initial.id ?: "new").isEmpty()) {
                            Selector("重复规则",recurrence,listOf("NONE" to "不重复","DAILY" to "每天","WEEKLY" to "每周指定星期")) { recurrence=it }
                            if(recurrence == "WEEKLY") FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) { (1..7).forEach { day->FilterChip(day in days,onClick={days=if(day in days) days-day else days+day},label={Text(listOf("一","二","三","四","五","六","日")[day-1])}) } }
                            if(recurrence != "NONE") { Text("计划日期作为重复开始日。",style=MaterialTheme.typography.bodySmall);OutlinedTextField(end,{end=it},label={Text("重复结束日期（可留空）")},singleLine=true,modifier=Modifier.fillMaxWidth()) }
                        }
                    }
                    if(initial.id == null && !simple) TextButton(onClick={save(true)},enabled=valid,modifier=Modifier.fillMaxWidth()) { Text("保存并再添加一项") }
                }
                Button(onClick={save(false)},enabled=valid,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("TaskSave")) { Text(if(saving) "正在保存…" else if(onlyThis) "保存本次实例" else "保存任务") }
                if(!simple && learningContext!=null && canOpenDevice && sendToDevice && plan.isNotBlank() && plan<=AppController.today()) {
                    OutlinedButton(onClick={save(false,true)},enabled=valid,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("V5SaveAndViewDevice")) { Text("保存并查看设备") }
                }
            }
        }
        }
        BackHandler { close() }
    }
    if(discard) AlertDialog(onDismissRequest={discard=false},title={Text("保留这份草稿？")},text={Text("标题、日期和重复设置都会一起保留，下次可以继续编辑。")},confirmButton={TextButton(onClick={controller.action { persistDraft();discard=false;onDismiss() }}) { Text("保留草稿并返回") }},dismissButton={TextButton(onClick={controller.action { saving=true;controller.tasks.clearDraft("editor");discard=false;onDismiss() }}) { Text("放弃改动") }})
}
@Composable private fun Selector(label: String, selected: String, options: List<Pair<String, String>>, onSelected: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box { OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text("$label：${options.firstOrNull { it.first == selected }?.second ?: "请选择"}", Modifier.weight(1f)); Icon(Icons.Outlined.ExpandMore, null) }; DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 280.dp)) { options.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { onSelected(id); open = false }) } } }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable private fun ListManager(controller: AppController, onTrash: () -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }; var editing by rememberSaveable { mutableStateOf<String?>(null) }; var color by rememberSaveable { mutableLongStateOf(0xFF67958A) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("学习清单", style = MaterialTheme.typography.titleLarge)
            controller.state.tasks.lists.forEach { list ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(list.name + if (list.deletedAt != null) "（已删除）" else "", Modifier.weight(1f))
                    if (list.deletedAt == null) { IconButton(onClick = { editing = list.id; name = list.name; color = list.color }) { Icon(Icons.Outlined.Edit, "编辑${list.name}") }; IconButton(onClick = { controller.action("清单及任务已移入回收站") { controller.tasks.deleteList(list.id) } }) { Icon(Icons.Outlined.DeleteOutline, "删除清单${list.name}") } }
                    else TextButton(onClick = { controller.action("已恢复清单") { controller.tasks.restoreList(list.id) } }) { Text("恢复") }
                }
            }
            OutlinedTextField(name, { name = it }, label = { Text(if (editing == null) "新清单名称" else "修改清单名称") }, modifier = Modifier.fillMaxWidth(), supportingText = { Text("1～30 个字符") })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(0xFF67958A to "松绿", 0xFF246BFD to "星蓝", 0xFFB17745 to "暖橙", 0xFF8B7DA8 to "暮紫").forEach { (value, label) -> FilterChip(color == value, onClick = { color = value }, label = { Text(label) }) } }
            Button(onClick = { controller.action { if (editing == null) controller.tasks.createList(name, color) else controller.tasks.editList(editing!!, name, color); editing = null; name = "" } }, enabled = name.isNotBlank() && !controller.state.busy) { Text(if (editing == null) "创建清单" else "保存清单") }
            TextButton(onClick = onTrash) { Icon(Icons.Outlined.RestoreFromTrash, null); Text("查看任务回收站") }
            Spacer(Modifier.height(16.dp))
        }
    }
}
