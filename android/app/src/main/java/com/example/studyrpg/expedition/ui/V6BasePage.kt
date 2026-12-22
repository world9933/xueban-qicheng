package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import kotlin.math.*

@Composable fun V6Terminal(controller: ExpeditionController) {
    val s = controller.deviceState?.snapshot ?: return
    val v = s.v6 ?: return
    val voyage = v.voyage
    if (voyage != null) {
        V6AdventureScreen(voyage, onInput = { controller.sendVoyageInput(it) }, lowMotion = controller.deviceState?.lowMotion == true,
            onExit = { controller.page(DevicePage.STUDY) })
        return
    }
    var selected by rememberSaveable { mutableStateOf("prologue") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val route = requireNotNull(V6Content.route(selected))
    val access = V6Engine.routeAvailability(s, selected)
    val permitted = selected in v.licenses
    val cost = if (permitted) route.revisitCost else route.firstCost
    Row(Modifier.fillMaxSize().testTag("V6Terminal"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyColumn(Modifier.weight(.40f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item { Text("回声航路 · 选择目的地", color = V4Teal, fontWeight = FontWeight.Bold) }
            items(V6Content.routes, key = { it.id }) { r ->
                Surface(onClick = { selected = r.id; confirm = false }, color = if (r.id == selected) Color(0xFF24483F) else V4Surface,
                    shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("V6Route-${r.id}")) {
                    Column(Modifier.padding(10.dp)) { Text(r.title, style = MaterialTheme.typography.labelLarge)
                        Text(if (r.id in v.completedRoutes) "已完成 · 可重访" else if (V6Engine.routeAvailability(s,r.id).enabled) "可以出航" else "待开放", color = V4Muted, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
        Column(Modifier.weight(.60f).fillMaxHeight().verticalScroll(rememberScrollState()).testTag("V6RouteDetail"), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(route.title, style = MaterialTheme.typography.titleLarge, color = V4Text)
            Text(route.subtitle, color = Amber)
            Text(route.introduction, style = MaterialTheme.typography.bodySmall, color = V4Muted)
            Text("预计 ${route.estimatedMinutes} · 带回：${route.destination}", style = MaterialTheme.typography.bodySmall)
            Text("${v5Energy(s.v5!!.energy.balanceUnits)} 航能 / ${s.v5.lockResources.balance} 核晶", color = V4Teal)
            Text(if (permitted) "许可已拥有 · 本次补给 ${cost.label}" else "首次总价 ${cost.label}（包含本次补给）", fontWeight = FontWeight.Bold)
            if (!permitted && cost.energy > 0) Text("永久许可：${(cost.energy - route.revisitCost.energy).coerceAtLeast(0)} 航能＋${(cost.crystals-route.revisitCost.crystals).coerceAtLeast(0)} 核晶\n首次补给：${minOf(cost.energy,route.revisitCost.energy)} 航能＋${minOf(cost.crystals,route.revisitCost.crystals)} 核晶", style=MaterialTheme.typography.bodySmall,color=V4Muted)
            if (!access.enabled) Text(access.reason, color = Amber, modifier = Modifier.testTag("V6DepartureError"))
            if (confirm) {
                Text("确认 ${cost.label}。恢复本次现场和现场重试不再收费；主动放弃消耗的补给不退回。", style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Button(onClick={controller.v6("depart",selected);confirm=false},enabled=access.enabled&&!controller.busy,modifier=Modifier.heightIn(min=48.dp).testTag("V6ConfirmDeparture")){Text("确认出航")}
                    OutlinedButton(onClick={confirm=false},modifier=Modifier.heightIn(min=48.dp)){Text("返回")}
                }
            } else Button(onClick={confirm=true}, enabled=access.enabled&&!controller.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("V6PrepareDeparture")){Text("检查补给并出航")}
            controller.notice?.let { Text(it, color=V4Teal,style=MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun ExpeditionController.sendVoyageInput(input: V6AdventureInput) {
    when(input) {
        is V6AdventureInput.Move -> v6("adventure",when{input.dx<0->"left";input.dx>0->"right";input.dy<0->"up";else->"down"})
        is V6AdventureInput.ChooseRoute -> v6("adventure","route",slot=input.index)
        is V6AdventureInput.ChooseEvent -> v6("adventure","event",slot=input.index)
        V6AdventureInput.Scan -> v6("adventure","scan"); V6AdventureInput.Interact -> v6("adventure","interact")
        V6AdventureInput.Tow -> v6("adventure","tow"); V6AdventureInput.Dock -> v6("adventure","dock")
        V6AdventureInput.Pause -> v6("adventure","pause"); V6AdventureInput.Resume -> v6("adventure","resume")
        V6AdventureInput.Abandon -> v6("adventure","abandon")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun V6BasePage(controller: ExpeditionController, onDevice: () -> Unit, onTasks: () -> Unit) {
    val s = controller.deviceState?.snapshot ?: return
    val v = s.v6 ?: run { V5BasePage(controller,onDevice,onTasks);return }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val next = V6Content.routes.firstOrNull { !it.repeatable && it.chapter != null && it.id !in v.completedRoutes } ?: requireNotNull(V6Content.route("recovery"))
    val readyJob = v.jobs.firstOrNull { it.completed && !it.unveiled }
    val encounter = v.encounters.firstOrNull { it.kind != "NONE" && !it.claimed }
    LazyColumn(Modifier.fillMaxSize().testTag("V6BasePage"), contentPadding=PaddingValues(18.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("STARSPROUT  /  HOME",color=V4Teal,style=MaterialTheme.typography.labelSmall);Text("星芽基地",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold) }
            Text("${V6Rules.unlockedBlocks(v)} / 12 区块",color=V4Muted,style=MaterialTheme.typography.labelMedium)
        } }
        item { V6BaseScene(s,onBuilding={selected=it}) }
        item { FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick={selected="inventory"},label={Text("${v5Energy(s.v5!!.energy.balanceUnits)} 航能")})
            AssistChip(onClick={selected="inventory"},label={Text("${s.v5!!.lockResources.balance} 核晶")})
            AssistChip(onClick={selected="survey"},label={Text("测绘 ${v.universe.multiplier}×")})
        } }
        item { Surface(color=Color(0xFF173D38),shape=RoundedCornerShape(20.dp)) { Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
            Text(when { readyJob!=null->"新设施正在等待你";encounter!=null->"航行结束后，收到一条新线索";v.recentReturn!=null->"欢迎归航";else->"下一段故事" },color=V4Teal,style=MaterialTheme.typography.labelMedium)
            Text(when { readyJob!=null->"${V6Rules.buildingNames[readyJob.buildingId]} · 已建成";encounter!=null->"调查静海中的${if(encounter.kind=="CRYSTAL")"核晶信号"else"未知回声"}";v.recentReturn!=null->v.recentReturn;else->next.title } ?: next.title,style=MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                Button(onClick={when { readyJob!=null->selected=readyJob.buildingId;encounter!=null->selected="encounters";else->{controller.page(DevicePage.EXPLORE);onDevice()} }},modifier=Modifier.heightIn(min=48.dp).testTag("V6NextAction")){Text(when{readyJob!=null->"查看新面貌";encounter!=null->"查看线索";v.voyage!=null->"继续保存的航行";else->"前往航路"})}
                OutlinedButton(onClick=onTasks,modifier=Modifier.heightIn(min=48.dp)){Text("安排任务")}
            }
        } } }
        item { Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={controller.page(DevicePage.STUDY);onDevice()},modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text("开始专注航行")}
            OutlinedButton(onClick={selected="shipyard"},modifier=Modifier.weight(1f).heightIn(min=48.dp)){Text("整备飞船")}
        } }
        item { Text("每一段真实投入都留下航迹。带回的伙伴、设备和生态样本，都有自己的位置。",color=V4Muted,style=MaterialTheme.typography.bodySmall) }
        controller.notice?.let { item { Text(it,color=Amber,modifier=Modifier.testTag("V6BaseNotice")) } }
    }
    selected?.let { id ->
        AlertDialog(onDismissRequest={selected=null},title={Text(when(id){"survey"->"测绘阵列";"inventory"->"航能与跃迁晶核";"encounters"->"航行后待处理线索";else->V6Rules.buildingNames[id]?:"基地成果"})},
            text={Column(Modifier.heightIn(max=460.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                when(id) {
                    "inventory" -> {
                        Text("航能 ${v5Energy(s.v5!!.energy.balanceUnits)} · 核晶 ${s.v5.lockResources.balance}\n盒锁生成 ${s.v5.lockResources.minted} · 奇遇取得 ${s.v5.lockResources.encounterMinted}")
                        Text("${materialText(s.inventory)}\n兑换保留来源，不增加真实投入或测绘。")
                        Button(onClick={controller.v6("exchange")},enabled=s.v5.lockResources.balance>=1&&!controller.busy){Text("1 核晶兑换 15 航能")}
                        v.transactions.takeLast(8).reversed().forEach { Text("${it.kind} · 航能 ${it.energyUnits/120.0} · 核晶 ${it.crystals}",style=MaterialTheme.typography.bodySmall) }
                    }
                    "survey" -> {
                        Text("累计真实专注 ${v.universe.totalRealSeconds/60} 分钟\n当前效率 ${v.universe.multiplier}× · 第 ${v.universe.arrayLevel+1} 级")
                        val upgrade=V6Universe.nextUpgrade(v.universe)
                        if(upgrade!=null){Text("下一次升级：累计 ${upgrade.requiredRealSeconds/3600} 小时真实专注，${upgrade.energyCost} 航能，施工 ${upgrade.durationMillis/60000} 分钟。仅后续投入使用 ${upgrade.multiplier}×。")
                            Button(onClick={controller.v6("surveyUpgrade")},enabled=v.universe.totalRealSeconds>=upgrade.requiredRealSeconds&&V5Rules.energyUnits(s)>=upgrade.energyCost*120&&!controller.busy){Text("开始阵列升级")}}
                        else Text(if(v.universe.construction!=null)"阵列施工中，退出后继续计时"else"六级测绘阵列已全部启用")
                    }
                    "encounters" -> {
                        v.encounters.filter{it.kind!="NONE"&&!it.claimed}.forEach { e ->
                            Text("${if(e.kind=="CRYSTAL")"核晶线索"else"静海奇遇"} · 时间槽 ${e.slot+1}",fontWeight=FontWeight.Bold)
                            Text(listOf("一束弱信号在碎石后闪烁。扫描确认它的位置。","信号被断开的回路遮蔽。接通备用导线。","回路已经稳定。核对样本舱并带回调查成果。")[e.progress.coerceIn(0,2)])
                            Button(onClick={controller.v6("encounter",e.slot.toString())},enabled=!controller.busy){Text(listOf("扫描信号","修复回路","带回成果")[e.progress.coerceIn(0,2)])}
                        }
                        if(v.encounters.none{it.kind!="NONE"&&!it.claimed})Text("本次航行没有待处理线索。普通航行每累计25分钟有20%概率发现奇遇；其中20%是核晶线索。")
                    }
                    else -> {
                        Text("${v.buildings[id]?:0} / 3 外观阶段")
                        v.jobs.filter{it.buildingId==id}.takeLast(1).forEach { job ->
                            Text(if(job.completed)"已完成，功能已启用"else"施工中：地基 → 框架 → 外壳 → 运行；离线继续计时")
                            if(job.completed&&!job.unveiled)TextButton(onClick={controller.v6("unveil",job.id)}){Text("完成揭幕 / 跳过")}
                        }
                        if(id in V6Rules.buildingNames)Button(onClick={controller.v6("build",id)},enabled=(v.buildings[id]?:0)<3&&v.jobs.none{it.buildingId==id&&!it.completed}&&!controller.busy){Text("${((v.buildings[id]?:0)+1)*30} 航能 · 扩建设施")}
                        if(id=="shipyard"||id=="dock"||id=="workshop") {
                            Text("船体形态 ${v.hullLevel}/3 · 模块在出航时冻结",fontWeight=FontWeight.Bold)
                            V6Content.modules.forEach { m ->
                                Text("${m.title}：${m.effect}",style=MaterialTheme.typography.bodySmall)
                                FilterChip(m.id in v.installedModules,onClick={controller.v6("equip",m.id)},enabled=m.id in v.ownedModules&&v.voyage==null,label={Text(if(m.id in v.ownedModules)if(m.id in v.installedModules)"已安装"else"安装"else"探索获得")})
                            }
                        }
                        if(id=="habitat")v.companions.forEach { c -> FilterChip(c==s.v5!!.selectedCompanionId,onClick={controller.v6("companion",c)},label={Text(V6Rules.companionNames[c]?:c)}) }
                        if(id=="greenhouse"||id=="water") {
                            Text("荧光藓：照明与养护\n回声蕨：生态与样本处理\n星纹花：外观与伙伴培养。植物只随真实专注成长，不枯萎。")
                            V6PlantCare(controller,s)
                        }
                        v.displays.filter { it.id.contains(id)||id=="museum" }.takeLast(10).forEach { d -> Text("${d.id.substringAfter(':')} · 来自 ${V6Content.routes.firstOrNull{it.id==d.routeId}?.title?:d.routeId}\n${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.CHINA).format(java.util.Date(d.atMillis))}",style=MaterialTheme.typography.bodySmall) }
                    }
                }
                controller.notice?.let { Text(it,color=Amber) }
            }},confirmButton={TextButton(onClick={selected=null}){Text("回到基地")}})
    }
}

@Composable private fun V6PlantCare(controller: ExpeditionController,s: ExpeditionSnapshot) {
    s.base.plantSlots.forEach { plant ->
        val def=V4Content.plants.firstOrNull{it.id==plant.plantId}
        Text("${def?.name?:plant.plantId} · ${plant.growthSeconds/60} 分钟",style=MaterialTheme.typography.bodySmall)
        Button(onClick={controller.gameAction(ExpeditionActionKind.HARVEST,slot=plant.slot)},enabled=def!=null&&plant.growthSeconds>=def.requiredSeconds){Text("收获")}
    }
    if(s.base.plantSlots.isEmpty())V4Content.plants.forEach { p -> TextButton(onClick={controller.gameAction(ExpeditionActionKind.PLANT,slot=0,itemId=p.id)}){Text("种植${p.name}")} }
}

private val basePositions=listOf(0f to 0f, 0f to 2.6f, 2.6f to 0f, 2.6f to 2.6f, 5.2f to 0f, 5.2f to 2.6f, 0f to 5.2f, 2.6f to 5.2f, 5.2f to 5.2f, 7.8f to 0f, 7.8f to 2.6f, 7.8f to 5.2f)
private val baseSites=listOf("survey","workshop","greenhouse","habitat","dock","signal","water","shipyard","museum","workshop","habitat","greenhouse")
@Composable internal fun V6BaseScene(s: ExpeditionSnapshot,onBuilding:(String)->Unit) {
    val v=s.v6!!
    Canvas(Modifier.fillMaxWidth().aspectRatio(1.32f).testTag("V6BaseScene").semantics{contentDescription="星芽微缩基地，${V6Rules.unlockedBlocks(v)}个区块，${v.companions.size}位伙伴，${v.hullLevel}级飞船。点击建筑查看设施。"}
        .pointerInput(v){detectTapGestures{p->
            val x=p.x/size.width*1000f;val y=p.y/size.height*760f
            val site=(0..11).minByOrNull { i-> val c=baseIso(basePositions[i].first+1.2f,basePositions[i].second+1.2f);(c.x-x).pow(2)+(c.y-y).pow(2) }?:0
            if(site<V6Rules.unlockedBlocks(v))onBuilding(baseSites[site])
        }}) {
        scale(size.width/1000f,size.height/760f,Offset.Zero){
            drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1728),Color(0xFF193744))),size=Size(1000f,760f))
            repeat(72){i->drawCircle(Color(0xFFCCECF0).copy(alpha=.12f+(i%5)*.05f),if(i%11==0)2f else 1f,Offset((i*137%990).toFloat(),(i*83%700).toFloat()))}
            drawOval(Color.Black.copy(alpha=.3f),Offset(70f,515f),Size(840f,145f))
            (0..11).sortedBy{basePositions[it].first+basePositions[it].second}.forEach { i ->
                val u=basePositions[i].first;val w=basePositions[i].second;val open=i<V6Rules.unlockedBlocks(v)
                if(open) {
                    baseBox(u,w,2.44f,2.44f,-.3f,.38f,Color(0xFF465D69))
                    baseBox(u+.1f,w+.1f,2.24f,2.24f,.08f,.05f,Color(0xFF5C767C))
                    drawLine(V4Teal.copy(alpha=.45f),baseIso(u+.2f,w+.1f,.16f),baseIso(u+2.2f,w+.1f,.16f),3f)
                    val id=baseSites[i];val level=if(id=="survey")v.universe.arrayLevel+1 else v.buildings[id]?:0
                    val job=v.jobs.lastOrNull{it.buildingId==id&&!it.completed}
                    val stage=job?.stage(System.currentTimeMillis())?:4
                    if(level>0||job!=null)drawBaseFacility(id,u+.36f,w+.38f,if(job!=null)job.targetLevel else level,stage)
                    else {baseBox(u+.45f,w+.45f,1.5f,1.5f,.15f,.1f,Color(0xFF3B5665));drawCircle(V4Teal.copy(alpha=.3f),8f,baseIso(u+1.2f,w+1.2f,.35f),style=Stroke(2f))}
                } else {
                    val points=listOf(baseIso(u,w),baseIso(u+2.44f,w),baseIso(u+2.44f,w+2.44f),baseIso(u,w+2.44f))
                    baseQuad(points,Color(0xFF344B59).copy(alpha=.20f));val path=Path().apply{moveTo(points[0].x,points[0].y);points.drop(1).forEach{lineTo(it.x,it.y)};close()};drawPath(path,V4Teal.copy(alpha=.12f),style=Stroke(1.2f,pathEffect=PathEffect.dashPathEffect(floatArrayOf(6f,6f))))
                }
            }
            // The parked ship changes silhouette, engines and module attachments with progress.
            val ship=baseIso(5.0f,6.9f,.4f)
            translate(ship.x,ship.y){
                drawOval(Color.Black.copy(alpha=.35f),Offset(-44f,12f),Size(110f,24f))
                val length=47f+v.hullLevel*9f
                baseQuad(listOf(Offset(-length,0f),Offset(12f,-23f),Offset(length,0f),Offset(10f,23f)),Color(0xFF86C6C4))
                baseQuad(listOf(Offset(-length,0f),Offset(10f,23f),Offset(10f,32f),Offset(-length,8f)),Color(0xFF406D7A))
                drawOval(Color(0xFF203C56),Offset(0f,-13f),Size(39f,24f));drawLine(Color(0xFFBDFAE2),Offset(5f,-7f),Offset(22f,-6f),3f)
                repeat(v.hullLevel){i->drawRoundRect(Color(0xFF72DDDC),Offset(-length-8f,-13f+i*13),Size(13f,7f),androidx.compose.ui.geometry.CornerRadius(3f,3f))}
                v.installedModules.sorted().forEachIndexed{i,_->drawCircle(if(i%2==0)Amber else V4Teal,5f,Offset(-20f+i*10f,13f))}
            }
            v.companions.take(6).forEachIndexed { i,c -> val p=baseIso(3.3f+i*.42f,4.6f,.25f);drawOval(Color.Black.copy(alpha=.3f),p+Offset(-10f,13f),Size(22f,9f));drawRoundRect(if(c=="maoding")Amber else if(c=="qiqi")Color(0xFFCFB4F0)else V4Teal,p+Offset(-9f,-3f),Size(19f,21f),androidx.compose.ui.geometry.CornerRadius(7f,7f));drawCircle(Color(0xFFB3CFD0),11f,p+Offset(0f,-10f));drawRoundRect(Color(0xFF183547),p+Offset(-7f,-13f),Size(14f,7f),androidx.compose.ui.geometry.CornerRadius(3f,3f)) }
        }
    }
}
private fun baseIso(u:Float,v:Float,z:Float=0f)=Offset(420f+(u-v)*45f,95f+(u+v)*28f-z*44f)
private fun DrawScope.baseQuad(points:List<Offset>,color:Color){drawPath(Path().apply{moveTo(points[0].x,points[0].y);points.drop(1).forEach{lineTo(it.x,it.y)};close()},color)}
private fun DrawScope.baseBox(u:Float,v:Float,w:Float,d:Float,z:Float,h:Float,color:Color){
    val top=listOf(baseIso(u,v,z+h),baseIso(u+w,v,z+h),baseIso(u+w,v+d,z+h),baseIso(u,v+d,z+h))
    baseQuad(listOf(top[1],baseIso(u+w,v,z),baseIso(u+w,v+d,z),top[2]),color.copy(red=color.red*.62f,green=color.green*.62f,blue=color.blue*.62f))
    baseQuad(listOf(top[2],baseIso(u+w,v+d,z),baseIso(u,v+d,z),top[3]),color.copy(red=color.red*.78f,green=color.green*.78f,blue=color.blue*.78f));baseQuad(top,color)
}
private fun DrawScope.drawBaseFacility(id:String,u:Float,v:Float,level:Int,stage:Int){
    val body=when(id){"greenhouse","water"->Color(0xFF8EC8AF);"workshop","shipyard"->Color(0xFFB1B9B7);"survey","signal"->Color(0xFFABC4DA);else->Color(0xFFB9CABF)}
    baseBox(u,v,1.65f,1.65f,.18f,.13f,Color(0xFF324F60))
    if(stage==0)return
    if(stage==1){for(a in listOf(0f,1.45f))for(b in listOf(0f,1.45f))baseBox(u+a,v+b,.15f,.15f,.3f,1.2f,Color(0xFFDCB16E));return}
    if(id=="water"){baseQuad(listOf(baseIso(u+.12f,v+.12f,.38f),baseIso(u+1.5f,v+.12f,.38f),baseIso(u+1.5f,v+1.5f,.38f),baseIso(u+.12f,v+1.5f,.38f)),Color(0xFF478E9B));repeat(level*3){i->drawCircle(V4Teal,4f,baseIso(u+.25f+(i%3)*.45f,v+.3f+(i/3)*.4f,.45f))};return}
    val h=if(id=="survey"||id=="signal")1.4f else .65f+level*.16f
    baseBox(u+.14f,v+.14f,1.36f,1.36f,.3f,h,body)
    if(stage>=3){repeat(3){i->drawLine(V4Teal,baseIso(u+.23f+i*.4f,v+1.51f,.55f),baseIso(u+.43f+i*.4f,v+1.51f,.55f),4f)}
        baseBox(u+.33f,v+.33f,1f,.9f,h+.31f,.15f,Color(0xFF416F7D))}
    if(id=="survey"||id=="signal"){val p=baseIso(u+.82f,v+.82f,h+.7f);drawLine(body,p,baseIso(u+.82f,v+.82f,h+.2f),5f);drawArc(V4Teal,20f,270f,false,p-Offset(21f,17f),Size(42f,26f),style=Stroke(4f));repeat(level.coerceAtMost(6)){i->drawCircle(Amber,2.4f,p+Offset(-14f+i*6,16f))}}
    if(id=="greenhouse"){repeat(3+level){i->drawCircle(Color(0xFFBCD997),7f,baseIso(u+.35f+(i%3)*.32f,v+.35f+(i/3)*.5f,h+.58f))}}
    if(level>=2){baseBox(u+1.15f,v-.12f,.6f,.7f,.3f,.45f,body);drawLine(Amber,baseIso(u+1.3f,v+.1f,.9f),baseIso(u+1.6f,v+.1f,.9f),4f)}
    if(level>=3){baseBox(u-.2f,v+1.12f,.8f,.63f,.3f,.5f,Color(0xFF839DA5));baseBox(u-.12f,v+1.2f,.6f,.4f,.8f,.07f,V4Teal)}
}
