package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*

/** This entire surface is the device display. No normal study or game action lives outside it. */
@Composable
fun V4DeviceSurface(controller: ExpeditionController, modifier: Modifier = Modifier) {
    val state = controller.deviceState ?: return
    val content = controller.content ?: return
    val snapshot = state.snapshot
    val enlargedText=LocalDensity.current.fontScale>=1.5f
    val focused = state.phase !in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)
    val field=snapshot.scene in setOf(ExpeditionScene.MAP,ExpeditionScene.WIRING,ExpeditionScene.INSPECT,ExpeditionScene.PAUSE,ExpeditionScene.ENDING)
    val focusRequester = remember { FocusRequester() }
    var focusRequested by remember{mutableStateOf(false)}
    val confirmationKeys=remember{DeviceConfirmationKeys()}
    Surface(modifier.testTag("V4DeviceSurface").focusRequester(focusRequester).onGloballyPositioned{
        if(!focusRequested){focusRequester.requestFocus();focusRequested=true}
    }.onPreviewKeyEvent { event ->
        confirmationKeys.handler?.let{return@onPreviewKeyEvent it(event)}
        if(!focused&&state.page!=DevicePage.STUDY&&snapshot.v6?.voyage!=null)return@onPreviewKeyEvent false
        if(event.type!=KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val input = when(event.key) { Key.DirectionUp->DeviceInput.UP;Key.DirectionDown->DeviceInput.DOWN;Key.DirectionLeft->DeviceInput.LEFT;Key.DirectionRight->DeviceInput.RIGHT;
            Key.Enter,Key.DirectionCenter,Key.ButtonA->DeviceInput.CONFIRM;Key.Escape,Key.ButtonB->DeviceInput.BACK;Key.Spacebar,Key.ButtonStart->DeviceInput.PAUSE;else->null }
        input?.let { controller.deviceInput(it) };input!=null
    }.focusable(),shape=RoundedCornerShape(24.dp),color=V4Background,contentColor=V4Text) {
        CompositionLocalProvider(LocalDeviceConfirmationKeys provides confirmationKeys) {
        Column(Modifier.fillMaxSize().padding(10.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                if(!enlargedText){
                    Icon(Icons.Outlined.Sensors,null,tint=V4Teal,modifier=Modifier.size(18.dp))
                    Text(" 星芽终端",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleSmall,modifier=Modifier.weight(1f))
                }
                Text("✦ ${snapshot.v5?.let{v5Energy(it.energy.balanceUnits)}?:energyLabel(snapshot.focus.reserveSeconds)} 航能",color=Amber,fontWeight=FontWeight.Bold,style=MaterialTheme.typography.labelLarge,modifier=Modifier.then(if(enlargedText)Modifier.weight(1f)else Modifier).testTag("V4EnergyBalance"))
            }
            Row(Modifier.fillMaxWidth().padding(bottom=6.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf(DevicePage.BASE to "基地",DevicePage.EXPLORE to if(focused)"自动航行"else"探索",DevicePage.STUDY to "航行").forEach { (page,label)->
                    val selected=if(focused)page==state.page else if(field&&state.page!=DevicePage.STUDY)page==DevicePage.EXPLORE else state.page==page
                    Surface(modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("V4DeviceTab-${page.name}"),onClick={controller.page(page)},enabled=!focused||page!=DevicePage.BASE,
                        shape=RoundedCornerShape(12.dp),color=if(selected)V4Teal.copy(alpha=.16f)else V4Surface,contentColor=if(selected)V4Teal else V4Muted){Box(contentAlignment=Alignment.Center){Text(label,fontWeight=if(selected)FontWeight.Bold else FontWeight.Normal)}}
                }
            }
            controller.focusConfirmation?.let { V4Feedback("$it · 方向键选择，A确认，B取消") }
            if(controller.storageFailure!=null) V4Feedback("存储失败，计时已停止：${controller.storageFailure}",true)
            Box(Modifier.weight(1f).testTag("V4DeviceProjection-${snapshot.revision}")) {
                when {
                    focused&&state.page==DevicePage.EXPLORE -> V6AutoVoyage(controller)
                    focused||state.page==DevicePage.STUDY -> V4DeviceStudy(controller)
                    snapshot.v6!=null -> V6Terminal(controller)
                    state.page==DevicePage.BASE&&!field -> V4DeviceBase(controller)
                    else -> V4GamePanel(controller,content)
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun V4DeviceStudy(controller:ExpeditionController) {
    val state=controller.deviceState?:return
    if(state.snapshot.v5!=null){V5DeviceStudy(controller);return}
    val session=state.session
    // Read the session and its completion from one immutable projection. Durable writes may
    // precede the controller refresh while queue and mirror acknowledgements are in progress.
    val completion=state.taskCompletions.lastOrNull { it.sessionId==session?.sessionId }
    val canStart=state.phase in setOf(DeviceSessionPhase.IDLE,DeviceSessionPhase.REST)
    var customMinutes by rememberSaveable(state.plannedSeconds){mutableStateOf((state.plannedSeconds/60).toString())}
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().testTag("V4StudyPage"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item { Text(if(canStart)"为下一次远行充能" else session?.taskTitle?:"自由专注",fontSize=22.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=6.dp))
            Text(if(canStart)"每学习 1 分钟获得 1 航能，积累后可以连续探索。" else "有效投入会保存，暂停和休息不计入学习。",color=V4Muted,style=MaterialTheme.typography.bodySmall) }
        if(canStart) {
            item { Text("选择这次要做的事",color=V4Teal,style=MaterialTheme.typography.labelLarge) }
            item { V4TaskChoice("自由专注","暂时没有具体任务也可以开始",state.selectedOccurrenceId==null){controller.selectTask(null)} }
            items(state.taskQueue,key={it.occurrenceId}) { task->
                val date=task.scheduledDate?.let{value->val today=java.time.LocalDate.now().toString();"$value · ${when{value<today->"逾期";value==today->"今日";else->"已安排"}}"}
                V4TaskChoice(task.title,(listOf(task.listName)+task.path+listOfNotNull(date)).filter(String::isNotBlank).joinToString(" / "),state.selectedOccurrenceId==task.occurrenceId){controller.selectTask(task.occurrenceId)}
            }
            item {
                if(state.taskQueue.isEmpty())Text("还没有待学任务。可以在 App 任务页安排，连接后自动出现在这里。",style=MaterialTheme.typography.bodySmall,color=V4Muted)
                Text(queueLabel(controller),style=MaterialTheme.typography.labelSmall,color=V4Muted)
            }
            item { Text("这一段学习多久",color=V4Teal,style=MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(7.dp)) { listOf(5L,15L,25L,45L,60L).forEach { minutes->
                    FilterChip(state.plannedSeconds==minutes*60,onClick={controller.configureFocus(minutes,state.selectedLockMode==LockMode.LOCKBOX)},label={Text("${minutes}分")})
                } }
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(customMinutes,{if(it.length<=3&&it.all(Char::isDigit))customMinutes=it},label={Text("自定义 1—120 分钟")},singleLine=true,modifier=Modifier.weight(1f).testTag("expedition-minutes"))
                    TextButton(onClick={controller.configureFocus(customMinutes.toLongOrNull()?:0,state.selectedLockMode==LockMode.LOCKBOX)},enabled=(customMinutes.toLongOrNull()?:0)in 1..120){Text("设定")}
                }
                Row(verticalAlignment=Alignment.CenterVertically){Switch(state.selectedLockMode==LockMode.LOCKBOX,{controller.configureFocus(state.plannedSeconds/60,it)});Text("  使用锁盒",color=V4Text)}
                Text("航能倍率相同。启用锁盒后，关盒确认才开始计时。",color=V4Muted,style=MaterialTheme.typography.labelSmall)
            }
            item { Button(onClick=controller::startSelected,enabled=!controller.busy,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("expedition-start-focus")){Icon(Icons.Outlined.PlayArrow,null);Text("开始学习 · ${state.plannedSeconds/60} 分钟")} }
        } else {
            item {
                Surface(shape=RoundedCornerShape(22.dp),color=V4Surface){Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(phaseTitle(state.phase),color=V4Teal,modifier=Modifier.testTag("expedition-focus-state"))
                    val remaining=((session?.plannedSeconds?:0)-(session?.effectiveSeconds?:0)).coerceAtLeast(0)
                    Text(clockText(if(state.phase==DeviceSessionPhase.RESULT)session?.effectiveSeconds?:0 else remaining),fontSize=48.sp,fontWeight=FontWeight.Light)
                    Text("有效学习 ${duration(session?.effectiveSeconds?:0)}",color=V4Muted)
                    if(state.phase==DeviceSessionPhase.RESULT){ Text("本次 +${energyLabel(session?.committedEffectiveSeconds?:0)} 航能",color=Amber,fontWeight=FontWeight.Bold);Text("余额 ${energyLabel(state.snapshot.focus.reserveSeconds)} 航能",color=V4Muted) }
                    if(state.phase==DeviceSessionPhase.FOCUSING)LinearProgressIndicator(progress={((session?.effectiveSeconds?:0).toFloat()/(session?.plannedSeconds?:1).coerceAtLeast(1)).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                }}
            }
            item {
                when(state.phase){
                    DeviceSessionPhase.WAIT_DRAWER -> V4Feedback("请放入手机并关闭锁盒。关盒前不会开始计时。")
                    DeviceSessionPhase.FOCUSING -> Button(onClick=controller::pause,modifier=Modifier.fillMaxWidth()){Text("暂停学习")}
                    DeviceSessionPhase.PAUSED -> {V4Feedback("学习已暂停。继续或结束这一段后再探索，暂停不增加航能。");Button(onClick=controller::resume,modifier=Modifier.fillMaxWidth()){Text("继续学习")}}
                    DeviceSessionPhase.RECOVERY -> {V4Feedback("中断前已保存的投入会保留，未知离线时间不计入学习。");Button(onClick=controller::recover,modifier=Modifier.fillMaxWidth()){Text("确认中断并保留进度")}}
                    DeviceSessionPhase.RESULT -> Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(session?.taskId!=null){
                            Text("这项任务完成了吗？",fontWeight=FontWeight.Bold)
                            Button(onClick=controller::completeTask,enabled=!controller.busy&&completion==null,modifier=Modifier.fillMaxWidth().testTag("V4CompleteStudyTask")){Text("标记本次任务完成")}
                        }
                        if(controller.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                        completion?.let{V4Feedback(it.message)}
                        OutlinedButton(onClick=controller::continueTask,enabled=!controller.busy,modifier=Modifier.fillMaxWidth()){Text("继续做这项任务")}
                        Button(onClick=controller::rest,enabled=!controller.busy,modifier=Modifier.fillMaxWidth()){Text("确认结算，进入休息")}
                    }
                    else -> Unit
                }
                if(state.phase in setOf(DeviceSessionPhase.WAIT_DRAWER,DeviceSessionPhase.PAUSED,DeviceSessionPhase.FOCUSING))TextButton(onClick={confirmEnd=true},modifier=Modifier.fillMaxWidth()){Text("提前结束 / 应急取机")}
            }
        }
        if(state.phase==DeviceSessionPhase.REST)item { OutlinedButton(onClick=controller::idle,modifier=Modifier.fillMaxWidth()){Text("结束休息，返回准备") } }
        controller.focusConfirmation?.let { item { V4Feedback(it) } }
        controller.notice?.let { item { V4Feedback(it) } }
        item { Spacer(Modifier.height(10.dp)) }
    }
    if(confirmEnd) AlertDialog(onDismissRequest={confirmEnd=false},title={Text("结束这一段学习？")},text={Text("已投入的有效时间会保存，剩余计划时间不计入航能。锁盒将进入安全结束流程。")},
        confirmButton={TextButton(onClick={confirmEnd=false;controller.end()}){Text("结束并结算")}},dismissButton={TextButton(onClick={confirmEnd=false}){Text("继续学习")}})
}

@Composable internal fun V4TaskChoice(title:String,detail:String,selected:Boolean,onClick:()->Unit) {
    Surface(onClick=onClick,shape=RoundedCornerShape(14.dp),color=if(selected)V4Teal.copy(alpha=.15f)else V4Surface,border=if(selected)androidx.compose.foundation.BorderStroke(1.dp,V4Teal)else null){
        Row(Modifier.fillMaxWidth().padding(13.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Icon(if(selected)Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,null,tint=if(selected)V4Teal else V4Muted,modifier=Modifier.size(21.dp))
            Column{Text(title,fontWeight=FontWeight.Medium);if(detail.isNotBlank())Text(detail,style=MaterialTheme.typography.bodySmall,color=V4Muted)}
        }
    }
}

@Composable private fun V4DeviceBase(controller:ExpeditionController) {
    val state=controller.deviceState?:return
    val snapshot=state.snapshot
    val content=controller.content?:return
    val reducer=remember(content){ExpeditionReducer(content)}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item{ V4WorldScene(snapshot,reduceMotion=state.lowMotion,onFacility={id->
            controller.page(DevicePage.BASE)
            when(id){"workshop"->controller.selectOption("workshop");"greenhouse"->controller.selectOption("greenhouse");"signal"->controller.selectOption("expedition");else->controller.selectOption("companions")}
        }) }
        item { Text(nextStepV4(snapshot),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold);Text(materialText(snapshot.inventory),style=MaterialTheme.typography.bodySmall,color=V4Muted) }
        item { V4Feedback(snapshot.message) }
        items(reducer.menuOptions(snapshot),key={it.id}){option->V4MenuOption(option,snapshot.menuIndex==reducer.menuOptions(snapshot).indexOf(option)){controller.selectOption(option.id)}}
        item { OutlinedButton(onClick={controller.page(DevicePage.EXPLORE)},modifier=Modifier.fillMaxWidth()){Text("打开探索地图")}}
    }
}

@Composable private fun V4GamePanel(controller:ExpeditionController,content:ExpeditionContent) {
    val state=controller.deviceState?:return
    val snapshot=state.snapshot
    val reducer=remember(content){ExpeditionReducer(content)}
    val map=reducer.currentMap(snapshot)
    val options=reducer.menuOptions(snapshot)
    val collision=committedWallFeedback(snapshot)
    val enlargedText=LocalDensity.current.fontScale>=1.5f
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>maxHeight*1.15f && maxWidth>=500.dp
        if(wide) Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            V4GameBoard(snapshot,content,reducer,Modifier.weight(1.2f).fillMaxHeight(),collision!=null,onObject={controller.deviceInput(DeviceInput.INTERACT,it)}){controller.gameAction(ExpeditionActionKind.ROTATE_WIRE,targetId=it.toString())}
            Column(Modifier.weight(1f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                V4GameDetails(controller,options,Modifier.weight(1f))
                V4Dpad(controller,snapshot.scene in setOf(ExpeditionScene.MAP,ExpeditionScene.TUTORIAL,ExpeditionScene.WIRING))
            }
        } else if(maxWidth<360.dp&&enlargedText) {
            V4CompactPlayPanel(controller,content,reducer,collision!=null)
        } else if(maxHeight<460.dp||enlargedText) Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            // Preserve a real, touchable board instead of assigning zero height to weighted children.
            // Resources remain visible while the board, controls and inspection actions can scroll.
            Text(map?.name?:"失联的信号",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            if(map!=null)V4FieldStatus(snapshot,content)
            val scroll=rememberLazyListState()
            LaunchedEffect(snapshot.scene){scroll.scrollToItem(if(snapshot.scene in setOf(ExpeditionScene.INSPECT,ExpeditionScene.PAUSE))2 else 0)}
            LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("V4CompactGameScroll"),state=scroll,verticalArrangement=Arrangement.spacedBy(9.dp)) {
                item { V4GameBoard(snapshot,content,reducer,Modifier.fillMaxWidth().aspectRatio(9f/7f),collision!=null,
                    onObject={controller.deviceInput(DeviceInput.INTERACT,it)}){controller.gameAction(ExpeditionActionKind.ROTATE_WIRE,targetId=it.toString())} }
                item { V4Dpad(controller,snapshot.scene in setOf(ExpeditionScene.MAP,ExpeditionScene.TUTORIAL,ExpeditionScene.WIRING)) }
                item { V4Feedback(snapshot.message) }
                items(options,key={it.id}){option->V4MenuOption(option,options.indexOf(option)==snapshot.menuIndex){controller.selectOption(option.id)}}
                item { V4GameStats(snapshot,content,reducer) }
            }
        } else Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(map?.name?:"失联的信号",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            if(map!=null)V4FieldStatus(snapshot,content)
            V4GameBoard(snapshot,content,reducer,Modifier.fillMaxWidth().weight(if(options.isEmpty())1.1f else .75f),collision!=null,onObject={controller.deviceInput(DeviceInput.INTERACT,it)}){controller.gameAction(ExpeditionActionKind.ROTATE_WIRE,targetId=it.toString())}
            if(options.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)){
                item { V4Feedback(snapshot.message) }
                items(options,key={it.id}){option->V4MenuOption(option,options.indexOf(option)==snapshot.menuIndex){controller.selectOption(option.id)}}
                item { V4GameStats(snapshot,content,reducer) }
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max=128.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                item { V4Feedback(snapshot.message) }
                item { V4GameStats(snapshot,content,reducer) }
            }
            V4Dpad(controller,snapshot.scene in setOf(ExpeditionScene.MAP,ExpeditionScene.TUTORIAL,ExpeditionScene.WIRING))
        }
    }
}

/** Large text on a narrow phone keeps the vehicle and four directions in view together. */
@Composable private fun V4CompactPlayPanel(controller:ExpeditionController,content:ExpeditionContent,reducer:ExpeditionReducer,collision:Boolean){
    val snapshot=controller.deviceState?.snapshot?:return
    val options=reducer.menuOptions(snapshot)
    val showMap=snapshot.scene in setOf(ExpeditionScene.MAP,ExpeditionScene.TUTORIAL,ExpeditionScene.WIRING)
    var goalVisible by rememberSaveable{mutableStateOf(false)}
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(4.dp)){
        if(reducer.currentMap(snapshot)!=null)V4FieldStatus(snapshot,content)
        if(showMap){
            V4GameBoard(snapshot,content,reducer,Modifier.fillMaxWidth().weight(1f),collision,
                onObject={controller.deviceInput(DeviceInput.INTERACT,it)}){controller.gameAction(ExpeditionActionKind.ROTATE_WIRE,targetId=it.toString())}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                listOf(DeviceInput.LEFT to Icons.Outlined.KeyboardArrowLeft,DeviceInput.UP to Icons.Outlined.KeyboardArrowUp,
                    DeviceInput.DOWN to Icons.Outlined.KeyboardArrowDown,DeviceInput.RIGHT to Icons.Outlined.KeyboardArrowRight).forEach{(input,icon)->
                    FilledTonalButton(onClick={controller.deviceInput(input)},contentPadding=PaddingValues(0.dp),shape=RoundedCornerShape(10.dp),
                        modifier=Modifier.weight(1f).height(48.dp).testTag("V4Move-${input.name}")){
                        Icon(icon,when(input){DeviceInput.LEFT->"向左移动";DeviceInput.RIGHT->"向右移动";DeviceInput.UP->"向上移动";else->"向下移动"},modifier=Modifier.size(30.dp))
                    }
                }
            }
        }else LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("V4CompactGameScroll"),verticalArrangement=Arrangement.spacedBy(8.dp)){
            item{Text(reducer.currentMap(snapshot)?.name?:"探索",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)}
            item{V4Feedback(snapshot.message)}
            items(options,key={it.id}){option->V4MenuOption(option,options.indexOf(option)==snapshot.menuIndex){controller.selectOption(option.id)}}
            item{V4GameStats(snapshot,content,reducer)}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
            if(showMap)Button(onClick={controller.deviceInput(DeviceInput.INTERACT)},contentPadding=PaddingValues(4.dp),
                modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("V4Interact")){Text(if(snapshot.scene==ExpeditionScene.WIRING)"旋转"else"交互")}
            TextButton(onClick={controller.deviceInput(DeviceInput.BACK)},contentPadding=PaddingValues(4.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text("返回")}
            if(showMap)TextButton(onClick={controller.deviceInput(DeviceInput.PAUSE)},contentPadding=PaddingValues(4.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("V4Pause")){Text("暂停")}
            TextButton(onClick={goalVisible=true},contentPadding=PaddingValues(4.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("V4CurrentGoal")){Text("目标")}
        }
    }
    if(goalVisible)AlertDialog(onDismissRequest={goalVisible=false},title={Text("当前目标")},text={
        Column(Modifier.heightIn(max=280.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(reducer.objective(snapshot));Text(snapshot.message,color=V4Muted)
        }
    },confirmButton={TextButton(onClick={goalVisible=false}){Text("继续探索")}})
}

@Composable private fun V4GameDetails(controller:ExpeditionController,options:List<MenuOption>,modifier:Modifier) {
    val s=controller.deviceState?.snapshot?:return;val c=controller.content?:return;val reducer=remember(c){ExpeditionReducer(c)}
    Column(modifier.fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Text(reducer.currentMap(s)?.name?:"失联的信号",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)
        if(reducer.currentMap(s)!=null)V4FieldStatus(s,c)
        LazyColumn(Modifier.fillMaxWidth().weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item{V4Feedback(s.message)}
            items(options,key={it.id}){option->V4MenuOption(option,options.indexOf(option)==s.menuIndex){controller.selectOption(option.id)}}
            item{V4GameStats(s,c,reducer)}
        }
    }
}

/** Live resources stay outside the scrollable message/menu area, including at large font sizes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun V4FieldStatus(s:ExpeditionSnapshot,c:ExpeditionContent){
    val equipment=s.active?.lockedEquipment?:s.equipped
    val capacity=(if(equipment==Equipment.RACK)c.rackCapacity else c.baseCapacity)+(s.active?.v5CargoBonus?:0)
    FlowRow(Modifier.fillMaxWidth().testTag("V4FieldStatus"),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text("货仓 ${s.active?.cargo?.units?:0}/$capacity",style=MaterialTheme.typography.labelMedium,color=Amber,fontWeight=FontWeight.Bold)
        Text(equipmentName(equipment),style=MaterialTheme.typography.labelMedium,color=V4Teal)
        Text("照明 ${s.base.consumables["glow"]?:0}",style=MaterialTheme.typography.labelMedium,color=V4Muted)
        Text("提示 ${s.base.consumables["echo"]?:0}",style=MaterialTheme.typography.labelMedium,color=V4Muted)
        (s.active?.v5ToolId?:s.v5?.equippedTool)?.let{id->Text(V5Content.tools.firstOrNull{it.id==id}?.name?:id,style=MaterialTheme.typography.labelMedium,color=V4Teal)}
    }
}

@Composable private fun V4GameStats(s:ExpeditionSnapshot,c:ExpeditionContent,r:ExpeditionReducer) {
    val run=s.active
    Surface(shape=RoundedCornerShape(14.dp),color=V4Surface){Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text(r.objective(s),style=MaterialTheme.typography.bodyMedium,color=V4Text)
        Text("货仓 ${run?.cargo?.units?:0} / ${(if((run?.lockedEquipment?:s.equipped)==Equipment.RACK)c.rackCapacity else c.baseCapacity)+(run?.v5CargoBonus?:0)}  ·  ${equipmentName(run?.lockedEquipment?:s.equipped)}",color=Amber,style=MaterialTheme.typography.labelLarge)
        Text("辅助用品 ${s.base.consumables.entries.joinToString(" · "){"${plantName(it.key)} ${it.value}"}.ifBlank{"暂无"}}",color=V4Muted,style=MaterialTheme.typography.labelMedium)
        Text(r.interactionLabel(s),color=V4Teal,style=MaterialTheme.typography.bodySmall)
        val echoCells=echoHintCells(r.currentMap(s),run)
        if(echoCells.isNotEmpty())Text("回声范围已标出：目标附近 ${echoCells.size} 格。${if(V4Content.targetVisible(run))"仍需亲自操作机关。"else"这是范围线索，尚未自动定位或修复目标。"}",color=Color(0xFFC8B4F0),style=MaterialTheme.typography.bodySmall)
        if(run?.kind==RunKind.PROLOGUE)Text("教学工具：${listOfNotNull("应急手柄".takeIf{"handle_found" in run.mechanism.flags},"备用电芯".takeIf{"battery_found" in run.mechanism.flags},"芽芽同行".takeIf{"yaya_following" in run.mechanism.flags}).joinToString(" · ").ifBlank{"寻找手柄或电芯"}}",color=Amber,style=MaterialTheme.typography.labelMedium)
        if(run?.mechanism?.measurements?.isNotEmpty()==true){
            Text("测量记录：${run.mechanism.measurements.entries.joinToString(" · "){"${it.key} 点距 ${it.value} 格"}}",color=Amber,style=MaterialTheme.typography.labelMedium)
            Text(if(V4Content.targetVisible(run))"目标已定位，接收器显示在地图上。"else if(run.mechanism.measurements.size>=2)"范围已经交叉。回到测量台，确认候选坐标。"else"到另一个标记点再次测量，用两条距离线索定位。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
        }
        if(run?.kind==RunKind.FREE&&run.expeditionId==3)Text("定向中继：${directionLabel(V4Content.relayDirection(run.mechanism))} · ${if(V4Content.targetVisible(run))"目标已定位"else"目标尚未锁定"}",color=V4Teal,style=MaterialTheme.typography.bodySmall)
        if(run?.kind==RunKind.FREE&&run.expeditionId==4)r.currentMap(s)?.let{map->Text("备用接收器：${if(V4Content.bypassPowered(run,map))"已供电"else if("bypass_latched" in run.mechanism.flags)"闸已合，等待X压住供电板"else"等待货箱压板与合闸"}",color=V4Teal,style=MaterialTheme.typography.bodySmall)}
    }}
}

@Composable private fun V4Dpad(controller:ExpeditionController,showDirections:Boolean) {
    val enlargedText=LocalDensity.current.fontScale>=1.5f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if(maxWidth<340.dp&&enlargedText)Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(showDirections)V4DirectionCluster(controller)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                if(showDirections)Button(onClick={controller.deviceInput(DeviceInput.INTERACT)},contentPadding=PaddingValues(horizontal=8.dp,vertical=8.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("V4Interact")){
                    Text(if(controller.deviceState?.snapshot?.scene==ExpeditionScene.WIRING)"旋转"else"交互")
                }
                TextButton(onClick={controller.deviceInput(DeviceInput.BACK)},contentPadding=PaddingValues(horizontal=8.dp,vertical=8.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text("返回")}
                TextButton(onClick={controller.deviceInput(DeviceInput.PAUSE)},contentPadding=PaddingValues(horizontal=8.dp,vertical=8.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("V4Pause")){Text("暂停")}
            }
        }else V4StandardDpad(controller,showDirections)
    }
}
@Composable private fun V4DirectionCluster(controller:ExpeditionController){
    Column(horizontalAlignment=Alignment.CenterHorizontally){
        V4Direction("↑",DeviceInput.UP,controller)
        Row{V4Direction("←",DeviceInput.LEFT,controller);Spacer(Modifier.width(47.dp));V4Direction("→",DeviceInput.RIGHT,controller)}
        V4Direction("↓",DeviceInput.DOWN,controller)
    }
}
@Composable private fun V4StandardDpad(controller:ExpeditionController,showDirections:Boolean) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
        if(showDirections)V4DirectionCluster(controller)
        else IconButton(onClick={controller.deviceInput(DeviceInput.BACK)}){Icon(Icons.Outlined.ArrowBack,"返回",tint=V4Teal)}
        Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(3.dp)){
            if(showDirections) Button(onClick={controller.deviceInput(DeviceInput.INTERACT)},modifier=Modifier.heightIn(min=48.dp).testTag("V4Interact")){Text(if(controller.deviceState?.snapshot?.scene==ExpeditionScene.WIRING)"旋转零件" else "交互 / 确认")}
            Row {TextButton(onClick={controller.deviceInput(DeviceInput.BACK)}){Text("返回")};TextButton(onClick={controller.deviceInput(DeviceInput.PAUSE)},modifier=Modifier.testTag("V4Pause")){Text("暂停")}}
        }
    }
}
@Composable private fun V4Direction(label:String,input:DeviceInput,controller:ExpeditionController){
    FilledTonalButton(onClick={controller.deviceInput(input)},contentPadding=PaddingValues(0.dp),shape=RoundedCornerShape(10.dp),modifier=Modifier.size(47.dp).padding(1.dp).testTag("V4Move-${input.name}")){Text(label,fontSize=23.sp)}
}

@Composable internal fun V4Feedback(text:String,error:Boolean=false){
    if(text.isBlank())return
    Surface(shape=RoundedCornerShape(12.dp),color=if(error)Color(0xFF4B2B31)else Color(0xFF203B42),contentColor=if(error)Color(0xFFFFBDC4)else V4Text){
        Text(text,Modifier.fillMaxWidth().padding(12.dp).testTag("V4ScreenFeedback"),style=MaterialTheme.typography.bodyMedium)
    }
}
@Composable internal fun V4MenuOption(option:MenuOption,selected:Boolean=false,onClick:()->Unit){
    Surface(onClick=onClick,enabled=option.enabled,shape=RoundedCornerShape(13.dp),color=if(selected)V4Teal.copy(alpha=.13f)else V4Surface,
        border=if(selected)androidx.compose.foundation.BorderStroke(1.dp,V4Teal.copy(alpha=.5f))else null,modifier=Modifier.fillMaxWidth().testTag("V4Option-${option.id}")){
        Row(Modifier.padding(13.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Column(Modifier.weight(1f)){Text(option.label,fontWeight=FontWeight.Medium,color=if(option.enabled)V4Text else V4Muted);if(option.detail.isNotBlank())Text(option.detail,style=MaterialTheme.typography.bodySmall,color=if(option.enabled)V4Muted else Amber)}
            Icon(if(option.enabled)Icons.Outlined.ChevronRight else Icons.Outlined.Info,null,tint=if(option.enabled)V4Teal else Amber,modifier=Modifier.size(20.dp))
        }
    }
}

@Composable internal fun V4GameBoard(s:ExpeditionSnapshot,c:ExpeditionContent,r:ExpeditionReducer,modifier:Modifier=Modifier,collision:Boolean=false,onObject:(String)->Unit={},onWire:(Int)->Unit={}){
    val map=r.currentMap(s);val run=s.active;val wiring=r.currentWiring(s)
    val echoCells=echoHintCells(map,run)
    Canvas(modifier.clip(RoundedCornerShape(18.dp)).background(V4Surface).border(if(collision)3.dp else 1.dp,if(collision)Amber else V4Line,RoundedCornerShape(18.dp))
        .testTag("V4GameBoard").semantics {contentDescription="${map?.name?:"星芽基地"}。${s.message}。${run?.facing?.name.orEmpty()}"+if(echoCells.isNotEmpty())"。回声范围覆盖${echoCells.size}格，提供范围线索，机关仍需亲自操作。"else""}
        .pointerInput(wiring,map,run?.mechanism,s.scene){detectTapGestures{pos->
            val viewport=BoardViewport(size.width.toFloat(),size.height.toFloat())
            val x=(pos.x-viewport.left)/viewport.scale+24f;val y=(pos.y-viewport.top)/viewport.scale+64f
            if(wiring!=null&&(s.scene==ExpeditionScene.WIRING||s.scene==ExpeditionScene.TUTORIAL)){
                val col=((x-78f)/104f).toInt();val row=((y-127f)/104f).toInt()
                if(x in 78f..390f&&y in 127f..335f&&col in 0..2&&row in 0..1)onWire(row*3+col)
            }else if(map!=null&&x in 24f..456f&&y in 64f..400f){
                val col=((x-24f)/48f).toInt();val row=((y-64f)/48f).toInt()
                val crate=run?.mechanism?.crates?.entries?.firstOrNull{it.value.x==col&&it.value.y==row}?.key
                val tile=map.rows.getOrNull(row)?.getOrNull(col)
                val objectId=crate?:tile?.takeIf{it !in ".#XY"&&(it!='G'||V4Content.targetVisible(run))&&V4Content.objectLabel(it).isNotBlank()}?.toString()
                objectId?.let(onObject)
            }
        }}){
        val viewport=BoardViewport(size.width,size.height)
        translate(viewport.left,viewport.top){scale(viewport.scale,viewport.scale,Offset.Zero){translate(-24f,-64f){
            if(wiring!=null&&(s.scene==ExpeditionScene.WIRING||s.scene==ExpeditionScene.TUTORIAL)){
                drawCircuit(wiring.orientations,wiring.rotatableCells,wiring.rotatableCells.getOrElse(wiring.selectedIndex){0},r.poweredCells(wiring),wiring.template=="B",wiring.completed,wiring.highlightedCell)
            } else if(map!=null){
                val position=s.visit?.position?:run?.position?:s.tutorial.position
                val facing=s.visit?.facing?:run?.facing?:s.tutorial.facing
                val claimed=run?.claimedSites?:s.history.lastOrNull{it.expeditionId==s.visit?.expeditionId}?.claimedSites.orEmpty()
                val visibleRows=if(V4Content.targetVisible(run))map.rows else map.rows.map{it.replace('G','.')}
                drawMap(visibleRows,(map.id-1).coerceIn(0,3),position.x,position.y,facing.ordinal,claimed,
                    run?.kind!=RunKind.LEGACY||"POWER" in s.milestones,"TRACKS" in s.milestones,"ANTENNA" in s.milestones,
                    (run?.lockedEquipment?:s.equipped)==Equipment.SEARCHLIGHT,(run?.lockedEquipment?:s.equipped)==Equipment.RACK,
                    run?.status==ExpeditionStatus.REPAIRED||map.id in s.completedExpeditions,0f)
                // Echo marks nearby terrain without revealing a hidden G or modifying any mechanism.
                // Tint bare terrain only; resource/goal icons remain intact and the rover is redrawn last.
                echoCells.forEach{point->
                    val topLeft=Offset(26f+point.x*48f,66f+point.y*48f)
                    if(visibleRows[point.y][point.x] in ".wM")drawRoundRect(Color(0xFFBAA0EB).copy(alpha=.18f),topLeft,Size(44f,44f),CornerRadius(6f))
                    drawRoundRect(Color(0xFFD3BFFA).copy(alpha=.72f),topLeft,Size(44f,44f),CornerRadius(6f),style=Stroke(1.4f))
                }
                val measurements=run?.mechanism?.measurements.orEmpty()
                if(run?.kind==RunKind.FREE&&run.expeditionId==3&&!V4Content.targetVisible(run)&&measurements.isNotEmpty())V4Content.signalCandidates(map).forEach{point->
                    val center=Offset(48f+point.x*48f,88f+point.y*48f)
                    drawCircle(V4Muted.copy(alpha=.7f),14f,center,style=Stroke(1.5f))
                    gameText("?",center.x-7f,center.y+7f,21f,V4Muted,true)
                }
                if(measurements.isNotEmpty())map.rows.forEachIndexed{row,line->line.forEachIndexed{col,tile->
                    if(tile!='#'&&measurements.all{(point,distance)->val origin=map.find(point.single());kotlin.math.abs(col-origin.x)+kotlin.math.abs(row-origin.y)==distance}){
                        drawRoundRect(Amber.copy(alpha=.16f),Offset(26f+col*48f,66f+row*48f),Size(43f,43f),CornerRadius(6f))
                        drawRoundRect(Amber.copy(alpha=.8f),Offset(26f+col*48f,66f+row*48f),Size(43f,43f),CornerRadius(6f),style=Stroke(1.5f))
                    }
                }}
                map.rows.forEachIndexed {row,line->line.forEachIndexed {col,tile->
                    if(tile in "pevkn123hfHwlgnro") {
                        val center=Offset(48f+col*48f,88f+row*48f)
                        val mechanism=run?.mechanism?:MechanismState()
                        val active=when(tile){'p'->mechanism.poweredSystems.isNotEmpty();'g'->"gate_open" in mechanism.flags||"emergency" in mechanism.flags||"gate" in mechanism.poweredSystems;
                            'l'->"lift" in mechanism.poweredSystems||"bridge" in mechanism.flags||"bridge_locked" in mechanism.flags;'w'->"drained" in mechanism.flags;'1','2','3'->tile.toString() in mechanism.measurements;
                            'e'->"emergency" in mechanism.flags||"bypass_latched" in mechanism.flags;'h'->"rescued" in mechanism.flags;'n'->"ANTENNA" in s.milestones;
                            'r'->"target_located" in mechanism.flags;'o'->mechanism.crates["X"]==GridPoint(col,row);else->false}
                        drawRoundRect(if(active)Color(0xFF315A4E)else Color(0xFF17384A),center-Offset(18f,18f),Size(36f,36f),CornerRadius(7f))
                        if(run?.kind==RunKind.PROLOGUE&&tile in "hf"){
                            if((tile=='h'&&"handle_found" in mechanism.flags)||(tile=='f'&&"battery_found" in mechanism.flags)){gameText("✓",center.x-10f,center.y+7f,25f,V4Teal,true);gameText("已取走",center.x-20f,center.y+23f,13f,V4Text,true)}
                            else if(tile=='h'){drawLine(Amber,center+Offset(-10f,4f),center+Offset(7f,-11f),5f);drawCircle(Amber,5f,center+Offset(10f,-13f));gameText("手柄",center.x-15f,center.y+23f,13f,V4Text,true)}
                            else {drawRoundRect(V4Teal,center-Offset(9f,13f),Size(18f,26f),CornerRadius(4f));drawLine(V4Background,center+Offset(-5f,0f),center+Offset(5f,0f),2f);drawLine(V4Background,center+Offset(0f,-5f),center+Offset(0f,5f),2f);gameText("电芯",center.x-15f,center.y+23f,13f,V4Text,true)}
                        }else if(tile=='r'){
                            val vector=directionVector(V4Content.relayDirection(mechanism))
                            val side=Offset(-vector.y,vector.x)
                            val tip=center+vector*14f
                            drawCircle(if("receiver" in mechanism.poweredSystems)V4Teal else V4Muted,15f,center,style=Stroke(2f))
                            drawLine(Amber,center-vector*10f,tip,3f)
                            drawLine(Amber,tip,tip-vector*7f+side*6f,3f);drawLine(Amber,tip,tip-vector*7f-side*6f,3f)
                            gameText("中继",center.x-15f,center.y+23f,13f,V4Text,true)
                        }else if(tile=='o'){
                            val powered=run?.let{V4Content.bypassPowered(it,map)}==true
                            drawRoundRect(if(active)Color(0xFF64835F)else Color(0xFF405565),center-Offset(21f,21f),Size(42f,42f),CornerRadius(4f))
                            drawRoundRect(if(powered)Amber else V4Teal,center-Offset(19f,19f),Size(38f,38f),CornerRadius(3f),style=Stroke(if(active)3f else 1.5f))
                            if(!active)gameText("↓",center.x-9f,center.y+7f,24f,V4Muted,true)
                            gameText("压板",center.x-15f,center.y+23f,13f,V4Text,true)
                        }else if(tile=='w'){
                            repeat(3){n->drawLine(if(active)Color(0xFFAB936C)else Color(0xFF75C5E3),center+Offset(-16f,-9f+n*9f),center+Offset(15f,-5f+n*9f),2f)}
                        }else if(tile=='g'||tile=='l'){
                            repeat(if(active)2 else 4){n->drawLine(if(active)V4Teal else Amber,center+Offset(-13f+n*(if(active)26 else 8),-15f),center+Offset(-13f+n*(if(active)26 else 8),15f),3f)}
                        } else {
                            drawRoundRect(if(active)V4Teal else V4Teal.copy(alpha=.5f),center-Offset(18f,18f),Size(36f,36f),CornerRadius(7f),style=Stroke(1.5f))
                            gameText(when(tile){'p'->"ϟ";'1','2','3'->tile.toString();'e'->"⇥";'v'->"≈";'k'->"↔";'n'->"⌁";'h','f'->if(active)"✓"else"✦";'H'->"↓";else->"○"},center.x-10f,center.y+8f,22f,if(active)V4Teal else Amber,true)
                        }
                    }
                }}
                if (run?.kind == RunKind.PROLOGUE) {
                    val goal = map.find('G')
                    val center = Offset(48f + goal.x * 48f, 88f + goal.y * 48f)
                    drawRoundRect(Color(0xFF284B59),center-Offset(22f,22f),Size(44f,44f),CornerRadius(6f))
                    if ("yaya_following" !in run.mechanism.flags) {
                        drawRobot(center.x, center.y + 1f, 28f)
                        drawLine(Amber, center + Offset(-19f, -19f), center + Offset(-19f, 17f), 2f)
                        drawLine(Amber, center + Offset(19f, -19f), center + Offset(19f, 17f), 2f)
                    } else {
                        gameText("✓", center.x - 10f, center.y + 7f, 25f, V4Teal, true)
                    }
                    gameText(if("yaya_following" in run.mechanism.flags)"已获救"else"芽芽",center.x-19f,center.y+23f,13f,V4Text,true)
                    drawRoundRect(V4Background.copy(alpha=.95f),Offset(26f,65f),Size(429f,23f),CornerRadius(3f))
                    gameText("你驾驶探索车   ϟ 配电台   ⇥ 应急杆   伙伴：芽芽",34f,82f,14f,V4Text,true,414f)
                }
                if(run?.contentVersion==3&&run.kind==RunKind.FREE){
                    val quest=V5Content.sideQuests.firstOrNull{it.regionId==run.expeditionId}
                    if(quest!=null){
                        val spot=map.find(quest.site);val center=Offset(48f+spot.x*48f,88f+spot.y*48f)
                        if(quest.site=='h'){
                            drawRoundRect(Color(0xFF284B59),center-Offset(20f,20f),Size(40f,40f),CornerRadius(6f))
                            if(quest.id in s.v5?.sideQuestClaims.orEmpty())gameText("✓",center.x-10f,center.y+7f,25f,V4Teal,true)
                            else if(run.expeditionId==1)drawRobot(center.x,center.y,25f)
                            else if(run.expeditionId==5){drawOval(Color(0xFF9ABE93),center-Offset(13f,11f),Size(26f,25f));drawOval(Color(0xFFBCDBA7),center-Offset(13f,17f),Size(8f,13f));drawCircle(V4Background,2f,center+Offset(-4f,0f));drawCircle(V4Background,2f,center+Offset(4f,0f))}
                            else gameText("⌁",center.x-11f,center.y+7f,25f,Amber,true)
                            gameText(when(run.expeditionId){1->"零零";5->"澜澜";else->"运输试验"},center.x-19f,center.y+23f,12f,V4Text,true)
                        }
                    }
                }
                run?.mechanism?.crates?.forEach { (crate,point)->
                    val center=Offset(48f+point.x*48f,88f+point.y*48f)
                    drawRoundRect(Color(0xFFB39868),center-Offset(15f,15f),Size(30f,30f),CornerRadius(5f))
                    drawLine(Color(0xFF6A6554),center+Offset(-10f,-13f),center+Offset(-10f,13f),3f);drawLine(Color(0xFF6A6554),center+Offset(10f,-13f),center+Offset(10f,13f),3f)
                    gameText(crate,center.x-6f,center.y+6f,15f,Color(0xFF283D44),true)
                    if(crate==run.mechanism.attachedCrate)drawLine(Amber,center,Offset(48f+position.x*48f,88f+position.y*48f),3f)
                    if(crate==run.mechanism.secondCrate)run.mechanism.crates[run.mechanism.attachedCrate]?.let{front->drawLine(V4Teal,center,Offset(48f+front.x*48f,88f+front.y*48f),3f)}
                }
                // Mechanism symbols are scenery; redraw actor last so it never disappears under an object.
                if(run?.kind!=RunKind.LEGACY||"POWER" in s.milestones)drawRover(48f+position.x*48f,94f+position.y*48f,.34f,"POWER" in s.milestones,"TRACKS" in s.milestones,"ANTENNA" in s.milestones,(run?.lockedEquipment?:s.equipped)==Equipment.SEARCHLIGHT,(run?.lockedEquipment?:s.equipped)==Equipment.RACK,facing.ordinal,bodyTint=cosmeticTint(s.base.equippedCosmetics["vehicle"].orEmpty()))
                else drawRobot(48f+position.x*48f,91f+position.y*48f,30f,facing.ordinal)
                if(run?.kind==RunKind.PROLOGUE&&"yaya_following" in run.mechanism.flags){
                    val direction=when(facing){Direction.NORTH->Offset(0f,-1f);Direction.EAST->Offset(1f,0f);Direction.SOUTH->Offset(0f,1f);Direction.WEST->Offset(-1f,0f)}
                    drawRobot(48f+position.x*48f-direction.x*22f,91f+position.y*48f-direction.y*22f,20f,celebrating=true)
                }
            } else if(s.scene==ExpeditionScene.ENDING)drawEnding(0f)
            else drawBase("POWER" in s.milestones,"TRACKS" in s.milestones,"ANTENNA" in s.milestones,s.equipped==Equipment.SEARCHLIGHT,s.equipped==Equipment.RACK,Equipment.NAMEPLATE in s.ownedEquipment,s.chapterSouvenir,0f)
        }}}
    }
}
/** The same letterbox transform is used for painting and inverse touch coordinates. */
internal data class BoardViewport(val width:Float,val height:Float){
    val scale=minOf(width/432f,height/336f).coerceAtLeast(.001f)
    val left=(width-432f*scale)/2f
    val top=(height-336f*scale)/2f
}
/** A presentation of the persisted, already-authorized echo effect; never grants target knowledge. */
internal fun echoHintCells(map:MapDefinition?,run:ExpeditionRun?):Set<GridPoint>{
    if(map==null||run==null||"echo" !in run.mechanism.usedItems)return emptySet()
    val goal=map.rows.flatMapIndexed{y,row->row.mapIndexedNotNull{x,tile->if(tile=='G')GridPoint(x,y)else null}}.singleOrNull()?:return emptySet()
    return map.rows.flatMapIndexed{y,row->row.mapIndexedNotNull{x,tile->
        if(tile!='#'&&kotlin.math.abs(x-goal.x)+kotlin.math.abs(y-goal.y)<=2)GridPoint(x,y)else null
    }}.toSet()
}
private fun directionVector(direction:Direction)=when(direction){Direction.NORTH->Offset(0f,-1f);Direction.EAST->Offset(1f,0f);Direction.SOUTH->Offset(0f,1f);Direction.WEST->Offset(-1f,0f)}
private fun directionLabel(direction:Direction)=when(direction){Direction.NORTH->"朝北";Direction.EAST->"朝东";Direction.SOUTH->"朝南";Direction.WEST->"朝西"}
internal fun energyLabel(seconds:Long)=if(seconds%60==0L)(seconds/60).toString()else "${seconds/60} + ${seconds%60}秒"
internal fun clockText(seconds:Long)="${(seconds/60).toString().padStart(2,'0')}:${(seconds%60).toString().padStart(2,'0')}"
internal fun phaseTitle(phase:DeviceSessionPhase)=when(phase){DeviceSessionPhase.IDLE->"准备就绪";DeviceSessionPhase.REST->"休息中";DeviceSessionPhase.FOCUSING->"专注航行中";DeviceSessionPhase.PAUSED->"航行已暂停";DeviceSessionPhase.RESULT->"这一段努力已保存";DeviceSessionPhase.RECOVERY->"请确认中断会话";DeviceSessionPhase.WAIT_DRAWER->"等待关闭锁盒";else->"设备正在处理"}
internal fun nextStepV4(s:ExpeditionSnapshot):String=when{
    !s.tutorial.completed&&s.milestones.isEmpty()->"先救出芽芽，让基地重新亮起来。"
    s.active?.kind==RunKind.PROLOGUE->"恢复供电或松开门锁，帮助芽芽回到基地。"
    s.active?.kind==RunKind.COMMISSION->"继续${V4Content.commissions.firstOrNull{it.type==s.active?.commissionType}?.name?:"探索委托"} · 现场已保存，再次继续不扣航能。"
    s.active!=null->"${V4Content.regions.firstOrNull{it.id==s.active?.expeditionId}?.name?:"探索现场"} · 完成目标，也可以寻找沿路的支线。"
    s.chapterSouvenir->"信号已经送达。选一个委托，或回旧地寻找遗漏的故事。"
    else->"下个目标：${listOf("修复长途动力与牵引装置","沿河岸救回维护机器人","追踪雾林中继信号","让沉默的信号塔再次亮起")[s.completedExpeditions.size.coerceIn(0,3)]}"
}
internal fun plantName(id:String)=when(id.uppercase()){ "GLOWMOSS","GLOW_MOSS","MOSS","LIGHT","GLOW"->"荧光藓照明";"ECHOFERN","ECHO_FERN","FERN","HINT","ECHO"->"回声提示";"STARFLOWER","STAR_FLOWER","FLOWER","PIGMENT"->"星纹染料";else->id }
internal fun queueLabel(controller: ExpeditionController): String {
    if (controller.tasksHost.profile == "expedition-first") {
        val state = controller.tasksHost.state
        val queue = state.accessoryResult?.queue
        return when {
            state.accessoryError != null -> "同步异常 · ${state.accessoryError}"
            queue == null || queue.revision != state.taskRevision -> "待同步 · 连接后自动更新"
            queue.deferred -> "已发送 · 本次专注结束后更新"
            else -> "已到设备 · ${queue.itemCount} 项待学"
        }
    }
    return when(controller.queueSyncStatus) {
        QueueSyncStatus.SYNCED -> "已到设备 · ${controller.deviceState?.taskQueue?.size?:0} 项待学"
        QueueSyncStatus.PENDING -> "待同步 · 连接后自动更新"
        QueueSyncStatus.ERROR -> "同步异常 · ${controller.queueSyncError.orEmpty()}"
    }
}
