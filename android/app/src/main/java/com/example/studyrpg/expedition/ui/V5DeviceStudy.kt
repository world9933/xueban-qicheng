package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.unit.sp
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*

@Composable fun V5DeviceSurface(controller:ExpeditionController,modifier:Modifier=Modifier)=V4DeviceSurface(controller,modifier)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun V5DeviceStudy(controller:ExpeditionController){
    val state=controller.deviceState?:return
    val world=state.snapshot.v5?:return
    val session=state.session
    val selected=state.taskQueue.firstOrNull{it.occurrenceId==state.selectedOccurrenceId}
    val canStart=state.phase in setOf(DeviceSessionPhase.IDLE,DeviceSessionPhase.REST)
    val locked=state.selectedLockMode==LockMode.LOCKBOX
    var minutes by rememberSaveable(state.plannedSeconds){mutableStateOf((state.plannedSeconds/60).toString())}
    var showReceipt by rememberSaveable{mutableStateOf(false)}
    var ordinaryConfirm by rememberSaveable{mutableStateOf(false)}
    var endConfirm by rememberSaveable{mutableStateOf(false)}
    var emergencyConfirm by rememberSaveable{mutableStateOf(false)}
    val compact=LocalDensity.current.fontScale>=1.5f
    val studyListState=rememberLazyListState()
    // A new phase has a new primary message. Ticks and sensor sample sequence updates preserve the user's reading position.
    LaunchedEffect(state.phase,state.lockFlow.stage,session?.sessionId){
        if(state.phase in setOf(DeviceSessionPhase.REST,DeviceSessionPhase.IDLE)){
            endConfirm=false
            ordinaryConfirm=false
        }
        studyListState.scrollToItem(0)
    }
    if(ordinaryConfirm){
        DeviceInlineConfirmation(if(state.snapshot.v6!=null)"仅本次改为普通航行？"else"仅本次改为普通学习？","保留此前确认的盒锁投入。之后普通航行每分钟1航能、核晶来自概率奇遇；真实星图与植物进度相同。任务默认盒锁设置不变，已锁定时会先请求开锁。","本次使用普通模式","继续盒锁",
            onConfirm={ordinaryConfirm=false;controller.switchToOrdinary()},onDismiss={ordinaryConfirm=false},confirmTag="V5ConfirmOrdinary")
        return
    }
    if(endConfirm){
        DeviceInlineConfirmation("结束本段航行？","保留实际确认的投入，不补算剩余计划时间。需要取机时设备会请求开锁。","结束并进入休息","继续航行",
            onConfirm={endConfirm=false;controller.end()},onDismiss={endConfirm=false})
        return
    }
    if(emergencyConfirm){
        DeviceInlineConfirmation("暂停并请求开锁","立刻暂停新增计时和收益，保留之前的有效投入。界面会等待实际锁舌反馈；取机后可以结束结算，或重新选择如何继续。","立即请求开锁","取消",
            onConfirm={emergencyConfirm=false;controller.emergencyUnlock()},onDismiss={emergencyConfirm=false},confirmTag="V5ConfirmEmergency")
        return
    }
    LazyColumn(Modifier.fillMaxSize().testTag("V4StudyPage"),state=studyListState,verticalArrangement=Arrangement.spacedBy(11.dp)){
        if(canStart){
            if(state.phase==DeviceSessionPhase.REST || showReceipt){
                item{Text(if(state.phase==DeviceSessionPhase.REST) "本段已到账 · 休息中" else "上次航行成果",style=MaterialTheme.typography.headlineSmall,color=V4Teal)}
                v5LearningResults(controller)
                val completion=state.taskCompletions.lastOrNull{it.sessionId==session?.sessionId}
                if(session?.taskId!=null)item{OutlinedButton(onClick=controller::completeTask,enabled=!controller.busy&&completion==null,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("V4CompleteStudyTask")){Text("标记本次任务完成")}}
                completion?.let{item{V4Feedback(it.message)}}
                if(session?.lockRequested==true || state.lockFlow.command=="UNLOCK"){
                    v5LockStatus(state,controller.busy,onRetry=controller::retryLockDetection,onOrdinary={ordinaryConfirm=true})
                    item{OutlinedButton(onClick={emergencyConfirm=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("V5EmergencyUnlock")){Text("重试开锁 / 应急取机")}}
                }
                if(state.phase==DeviceSessionPhase.REST)item{OutlinedButton(onClick=controller::idle,modifier=Modifier.fillMaxWidth()){Text("结束休息，准备下一段")}}
            }
            if(state.phase!=DeviceSessionPhase.REST && !showReceipt && state.lockFlow.command=="UNLOCK" && state.lockFlow.stage!=LockFlowStage.UNLOCKED){
                v5LockStatus(state,controller.busy,onRetry=controller::retryLockDetection,onOrdinary={ordinaryConfirm=true})
                item{OutlinedButton(onClick={emergencyConfirm=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("重试开锁 / 应急取机")}}
            }
            if(state.receipts.isNotEmpty() && state.phase!=DeviceSessionPhase.REST)item{TextButton(onClick={showReceipt=!showReceipt}){Text(if(showReceipt)"收起上次成果"else"回看上次航行成果")}}
            item{Text("这次想完成什么？",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                Text("${state.taskQueue.size} 项已到设备 · 选择后就在这里开始",style=MaterialTheme.typography.bodySmall,color=V4Teal)}
            items(state.taskQueue,key={it.occurrenceId}){task->
                V4TaskChoice(task.title,listOfNotNull(task.listName.takeIf{it.isNotBlank()},task.scheduledDate,if(task.lockRequired)"使用盒锁"else"普通航行").joinToString(" · "),state.selectedOccurrenceId==task.occurrenceId){controller.selectTask(task.occurrenceId)}
            }
            item{V4TaskChoice("自由专注","没有具体任务也能留下航迹",state.selectedOccurrenceId==null){controller.selectTask(null)}}
            item{Text(queueLabel(controller),color=V4Muted,style=MaterialTheme.typography.labelSmall)
                if(state.taskQueue.isEmpty())V4Feedback("手机任务页保存今天要做的事，确认同步后会直接出现在这里。")}
            item{V5Panel{
                Text("这一段专注多久",color=V4Teal,fontWeight=FontWeight.Bold)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf(5L,15L,25L,45L,60L).forEach{value->FilterChip(state.plannedSeconds==value*60,{controller.configureFocus(value,locked)},label={Text("${value}分")})}}
            }}
            item{V5Panel{
                Row(verticalAlignment=Alignment.CenterVertically){OutlinedTextField(minutes,{if(it.length<=3&&it.all(Char::isDigit))minutes=it},label={Text("自定义1—120分钟")},singleLine=true,modifier=Modifier.weight(1f).testTag("expedition-minutes"))
                    TextButton(onClick={controller.configureFocus(minutes.toLongOrNull()?:0,locked)},enabled=(minutes.toLongOrNull()?:0)in 1..120){Text("设定")}}
            }}
            item{V5Panel{
                Row(verticalAlignment=Alignment.CenterVertically){Switch(locked,{controller.configureFocus(state.plannedSeconds/60,it)},modifier=Modifier.testTag("V5UseLockbox"));Text(if(locked)"  使用盒锁"else"  普通航行")}
                Text(if(locked)"检测到放入、关闭并锁定后才计时。星图按真实时间，航能1.5倍。"else"星图和植物正常成长，航能每分钟1点；结束后有概率获得奇遇，核晶线索需探索完成。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
            }}
            item{V5Panel{
                val project=selected?.projectId?:world.selectedProjectId
                val companion=controller.deviceUiState?.selectedStudyCompanionId
                val goal=if(selected!=null)selected.voyageGoalId else state.snapshot.v6?.selectedGoalId
                Text("航行目标：${V6Rules.goals.firstOrNull{it.id==goal}?.name ?: "自由测绘"} · 开始后固定",color=Amber,style=MaterialTheme.typography.bodySmall)
                Text("支持 ${v5BuildingName(project)} · ${v5CompanionSummary(companion)}",color=V4Teal,style=MaterialTheme.typography.bodyMedium)
                if(companion==null)Text("完成免费序章后可以结识芽芽，让伙伴陪你学习与探索。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
            }}
            item{V5Panel{
                val universe=state.snapshot.v6?.universe
                val expectedCells=if(universe!=null)(universe.surveyUnits % V6Universe.ASTEROID_UNITS + state.plannedSeconds * V6Universe.multiplierNumerator(universe.arrayLevel))/V6Universe.ASTEROID_UNITS else (world.chart.liveCellSeconds+state.plannedSeconds)/world.chart.rules.cellSeconds
                val expectedCrystals=if(locked)(world.lockResources.remainderSeconds+state.plannedSeconds)/1500 else 0
                Text("预计推进 ${expectedCells} 颗陨石 · ${v5Energy(state.plannedSeconds*(if(locked)3L else 2L))} 航能"+(if(locked)" · $expectedCrystals 枚核晶"else""),color=Amber)
                Text("按实际有效学习结算，未满部分继续累积。任务完成勾选不发放这些收益。",color=V4Muted,style=MaterialTheme.typography.labelSmall)
            }}
            item{Button(onClick=controller::startSelected,enabled=!controller.busy,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("expedition-start-focus")){Icon(if(locked)Icons.Outlined.Lock else Icons.Outlined.PlayArrow,null);Text(if(locked)"检查盒锁并开始专注航行"else"开始专注航行")}}
        }else{
            item{Text(session?.taskTitle?:"这段学习",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                Text("支持 ${v5BuildingName(session?.projectId)} · ${v5CompanionSummary(session?.companionId)}",color=V4Muted,style=MaterialTheme.typography.bodySmall)}
            if(session?.lockRequested==true||state.lockFlow.stage !in setOf(LockFlowStage.IDLE,LockFlowStage.UNLOCKED)){
                v5LockStatus(state,controller.busy,onRetry=controller::retryLockDetection,onOrdinary={ordinaryConfirm=true})
            }
            item{V5Panel{
                Text(phaseTitle(state.phase),color=V4Teal,modifier=Modifier.testTag("expedition-focus-state"))
                Text(clockText(if(state.phase==DeviceSessionPhase.RESULT)session?.effectiveSeconds?:0 else ((session?.plannedSeconds?:0)-(session?.effectiveSeconds?:0)).coerceAtLeast(0)),fontSize=if(compact)34.sp else 48.sp,fontWeight=FontWeight.Light)
                Text("真实有效 ${duration(session?.effectiveSeconds?:0)}",color=V4Text)
                Text("其中已验证盒锁 ${duration(session?.verifiedLockSeconds?:0)}",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                if(state.phase==DeviceSessionPhase.FOCUSING){
                    LinearProgressIndicator(progress={((session?.effectiveSeconds?:0).toFloat()/(session?.plannedSeconds?:1).coerceAtLeast(1)).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                    Text(if(session?.currentSegmentMode==LockMode.LOCKBOX)"本段已验证盒锁 · 1.5倍航能"else"本段普通航行 · 1倍航能",color=Amber,style=MaterialTheme.typography.bodySmall)
                }
            }}
            when(state.phase){
                DeviceSessionPhase.FOCUSING->item{Button(onClick=controller::pause,modifier=Modifier.fillMaxWidth()){Text("暂停航行")}}
                DeviceSessionPhase.PAUSED->item{
                    val waitingUnlock=state.sensorCapabilities.actuator&&state.lockFlow.command=="UNLOCK"&&state.lockFlow.stage!=LockFlowStage.UNLOCKED
                    Button(onClick=if(session?.currentSegmentMode==LockMode.LOCKBOX)controller::retryLockDetection else controller::resume,enabled=!waitingUnlock&&!controller.busy,modifier=Modifier.fillMaxWidth()){
                        Text(if(waitingUnlock)"等待锁舌确认解锁"else if(session?.currentSegmentMode==LockMode.LOCKBOX)"重新确认并继续"else"继续航行")
                    }
                    if(waitingUnlock)Text("还未确认解锁，暂不恢复计时。可使用下方应急取机重新发出请求。",color=Amber,style=MaterialTheme.typography.bodySmall)
                }
                DeviceSessionPhase.RECOVERY->item{V4Feedback("此前已确认的学习保留，未知离线时间不补计。")
                    Button(onClick=controller::recover,modifier=Modifier.fillMaxWidth()){Text("确认中断并保留进度")}}
                DeviceSessionPhase.RESULT->{
                    v5LearningResults(controller)
                    val completion=state.taskCompletions.lastOrNull{it.sessionId==session?.sessionId}
                    if(session?.taskId!=null)item{Button(onClick=controller::completeTask,enabled=!controller.busy&&completion==null,modifier=Modifier.fillMaxWidth().testTag("V4CompleteStudyTask")){Text("标记本次任务完成")}}
                    completion?.let{item{V4Feedback(it.message)}}
                    item{OutlinedButton(onClick=controller::continueTask,enabled=!controller.busy,modifier=Modifier.fillMaxWidth()){Text("继续做这项任务")}}
                    item{Button(onClick=controller::rest,enabled=!controller.busy,modifier=Modifier.fillMaxWidth()){Text("查看休息")}}
                }
                else->Unit
            }
            if(state.phase !in setOf(DeviceSessionPhase.RESULT,DeviceSessionPhase.REST))item{
                TextButton(onClick={endConfirm=true},modifier=Modifier.fillMaxWidth().testTag("V5EndStudy")){Text("结束本段航行")}
            }
            if(session?.lockRequested==true||state.sensors.bolt==BoltPosition.LOCKED)item{OutlinedButton(onClick={emergencyConfirm=true},modifier=Modifier.fillMaxWidth().testTag("V5EmergencyUnlock")){Text("应急取机 / 请求开锁")}}
        }
        controller.notice?.let{item{V4Feedback(it)}}
        if(controller.busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
        item{Spacer(Modifier.height(14.dp))}
    }
}

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.v5LockStatus(state:ExpeditionDeviceState,busy:Boolean,onRetry:()->Unit,onOrdinary:()->Unit){
    item{V5Panel(Modifier.testTag("V5LockStatus")){
        Row(verticalAlignment=Alignment.CenterVertically){Icon(if(state.lockFlow.stage==LockFlowStage.VERIFIED)Icons.Outlined.Lock else Icons.Outlined.LockOpen,null,tint=V4Teal);Spacer(Modifier.width(8.dp));Text(if(state.sensorCapabilities.simulated)"模拟盒锁检测"else"盒锁检测",fontWeight=FontWeight.Bold)}
    }}
    item{
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            V5StatePill(when(state.sensors.occupancy){SlotOccupancy.OCCUPIED->"已检测到放入";SlotOccupancy.EMPTY->"放机槽为空";SlotOccupancy.FAULT->"占位检测故障";else->"放入状态未知"},state.sensors.occupancy==SlotOccupancy.OCCUPIED)
            V5StatePill(when(state.sensors.drawer){DrawerPosition.CLOSED->"抽屉已关闭";DrawerPosition.OPEN->"等待关闭抽屉";DrawerPosition.FAULT->"抽屉检测故障";else->"抽屉状态未知"},state.sensors.drawer==DrawerPosition.CLOSED)
            V5StatePill(when(state.sensors.bolt){BoltPosition.LOCKED->"锁舌已锁定";BoltPosition.UNLOCKED->"锁舌已解锁";BoltPosition.FAULT->"锁定反馈故障";else->"锁定反馈未知"},state.sensors.bolt==BoltPosition.LOCKED)
        }
    }
    item{Text(state.lockFlow.message,modifier=Modifier.testTag("V5LockFlow-${state.lockFlow.stage.name}"),color=if(state.lockFlow.stage in setOf(LockFlowStage.FAULT,LockFlowStage.LOCK_TIMEOUT,LockFlowStage.UNLOCK_TIMEOUT))Amber else V4Text)}
    if(state.lockFlow.stage !in setOf(LockFlowStage.IDLE,LockFlowStage.VERIFIED,LockFlowStage.UNLOCKED)){
        if(state.lockFlow.stage in setOf(LockFlowStage.LOCKING,LockFlowStage.UNLOCKING))item{LinearProgressIndicator(Modifier.fillMaxWidth())}
        if(state.session?.settled==false){
            item{OutlinedButton(onClick=onRetry,enabled=!busy&&state.session.currentSegmentMode==LockMode.LOCKBOX,modifier=Modifier.fillMaxWidth().testTag("V5RetryDetection")){Text("重新检测")}}
            item{TextButton(onClick=onOrdinary,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("V5SwitchOrdinary")){Text(if(state.snapshot.v6!=null)"仅本次改为普通航行"else"仅本次改为普通学习")}}
        }
    }
    if(state.sensorCapabilities.simulated)item{Text("模拟信号不代表实体传感器已完成验证。",style=MaterialTheme.typography.labelSmall,color=V4Muted)}
}
private fun LazyListScope.v5LearningResults(controller:ExpeditionController){
    val state=controller.deviceState?:return
    val receipt=state.receipts.lastOrNull() ?: return
    item{V5Panel(Modifier.testTag("V5LearningResults")){
        Text("本次航行成果 · 已保存",fontWeight=FontWeight.Bold,color=V4Teal)
        Text("${receipt.taskTitle} · ${duration(receipt.effectiveSeconds)} 真实投入")
        Text("普通 ${duration(receipt.ordinarySeconds)} · 已验证盒锁 ${duration(receipt.verifiedLockSeconds)}",color=V4Muted,style=MaterialTheme.typography.bodySmall)
        Text("+${v5Energy(receipt.energyUnits)} 航能 · +${receipt.lockCrystals} 核晶",color=Amber)
        Text("测绘推进 ${duration(receipt.surveySeconds)} · ${receipt.celestialIds.size} 项天体显现；不足部分已留在航迹",color=V4Muted,style=MaterialTheme.typography.bodySmall)
        receipt.voyageGoalId?.let{id->Text("${V6Rules.goals.firstOrNull{it.id==id}?.name ?: id} +${duration(receipt.goalSeconds)}",color=V4Teal)}
        val encounters=state.snapshot.v6?.encounters.orEmpty().count{it.sessionId==receipt.sessionId && it.kind!="NONE"}
        if(encounters>0)Text("发现 $encounters 条奇遇线索，可在基地处理。",color=Amber)
        Text("任务是否完成可以单独标记。再次查看不会发放收益。",color=V4Muted,style=MaterialTheme.typography.labelSmall)
    }}
}
internal fun v5BuildingName(id:String?)=if(id=="survey")"测绘阵列"else V6Rules.buildingNames[id]?:V5Content.buildings.firstOrNull{it.id==id}?.name?:"当前基地目标"
internal fun v5CompanionName(id:String?)=V6Rules.companionNames[id]?:V5Content.companions.firstOrNull{it.id==id}?.name?:"独自同行"
internal fun v5CompanionSummary(id:String?)=if(id==null)"独自同行"else"${v5CompanionName(id)}同行"
