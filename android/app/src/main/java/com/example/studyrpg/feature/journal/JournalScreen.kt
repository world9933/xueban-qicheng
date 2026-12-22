package com.example.studyrpg.feature.journal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.studyrpg.app.*
import com.example.studyrpg.core.database.FocusSegmentEntity
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class JournalTotals(val seconds: Long, val unknownSeconds: Long, val days: Map<String,Long>, val sessionSeconds: Map<String,Long>)

/** Date attribution comes from immutable device segments; end dates never absorb an entire session. */
fun journalTotals(segments: List<FocusSegmentEntity>, sessions: List<FocusSession>, start: LocalDate?, end: LocalDate): JournalTotals {
    val selected=segments.filter { it.localDate != null && it.localDate<=end.toString() && (start == null || it.localDate>=start.toString()) }
    val dated=selected.groupBy { requireNotNull(it.localDate) }.mapValues { (_,rows)->rows.sumOf { it.effectiveSeconds } }
    val bySession=selected.groupBy { it.sessionId }.mapValues { (_,rows)->rows.sumOf { it.effectiveSeconds } }
    val storedBySession=segments.groupBy { it.sessionId }.mapValues { (_,rows)->rows.sumOf { it.effectiveSeconds } }
    val unknown=segments.filter { it.localDate == null }.sumOf { it.effectiveSeconds }+sessions.sumOf { (it.effectiveSeconds-(storedBySession[it.sessionId] ?: 0)).coerceAtLeast(0) }
    return JournalTotals(dated.values.sum(),unknown,dated,bySession)
}

fun journalListDistribution(sessions: List<FocusSession>, totals: JournalTotals): Map<String,Long> = sessions
    .filter { (totals.sessionSeconds[it.sessionId] ?: 0)>0 }
    .groupBy { if(it.taskId==null) "自由专注" else it.listName?.takeIf(String::isNotBlank) ?: "未分类任务" }
    .mapValues { (_,rows)->rows.sumOf { totals.sessionSeconds[it.sessionId] ?: 0 } }

private data class JournalChange(val eventId:String,val sessionId:String?,val title:String,val date:String?,val sequence:Long)
private data class SessionDetailLoad(val loaded:Boolean=false,val session:FocusSession?=null)
private fun growthChanges(events:List<DeviceEvent>,world:WorldSnapshot,content:com.example.studyrpg.core.game.GameContent):List<JournalChange> = events.mapNotNull { event ->
    fun delta(key:String)=event.payload[key]?.jsonPrimitive?.longOrNull ?: 0
    val labels=mutableListOf<String>()
    if(delta("harvestDelta")>0) labels.add("植物收获 ${delta("harvestDelta")} 次")
    if(delta("buildDelta")>0) labels.add("完成 ${delta("buildDelta")} 项建设")
    if(delta("craftDelta")>0) labels.add("完成 ${delta("craftDelta")} 件制作")
    world.achievements.filter { it.unlockedEventId==event.eventId }.forEach { achievement -> labels.add("纪念：${content.catalog.achievements.find { it.id==achievement.achievementId }?.name ?: achievement.achievementId}") }
    world.inventory.filter { it.obtainedEventId==event.eventId }.map { it.itemId }.distinct().forEach { id->labels.add("获得${content.catalog.items.find { it.id==id }?.name ?: id}") }
    if(labels.isEmpty()) return@mapNotNull null
    val session=event.payload["session"]?.let { GameContent.json.decodeFromJsonElement<FocusSession>(it) }
    val date=if(event.clockQuality!=ClockQuality.UNKNOWN && event.occurredAt!=null) Instant.ofEpochMilli(event.occurredAt).atZone(ZoneId.of(session?.timezone ?: world.timezone)).toLocalDate().toString() else session?.segments?.lastOrNull { it.localDate!=null }?.localDate
    JournalChange(event.eventId,event.sessionId,labels.joinToString(" · "),date,event.eventSeq)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun JournalScreen(controller: AppController) {
    val s=controller.state;val world=s.world;val content=s.content ?: return
    var range by rememberSaveable { mutableIntStateOf(7) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var growthPage by rememberSaveable { mutableIntStateOf(0) }
    var sessionPage by rememberSaveable { mutableIntStateOf(0) }
    val today=LocalDate.now(ZoneId.of(world.timezone));val start=if(range == 0) null else today.minusDays(range.toLong()-1)
    LaunchedEffect(range) { sessionPage=0;growthPage=0 }
    val dao=remember(controller) { controller.db.dao() }
    val dayRows by remember(dao,start,today) { dao.observeDayEffort(start?.toString(),today.toString()) }.collectAsState(initial=emptyList())
    val listRows by remember(dao,start,today) { dao.observeListEffort(start?.toString(),today.toString()) }.collectAsState(initial=emptyList())
    val unknownSeconds by remember(dao) { dao.observeUnknownEffort() }.collectAsState(initial=0L)
    val sessionCount by remember(dao,start,today) { dao.observeSessionCount(start?.toString(),today.toString()) }.collectAsState(initial=0L)
    val visibleSessions by remember(dao,start,today,sessionPage) { dao.observeSessionPage(start?.toString(),today.toString(),50,sessionPage*50).map { rows -> rows.map { GameContent.json.decodeFromString<FocusSession>(it.payload) } }.flowOn(Dispatchers.Default) }.collectAsState(initial=emptyList())
    val pageIds=remember(visibleSessions) { visibleSessions.map { it.sessionId } }
    val pageEffort by remember(dao,start,today,pageIds) { dao.observePageSessionEffort(pageIds,start?.toString(),today.toString()) }.collectAsState(initial=emptyList())
    val totals=remember(dayRows,pageEffort,unknownSeconds) { JournalTotals(dayRows.sumOf { it.seconds },unknownSeconds,dayRows.associate { it.date to it.seconds },pageEffort.associate { it.sessionId to it.seconds }) }
    val distribution=remember(listRows) { listRows.associate { it.label to it.seconds } }
    val freeSeconds=distribution["自由专注"] ?: 0
    val activeTaskIds=remember(s.tasks.activeNodes) { s.tasks.activeNodes.map { it.id }.toSet() }
    val growthRows by remember(controller,world.worldId,world.worldEpoch,growthPage) { controller.db.dao().observeGrowthEvents(world.worldId,world.worldEpoch,50,growthPage*50) }.collectAsState(initial=emptyList())
    val changes by produceState(emptyList<JournalChange>(),growthRows,world,range,today) {
        value=withContext(Dispatchers.Default) {
            growthChanges(growthRows.map { GameContent.json.decodeFromString<DeviceEvent>(it.payload) },world,content).filter { change ->
                range==0 || change.date?.let { it<=today.toString() && it>=requireNotNull(start).toString() }==true
            }
        }
    }
    val detailLoad by produceState(SessionDetailLoad(),detailId,world.revision) {
        value=SessionDetailLoad()
        val id=detailId
        if(id!=null) value=withContext(Dispatchers.IO) { SessionDetailLoad(true,dao.session(id)?.let { GameContent.json.decodeFromString<FocusSession>(it.payload) }) }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=22.dp), contentPadding=PaddingValues(bottom=32.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
        if (s.historyIncomplete) item { Text("历史记录不完整：部分旧记录已从设备压缩，可从备份补齐。以下统计仅包含当前可读取的记录。", color = MaterialTheme.colorScheme.error) }
        item { PageHeading("JOURNAL  /  投入有迹可循","学习足迹",if(controller.profile == "real") "来自设备的已确认记录，每一分钟只记一次。" else "当前为${if(controller.profile == "demo") "演示" else "模拟"}档案，与真实记录分开保存。") }
        item { FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf(1 to "今日",7 to "近 7 天",30 to "近 30 天",0 to "全部").forEach { (value,label)-> FilterChip(selected=range==value,onClick={range=value},label={Text(label)}) }
        } }
        item { Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.fillMaxWidth().padding(22.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("${if(range==0) "全部已归日" else "这段时间的"}投入",style=MaterialTheme.typography.labelLarge)
                Text(formatDuration(totals.seconds),style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("${totals.days.values.count { it>0 }} 个学习日");Text("${sessionCount} 次记录");Text("自由专注 ${formatDuration(freeSeconds)}")
                }
            }
        } }
        if(totals.unknownSeconds>0) item { OutlinedCard { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("另有 ${formatDuration(totals.unknownSeconds)} 日期待校准",fontWeight=FontWeight.SemiBold)
            Text("这些投入已保留，未分摊到某一天。设备校时不会重发收益。",style=MaterialTheme.typography.bodySmall)
        } } }
        if(totals.days.isNotEmpty()) item {
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("按天回看",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                val maximum=totals.days.values.maxOrNull()?.coerceAtLeast(1) ?: 1
                totals.days.entries.sortedByDescending { it.key }.take(14).forEach { (date,seconds) ->
                    Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Text(date,style=MaterialTheme.typography.labelMedium);Text(formatDuration(seconds),style=MaterialTheme.typography.labelMedium) }
                        LinearProgressIndicator(progress={ (seconds.toDouble()/maximum).toFloat() },modifier=Modifier.fillMaxWidth().height(7.dp))
                    }
                }
                if(totals.days.size>14) Text("图表展示最近 14 个有记录的日期；统计包含所选范围全部数据。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if(distribution.isNotEmpty()) item { Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("投入分布",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            Text("按学习时的清单名称归类；移动、改名和删除任务不会挪走历史投入。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            distribution.entries.sortedByDescending { it.value }.forEach { (name,seconds)->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) { Text(name,Modifier.weight(1f));Text(formatDuration(seconds),fontWeight=FontWeight.SemiBold) }
            }
        } }
        item { Text("学习记录",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold) }
        if(visibleSessions.isEmpty()) item { EmptyPanel(if(sessionCount>0) "正在读取这页记录" else "这里会留下你的旅程","在硬件完成专注并同步后，可以回看真实投入、自由专注和每次家园收获。",Icons.Outlined.AutoAwesome) }
        items(visibleSessions,key={it.sessionId}) { session ->
            OutlinedCard(onClick={detailId=session.sessionId}) {
                ListItem(headlineContent={Text(session.taskTitle.ifBlank { "自由专注" },fontWeight=FontWeight.SemiBold)},
                    supportingContent={Text(listOfNotNull(session.listName?.takeIf { it.isNotBlank() },session.taskPath.takeIf { it.isNotEmpty() }?.joinToString(" / "),if(session.taskId!=null && session.taskId !in activeTaskIds) "原任务已删除" else null,endReason(session.endReason)).joinToString(" · "))},
                    leadingContent={Icon(if(session.taskId==null) Icons.Outlined.WbSunny else Icons.Outlined.MenuBook,null)},
                    trailingContent={Column(horizontalAlignment=Alignment.End) { Text(formatDuration(totals.sessionSeconds[session.sessionId] ?: session.effectiveSeconds));Text(if(session.settled) "已结算" else "已保存检查点",style=MaterialTheme.typography.labelSmall) }})
            }
        }
        if(sessionCount>50 || sessionPage>0) item { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={sessionPage--},enabled=sessionPage>0) { Text("上一页") };Text("第 ${sessionPage+1} 页 · 共 $sessionCount 次",style=MaterialTheme.typography.labelSmall);TextButton(onClick={sessionPage++},enabled=(sessionPage+1L)*50<sessionCount) { Text("下一页") }
        } }
        item { Text("家园变化",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold) }
        if(changes.isEmpty()) item { Text(if(growthRows.isEmpty() && growthPage==0) "同步后，植物收获、建设完成和纪念会留在这里。" else "这一事件页在所选日期范围内没有收获或解锁；可翻页查看更早记录。",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant) }
        items(changes,key={"change-${it.eventId}"}) { change -> OutlinedCard {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(change.title,fontWeight=FontWeight.SemiBold);Text(change.date ?: "日期待校准",style=MaterialTheme.typography.labelSmall)
                change.sessionId?.let { id->
                    TextButton(onClick={detailId=id}) { Text("查看这次学习") }
                }
            }
        } }
        if(growthRows.isNotEmpty() || growthPage>0) item { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={growthPage--},enabled=growthPage>0) { Text("较新变化") };Text("事件页 ${growthPage+1}",style=MaterialTheme.typography.labelSmall);TextButton(onClick={growthPage++},enabled=growthRows.size==50) { Text("更早变化") }
        } }
        item { Text("这一路的纪念",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold) }
        item { FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            content.catalog.achievements.forEach { definition ->
                val achievement=world.achievements.find { it.achievementId == definition.id };val unlocked=achievement?.unlockedEventId != null
                Surface(shape=RoundedCornerShape(18.dp),color=if(unlocked) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant,modifier=Modifier.widthIn(min=140.dp,max=185.dp)) {
                    Column(Modifier.padding(14.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        ArtThumbnail(controller,"achievement.${definition.id}",Modifier.size(58.dp).alpha(if(unlocked) 1f else .35f))
                        Text(definition.name,style=MaterialTheme.typography.titleSmall)
                        Text(if(unlocked) "已留下纪念" else "${achievement?.progress ?: 0} / ${definition.threshold}",style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
        } }
        item { Text("植物图鉴",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold) }
        item { FlowRow(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            content.catalog.plants.forEach { plant ->
                val collected=plant.id in world.collection
                OutlinedCard(Modifier.widthIn(min=140.dp,max=185.dp)) {
                    Column(Modifier.padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        ArtThumbnail(controller,"plant.${plant.id}.stage3",Modifier.size(86.dp).alpha(if(collected) 1f else .35f))
                        Text(plant.name,style=MaterialTheme.typography.titleMedium)
                        Text(if(collected) "已收获并收录" else "首次收获后收录",style=MaterialTheme.typography.bodySmall)
                        Text("${plant.cycleSeconds/60} 分钟 · ${plant.materials} 材料",style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
        } }
    }
    if(detailId!=null && detailLoad.loaded) {
        val session=detailLoad.session
        if(session!=null) SessionDetails(session,world,totals.sessionSeconds[session.sessionId],session.taskId!=null && session.taskId !in activeTaskIds) { detailId=null }
        else AlertDialog(onDismissRequest={detailId=null},title={Text("关联会话未保存在本机")},text={Text("这条变化已保留，可尝试从设备剩余日志或旧备份补齐会话。")},confirmButton={TextButton(onClick={detailId=null}) { Text("关闭") }})
    }
}

@Composable private fun SessionDetails(session: FocusSession,world: WorldSnapshot,rangeSeconds: Long?,deleted:Boolean,close:()->Unit) {
    AlertDialog(onDismissRequest=close,title={Text(session.taskTitle.ifBlank { "自由专注" })},confirmButton={TextButton(onClick=close) { Text("关闭") }},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(if(session.taskId==null) "自由专注" else "${session.listName.orEmpty()} / ${(session.taskPath+session.taskTitle).joinToString(" / ")}")
            if(deleted) Text("原任务已删除，学习时的标题与路径仍保留。",color=MaterialTheme.colorScheme.secondary)
            Text("有效投入 ${formatDuration(session.effectiveSeconds)} · 预设 ${formatDuration(session.plannedSeconds)}",fontWeight=FontWeight.SemiBold)
            if(rangeSeconds != null && rangeSeconds != session.effectiveSeconds) Text("所选日期内 ${formatDuration(rangeSeconds)}；其余片段归属于其他日期。")
            Text("基础收入 ${session.baseStardust} 星砂\n完整锁盒加成 ${session.lockBonusStardust} 星砂")
            Text("模式：${if(session.lockMode == LockMode.LOCKBOX) "锁盒" else "不锁盒"}\n结果：${endReason(session.endReason)}\n记录状态：${if(session.settled) "已结算" else "设备检查点"}")
            session.occurrenceId?.let { id -> world.completionAwards.find { it.occurrenceId == id }?.let { Text("此任务实例已获 1 星砂完成奖励（${it.sourceDate}），重开不会重复领取。") } }
            HorizontalDivider()
            Text("时间片段",fontWeight=FontWeight.SemiBold)
            session.segments.forEach { segment -> Text("${segment.localDate ?: "日期待校准"} · ${formatDuration(segment.effectiveSeconds)}\n${segment.startedAtUtc?.let { journalTimestamp(it,session.timezone) } ?: "起始时刻未知"} — ${segment.endedAtUtc?.let { journalTimestamp(it,session.timezone) } ?: "结束时刻未知"}",style=MaterialTheme.typography.bodySmall) }
            Text("${session.timezone} · ${when(session.clockQuality) { ClockQuality.SYNCED->"日期已同步";ClockQuality.ESTIMATED->"日期为设备估计";ClockQuality.UNKNOWN->"日期未知" }} · 规则 v${session.rulesVersion}",style=MaterialTheme.typography.labelSmall)
            Text("任务名称与清单为学习时的快照，后来移动或删除任务不会改写这条记录。",style=MaterialTheme.typography.bodySmall)
        }
    })
}
private fun journalTimestamp(millis: Long,timezone: String) = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").format(Instant.ofEpochMilli(millis).atZone(ZoneId.of(timezone)))
private fun endReason(reason: SessionEndReason?): String = when(reason) { SessionEndReason.TARGET_REACHED->"按预设完成";SessionEndReason.EARLY_END->"提前结束，投入保留";SessionEndReason.PAUSE_LIMIT->"暂停达到上限";SessionEndReason.DRAWER_OPENED->"抽屉异常中断";SessionEndReason.POWER_LOSS->"掉电恢复，保留检查点";SessionEndReason.STORAGE_ERROR->"设备存储异常";null->"会话进行中" }
