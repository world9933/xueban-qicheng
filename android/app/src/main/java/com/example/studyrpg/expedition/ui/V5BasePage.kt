package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable fun V5BasePage(controller:ExpeditionController,onDevice:()->Unit,onTasks:()->Unit){
    val snapshot=controller.mirror?:return
    val world=snapshot.v5?:run{V4BasePage(controller,onDevice,onTasks);return}
    var section by rememberSaveable{mutableStateOf("建设")}
    var selected by rememberSaveable{mutableStateOf<String?>(null)}
    var reveal by rememberSaveable{mutableStateOf<String?>(null)}
    var spotlight by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf<Pair<ExpeditionActionKind,String>?>(null)}
    val unseen=world.buildJobs.firstOrNull{it.completed&&it.id !in world.unveilingSeen}
    LaunchedEffect(unseen?.id){if(unseen!=null)reveal=unseen.id}
    LaunchedEffect(reveal){spotlight=reveal!=null;if(reveal!=null){delay(2800);spotlight=false}}
    val revealing=world.buildJobs.firstOrNull{it.id==reveal}
    val model=v5SceneModel(snapshot,selected?:world.selectedProjectId,if(spotlight)revealing?.buildingId else null)
    val send:(ExpeditionActionKind,String)->Unit={kind,id->controller.submitProposal(kind,itemId=id)}
    LazyColumn(Modifier.fillMaxSize().testTag("V5BasePage"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(15.dp)){
        item{V4PageHeading("A PLACE WE BUILD","这里，因你而改变","学习准备资源，探索带回蓝图，一座座建成自己的基地。")}
        item{Box(Modifier.fillMaxWidth().testTag("V5BaseProjection-${snapshot.revision}")){V5MicroBaseScene(model,lowMotion=controller.deviceState?.lowMotion==true,onBuilding={selected=it;section="建设"})}}
        if(revealing!=null)item{V5Panel(Modifier.testTag("V5Unveiling")){
            Text("${v5BuildingName(revealing.buildingId)} · 新面貌",fontWeight=FontWeight.Bold,color=Amber)
            Text("${V5Content.buildings.single{it.id==revealing.buildingId}.function}。功能已启用，揭幕不会阻止使用。",color=V4Muted)
            Button(onClick={send(ExpeditionActionKind.ACK_UNVEILING,revealing.id);reveal=null},enabled=!controller.busy,modifier=Modifier.fillMaxWidth().testTag("V5AckUnveiling")){Text("看到了，回到基地")}
            TextButton(onClick={send(ExpeditionActionKind.ACK_UNVEILING,revealing.id);reveal=null}){Text("跳过揭幕")}
        }}
        item{FlowRow(horizontalArrangement=Arrangement.spacedBy(7.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            V5StatePill("${v5Energy(world.energy.balanceUnits)} 航能",true);V5StatePill("${world.lockResources.balance} 晶核",true);V5StatePill("${world.engineeringSupplies} 工程补给",world.engineeringSupplies>0)
        };Text(materialText(snapshot.inventory),color=V4Muted,style=MaterialTheme.typography.bodySmall)}
        item{FlowRow(horizontalArrangement=Arrangement.spacedBy(7.dp)){listOf("建设","温室","伙伴","装备").forEach{tab->FilterChip(section==tab,{section=tab},label={Text(tab)},modifier=Modifier.testTag("V5BaseTab-$tab"))}}}
        if(section=="建设"){
            item{V5Panel{
                Text("正在支持：${v5BuildingName(world.selectedProjectId)}",fontWeight=FontWeight.Bold)
                val companion=world.selectedCompanionId.takeIf{it in world.companions}
                Text("${v5CompanionSummary(companion)} · 默认用于下一段自由学习与新建任务；已安排的任务保留自己的选择。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                if(companion==null)Text("完成免费序章后结识芽芽，再一起建设这里。",color=V4Teal,style=MaterialTheme.typography.bodySmall)
                TextButton(onClick=onTasks){Text("安排下一项学习")}
            }}
            if(snapshot.scene!=ExpeditionScene.BASE)item{V5Panel{
                Text("设备还有一个现场",fontWeight=FontWeight.Bold);Text("建设方案要在设备回到基地后确认。已保存的探索可以稍后继续。",color=V4Muted)
                OutlinedButton(onClick={controller.page(DevicePage.BASE)},enabled=!controller.busy){Text("让设备返回基地")}
            }}
            items(V5Content.buildings.sortedBy{if(it.id==selected)0 else 1},key={it.id}){definition->
                V5BuildingCard(snapshot,definition,controller.busy,
                    onBuild={confirm=ExpeditionActionKind.BUILD to definition.id},
                    onSupport={send(ExpeditionActionKind.SELECT_SUPPORT,definition.id)},
                    onAccelerate={confirm=ExpeditionActionKind.ACCELERATE_BUILD to it},
                    onTutorialSkip={send(ExpeditionActionKind.ACK_UNVEILING,it)},onReplay={reveal=it;selected=definition.id})
            }
        }
        if(section=="温室"){
            item{V5Panel{Text("${V5Rules.plantSlots(snapshot)} 处培育位 · ${snapshot.base.plantSlots.size} 株在这里",fontWeight=FontWeight.Bold)
                Text("只随种下后的真实学习成长。成熟后等你收获，不枯萎、不自动连续生产。",color=V4Muted)}}
            items((0 until V5Rules.plantSlots(snapshot)).toList(),key={"plot-$it"}){slotIndex->
                val slot=snapshot.base.plantSlots.firstOrNull{it.slot==slotIndex}
                V5Panel(Modifier.testTag("V5PlantSlot-$slotIndex")){
                    Text("${slotIndex+1}号培育位",color=V4Teal,fontWeight=FontWeight.Bold)
                    if(slot==null){Text("一块等待发芽的土地",color=V4Muted)
                        V4Content.plants.forEach{plant->
                            Text("${plant.name} · ${plant.requiredSeconds/60}分钟真实学习",fontWeight=FontWeight.Medium)
                            Text("用途：${V5Rules.plantUses(plant.id).joinToString("、")}",style=MaterialTheme.typography.bodySmall,color=V4Muted)
                            OutlinedButton(onClick={controller.submitProposal(ExpeditionActionKind.PLANT,slot=slotIndex,itemId=plant.id)},enabled=!controller.busy&&plant.id in snapshot.base.unlockedPlants,modifier=Modifier.testTag("V5Plant-$slotIndex-${plant.id}")){Text(if(plant.id in snapshot.base.unlockedPlants)"种下${plant.name}"else"探索后解锁")}
                        }
                    }else{
                        val plant=V4Content.plants.single{it.id==slot.plantId};val mature=slot.growthSeconds>=plant.requiredSeconds
                        Text(plant.name,fontWeight=FontWeight.Bold);LinearProgressIndicator(progress={(slot.growthSeconds.toFloat()/plant.requiredSeconds).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                        Text(if(mature)"已经成熟，等你收获"else"${slot.growthSeconds/60} / ${plant.requiredSeconds/60}分钟真实学习",color=Amber)
                        Text("收获后可用于：${V5Rules.plantUses(plant.id).joinToString("、")}",color=V4Muted)
                        Button(onClick={controller.submitProposal(ExpeditionActionKind.HARVEST,slot=slotIndex)},enabled=mature&&!controller.busy,modifier=Modifier.testTag("V5Harvest-$slotIndex")){Text(if(mature)"收获并存入仓库"else"继续学习，让它长大")}
                    }
                }
            }
            item{V5Panel{Text("植物产物仓库",fontWeight=FontWeight.Bold);V4Content.plants.forEach{plant->Text("${plant.name}产物 ${snapshot.base.consumables[plant.itemId]?:0} 份",color=V4Teal);Text(V5Rules.plantUses(plant.id).joinToString(" · "),color=V4Muted,style=MaterialTheme.typography.bodySmall)}}}
        }
        if(section=="伙伴"){
            items(V5Content.companions,key={it.id}){companion->
                val progress=world.companions[companion.id]
                val available=V5Rules.trainingAvailability(snapshot,companion.id)
                V5Panel(Modifier.testTag("V5Companion-${companion.id}")){
                    Text(companion.name,fontWeight=FontWeight.Bold,color=if(progress==null)V4Muted else V4Teal)
                    Text(companion.description,color=V4Muted,style=MaterialTheme.typography.bodyMedium)
                    if(progress==null){Text(when(companion.id){"yaya"->"完成免费序章救援后回家";"maintenance"->"在河岸探索中完成实际救援";"lingling"->"发现维修站微弱应答后，登陆并完成支线";else->"发现折光温室坐标后，登陆并完成生态救援"},color=Amber)}
                    else{
                        Text("培养阶段 ${progress.stage}/3 · 同行 ${progress.collaborationSeconds/60}分钟",color=Amber)
                        if(progress.stage<3){val threshold=listOf(3600L,10800L,21600L)[progress.stage]
                            LinearProgressIndicator(progress={(progress.collaborationSeconds.toFloat()/threshold).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                            Text("下一阶段：累计${threshold/60}分钟同行 + ${v5CostText(V5Rules.trainingCost(snapshot,companion.id))}",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                            Text(available.reason.ifBlank{"条件已备齐，培养后获得新的配件与动作"},color=if(available.enabled)V4Teal else V4Muted,style=MaterialTheme.typography.bodySmall)
                            Button(onClick={confirm=ExpeditionActionKind.TRAIN_COMPANION to companion.id},enabled=available.enabled&&!controller.busy,modifier=Modifier.testTag("V5Train-${companion.id}")){Text("进行阶段培养")}
                        }
                        OutlinedButton(onClick={send(ExpeditionActionKind.SELECT_COMPANION,companion.id)},enabled=world.selectedCompanionId!=companion.id&&!controller.busy,modifier=Modifier.testTag("V5SelectCompanion-${companion.id}")){Text(if(world.selectedCompanionId==companion.id)"正在同行"else"设为同行伙伴")}
                        if(progress.sources.isNotEmpty())Text("来自 ${progress.sources.size} 段真实学习的协作记录，可在星图按任务追溯。",style=MaterialTheme.typography.bodySmall,color=V4Muted)
                    }
                }
            }
        }
        if(section=="装备"){
            items(V5Content.tools,key={it.id}){tool->V5Panel{
                Text(tool.name,fontWeight=FontWeight.Bold);Text(tool.description,color=V4Muted)
                val owned=tool.id in world.ownedTools
                if(!owned)Text(if(tool.id=="long_scanner")"河岸封存蓝图支线中取得"else"坠星货港双节试运支线中取得",color=Amber)
                Button(onClick={send(ExpeditionActionKind.EQUIP_TOOL,tool.id)},enabled=owned&&world.equippedTool!=tool.id&&!controller.busy,modifier=Modifier.testTag("V5EquipTool-${tool.id}")){Text(if(world.equippedTool==tool.id)"已安装"else if(owned)"安装到探索车"else"尚未取得")}
            }}
            items(controller.content?.recipes.orEmpty(),key={"recipe-${it.equipment}"}){recipe->V5Panel{
                val owned=recipe.equipment in snapshot.ownedEquipment;val displayOnly=recipe.equipment==Equipment.NAMEPLATE
                Text(recipe.name,fontWeight=FontWeight.Bold);Text(recipe.description,color=V4Muted)
                Text(if(owned)"已拥有"else"制作：${materialText(recipe.cost)}",color=Amber)
                if(displayOnly&&owned)Text("启程纪念铭牌已陈列在基地入口。",color=V4Teal)
                else Button(onClick={controller.submitProposal(if(owned)ExpeditionActionKind.EQUIP else ExpeditionActionKind.CRAFT,equipment=recipe.equipment)},enabled=!controller.busy&&snapshot.equipped!=recipe.equipment){Text(if(owned)"安装"else"提交制作方案")}
            }}
            items(V4Content.cosmetics,key={"cosmetic-${it.id}"}){cosmetic->V5Panel{
                Text(cosmetic.name,fontWeight=FontWeight.Bold);Text(when(cosmetic.category){"vehicle"->"改变探索车外观";"companion"->"改变伙伴配件";else->"改变基地装饰"},color=V4Muted)
                Button(onClick={send(ExpeditionActionKind.APPLY_COSMETIC,cosmetic.id)},enabled=!controller.busy&&snapshot.base.equippedCosmetics[cosmetic.category]!=cosmetic.id){Text(if(snapshot.base.equippedCosmetics[cosmetic.category]==cosmetic.id)"正在展示"else if(cosmetic.id in snapshot.base.ownedCosmetics)"使用这套外观"else"${cosmetic.cost}份星纹花产物 · 制作")}
            }}
        }
        item{Text("手机方案由设备确认后生效。离线或学习中会保存待执行，材料尚未扣除。",color=V4Muted,style=MaterialTheme.typography.bodySmall)}
        items(controller.proposals.takeLast(5).reversed(),key={it.id}){proposal->V4Feedback(proposal.message)}
        controller.notice?.let{item{V4Feedback(it)}}
        item{OutlinedButton(onClick={controller.page(DevicePage.STUDY);onDevice()},modifier=Modifier.fillMaxWidth()){Text("去设备开始下一段学习")};Spacer(Modifier.height(16.dp))}
    }
    confirm?.let{(kind,id)->
        val title=when(kind){ExpeditionActionKind.BUILD->"${if((world.buildings[id]?:0)>0)"升级"else"建设"}${v5BuildingName(id)}";ExpeditionActionKind.TRAIN_COMPANION->"培养${v5CompanionName(id)}";else->"使用一份工程补给"}
        val text=when(kind){ExpeditionActionKind.BUILD->"设备确认后一次扣除：${v5CostText(V5Rules.buildingCost(snapshot,id))}。施工按现实时间继续，退出App也会推进；原等级功能保留。";ExpeditionActionKind.TRAIN_COMPANION->"设备确认后消耗：${v5CostText(V5Rules.trainingCost(snapshot,id))}。同行学习记录会保留。";else->"减少本次施工10分钟剩余时间，每个工程只能用一份。不会增加真实学习或星图进度。"}
        AlertDialog(onDismissRequest={confirm=null},title={Text(title)},text={Text(text)},confirmButton={TextButton(onClick={confirm=null;send(kind,id)},modifier=Modifier.testTag("V5ConfirmBaseAction")){Text("提交设备确认")}},dismissButton={TextButton(onClick={confirm=null}){Text("取消")}})
    }
}

@Composable private fun V5BuildingCard(snapshot:ExpeditionSnapshot,definition:BuildingDefinition,busy:Boolean,onBuild:()->Unit,onSupport:()->Unit,onAccelerate:(String)->Unit,onTutorialSkip:(String)->Unit,onReplay:(String)->Unit){
    val world=snapshot.v5?:return;val level=world.buildings[definition.id]?:0
    val job=world.buildJobs.lastOrNull{it.buildingId==definition.id&&!it.completed}
    val finished=world.buildJobs.lastOrNull{it.buildingId==definition.id&&it.completed}
    val availability=V5Rules.buildAvailability(snapshot,definition.id)
    val canUpgrade=level<2&&(level==0||definition.upgradeSeconds>0)
    V5Panel(Modifier.testTag("V5BuildingCard-${definition.id}")){
        Text(definition.name,fontWeight=FontWeight.Bold,color=V4Teal)
        Text(definition.function,color=V4Text)
        if(job!=null){
            Text("${listOf("地基施工","搭建框架","安装外壳","接通能源")[job.constructionStage.coerceIn(0,3)]} · 剩余 ${v5BuildTime(job.remainingMillis)}",color=Amber,modifier=Modifier.testTag("V5Construction-${definition.id}"))
            LinearProgressIndicator(progress={(job.elapsedMillis.toFloat()/job.durationMillis.coerceAtLeast(1)).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            Text(if(level>0)"${level}级功能继续使用，施工完成自动启用${job.targetLevel}级。"else"材料已扣除，按现实时间施工；学习负责其他项目的准备。",color=V4Muted,style=MaterialTheme.typography.bodySmall)
            if(job.tutorial)TextButton(onClick={onTutorialSkip(job.id)},enabled=!busy,modifier=Modifier.testTag("V5SkipTutorialBuild")){Text("跳过首次施工演出")}
            else OutlinedButton(onClick={onAccelerate(job.id)},enabled=!busy&&!job.supplyUsed&&world.engineeringSupplies>0){Text(if(job.supplyUsed)"本工程已用过补给"else"用1份工程补给 · 减少10分钟")}
        }else{
            Text(if(level>0)"${level}级已运行"else if(definition.id in world.unlockedBuilds)"蓝图就绪 · 等待材料"else"等待探索带回建设资格",color=Amber)
            if(canUpgrade){Text("${if(level>0)"升级"else"初建"}需要：${v5CostText(V5Rules.buildingCost(snapshot,definition.id))}",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                Text("现实施工 ${v5BuildTime((if(level>0)definition.upgradeSeconds else definition.initialSeconds)*1000)}",color=V4Muted,style=MaterialTheme.typography.bodySmall)
                Text(availability.reason.ifBlank{"条件齐备，可以开工"},color=if(availability.enabled)V4Teal else V4Muted,style=MaterialTheme.typography.bodySmall)
                Button(onClick=onBuild,enabled=!busy&&availability.enabled,modifier=Modifier.testTag("V5Build-${definition.id}")){Text(if(level>0)"升级这座建筑"else"开始建设")}
            }
            finished?.let{TextButton(onClick={onReplay(it.id)}){Text("回看建成时刻")}}
        }
        if(definition.id!="base_lights")TextButton(onClick=onSupport,enabled=!busy&&world.selectedProjectId!=definition.id,modifier=Modifier.testTag("V5Support-${definition.id}")){Text(if(world.selectedProjectId==definition.id)"当前支持目标"else"设为下一段学习的支持目标")}
        if((world.projectStudySeconds[definition.id]?:0)>0)Text("累计支持学习 ${(world.projectStudySeconds[definition.id]?:0)/60}分钟 · 记录投入，不折算施工加速",color=V4Muted,style=MaterialTheme.typography.labelSmall)
    }
}

internal fun v5SceneModel(snapshot:ExpeditionSnapshot,selected:String?,reveal:String?):V5MicroSceneModel{
    val world=requireNotNull(snapshot.v5)
    val buildings=V5Content.buildings.filter{it.id!="base_lights"}.map{definition->
        val level=world.buildings[definition.id]?:0;val job=world.buildJobs.lastOrNull{it.buildingId==definition.id&&!it.completed}
        val stage=when{job!=null->listOf(V5BuildingStage.FOUNDATION,V5BuildingStage.FRAME,V5BuildingStage.SHELL,V5BuildingStage.POWERING)[job.constructionStage.coerceIn(0,3)];level>0->V5BuildingStage.OPERATING;definition.id in world.unlockedBuilds->V5BuildingStage.AVAILABLE;else->V5BuildingStage.RUIN}
        V5SceneBuilding(definition.id,definition.name,stage,job?.targetLevel?:level.coerceAtLeast(1),job?.let{it.elapsedMillis.toFloat()/it.durationMillis.coerceAtLeast(1)}?:0f,definition.id==selected,level)
    }
    return V5MicroSceneModel(buildings,snapshot.base.plantSlots.map{slot->V5ScenePlant(slot.plantId,slot.growthSeconds.toFloat()/V4Content.plants.single{it.id==slot.plantId}.requiredSeconds,slot.slot)},
        world.companions.values.map{V5SceneCompanion(it.id,it.stage,it.id==world.selectedCompanionId)},
        vehiclePaint=when(snapshot.base.equippedCosmetics["vehicle"]){"vehicle_amber"->Color(0xFFD7A675);"vehicle_night"->Color(0xFF8E9DCD);else->Color(0xFF76C8C0)},
        hasTracks="TRACKS" in snapshot.milestones,hasAntenna="ANTENNA" in snapshot.milestones,revealId=reveal,lightsOn=(world.buildings["base_lights"]?:0)>0,
        nameplate=Equipment.NAMEPLATE in snapshot.ownedEquipment,companionCosmetic=snapshot.base.equippedCosmetics["companion"],baseCosmetic=snapshot.base.equippedCosmetics["base"])
}
internal fun v5CostText(cost:V5Cost):String=buildList{
    if(cost.materials.alloy>0)add("合金${cost.materials.alloy}");if(cost.materials.wire>0)add("铜线${cost.materials.wire}");if(cost.materials.lens>0)add("透镜${cost.materials.lens}")
    if(cost.crystals>0)add("跃迁晶核${cost.crystals}");cost.plants.forEach{(id,n)->add("${V4Content.plants.firstOrNull{it.itemId==id}?.name?:id}产物$n")}
}.joinToString("、").ifBlank{"无需材料"}
internal fun v5BuildTime(millis:Long):String {val seconds=(millis.coerceAtLeast(0)+999)/1000;return when{seconds>=3600->"${seconds/3600}小时${seconds%3600/60}分";seconds>=60->"${seconds/60}分${seconds%60}秒";else->"${seconds}秒"}}
