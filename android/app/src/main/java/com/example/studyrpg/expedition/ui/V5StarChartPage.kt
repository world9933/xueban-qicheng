package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable fun V5StarChartPage(controller:ExpeditionController,onDevice:()->Unit,onBase:()->Unit){
    val snapshot=controller.mirror?:controller.deviceState?.snapshot?:return
    val world=snapshot.v5
    if(world==null){V4JourneyPage(controller,onDevice);return}
    val chart=world.chart
    var selectedPlanet by rememberSaveable{mutableStateOf<Long?>(null)}
    var page by rememberSaveable{mutableLongStateOf(0)}
    var filterOpen by rememberSaveable{mutableStateOf(false)}
    var dateFilter by rememberSaveable{mutableStateOf<String?>(null)}
    var listFilter by rememberSaveable{mutableStateOf<String?>(null)}
    var taskFilter by rememberSaveable{mutableStateOf<String?>(null)}
    var sessionFilter by rememberSaveable{mutableStateOf<String?>(null)}
    val filtered=chart.contributions.filter{(dateFilter==null||(it.localDate?:"unknown")==dateFilter)&&(listFilter==null||it.source.listName==listFilter)&&(taskFilter==null||(it.source.taskId?:"free")==taskFilter)&&(sessionFilter==null||it.source.sessionId==sessionFilter)}
    val filteredActive=dateFilter!=null||listFilter!=null||taskFilter!=null||sessionFilter!=null
    val nodes=V5Rules.chartNodes(snapshot)
    val sector=StarChartAccounting.sector(chart,page)
    LazyColumn(Modifier.fillMaxSize().testTag("V5StarChartPage"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=28.dp)){
        item{Column(Modifier.padding(horizontal=20.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text("STELLAR ATLAS",color=V4Teal,style=MaterialTheme.typography.labelSmall,letterSpacing=2.sp);Text("每一份投入，都有光",fontSize=27.sp,fontWeight=FontWeight.SemiBold)}
                IconButton(onClick={filterOpen=true},modifier=Modifier.testTag("V5ChartFilter")){Icon(Icons.Outlined.FilterAlt,"按学习来源筛选",tint=V4Teal)}
            }
            Text(if(chart.totalSurveySeconds==0L)"从第一段学习开始，慢慢看见你的宇宙。"else"${chart.completedCells} 片永久测绘 · ${chart.completedPlanets} 颗完整星球",color=V4Muted)
            if(!snapshot.tutorial.completed){
                Text("先体验一小段探险，再决定今天要学什么。",color=V4Teal,style=MaterialTheme.typography.bodySmall)
                Button(onClick={controller.page(DevicePage.EXPLORE);onDevice()},modifier=Modifier.fillMaxWidth().testTag("V5FreePrologue")){Text("免费序章 · 救出芽芽")}
                OutlinedButton(onClick={controller.page(DevicePage.STUDY);onDevice()},modifier=Modifier.fillMaxWidth().testTag("V5FirstStudy")){Text("先去设备安排学习")}
                Text("序章不启动计时，也不消耗航能。",style=MaterialTheme.typography.labelSmall,color=V4Muted)
            }
            if(filteredActive)AssistChip(onClick={filterOpen=true},label={Text("筛选投入 ${duration(filtered.sumOf{it.endSecond-it.startSecond})} · 星图总成果保留")},leadingIcon={Icon(Icons.Outlined.FilterAlt,null,Modifier.size(16.dp))})
        }}
        item{V5ChartCanvas(chart,page,filtered.takeIf{filteredActive},onPlanet={selectedPlanet=it})}
        item{Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            IconButton(onClick={page=(page-1).coerceAtLeast(0)},enabled=page>0){Icon(Icons.Outlined.ChevronLeft,"前一组星球")}
            Text("星域 ${page+1} · ${sector.completedChildren}/${sector.requiredChildren} 星系完成",style=MaterialTheme.typography.labelSmall,color=V4Muted)
            IconButton(onClick={page++},enabled=page<chart.completedSectors){Icon(Icons.Outlined.ChevronRight,"后一组星球")}
        }}
        item{V5Panel(Modifier.padding(horizontal=20.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){Icon(Icons.Outlined.AutoAwesome,null,tint=V4Teal);Spacer(Modifier.width(9.dp));Text("下一片正在显现",fontWeight=FontWeight.Bold)}
            LinearProgressIndicator(progress={(chart.liveCellSeconds.toFloat()/chart.rules.cellSeconds).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            Text("${duration(chart.liveCellSeconds)} / ${duration(chart.rules.cellSeconds)} · 未满部分会跨任务保留",style=MaterialTheme.typography.bodySmall,color=V4Muted)
            Text("测绘来自真实学习。登陆与修复来自亲自探索。",style=MaterialTheme.typography.bodySmall,color=V4Teal)
            Button(onClick={controller.page(DevicePage.STUDY);onDevice()},modifier=Modifier.fillMaxWidth().testTag("V5ChartOpenStudy")){Text("到设备继续下一段学习")}
        }}
        val discoveries=chart.discoveries.values.sortedBy{it.cell}
        if(discoveries.isNotEmpty()){
            item{Text("在航迹里发现",Modifier.padding(horizontal=20.dp),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)}
            items(discoveries,key={it.id}){event->
                val quest=V5Content.sideQuests.firstOrNull{it.id==event.questId}
                V5Panel(Modifier.padding(horizontal=20.dp)){
                    Text(quest?.title?:"新的探索线索",fontWeight=FontWeight.Bold,color=V4Teal)
                    Text(quest?.objective?:"查看对应地点的调查记录。",style=MaterialTheme.typography.bodySmall)
                    Text(if(event.questId in world.sideQuestClaims)"已经亲自取得成果"else"线索已保存 · 需要登陆并完成操作",style=MaterialTheme.typography.labelMedium,color=if(event.questId in world.sideQuestClaims)Amber else V4Muted)
                    TextButton(onClick={selectedPlanet=nodes.firstOrNull{it.regionId==quest?.regionId}?.planetIndex?:0}){Text("查看落点与条件")}
                }
            }
        }
        item{OutlinedButton(onClick=onBase,modifier=Modifier.fillMaxWidth().padding(horizontal=20.dp)){Text("回基地看看新的变化")}}
    }
    if(filterOpen)ModalBottomSheet(onDismissRequest={filterOpen=false},containerColor=V4Background){
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.78f).padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            item{Text("学习来源",style=MaterialTheme.typography.headlineSmall);Text("筛选只强调相关航迹，不隐藏或收回其他成果。",color=V4Muted,style=MaterialTheme.typography.bodySmall)}
            item{TextButton(onClick={dateFilter=null;listFilter=null;taskFilter=null;sessionFilter=null}){Text("清除全部筛选")}}
            item{Text("日期",color=V4Teal);FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                chart.contributions.map{it.localDate?:"unknown"}.distinct().sortedDescending().forEach{date->FilterChip(date==dateFilter,{dateFilter=if(date==dateFilter)null else date},label={Text(if(date=="unknown")"历史日期未知"else date)})}
            }}
            item{Text("清单",color=V4Teal);FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                chart.contributions.map{it.source.listName}.distinct().sorted().forEach{list->FilterChip(list==listFilter,{listFilter=if(list==listFilter)null else list},label={Text(list.ifBlank{"自由学习"})})}
            }}
            item{Text("任务",color=V4Teal)}
            items(chart.contributions.map{it.source}.distinctBy{it.taskId?:"free"},key={it.taskId?:"free"}){source->
                val key=source.taskId?:"free"
                FilterChip(key==taskFilter,{taskFilter=if(key==taskFilter)null else key},label={Text(source.taskTitle)},modifier=Modifier.fillMaxWidth())
            }
            item{Text("单次学习",color=V4Teal)}
            items(chart.contributions.groupBy{it.source.sessionId}.toList(),key={"session-${it.first}"}){(sessionId,entries)->
                val first=entries.first()
                FilterChip(sessionId==sessionFilter,{sessionFilter=if(sessionId==sessionFilter)null else sessionId},label={Text("${first.source.taskTitle} · ${first.localDate?:"历史日期未知"} · ${duration(entries.sumOf{it.endSecond-it.startSecond})}")},modifier=Modifier.fillMaxWidth())
            }
            item{Button(onClick={filterOpen=false},modifier=Modifier.fillMaxWidth()){Text("查看筛选航迹")};Spacer(Modifier.height(24.dp))}
        }
    }
    selectedPlanet?.let{planet->
        val landedNodes=nodes.filter{it.planetIndex==planet}
        val summary=StarChartAccounting.planet(chart,planet)
        val sources=filtered.mapNotNull{entry->val overlap=chartSourceOverlap(entry,summary);if(overlap==0L)null else entry to overlap}
        ModalBottomSheet(onDismissRequest={selectedPlanet=null},containerColor=V4Background){
            LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.87f).padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                item{Text(if(planet==0L)"星芽星球"else"测绘星球 ${planet+1}",style=MaterialTheme.typography.headlineSmall);Text("测绘 ${summary.completedCells}/${summary.requiredCells} 片 · 永久保留",color=V4Teal)}
                if(landedNodes.isEmpty())item{V4Feedback("这是一颗学习测绘星球，目前没有可登陆关卡。继续学习仍会留下永久航迹。")}
                items(landedNodes,key={it.regionId?:it.title}){node->V5Panel{
                    Text(node.title,fontWeight=FontWeight.Bold)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(7.dp)){V5StatePill(if(node.surveyed)"已测绘"else"待测绘",node.surveyed);V5StatePill(if(node.visited)"已到访"else"未到访",node.visited);if(node.completed)V5StatePill("已修复",true)}
                    Text(node.access.reason.ifBlank{if(node.access.enabled)"满足登陆条件"else"尚未开放"},style=MaterialTheme.typography.bodySmall,color=V4Muted)
                    if(node.regionId!=null)OutlinedButton(onClick={selectedPlanet=null;controller.openRegionMenu(node.regionId);onDevice()},modifier=Modifier.fillMaxWidth().testTag("V5Landing-${node.regionId}")){Text(if(snapshot.active!=null)"到设备处理已保存的现场"else"到设备查看这个落点")}
                }}
                item{Text("这些学习留下了这片航迹",fontWeight=FontWeight.Bold)}
                if(sources.isEmpty())item{Text(if(filteredActive)"当前筛选在这里没有学习记录。"else"这里等待新的学习投入。",color=V4Muted)}
                items(sources,key={it.first.id}){(entry,seconds)->Column{
                    Text(entry.source.taskTitle,fontWeight=FontWeight.Medium)
                    Text(listOf(entry.source.listName,entry.localDate?:"历史日期未知",duration(seconds)).filter{it.isNotBlank()}.joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=V4Muted)
                }}
                item{Spacer(Modifier.height(28.dp))}
            }
        }
    }
}

internal data class V5ChartPlanetLayout(val summary:ChartPlanetSummary,val center:Offset)
internal data class V5ChartSystemLayout(val summary:ChartGroupSummary,val top:Float,val height:Float,val planets:List<V5ChartPlanetLayout>)
internal data class V5ChartLayout(val sector:ChartGroupSummary,val systems:List<V5ChartSystemLayout>,val height:Float)

internal fun v5ChartLayout(chart:StarChartProgress,page:Long):V5ChartLayout{
    val sector=StarChartAccounting.sector(chart,page)
    var top=8f
    val systems=(sector.childStart until sector.childEnd).map{index->
        val summary=StarChartAccounting.system(chart,index)
        // Four is a visual column limit, independent of the saved progression ratios.
        val columns=summary.requiredChildren.coerceIn(1,4)
        val rows=(summary.requiredChildren+columns-1)/columns
        val planets=(summary.childStart until summary.childEnd).mapIndexed{position,planet->
            V5ChartPlanetLayout(StarChartAccounting.planet(chart,planet),Offset(19f+762f*(position%columns+.5f)/columns,top+64f+(position/columns)*145f))
        }
        V5ChartSystemLayout(summary,top,(rows*145f-5f).coerceAtLeast(140f),planets).also{top+=rows.coerceAtLeast(1)*145f}
    }
    return V5ChartLayout(sector,systems,(top+12f).coerceAtLeast(600f))
}
internal fun chartSourceOverlap(entry:ChartContribution,planet:ChartPlanetSummary):Long=
    (minOf(entry.endSecond,planet.endSecond)-maxOf(entry.startSecond,planet.startSecond)).coerceAtLeast(0)

@Composable internal fun V5ChartCanvas(chart:StarChartProgress,page:Long,filtered:List<ChartContribution>?,onPlanet:(Long)->Unit){
    var zoom by rememberSaveable{mutableFloatStateOf(1f)}
    var pan by remember(page){mutableStateOf(Offset.Zero)}
    val layout=remember(chart,page){v5ChartLayout(chart,page)}
    val planets=remember(layout){layout.systems.flatMap{it.planets}}
    Box(Modifier.fillMaxWidth().heightIn(min=300.dp).aspectRatio(4f/3f).background(Color(0xFF091727)).testTag("V5StarChartCanvas")){
        Canvas(Modifier.fillMaxSize().clipToBounds().semantics{contentDescription="星域${page+1}，${layout.systems.size}个星系，${planets.size}颗星球。共${chart.completedCells}片永久测绘；每颗星球保留当时的分片规则。滑动或放大星图，点击星球查看真实来源和登陆条件。"}
            .pointerInput(page,layout.height){detectTransformGestures{_,move,scale,_->
                zoom=(zoom*scale).coerceIn(.7f,2.5f)
                val contentHeight=layout.height*size.width/800f*zoom
                pan=Offset((pan.x+move.x).coerceIn(-size.width*zoom+size.width*.2f,size.width*.8f),(pan.y+move.y).coerceIn(-contentHeight+size.height*.2f,size.height*.8f))
            }}
            .pointerInput(page,zoom,pan,planets){detectTapGestures{tap->
                val fit=size.width/800f;val local=(tap-pan)/(fit*zoom)
                planets.minByOrNull{(it.center-local).getDistance()}?.takeIf{(it.center-local).getDistance()<65f}?.let{onPlanet(it.summary.index)}
            }}){
            drawRect(Brush.radialGradient(listOf(Color(0xFF183A4B),Color(0xFF091727)),center=Offset(size.width*.55f,size.height*.45f),radius=size.width*.8f))
            repeat(65){i->drawCircle(V4Muted.copy(alpha=.15f+(i%5)*.05f),if(i%7==0)1.4f else .65f,Offset((i*139%997)/997f*size.width,(i*83%991)/991f*size.height))}
            val visibleTop=-pan.y/(size.width/800f*zoom)
            val visibleBottom=(size.height-pan.y)/(size.width/800f*zoom)
            translate(pan.x,pan.y){scale(size.width/800f*zoom,size.width/800f*zoom,Offset.Zero){
                layout.systems.filter{it.top+it.height>=visibleTop&&it.top<=visibleBottom}.forEach{system->
                    drawRoundRect(Color(0xFF294455).copy(alpha=.23f),Offset(19f,system.top),Size(762f,system.height),androidx.compose.ui.geometry.CornerRadius(16f),style=Stroke(1f))
                    gameText("星系 ${system.summary.index+1} · ${system.summary.completedChildren} / ${system.summary.requiredChildren} 星球",31f,system.top+18f,14f,V4Muted,false,430f)
                    system.planets.zipWithNext().forEach{(a,b)->if(a.center.y==b.center.y)drawLine(if(a.summary.completedCells>0)V4Teal.copy(alpha=.48f)else V4Line.copy(alpha=.55f),a.center,b.center,2f)}
                }
                planets.filter{it.center.y+80f>=visibleTop&&it.center.y-45f<=visibleBottom}.forEach{placed->
                    val summary=placed.summary;val p=placed.center
                    val completed=summary.completedCells.toInt();val required=summary.requiredCells.coerceAtLeast(1)
                    val matched=filtered?.any{chartSourceOverlap(it,summary)>0}?:true
                    val body=if(completed>0||summary.active)Color(0xFF54848F)else Color(0xFF203343)
                    drawCircle(Brush.radialGradient(listOf(body.litChart(1.5f),body,Color(0xFF142A39)),p-Offset(10f,12f),58f),29f,p)
                    drawCircle(if(matched)V4Teal.copy(alpha=.12f)else V4Line,39f,p,style=Stroke(7f))
                    val slice=360f/required;val sweep=slice*.8667f
                    repeat(summary.requiredCells){cell->
                        val progress=if(cell<completed)1f else if(summary.active&&cell==completed)summary.liveCellFraction.coerceIn(0f,1f) else 0f
                        drawArc(V4Line,-90f+cell*slice,sweep,false,p-Offset(40f,40f),Size(80f,80f),style=Stroke(3f))
                        if(progress>0)drawArc(if(matched)V4Teal else V4Muted.copy(alpha=.4f),-90f+cell*slice,sweep*progress,false,p-Offset(40f,40f),Size(80f,80f),style=Stroke(4f))
                    }
                    val revealed=((completed+summary.liveCellFraction)/required).coerceIn(0f,1f)
                    if(revealed>0){drawOval(Color(0xFF84AEA8).copy(alpha=(.2f+revealed*.55f).coerceAtMost(.75f)),p-Offset(23f,11f),Size(34f,15f));drawOval(Color(0xFF9BB69A).copy(alpha=revealed*.65f),p+Offset(0f,5f),Size(20f,10f))}
                    gameText(if(summary.index==0L)"星芽星球"else"星球 ${summary.index+1}",p.x-38,p.y+57,16f,if(matched)V4Text else V4Muted,true,110f)
                    gameText("$completed / ${summary.requiredCells}",p.x-18,p.y+75,13f,V4Muted,true)
                }
            }}
        }
        Row(Modifier.align(Alignment.TopEnd).padding(8.dp)){
            IconButton(onClick={zoom=(zoom/1.2f).coerceAtLeast(.7f)}){Icon(Icons.Outlined.Remove,"缩小星图",tint=V4Teal)}
            IconButton(onClick={zoom=(zoom*1.2f).coerceAtMost(2.5f)}){Icon(Icons.Outlined.Add,"放大星图",tint=V4Teal)}
            IconButton(onClick={zoom=1f;pan=Offset.Zero}){Icon(Icons.Outlined.CenterFocusStrong,"星图回到中心",tint=V4Muted)}
        }
    }
}
private fun Color.litChart(f:Float)=Color((red*f).coerceAtMost(1f),(green*f).coerceAtMost(1f),(blue*f).coerceAtMost(1f),alpha)
@Composable internal fun V5Panel(modifier:Modifier=Modifier,content: @Composable ColumnScope.() -> Unit){
    Surface(modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),color=V4Surface){Column(Modifier.padding(17.dp),verticalArrangement=Arrangement.spacedBy(9.dp),content=content)}
}
@Composable internal fun V5StatePill(label:String,active:Boolean){
    Surface(color=if(active)V4Teal.copy(alpha=.13f)else V4Line.copy(alpha=.35f),shape=RoundedCornerShape(8.dp)){Text(label,Modifier.padding(horizontal=9.dp,vertical=5.dp),color=if(active)V4Teal else V4Muted,style=MaterialTheme.typography.labelSmall)}
}
internal fun v5Energy(units:Long):String=java.math.BigDecimal(units).divide(java.math.BigDecimal(120),2,java.math.RoundingMode.DOWN).stripTrailingZeros().toPlainString()
