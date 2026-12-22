package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.expedition.core.V6Rules
import com.example.studyrpg.expedition.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sin

/** Visual projection only: no game input or rewards; paused/background views do not animate. */
@Composable internal fun V6AutoVoyage(controller: ExpeditionController) {
    val state = controller.deviceState ?: return
    val session = state.session ?: return
    val world = state.snapshot.v6
    var endConfirm by rememberSaveable { mutableStateOf(false) }
    var emergencyConfirm by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer); onDispose { lifecycle.removeObserver(observer) }
    }
    val animate = resumed && controller.deviceUiState?.lowMotion != true && state.phase == DeviceSessionPhase.FOCUSING
    var tick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animate) { while (animate) { delay(100); tick = (tick + .001f) % 1f } }
    if(endConfirm) {
        DeviceInlineConfirmation("结束本段航行？","按实际有效投入保存成果，随后直接进入休息。","结束并进入休息","继续航行",
            onConfirm={endConfirm=false;controller.end()},onDismiss={endConfirm=false})
        return
    }
    if(emergencyConfirm) {
        DeviceInlineConfirmation("暂停并请求开锁","立即停止新增计时，保留之前有效投入。开锁结果仍等待独立锁舌反馈。","立即请求开锁","取消",
            onConfirm={emergencyConfirm=false;controller.emergencyUnlock()},onDismiss={emergencyConfirm=false},confirmTag="V5ConfirmEmergency")
        return
    }
    Column(Modifier.fillMaxSize().testTag("V6AutoVoyage"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(session.taskTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${phaseTitle(state.phase)} · ${clockText((session.plannedSeconds-session.effectiveSeconds).coerceAtLeast(0))}", color = V4Teal)
            Text(if (session.currentSegmentMode == LockMode.LOCKBOX) if(state.lockFlow.stage==LockFlowStage.VERIFIED) "${if(state.sensorCapabilities.simulated) "模拟" else ""}盒锁已验证" else "盒锁状态待确认" else "普通航行", color = Amber)
        }
        Canvas(Modifier.fillMaxWidth().weight(1f).heightIn(min=50.dp)) {
            val w=size.width; val h=size.height
            drawRect(Brush.verticalGradient(listOf(Color(0xFF071421),Color(0xFF173346),Color(0xFF0C1D2C))))
            drawCircle(Brush.radialGradient(listOf(Color(0x4437839B),Color.Transparent), Offset(w*.7f,h*.35f),w*.45f),w*.45f,Offset(w*.7f,h*.35f))
            repeat(70) { i ->
                val x=((i*37.17f/w + 1f - tick*(.12f+i%3*.04f))%1f)*w
                val y=((i*71.13f)%h)
                drawCircle(Color(0xFFD3EBE9).copy(alpha=.18f+(i%4)*.13f),if(i%7==0)1.7f else .8f,Offset(x,y))
            }
            val planet=Offset(w*.83f-tick*w*.08f,h*.25f)
            drawCircle(Color(0xFF1E4659),h*.23f,planet)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF66A5AB),Color(0xFF1C314B)),planet-Offset(h*.06f,h*.06f),h*.34f),h*.215f,planet)
            drawOval(Color(0x8868C7C2),Offset(planet.x-h*.4f,planet.y-h*.04f),Size(h*.8f,h*.09f),style=Stroke(2f))
            val x=w*.42f; val y=h*.53f+sin(tick*6.283f)*h*.014f
            val length=minOf(w*.3f,h*.75f); val width=length*.32f
            drawOval(Color(0xFF152231),Offset(x-length*.55f,y-width*.55f),Size(length*1.16f,width*1.6f))
            drawOval(Brush.horizontalGradient(listOf(Color.Transparent,Color(0x6658F3D0),Color(0xFFABFFF0))),Offset(x-length*.95f,y-width*.25f),Size(length*.52f,width*.5f))
            val body=Path().apply{moveTo(x+length*.6f,y);lineTo(x+length*.23f,y-width*.62f);lineTo(x-length*.42f,y-width*.5f);lineTo(x-length*.5f,y+width*.5f);lineTo(x+length*.15f,y+width*.68f);close()}
            drawPath(body,Brush.verticalGradient(listOf(Color(0xFFCAD3C8),Color(0xFF8FA9AA),Color(0xFF3E5B70)),y-width,y+width))
            drawPath(body,Color(0xFFEBEFDA),style=Stroke(1.5f))
            drawOval(Color(0xFF193D51),Offset(x-length*.03f,y-width*.33f),Size(length*.27f,width*.6f))
            drawOval(Color(0xFF94E3DE),Offset(x+length*.04f,y-width*.25f),Size(length*.16f,width*.22f))
            repeat((world?.hullLevel ?: 1).coerceIn(1,3)) { i ->
                drawRoundRect(Color(0xFF6B858C),Offset(x-length*.37f+i*length*.15f,y-width*.68f),Size(length*.11f,width*.3f))
                drawCircle(Color(0xFFB0E9CC),3f,Offset(x-length*.31f+i*length*.15f,y-width*.54f))
            }
            val companions=world?.companions.orEmpty().take(4)
            companions.forEachIndexed { i,_ ->
                val cx=w*.12f+i*18f
                drawCircle(Color(0xFF7CD3BA),5f,Offset(cx,h*.84f))
                drawRoundRect(Color(0xFF476C69),Offset(cx-5,h*.84f+4),Size(10f,8f))
            }
            if((world?.hullLevel ?: 1)>=3){
                drawOval(Color(0xFF9AADAF),Offset(w*.24f,h*.7f),Size(35f,12f))
                drawLine(Color(0xFF5DE3D0),Offset(w*.22f,h*.7f+6),Offset(w*.24f,h*.7f+6),3f)
            }
        }
        Text("自动航行 · 无需驾驶或领取 · ${session.companionId?.let{V6Rules.companionNames[it]} ?: "独自同行"}", color=V4Muted,style=MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress={world?.universe?.planetProgress ?: (session.effectiveSeconds%1800)/1800f},modifier=Modifier.fillMaxWidth())
        Text("测绘 ${world?.universe?.multiplier ?: 1.0}× · 本段真实投入 ${duration(session.effectiveSeconds)}",color=V4Teal,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick={if(state.phase==DeviceSessionPhase.FOCUSING)controller.pause() else controller.page(DevicePage.STUDY)},modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text(if(state.phase==DeviceSessionPhase.FOCUSING)"暂停" else "返回航行")}
            OutlinedButton(onClick={endConfirm=true},modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text("结束本段")}
            OutlinedButton(onClick={emergencyConfirm=true},modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text("应急取机")}
        }
    }
}

internal class DeviceConfirmationKeys { var handler:((KeyEvent)->Boolean)?=null }
internal val LocalDeviceConfirmationKeys=staticCompositionLocalOf<DeviceConfirmationKeys?>{null}

/** A scrollable confirmation inside the hardware display, including its A/B and directional inputs. */
@Composable internal fun DeviceInlineConfirmation(title:String,body:String,confirmLabel:String,dismissLabel:String,
    onConfirm:()->Unit,onDismiss:()->Unit,confirmTag:String="V6ConfirmEnd") {
    val scroll=rememberScrollState()
    val scope=rememberCoroutineScope()
    val keys=LocalDeviceConfirmationKeys.current
    val confirm by rememberUpdatedState(onConfirm)
    val dismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(keys) {
        keys?.handler={event->
            if(event.type==KeyEventType.KeyDown)when(event.key){
                Key.Enter,Key.DirectionCenter,Key.A,Key.ButtonA->confirm()
                Key.Escape,Key.Back,Key.B,Key.ButtonB->dismiss()
                Key.DirectionUp->scope.launch{scroll.animateScrollTo((scroll.value-96).coerceAtLeast(0))}
                Key.DirectionDown->scope.launch{scroll.animateScrollTo((scroll.value+96).coerceAtMost(scroll.maxValue))}
                else->Unit
            }
            true
        }
        onDispose{keys?.handler=null}
    }
    Surface(Modifier.fillMaxSize().testTag("V6InlineConfirmation"),color=V4Surface,contentColor=V4Text) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=V4Teal)
            Text(body)
            Button(onClick=onConfirm,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(confirmTag)){Text(confirmLabel)}
            OutlinedButton(onClick=onDismiss,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text(dismissLabel)}
            Text("A 确认 · B 返回 · 上下滚动",style=MaterialTheme.typography.labelSmall,color=V4Muted)
        }
    }
}
