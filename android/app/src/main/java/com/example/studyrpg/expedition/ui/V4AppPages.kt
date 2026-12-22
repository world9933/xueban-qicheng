package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*

@Composable fun V4PageHeading(kicker:String,title:String,subtitle:String){
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text("✦  $kicker",color=V4Teal,letterSpacing=2.sp,style=MaterialTheme.typography.labelSmall)
        Text(title,fontSize=29.sp,fontWeight=FontWeight.Bold,color=V4Text)
        Text(subtitle,style=MaterialTheme.typography.bodyMedium,color=V4Muted)
    }
}

@Composable fun V4BasePage(controller:ExpeditionController,onDevice:()->Unit,onTasks:()->Unit){
    val s=controller.mirror?:return
    var facility by rememberSaveable{mutableStateOf<String?>(null)}
    var showBefore by rememberSaveable{mutableStateOf(false)}
    LazyColumn(Modifier.fillMaxSize().testTag("V4BasePage"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=24.dp)){
        item{Column(Modifier.padding(start=20.dp,end=20.dp,top=20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            V4PageHeading("STUDY · EXPLORE · GROW","欢迎回到星芽基地",if(s.base.companions.isEmpty())"一次小小的救援，将成为旅程的开始。"else"你带回的每个改变，都留在这里。")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                V4Metric("可用航能",energyLabel(s.focus.reserveSeconds),"不清零 · 按探索消费",Modifier.weight(1f),Amber)
                V4Metric("累计学习",(s.focus.totalCreditedSeconds/60).toString(),"分钟有效投入",Modifier.weight(1f),V4Teal)
            }
        }}
        item{
            V4WorldScene(if(showBefore)s.copy(milestones=emptySet(),completedExpeditions=emptySet(),chapterSouvenir=false,ownedEquipment=emptySet(),equipped=null,base=BaseState(),tutorial=s.tutorial.copy(completed=false))else s,
                reduceMotion=controller.deviceState?.lowMotion?:false,onFacility={facility=it})
            Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically){
                Text(if(controller.connected)"设备已确认 · 点击设施查看变化"else"离线 · 最近确认的基地",style=MaterialTheme.typography.labelSmall,color=V4Muted,modifier=Modifier.weight(1f))
                if(s.milestones.isNotEmpty())TextButton(onClick={showBefore=!showBefore}){Text(if(showBefore)"现在的基地"else"修复前对照")}
            }
        }
        item{Surface(Modifier.padding(horizontal=20.dp),color=V4Surface,shape=RoundedCornerShape(20.dp)){Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("下一段故事",color=V4Teal,style=MaterialTheme.typography.labelLarge)
            Text(nextStepV4(s),fontWeight=FontWeight.SemiBold,style=MaterialTheme.typography.titleMedium)
            Button(onClick={controller.page(DevicePage.EXPLORE);onDevice()},modifier=Modifier.fillMaxWidth().heightIn(min=50.dp).testTag("V4BeginAdventure")){Icon(Icons.Outlined.Explore,null);Text(if(s.tutorial.completed)"  在设备上探索"else"  先玩免费序章")}
            TextButton(onClick=onTasks,modifier=Modifier.fillMaxWidth()){Text("安排下一项学习任务")}
        }}}
        item{Text("基地正在发生",Modifier.padding(horizontal=20.dp),fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)}
        items(listOf("workshop","greenhouse","signal","companions")){id->
            Surface(onClick={facility=id},color=V4Surface,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().padding(horizontal=20.dp)){
                Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(13.dp)){
                    Icon(facilityIcon(id),null,tint=V4Teal,modifier=Modifier.size(28.dp))
                    Column(Modifier.weight(1f)){Text(facilityName(id),fontWeight=FontWeight.SemiBold);Text(facilityState(id,s),style=MaterialTheme.typography.bodySmall,color=V4Muted)}
                    Icon(Icons.Outlined.ChevronRight,null,tint=V4Muted)
                }
            }
        }
    }
    facility?.let{id->V4FacilitySheet(id,s,controller,{facility=null}){controller.page(DevicePage.BASE);onDevice()}}
}

@Composable private fun V4Metric(label:String,value:String,detail:String,modifier:Modifier,tint:Color){
    Surface(modifier,color=V4Surface,shape=RoundedCornerShape(16.dp)){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text(label,color=V4Muted,style=MaterialTheme.typography.labelMedium);Text(value,color=tint,fontSize=27.sp,fontWeight=FontWeight.SemiBold);Text(detail,color=V4Muted,style=MaterialTheme.typography.labelSmall)
    }}
}

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable private fun V4FacilitySheet(id:String,s:ExpeditionSnapshot,controller:ExpeditionController,onDismiss:()->Unit,onDevice:()->Unit){
    var previewCosmetic by rememberSaveable(id){mutableStateOf<String?>(null)}
    ModalBottomSheet(onDismissRequest=onDismiss,containerColor=V4Background){
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.85f),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{V4PageHeading("BASE FACILITY",facilityName(id),facilityState(id,s))}
            item{
                val preview=V4Content.cosmetics.firstOrNull{it.id==previewCosmetic}
                V4WorldScene(if(preview==null)s else s.copy(base=s.base.copy(equippedCosmetics=s.base.equippedCosmetics+(preview.category to preview.id))),reduceMotion=true)
                if(preview!=null)Text("外观预览：${preview.name} · 尚未改变设备存档",style=MaterialTheme.typography.labelMedium,color=Amber)
            }
            when(id){
                "workshop"->{
                    item{V4Feedback("货架与探照灯共享一个可选装备槽。主线牵引、履带和天线永久保留，不占这个槽。")}
                    items(controller.content?.recipes.orEmpty()){recipe->
                        Surface(color=V4Surface,shape=RoundedCornerShape(14.dp)){Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text(recipe.name,fontWeight=FontWeight.Bold);Text(recipe.description,color=V4Muted,style=MaterialTheme.typography.bodyMedium)
                            val owned=recipe.equipment in s.ownedEquipment
                            val displayOnly=recipe.equipment==Equipment.NAMEPLATE
                            Text(if(owned){if(displayOnly)"已制作 · 自动陈列在基地"else if(s.equipped==recipe.equipment)"已安装"else"已拥有 · 可切换"}else"制作需要 ${materialText(recipe.cost)}",color=Amber)
                            if(displayOnly&&owned)Text("启程纪念铭牌永久展示，不占车辆装备槽。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                            else Button(onClick={controller.submitProposal(if(owned)ExpeditionActionKind.EQUIP else ExpeditionActionKind.CRAFT,equipment=recipe.equipment)},
                                enabled=recipe.equipment!=s.equipped){Text(if(owned)"发送安装方案"else"发送制作方案")}
                        }}
                    }
                }
                "greenhouse"->{
                    item{V4Feedback("植物只随种下后的有效学习成长。成熟后会等你回来，不枯萎，也不会自动收割。")}
                    items(V4Content.plants){plant->
                        val slot=s.base.plantSlots.find{it.plantId==plant.id}
                        Surface(color=V4Surface,shape=RoundedCornerShape(14.dp)){Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                            Text(plant.name,fontWeight=FontWeight.Bold);Text(plant.description,color=V4Muted)
                            if(slot!=null){LinearProgressIndicator(progress={(slot.growthSeconds.toFloat()/plant.requiredSeconds).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth());Text(if(slot.growthSeconds>=plant.requiredSeconds)"已成熟 · 等待领取"else"${slot.growthSeconds/60} / ${plant.requiredSeconds/60} 分钟",color=V4Teal)}
                            else Text(if(plant.id in s.base.unlockedPlants)"已解锁 · 培育需要 ${plant.requiredSeconds/60} 分钟"else"继续探索，寻找这种植物",color=Amber)
                            if(slot!=null && slot.growthSeconds>=plant.requiredSeconds)Button(onClick={controller.submitProposal(ExpeditionActionKind.HARVEST,slot=slot.slot)}){Text("发送领取方案")}
                            if(slot==null && plant.id in s.base.unlockedPlants){
                                val available=(0 until if("greenhouse" in s.base.facilities)2 else 1).firstOrNull{index->s.base.plantSlots.none{it.slot==index}}
                                Button(onClick={available?.let{controller.submitProposal(ExpeditionActionKind.PLANT,slot=it,itemId=plant.id)}},enabled=available!=null){Text(if(available==null)"培育位使用中"else"安排到 ${available+1} 号培育位")}
                            }
                        }}
                    }
                    item{Button(onClick=onDevice,modifier=Modifier.fillMaxWidth()){Text("前往设备温室安排")}}
                }
                "signal"->{
                    items(V4Content.commissions){commission->
                        Surface(color=V4Surface,shape=RoundedCornerShape(14.dp)){Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text(commission.name,fontWeight=FontWeight.Bold);Text(commission.constraint,color=V4Muted)
                            Text("可选目标：${commission.optionalGoal}",color=V4Teal,style=MaterialTheme.typography.bodySmall)
                            Text("10 航能 · ${materialText(commission.reward)}",color=Amber)
                        }}
                    }
                    item{Button(onClick=onDevice,modifier=Modifier.fillMaxWidth()){Text("前往设备选择委托")}}
                }
                else->{
                    item{Text(if("maintenance" in s.base.companions)"芽芽和维护机器人都在这里：巡视车辆，照料温室，等你讲下一次探险。"else"救援成功后，芽芽会来到基地。沿河岸探索，还会遇见新的伙伴。",color=V4Muted)}
                    items(V4Content.cosmetics){cosmetic->
                        Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f).clickable{previewCosmetic=cosmetic.id}){Text(cosmetic.name);Text("点此预览 · "+when(cosmetic.category){"vehicle"->"车辆外观";"companion"->"伙伴配件";else->"基地摆件"},style=MaterialTheme.typography.bodySmall,color=V4Muted)}
                            TextButton(onClick={controller.submitProposal(ExpeditionActionKind.APPLY_COSMETIC,itemId=cosmetic.id)},enabled=s.base.equippedCosmetics[cosmetic.category]!=cosmetic.id){Text(when{ s.base.equippedCosmetics[cosmetic.category]==cosmetic.id->"已展示";cosmetic.id in s.base.ownedCosmetics->"发送安装";else->"${cosmetic.cost} 染料 · 制作"},color=Amber,style=MaterialTheme.typography.labelMedium)}
                        }
                    }
                    item{Button(onClick=onDevice,modifier=Modifier.fillMaxWidth()){Text("前往设备预览与更换")}}
                }
            }
            item{Text("方案先由设备确认，再更新基地与资源。离线或学习中会保留待执行。",color=V4Muted,style=MaterialTheme.typography.bodySmall)}
            items(controller.proposals.takeLast(6).reversed(),key={it.id}){proposal->V4Feedback(proposal.message)}
            item{Spacer(Modifier.height(20.dp))}
        }
    }
}

@Composable fun V4JourneyPage(controller:ExpeditionController,onDevice:()->Unit){
    val s=controller.mirror?:return
    var expanded by rememberSaveable{mutableStateOf<Int?>(null)}
    LazyColumn(Modifier.fillMaxSize().testTag("V4JourneyPage"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
        item{V4PageHeading("CHAPTER 01","失联的信号","地图记住你抵达的地方，基地留下你带回的改变。")}
        item{Canvas(Modifier.fillMaxWidth().height(170.dp).background(V4Surface,RoundedCornerShape(22.dp))){
            val points=(0..3).map{Offset(size.width*(.12f+it*.25f),size.height*(if(it%2==0).63f else .38f))}
            points.zipWithNext().forEachIndexed{i,(a,b)->drawLine(if(i+1 in s.completedExpeditions)V4Teal else V4Line,a,b,4.dp.toPx())}
            points.forEachIndexed{i,p->drawCircle(if(i+1 in s.regionAccess)V4Teal else V4Line,17.dp.toPx(),p);drawCircle(if(i+1 in s.completedExpeditions)Amber else V4Background,9.dp.toPx(),p);gameText("0${i+1}",p.x-13.dp.toPx(),p.y-26.dp.toPx(),15.sp.toPx(),V4Text,true)}
        }}
        items(V4Content.regions,key={it.id}){region->
            val done=region.id in s.completedExpeditions
            Surface(onClick={expanded=if(expanded==region.id)null else region.id},color=V4Surface,shape=RoundedCornerShape(18.dp)){
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){Text("0${region.id}",color=V4Teal,style=MaterialTheme.typography.titleLarge,modifier=Modifier.width(46.dp));Column(Modifier.weight(1f)){Text(region.name,fontWeight=FontWeight.Bold);Text(if(done)"已改变这里"else if(region.id in s.regionAccess)"永久通行已开放"else"开放需要 20 航能",color=if(done)Amber else V4Muted,style=MaterialTheme.typography.bodySmall)};Icon(if(done)Icons.Outlined.CheckCircle else Icons.Outlined.ChevronRight,null,tint=if(done)V4Teal else V4Muted)}
                    Text(if(done)region.completionText else region.story,color=V4Muted,style=MaterialTheme.typography.bodyMedium)
                    if(expanded==region.id){
                        val runs=s.history.filter{it.expeditionId==region.id}+listOfNotNull(s.active?.takeIf{it.expeditionId==region.id})
                        val runIds=runs.map{it.runId}.toSet()+"region:${region.id}"
                        val contributions=s.focus.allocations.filter{it.runId in runIds}.groupBy{it.source}.mapValues{(_,v)->v.sumOf{it.seconds}}.filterValues{it>0}
                        Text("这段旅程的学习来源",color=V4Teal,style=MaterialTheme.typography.labelLarge)
                        if(contributions.isEmpty())Text("首次开放或执行委托后，已确认的学习来源会保存在这里。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                        contributions.forEach{(source,seconds)->Text("${source.taskPath.ifBlank{source.taskTitle}} · ${duration(seconds)}",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("ExpeditionContribution"))}
                        OutlinedButton(onClick={controller.page(DevicePage.EXPLORE);onDevice()},modifier=Modifier.fillMaxWidth()){Text("到设备查看地图")}
                    }
                }
            }
        }
        if(s.base.memories.isNotEmpty()||s.archives.isNotEmpty())item{Text("保留下来的故事",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)}
        items((s.base.memories+s.archives).sorted()){memory->Surface(color=V4Surface,shape=RoundedCornerShape(16.dp)){Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){Text(memoryTitle(memory),fontWeight=FontWeight.SemiBold,color=Amber);Text(controller.content?.archiveTexts?.get(memory)?:memoryBody(memory),color=V4Muted,style=MaterialTheme.typography.bodyMedium)}}}
        if(s.chapterSouvenir)item{Surface(color=Color(0xFF334333),shape=RoundedCornerShape(18.dp)){Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){Icon(Icons.Outlined.AutoAwesome,null,tint=Amber);Text("北方观测站的回复",fontWeight=FontWeight.Bold,color=Amber);Text(controller.content?.ending.orEmpty());Text("信号塔点亮，基地灯网恢复。你们的努力有了回应。",color=V4Muted)}}}
    }
}
private fun facilityName(id:String)=when(id){"workshop"->"工坊";"greenhouse"->"温室";"signal"->"信号站";else->"伙伴生活区"}
private fun facilityIcon(id:String)=when(id){"workshop"->Icons.Outlined.Build;"greenhouse"->Icons.Outlined.Spa;"signal"->Icons.Outlined.Sensors;else->Icons.Outlined.SmartToy}
private fun facilityState(id:String,s:ExpeditionSnapshot)=when(id){
    "workshop"->if("workshop" in s.base.facilities)"升降架启用 · 制作工具，改变探索方式"else"完成维修站牵引目标后，工坊升降架将重新运转"
    "greenhouse"->"${if("greenhouse" in s.base.facilities)2 else 1} 处培育位 · ${s.base.plantSlots.size} 株正在成长或等待收获"
    "signal"->if("tower" in s.base.facilities)"灯网已恢复，远方的回复已经留存"else if("signal" in s.base.facilities)"地图投影在线 · 选择下一份委托"else"沿着失联的信号，逐步展开区域地图"
    else->if("maintenance" in s.base.companions)"芽芽与维护机器人 · 巡视和照料温室"else if("yaya" in s.base.companions)"芽芽已回家 · 为探索车做出发检查"else"在免费序章里救出芽芽"
}
private fun memoryTitle(id:String)=when(id){"prologue_rescue"->"救出芽芽 · 基地第一盏灯";"river_rescue"->"维护机器人回家了";"forest_plants"->"把雾林的植物带回家";"tower_reply"->"北方观测站的回复";else->when{ id.startsWith("region:")->V4Content.regions.firstOrNull{it.id==id.substringAfter(':').toIntOrNull()}?.name?.plus("的新面貌")?:"区域成果";id.startsWith("commission:")->"委托调查记录";id.startsWith("harvest:")->"温室的第一次收获";else->id}}
private fun memoryBody(id:String)=when(id){"prologue_rescue"->"隔离门打开，芽芽回到了基地。工坊门口的小灯从此一直亮着。";"river_rescue"->"沿着恢复通行的河岸，维护机器人带回温室图纸。现在它会照料植物，也会检查车辆。";"forest_plants"->"回声蕨与星纹花被带回温室。你可以从下一段学习开始培养它们。";else->if(id.startsWith("region:"))V4Content.regions.firstOrNull{it.id==id.substringAfter(':').toIntOrNull()}?.completionText?:"成果已保存。"else"这份发现已经保存在基地，下次回来仍然可以看见。"}
