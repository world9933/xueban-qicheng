package com.example.studyrpg.expedition.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.studyrpg.expedition.core.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

private val voyageInk=Color(0xFF0A1827)
private val voyagePanel=Color(0xFF142B3A)
private val voyageMint=Color(0xFF9DEBD2)
private val voyagePale=Color(0xFFDCEDEB)
private val voyageMuted=Color(0xFF9AB7C4)
private val voyageGold=Color(0xFFE4BD7E)
private val voyageBackground=Brush.verticalGradient(listOf(Color(0xFF081522),Color(0xFF173041),Color(0xFF101E30)))
private val voyageGrid=Path().apply {
    repeat(12){i->moveTo(22f+i*48f,74f);lineTo(22f+i*48f,332f)}
    repeat(6){i->moveTo(22f,74f+i*48f);lineTo(585f,74f+i*48f)}
}
private data class VoyageSceneGeometry(val objectives:List<V6Objective>,val hazards:List<V6Hazard>,
    val repaired:List<V6Objective>,val nebula:Brush) {
    val depthOrderedObjectives=objectives.sortedBy { it.y }
    val routeSegments=(listOf(wp(V6AdventureEngine.DOCK_X,V6AdventureEngine.DOCK_Y))+
        objectives.map { wp(it.x,it.y) }).zipWithNext()
}
private val alternateRouteSegments=listOf(wp(V6AdventureEngine.DOCK_X,V6AdventureEngine.DOCK_Y),
    wp(30,25),wp(220,25),wp(220,120)).zipWithNext()

/** 800 × 480 logical hardware reference; every action and error is inside its screen. */
@Composable fun V6AdventureScreen(state:V6VoyageState,onInput:(V6AdventureInput)->Unit,
    modifier:Modifier=Modifier,lowMotion:Boolean=false,onExit:()->Unit={}) {
    val route=V6Content.route(state.routeId)?:return
    val geometry=remember(state.routeId,state.layout,state.segment,state.routeChoice,state.completedBefore,state.inheritedFlags) {
        VoyageSceneGeometry(V6AdventureEngine.objectives(state),V6AdventureEngine.hazards(state).sortedBy { it.y },
            V6AdventureEngine.repairedScenery(state),Brush.radialGradient(
                listOf(Color(route.color).copy(alpha=.14f),Color.Transparent),Offset(390f,200f),220f))
    }
    val scanRange=remember(state.modules,state.companions){V6AdventureEngine.scanRange(state)}
    val visibleObjectives=remember(geometry,state.x,state.y,state.scanned,state.completed,scanRange) {
        geometry.objectives.filter { o->o.id in state.scanned||o.id in state.completed||
            kotlin.math.hypot((state.x-o.x).toDouble(),(state.y-o.y).toDouble()).toInt()<=scanRange+15 }
    }
    val visibleIds=remember(visibleObjectives){visibleObjectives.map{it.id}.toSet()}
    var selection by remember(state.phase,state.activeEventId) { mutableIntStateOf(0) }
    var confirmAbandon by remember(state.id,state.phase) { mutableStateOf(false) }
    val requester=remember { FocusRequester() }
    var focusNodeAttached by remember(state.id) { mutableStateOf(false) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var active by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver { _,_->active=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer);onDispose { lifecycle.removeObserver(observer) }
    }
    val animate=active&&!lowMotion&&state.phase==V6VoyagePhase.DRIVING
    val animationPhase:State<Float> = if(animate) {
        val transition=rememberInfiniteTransition(label="航路低频动态")
        transition.animateFloat(0f,1f,infiniteRepeatable(tween(18000,easing=LinearEasing)),label="航路星尘")
    }else rememberUpdatedState(0f)
    val primary:()->Unit={when(state.phase) {
        V6VoyagePhase.ROUTE_SELECT->onInput(V6AdventureInput.ChooseRoute(selection))
        V6VoyagePhase.EVENT->onInput(V6AdventureInput.ChooseEvent(selection))
        V6VoyagePhase.PAUSED->onInput(V6AdventureInput.Resume)
        V6VoyagePhase.DRIVING->{
            val near=V6AdventureEngine.nearest(state)
            when {
                near!=null&&near.id !in state.scanned->onInput(V6AdventureInput.Scan)
                near!=null->onInput(V6AdventureInput.Interact)
                state.x<45&&state.y>95->onInput(V6AdventureInput.Dock)
                else->onInput(V6AdventureInput.Scan)
            }
        }
        else->onExit()
    }}
    // BoxWithConstraints subcomposes its child later; restoration may launch effects before attachment.
    LaunchedEffect(state.id,focusNodeAttached) { if(focusNodeAttached)requester.requestFocus() }
    BoxWithConstraints(modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
    val fittedWidth=if(maxHeight==Dp.Infinity)maxWidth else minOf(maxWidth,maxHeight*(800f/480f))
    BoxWithConstraints(Modifier.width(fittedWidth).aspectRatio(800f/480f)
        .clip(RoundedCornerShape(16.dp)).background(voyageInk)
        .focusRequester(requester).onGloballyPositioned { focusNodeAttached=true }.onPreviewKeyEvent { event ->
            if(event.type!=KeyEventType.KeyDown)return@onPreviewKeyEvent false
            when(event.key) {
                Key.DirectionUp,Key.DirectionDown,Key.DirectionLeft,Key.DirectionRight->{
                    if(state.phase==V6VoyagePhase.DRIVING)onInput(V6AdventureInput.Move(
                        if(event.key==Key.DirectionLeft)-1 else if(event.key==Key.DirectionRight)1 else 0,
                        if(event.key==Key.DirectionUp)-1 else if(event.key==Key.DirectionDown)1 else 0))
                    else if(state.phase in setOf(V6VoyagePhase.EVENT,V6VoyagePhase.ROUTE_SELECT)) {
                        val count=if(state.phase==V6VoyagePhase.EVENT)V6AdventureEngine.event(state)?.options?.size?:3 else 3
                        selection=Math.floorMod(selection+if(event.key in setOf(Key.DirectionLeft,Key.DirectionUp))-1 else 1,count)
                    };true
                }
                Key.A,Key.Enter,Key.DirectionCenter,Key.ButtonA->{primary();true}
                Key.B,Key.Escape,Key.Back,Key.ButtonB,Key.ButtonStart,Key.Spacebar->{onInput(if(state.phase==V6VoyagePhase.PAUSED)V6AdventureInput.Resume else V6AdventureInput.Pause);true}
                Key.S->{onInput(V6AdventureInput.Scan);true}
                Key.T->{onInput(V6AdventureInput.Tow);true}
                Key.D->{onInput(V6AdventureInput.Dock);true}
                else->false
            }
        }.focusable().testTag("V6AdventureScreen")) {
        val unit=maxWidth/800f
        Canvas(Modifier.fillMaxSize().semantics { contentDescription="${route.title}，${state.x},${state.y}。${state.message}" }) {
            // Read the animation snapshot in draw only. Static controls never subscribe to frame ticks.
            scale(size.width/800f,size.height/480f,Offset.Zero) {
                drawVoyageScene(state,animationPhase.value,geometry,visibleIds,scanRange)
            }
        }
        VoyageText(route.title,unit,18f,12f,570f,30f,20,true,voyagePale)
        VoyageText("${state.segment+1}/${V6AdventureEngine.segmentCount(state)} · ${V6AdventureEngine.segmentTitle(state)} / ${listOf("碎星回廊","环岛折线","潮汐侧翼")[(state.layout+state.segment)%3]}",unit,20f,43f,560f,22f,11,false,voyageMuted)
        if(state.phase !in setOf(V6VoyagePhase.COMPLETE,V6VoyagePhase.ABANDONED)) {
            VoyageButton("返回 / B",unit,620f,10f,80f,52f,{onInput(V6AdventureInput.Pause)},tag="V6VoyageBack")
            VoyageButton("暂停",unit,710f,10f,72f,52f,{onInput(V6AdventureInput.Pause)},tag="V6VoyagePause")
        }
        when(state.phase) {
            V6VoyagePhase.ROUTE_SELECT->{
                VoyagePanel(unit,18f,78f,364f,324f)
                VoyageText(if(state.segment>0)"接续现场 · 第 ${state.segment+1} 段" else if(state.completedBefore)"再次出航 · 设施已保留" else "回声航路 / 航前简报",unit,36f,98f,326f,32f,17,true,voyageMint)
                VoyageText(state.message,unit,36f,142f,326f,144f,16,false,voyagePale)
                VoyageText("预计 ${route.estimatedMinutes}\n同行：${crewNames(state)}\n装备：${state.modules.mapNotNull { id->V6Content.modules.firstOrNull{it.id==id}?.title }.joinToString(" / ").ifBlank{"基础工具"}}",unit,36f,300f,326f,92f,13,false,voyageMuted)
                V6Content.routeChoices.forEachIndexed { index,choice ->
                    val y=78f+index*108f
                    VoyagePanel(unit,400f,y,382f,98f,selected=selection==index)
                    VoyageText(choice.title,unit,418f,y+10f,225f,26f,17,true,voyagePale)
                    VoyageText(choice.risk,unit,418f,y+38f,224f,22f,12,false,voyageGold)
                    VoyageText(choice.description,unit,418f,y+62f,250f,28f,11,false,voyageMuted)
                    VoyageButton("出发",unit,688f,y+23f,76f,52f,{onInput(V6AdventureInput.ChooseRoute(index))},accent=true,tag="V6ChooseRoute$index")
                }
                VoyageText("方向键选择航路，A 出发；驾驶时 A 自动扫描 / 交互，B 暂停。费用已随行动创建支付，恢复不重复收费。",unit,22f,420f,754f,40f,12,false,voyageMuted)
            }
            V6VoyagePhase.DRIVING->{
                visibleObjectives.forEach { o ->
                    if(state.towingId!=o.id) {
                        val p=wp(o.x,o.y)
                        VoyageText("${if(o.id in state.completed)"✓" else "○"} ${o.title}",unit,p.x-46f,p.y+17f,99f,20f,10,false,
                            if(o.id in state.completed)voyageMint else voyagePale)
                    }
                }
                VoyageText("接驳点",unit,36f,322f, 70f, 20f,10,true,voyageMint)
                VoyagePanel(unit,603f,73f,179f,312f)
                VoyageText("航行目标",unit,617f,83f,150f,25f,15,true,voyageMint)
                val objectives=geometry.objectives
                objectives.take(6).forEachIndexed { index,o ->
                    val done=o.id in state.completed
                    VoyageText("${if(done)"✓" else if(o.optional)"◇" else "○"} ${o.title}",unit,615f,119f+index*35f,151f,32f,12,done,if(done)voyageMint else voyagePale)
                }
                VoyageText("${objectives.count{it.id in state.completed}}/${objectives.size} 本段完成\n${crewNames(state)}\n${if(state.towingId!=null)"牵引中 · 回接驳点交付" else if(V6AdventureEngine.readyToReturn(state))"目标完成 · 可停靠接续" else "扫描 → 接近 → 操作"}",unit,617f,315f,151f,63f,11,false,voyageMuted)
                VoyagePanel(unit,190f,336f,401f,62f)
                VoyageText(state.message,unit,202f,344f,376f,46f,12,false,voyagePale)
                VoyageButton("▲",unit,74f,350f,52f,52f,{onInput(V6AdventureInput.Move(0,-1))},hold=true,tag="V6MoveUp")
                VoyageButton("◀",unit,18f,408f,52f,52f,{onInput(V6AdventureInput.Move(-1,0))},hold=true,tag="V6MoveLeft")
                VoyageButton("▼",unit,74f,408f,52f,52f,{onInput(V6AdventureInput.Move(0,1))},hold=true,tag="V6MoveDown")
                VoyageButton("▶",unit,130f,408f,52f,52f,{onInput(V6AdventureInput.Move(1,0))},hold=true,tag="V6MoveRight")
                VoyageButton("扫描",unit,207f,408f,84f,52f,{onInput(V6AdventureInput.Scan)},tag="V6Scan")
                VoyageButton("交互 / A",unit,299f,408f,92f,52f,primary,accent=true,tag="V6Interact")
                VoyageButton(if(state.towingId!=null)"牵引中" else "牵引",unit,399f,408f,84f,52f,{onInput(V6AdventureInput.Tow)},tag="V6Tow")
                VoyageButton(if(state.segment+1<V6AdventureEngine.segmentCount(state))"停靠接续" else "停靠返航",unit,491f,408f,100f,52f,{onInput(V6AdventureInput.Dock)},accent=V6AdventureEngine.readyToReturn(state),tag="V6Dock")
                VoyageText("环境冲击 ${state.impacts}\n${if("shield" in state.modules)if(state.shieldUsed)"防护罩已消耗" else "防护罩待命" else "可安全重试"}\n${if("stabilizer" in state.modules)"姿态稳定器在线" else "方向键 · A / B"}",unit,619f,404f,160f, 60f,11,false,voyageMuted)
            }
            V6VoyagePhase.EVENT->{
                val event=V6AdventureEngine.event(state)
                if(event!=null) {
                    VoyagePanel(unit,18f,78f,350f,324f)
                    VoyageText("${event.category} / 现场记录",unit,36f,95f,310f,25f,12,true,voyageGold)
                    VoyageText(event.title,unit,36f,132f,310f,48f,22,true,voyagePale)
                    VoyageText(event.story,unit,36f,195f,310f,156f,16,false,voyagePale)
                    VoyageText("${crewNames(state)}\n${if(state.activeOperationId!=null)"按维护牌依次操作，进度可恢复。" else "前两种方案无需特殊装备。"}",unit,36f,347f,310f,43f,12,false,voyageMuted)
                    event.options.forEachIndexed { index,option ->
                        val y=78f+index*108f
                        val available=V6AdventureEngine.optionAvailable(state,option)
                        VoyagePanel(unit,384f,y,398f,98f,selected=selection==index)
                        VoyageText(option.title,unit,400f,y+12f,268f,50f,16,true,if(available)voyagePale else voyageMuted)
                        val requirement=option.requiredModule?.let{id->V6Content.modules.firstOrNull{it.id==id}?.title}
                            ?:option.requiredCompanion?.let{if(it=="maoding")"铆钉同行" else "栖栖同行"}
                        VoyageText(if(state.activeOperationId!=null)"现场接口 ${index+1} · 核对维护顺序" else requirement?.let{"${if(available)"已具备" else "需要"}：$it"}?:"手动方案 · 始终可用",unit,400f,y+68f,265f,20f,11,false,if(available)voyageMint else voyageGold)
                        VoyageButton(if(available)"选择" else "待配备",unit,688f,y+23f,76f,52f,{onInput(V6AdventureInput.ChooseEvent(index))},accent=available,enabled=available,tag="V6EventOption$index")
                    }
                }
                VoyageText(state.message,unit,22f,421f,754f,40f,12,false,voyageMuted)
            }
            V6VoyagePhase.PAUSED->{
                VoyagePanel(unit,148f, 90f,504f,312f)
                VoyageText(if(confirmAbandon)"放弃这次出航？" else "航行已暂停",unit,176f,116f,448f,42f,25,true,voyagePale)
                VoyageText(if(confirmAbandon)"永久许可仍保留，本次补给不返还。未带回的现场成果不会结算。" else "现场、货物、扫描和事件选择都已保存。继续航行与恢复同一次行动不会再次收费。",unit,176f,177f,448f,92f,17,false,voyageMuted)
                VoyageButton(if(confirmAbandon)"继续保留" else "继续航行 / A",unit,176f,298f,206f, 60f,{confirmAbandon=false;onInput(V6AdventureInput.Resume)},accent=true,tag="V6Resume")
                VoyageButton(if(confirmAbandon)"确认放弃" else "放弃并返航",unit,402f,298f,222f, 60f,{if(confirmAbandon){onInput(V6AdventureInput.Abandon);onExit()}else confirmAbandon=true},tag="V6Abandon")
                VoyageText("返回键 B 恢复航行",unit,176f,372f,448f,24f,12,false,voyageMuted)
            }
            V6VoyagePhase.COMPLETE,V6VoyagePhase.ABANDONED->{
                VoyagePanel(unit, 90f,98f,620f,300f)
                VoyageText(if(state.phase==V6VoyagePhase.COMPLETE)"归航完成" else "已返回基地",unit,120f,125f,560f,46f,26,true,voyageMint)
                VoyageText(state.message,unit,120f,191f,560f,96f,18,false,voyagePale)
                VoyageText("成果位置：${route.destination}",unit,120f,295f,560f,32f,14,false,voyageGold)
                VoyageButton("返回基地 / A",unit,260f,338f,280f, 50f,onExit,accent=true,tag="V6AdventureComplete")
            }
        }
    }
    }
}





private fun crewNames(s:V6VoyageState)=s.companions.joinToString(" / "){when(it){"maoding"->"铆钉";"qiqi"->"栖栖";"yaya"->"芽芽";else->it}}.ifBlank{"芽芽远程协作"}

@Composable private fun VoyagePanel(unit:Dp,x:Float,y:Float,w:Float,h:Float,selected:Boolean=false) {
    Box(Modifier.offset(unit*x,unit*y).size(unit*w,unit*h).clip(RoundedCornerShape(unit*12f))
        .background(voyagePanel.copy(alpha=.97f)).border(unit*if(selected)1.6f else .7f,
            if(selected)voyageMint else Color(0xFF345361),RoundedCornerShape(unit*12f)))
}
/** Measure and draw with the same complete style; fitting is cached, never done per animation frame. */
@Composable private fun voyageFittedStyle(text:String,unit:Dp,w:Float,h:Float,font:Int,bold:Boolean,maxLines:Int=Int.MAX_VALUE):TextStyle {
    val density=LocalDensity.current
    val measurer=rememberTextMeasurer()
    return remember(text,unit,w,h,font,bold,maxLines,density.density,density.fontScale,measurer) {
        val constraints=Constraints(maxWidth=with(density){(unit*w).toPx()}.toInt().coerceAtLeast(1),
            maxHeight=with(density){(unit*h).toPx()}.toInt().coerceAtLeast(1))
        fun style(scale:Float)=TextStyle(fontFamily=FontFamily.Default,
            fontSize=(font*unit.value*scale).sp,lineHeight=(font*1.35f*unit.value*scale).sp,
            letterSpacing=0.sp,fontWeight=if(bold)FontWeight.SemiBold else FontWeight.Normal)
        fun fits(scale:Float)=!measurer.measure(text,style=style(scale),constraints=constraints,
            maxLines=maxLines,softWrap=maxLines!=1).hasVisualOverflow
        if(fits(1f)) style(1f) else {
            var low=0.1f;var high=1f
            repeat(12) { val mid=(low+high)/2f;if(fits(mid))low=mid else high=mid }
            style(low*.98f)
        }
    }
}
@Composable private fun VoyageText(text:String,unit:Dp,x:Float,y:Float,w:Float,h:Float,font:Int=14,bold:Boolean=false,color:Color=voyagePale) {
    val fitted=voyageFittedStyle(text,unit,w,h,font,bold)
    Text(text,Modifier.offset(unit*x,unit*y).size(unit*w,unit*h),color=color,style=fitted,
        overflow=TextOverflow.Clip)
}
@Composable private fun VoyageButton(text:String,unit:Dp,x:Float,y:Float,w:Float,h:Float,onClick:()->Unit,
    accent:Boolean=false,enabled:Boolean=true,hold:Boolean=false,tag:String="") {
    val latestClick by rememberUpdatedState(onClick)
    val fitted=voyageFittedStyle(text,unit,w-12f,h-10f,14,true,1)
    val action=if(hold)Modifier.pointerInput(enabled) {
        if(enabled)coroutineScope {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed=false).consume()
                latestClick()
                val repeat=launch { delay(280);while(true){latestClick();delay(110)} }
                try { waitForUpOrCancellation()?.consume() } finally { repeat.cancel() }
            }
        }
    }else Modifier.clickable(enabled=enabled,role=Role.Button,onClick=onClick)
    Box(Modifier.offset(unit*x,unit*y).size(unit*w,unit*h).clip(RoundedCornerShape(unit*10f))
        .background(if(accent)voyageMint else if(enabled)Color(0xFF264655) else Color(0xFF203440))
        .border(unit*.8f,if(accent)Color(0xFFC4FBEA)else Color(0xFF486776),RoundedCornerShape(unit*10f))
        .then(action).testTag(tag).semantics {
            role=Role.Button;contentDescription=text
            if(!enabled)disabled()
            if(hold)onClick { if(enabled){latestClick();true}else false }
        },contentAlignment=Alignment.Center) {
        Text(text,Modifier.width(unit*(w-12f)),color=if(accent)voyageInk else if(enabled)voyagePale else voyageMuted,
            style=fitted,textAlign=TextAlign.Center,maxLines=1,softWrap=false)
    }
}

private fun wp(x:Int,y:Int)=Offset(22f+x*2.32f,74f+y*1.94f)
private fun DrawScope.poly(points:List<Offset>,color:Color) {
    drawPath(Path().apply { moveTo(points[0].x,points[0].y);points.drop(1).forEach{lineTo(it.x,it.y)};close() },color)
}
private fun DrawScope.drawVoyageScene(state:V6VoyageState,phase:Float,geometry:VoyageSceneGeometry,visibleIds:Set<String>,scanRange:Int) {
    drawRect(voyageBackground,size=Size(800f,480f))
    drawCircle(geometry.nebula,220f,Offset(390f,200f))
    drawCircle(Color(0xFF37506C).copy(alpha=.3f),140f,Offset(490f,40f))
    drawCircle(Color(0xFF152A3D),137f,Offset(514f,28f))
    repeat(86) { i->
        val x=(i*139%795).toFloat()
        val y=((i*71%480)+phase*20f*(1+i%3))%480f
        drawCircle(Color(0xFFBED8DC).copy(alpha=.12f+(i%5)*.04f),if(i%13==0)1.4f else .65f,Offset(x,y))
    }
    // Survey reference grid, subdued so the miniature objects remain the visual focus.
    drawPath(voyageGrid,Color(0xFF779CAA).copy(alpha=.075f),style=Stroke(.6f))
    val dock=wp(V6AdventureEngine.DOCK_X,V6AdventureEngine.DOCK_Y)
    platform(dock,42f,26f,Color(0xFF577A88),true)
    drawOval(voyageMint.copy(alpha=.27f),dock-Offset(29f,10f),Size(58f,20f),style=Stroke(2f))
    drawLine(voyageMint,dock-Offset(18f,1f),dock+Offset(18f,-1f),2f)
    geometry.routeSegments.forEach { (a,b)->
        val delta=b-a
        repeat(10){i->val p=a+delta*((i+.5f)/10f);drawCircle(voyageMint.copy(alpha=.14f),1.4f,p)}
    }
    if(state.routeChoice==2||"scanner" in state.modules) {
        alternateRouteSegments.forEach{(a,b)->drawLine(Color(0xFFE1BD77).copy(alpha=.16f),a,b,1f)}
    }
    geometry.hazards.forEachIndexed { i,h->
        val p=wp(h.x,h.y);val r=h.radius*2.05f
        if(h.kind=="ion") {
            drawCircle(Color(0xFFBCA0EF).copy(alpha=.12f),r+9f,p)
            drawArc(Color(0xFFA99DDB).copy(alpha=.5f),25f+phase*120f,210f,false,p-Offset(r,r),Size(r*2,r*2),style=Stroke(1.5f))
        }
        drawOval(Color.Black.copy(alpha=.25f),p+Offset(-r,r*.23f),Size(r*2,r*.7f))
        poly(listOf(p+Offset(-r,-r*.1f),p+Offset(-r*.45f,-r*.6f),p+Offset(r*.6f,-r*.5f),p+Offset(r,r*.1f),p+Offset(r*.4f,r*.58f),p+Offset(-r*.6f,r*.48f)),if(h.kind=="eco")Color(0xFF547C78)else Color(0xFF5D6D7C))
        poly(listOf(p+Offset(-r,-r*.1f),p+Offset(-r*.45f,-r*.6f),p+Offset(r*.6f,-r*.5f),p+Offset(r*.25f,0f)),Color(0xFF9AAEB5).copy(alpha=.65f))
        poly(listOf(p+Offset(-r,-r*.1f),p+Offset(r*.25f,0f),p+Offset(r*.4f,r*.58f),p+Offset(-r*.6f,r*.48f)),Color(0xFF394F61))
        drawLine(Color(0xFFBED3D1).copy(alpha=.4f),p+Offset(-r*.1f,-r*.35f),p+Offset(r*.35f,-r*.23f),1f)
        if(i%2==0)drawCircle(voyageGold.copy(alpha=.65f),1.4f,p+Offset(r*.45f,-r*.2f))
    }
    geometry.repaired.forEach{objectiveModel(it,state,true,.35f)}
    geometry.depthOrderedObjectives.forEach { o ->
        val visible=o.id in visibleIds
        if(visible)objectiveModel(o,state,o.id in state.completed,1f)
        else {
            val p=wp(o.x,o.y)
            drawCircle(voyageGold.copy(alpha=.4f),4f,p,style=Stroke(1f))
            drawCircle(voyageGold.copy(alpha=.16f),10f,p)
        }
    }
    val ship=wp(state.x,state.y)
    if(state.towingId!=null) {
        val angle=state.heading.toDouble()*Math.PI/2
        val cargo=ship-Offset(cos(angle).toFloat()*37f,sin(angle).toFloat()*31f)
        drawLine(voyageGold.copy(alpha=.8f),ship,cargo,1.6f)
        drawLine(voyageMint.copy(alpha=.25f),ship+Offset(0f,3f),cargo+Offset(0f,3f),2f)
        platform(cargo,13f,8f,voyageGold,true)
    }
    drawOval(Color.Black.copy(alpha=.3f),ship+Offset(-18f,12f),Size(39f,14f))
    rotate(state.heading*90f,ship) {
        val engine=ship+Offset(-24f,0f)
        drawCircle(Brush.radialGradient(listOf(voyageMint.copy(alpha=.65f),Color.Transparent),engine,17f),17f,engine)
        poly(listOf(ship+Offset(-22f,-5f),ship+Offset(-31f-4f*sin(phase*6.28f),0f),ship+Offset(-22f,5f)),voyageMint.copy(alpha=.8f))
        if(state.hullLevel>=2) {
            poly(listOf(ship+Offset(-15f,-17f),ship+Offset(10f,-9f),ship+Offset(4f,-5f),ship+Offset(-20f,-8f)),Color(0xFF547B88))
            poly(listOf(ship+Offset(-15f,17f),ship+Offset(10f,9f),ship+Offset(4f,5f),ship+Offset(-20f,8f)),Color(0xFF365568))
        }
        if(state.hullLevel>=3) {
            drawRoundRect(Color(0xFFADC6C8),ship+Offset(-23f,-19f),Size(25f,7f),CornerRadius(3f))
            drawRoundRect(Color(0xFF658C9C),ship+Offset(-23f,12f),Size(25f,7f),CornerRadius(3f))
            drawCircle(voyageMint,3f,ship+Offset(-24f,-15f));drawCircle(voyageMint,3f,ship+Offset(-24f,15f))
        }
        poly(listOf(ship+Offset(26f,0f),ship+Offset(5f,-12f),ship+Offset(-20f,-10f),ship+Offset(-24f,0f),ship+Offset(-18f,12f),ship+Offset(5f,12f)),Color(0xFF7DAAB2))
        poly(listOf(ship+Offset(26f,0f),ship+Offset(5f,-12f),ship+Offset(-20f,-10f),ship+Offset(-11f,-1f),ship+Offset(10f,2f)),Color(0xFFC0D9D5))
        poly(listOf(ship+Offset(-20f,-10f),ship+Offset(-24f,0f),ship+Offset(-18f,12f),ship+Offset(5f,12f),ship+Offset(10f,2f),ship+Offset(-11f,-1f)),Color(0xFF557F91))
        drawRoundRect(Color(0xFF234A60),ship+Offset(1f,-7f),Size(12f,11f),CornerRadius(3f))
        drawLine(voyageMint,ship+Offset(3f,-5f),ship+Offset(10f,-3f),1.6f)
        if("scanner" in state.modules){drawLine(voyagePale,ship+Offset(-9f,-9f),ship+Offset(-8f,-18f),1.4f);drawCircle(voyageMint,3f,ship+Offset(-8f,-18f))}
        if("sample_bay" in state.modules)drawRoundRect(Color(0xFF93D599),ship+Offset(-14f,3f),Size(8f,6f),CornerRadius(2f))
        if("decoder" in state.modules)drawCircle(voyageGold,2.6f,ship+Offset(-13f,-4f))
        if("stabilizer" in state.modules) {
            drawLine(voyageGold,ship+Offset(-13f,-13f),ship+Offset(0f,-16f),2.2f)
            drawLine(voyageGold,ship+Offset(-13f,13f),ship+Offset(0f,16f),2.2f)
        }
        if("tractor" in state.modules)drawArc(voyageGold,-70f,140f,false,ship+Offset(18f,-7f),Size(14f,14f),style=Stroke(2f))
    }
    if("shield" in state.modules&&!state.shieldUsed)drawOval(Color(0xFFABDCEB).copy(alpha=.22f),ship-Offset(33f,24f),Size(66f,48f),style=Stroke(1.3f))
    state.companions.take(3).forEachIndexed { index,id->
        val p=ship+Offset(-17f+index*16f,28f+sin(phase*6.28f+index)*1.5f)
        val tint=if(id=="maoding")voyageGold else if(id=="qiqi")Color(0xFFB6DFA0)else voyageMint
        drawOval(Color.Black.copy(alpha=.18f),p+Offset(-5f,6f),Size(10f,4f))
        drawRoundRect(tint.copy(alpha=.8f),p+Offset(-3.5f,1f),Size(7f,5f),CornerRadius(2f))
        drawCircle(tint,4.5f,p)
        drawRoundRect(voyageInk,p+Offset(-2.5f,-1.5f),Size(5f,2.5f),CornerRadius(1f))
        drawCircle(voyagePale,.65f,p+Offset(-1.2f,-.3f));drawCircle(voyagePale,.65f,p+Offset(1.2f,-.3f))
        if(id=="maoding"){drawLine(voyageGold,p+Offset(3f,2f),p+Offset(7f,0f),1.5f);drawLine(voyagePale,p+Offset(7f,-2f),p+Offset(7f,2f),1.5f)}
        else if(id=="qiqi"){drawOval(tint,p+Offset(-4f,-8f),Size(5f,3f));drawOval(tint,p+Offset(0f,-8f),Size(5f,3f))}
        else drawLine(tint,p+Offset(0f,-4f),p+Offset(0f,-8f),1f)
    }
    if(state.scanned.isNotEmpty())drawCircle(voyageMint.copy(alpha=.065f),scanRange*1.5f,ship,style=Stroke(1f))
}
private fun DrawScope.platform(p:Offset,w:Float,h:Float,color:Color,lit:Boolean) {
    drawOval(Color.Black.copy(alpha=.25f),p+Offset(-w,h*.5f),Size(w*2,h*1.3f))
    poly(listOf(p+Offset(-w,0f),p+Offset(0f,-h),p+Offset(w,0f),p+Offset(w,h*.4f),p+Offset(0f,h*1.4f),p+Offset(-w,h*.4f)),color.copy(red=color.red*.65f,green=color.green*.65f,blue=color.blue*.72f))
    poly(listOf(p+Offset(-w,0f),p+Offset(0f,-h),p+Offset(w,0f),p+Offset(0f,h)),color)
    drawLine(if(lit)voyageMint else voyageMuted,p+Offset(-w*.8f,0f),p+Offset(0f,h*.8f),1.5f)
    drawLine(Color(0xFFE1E7D8).copy(alpha=.4f),p+Offset(-w*.8f,-1f),p+Offset(0f,-h*.8f),.8f)
}
private fun DrawScope.objectiveModel(o:V6Objective,s:V6VoyageState,done:Boolean,alpha:Float) {
    if(s.towingId==o.id)return
    val p=wp(o.x,o.y)
    val tint=when(o.kind){V6ObjectiveKind.SAMPLE->Color(0xFF8EBE90);V6ObjectiveKind.TOW,V6ObjectiveKind.ESCORT->voyageGold;V6ObjectiveKind.EVENT->Color(0xFFB6A4D3);else->Color(0xFF84B6C1)}.copy(alpha=alpha)
    platform(p,22f,13f,tint,done)
    when(o.kind) {
        V6ObjectiveKind.SCAN,V6ObjectiveKind.POWER->{
            drawLine(Color(0xFF698A9B).copy(alpha=alpha),p,p-Offset(0f,29f),7f)
            drawOval(Color(0xFFD1E3D9).copy(alpha=alpha),p-Offset(12f,34f),Size(24f,8f))
            drawOval(if(done)voyageMint.copy(alpha=alpha) else voyageGold.copy(alpha=alpha),p-Offset(8f,33f),Size(16f,5f))
            if(done)drawLine(voyageMint.copy(alpha=.3f*alpha),p-Offset(0f,35f),p-Offset(0f,57f),3f)
        }
        V6ObjectiveKind.SAMPLE->{
            drawOval(Color(0xFFB6EBD6).copy(alpha=.3f*alpha),p-Offset(16f,31f),Size(32f,37f))
            repeat(4){i->val root=p+Offset((i-1.5f)*6f,-2f);drawLine(Color(0xFF528A68).copy(alpha=alpha),root,root-Offset(2f,11f+i%2*7),2f);drawOval(tint,root-Offset(8f,15f+i%2*7),Size(12f,6f))}
        }
        V6ObjectiveKind.TOW->{
            platform(p-Offset(0f,8f),15f,9f,Color(0xFFCBA66F).copy(alpha=alpha),false)
            drawLine(voyageGold.copy(alpha=alpha),p-Offset(8f,14f),p+Offset(6f,-7f),2f)
            drawCircle(voyagePale.copy(alpha=alpha),4f,p+Offset(17f,-2f),style=Stroke(1.2f))
        }
        V6ObjectiveKind.ESCORT->{
            poly(listOf(p+Offset(21f,-9f),p+Offset(-5f,-19f),p+Offset(-20f,-6f),p+Offset(-10f,0f)),Color(0xFFBCD0CA).copy(alpha=alpha))
            drawRoundRect(Color(0xFF355A71).copy(alpha=alpha),p+Offset(0f,-15f),Size(10f,5f),CornerRadius(2f))
        }
        V6ObjectiveKind.REPAIR->{
            drawLine(Color(0xFF577B8D).copy(alpha=alpha),p-Offset(14f,3f),p-Offset(14f,28f),5f)
            drawLine(Color(0xFFB8C8BD).copy(alpha=alpha),p-Offset(14f,28f),p+Offset(14f,-28f),5f)
            drawLine(voyageGold.copy(alpha=alpha),p+Offset(10f,-27f),p+Offset(10f,-9f),1.5f)
            platform(p-Offset(0f,5f),10f,6f,Color(0xFF98ADB0).copy(alpha=alpha),done)
        }
        V6ObjectiveKind.EVENT->{
            drawRoundRect(Color(0xFF476475).copy(alpha=alpha),p-Offset(9f,24f),Size(18f,24f),CornerRadius(4f))
            drawRoundRect(if(done)voyageMint.copy(alpha=alpha)else tint,p-Offset(6f,21f),Size(12f,10f),CornerRadius(2f))
            drawLine(voyagePale.copy(alpha=alpha),p-Offset(3f,16f),p+Offset(3f,-16f),1f)
        }
    }
    if(o.id in s.scanned&&!done)drawCircle(voyageGold.copy(alpha=.65f*alpha),5f,p-Offset(0f,43f),style=Stroke(1.5f))
    if(done){drawLine(voyageMint.copy(alpha=alpha),p+Offset(-4f,-38f),p+Offset(0f,-34f),2f);drawLine(voyageMint.copy(alpha=alpha),p+Offset(0f,-34f),p+Offset(7f,-43f),2f)}
}
