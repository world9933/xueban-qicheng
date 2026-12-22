package com.example.studyrpg.expedition.core

import kotlin.math.abs

/** Pure semantic-input reducer. Authorization, charging and committing rewards belong to the caller. */
object V6AdventureEngine {
    const val WORLD_WIDTH = 240
    const val WORLD_HEIGHT = 140
    const val DOCK_X = 20
    const val DOCK_Y = 120
    private val cargoKinds = setOf(V6ObjectiveKind.TOW, V6ObjectiveKind.ESCORT)
    fun start(id: String, routeId: String, seed: Long, modules: Set<String> = emptySet(),
        companions: Set<String> = emptySet(), hullLevel: Int = 1, completedBefore: Boolean = false,
        persistentFlags: Set<String> = emptySet()): V6VoyageState {
        require(id.isNotBlank()) { "行动身份不能为空" }
        val route = requireNotNull(V6Content.route(routeId)) { "航路尚未制作，不能创建现场" }
        return V6VoyageState(id=id,routeId=route.id,seed=seed,
            layout=Math.floorMod(seed,3L).toInt(),modules=modules.intersect(V6Content.modules.map { it.id }.toSet()),
            companions=companions,hullLevel=hullLevel.coerceIn(1,3),completedBefore=completedBefore,
            inheritedFlags=persistentFlags,message=if(completedBefore&&!route.repeatable)
                "修复状态已保留。这次可以完成维护委托、补读日志；固定成果不会重复发放。" else route.introduction)
    }
    fun segmentCount(state:V6VoyageState)=if(state.completedBefore&&V6Content.route(state.routeId)?.repeatable!=true)2
        else V6Content.route(state.routeId)?.let{V6Content.segments(it).size}?:1
    fun segmentTitle(state:V6VoyageState)=if(state.completedBefore&&V6Content.route(state.routeId)?.repeatable!=true)
        if(state.segment==0)"设施巡检区" else "新委托接驳区"
        else V6Content.route(state.routeId)?.let{V6Content.segments(it).getOrNull(state.segment)?.title}.orEmpty()
    fun objectives(state: V6VoyageState): List<V6Objective> {
        val route=V6Content.route(state.routeId)?:return emptyList()
        val original=V6Content.segments(route).getOrNull(state.segment)?.objectives.orEmpty().mapIndexed { index,o ->
            if(!route.repeatable) o else when(state.layout) {
                1 -> o.copy(x= when(index){0->65;1->205;2->155;else->100}, y=when(index){0->35;1->40;2->115;else->85})
                2 -> o.copy(x= when(index){0->95;1->150;2->215;else->65}, y=when(index){0->115;1->65;2->110;else->30})
                else -> o
            }
        }
        if(!state.completedBefore||route.repeatable)return original
        // Repaired scenery stays repaired. Revisit work uses new IDs, so empty old sites never interrupt movement.
        val remainingLogs=route.objectives.filter { it.kind==V6ObjectiveKind.EVENT && "log:${it.id}" !in state.inheritedFlags }
        return if(state.segment==0)listOf(
            V6Objective("revisit_survey","复核归航灯","扫描已经修复的设施，留下本次巡检记录。",V6ObjectiveKind.SCAN,65,50,"原有设施保持运行，巡检记录已更新。"),
            V6Objective("revisit_service","维护接力电路","按检修顺序维护接力电路。",V6ObjectiveKind.REPAIR,195,45,"接力电路完成本次保养。"),
        )+remainingLogs.map { it.copy(optional=true) } else listOf(
            V6Objective("revisit_cargo","接取新补给委托","挂接本次新到的补给箱并拖回接驳点。",V6ObjectiveKind.TOW,200,100,"本次委托货物已安全接回。"),
            V6Objective("revisit_event","处理新委托","靠近委托浮标，与伙伴讨论现场情况。",V6ObjectiveKind.EVENT,155,40,"新的委托记录已加入档案。",eventId=selectedEvent(state,1)),
            V6Objective("revisit_power","启用委托引航灯","确认生命维持优先的供电顺序。",V6ObjectiveKind.POWER,75,60,"新的引航灯已接通。"))
    }
    fun repairedScenery(state:V6VoyageState)=V6Content.route(state.routeId)?.objectives.orEmpty()
        .filter { state.completedBefore && "site:${it.id}" in state.inheritedFlags }

    /** Each family has three distinct deterministic fields; route choice changes obstacles and drift. */
    fun hazards(state: V6VoyageState): List<V6Hazard> {
        val route=V6Content.route(state.routeId)?:return emptyList()
        val family=when{state.routeId.startsWith("recovery")->0;state.routeId.startsWith("rescue")->1;state.routeId.startsWith("survey")->2;else->Math.floorMod(state.routeId.hashCode(),3)}
        val layouts=listOf(
            listOf(V6Hazard(85,65),V6Hazard(125,75,11),V6Hazard(172,62),V6Hazard(185,95,8)),
            listOf(V6Hazard(85,90,11),V6Hazard(115,55),V6Hazard(170,75,12),V6Hazard(190,125,7)),
            listOf(V6Hazard(105,35),V6Hazard(125,105,12),V6Hazard(185,80,10),V6Hazard(220,55)),
        )
        val raw=layouts[(state.layout+family+state.segment)%3]+if(state.routeChoice==1)listOf(V6Hazard(105,80,9),V6Hazard(155,90,8))else emptyList()
        val safePoints=objectives(state)+V6Objective("dock","","",V6ObjectiveKind.SCAN,DOCK_X,DOCK_Y,"")
        return raw.filter { h->safePoints.none { abs(it.x-h.x)+abs(it.y-h.y)<h.radius+19 } }
            .map{it.copy(kind=if(route.deepSpace)"ion" else if(family==2)"eco" else "debris")}
    }
    fun visibleObjectives(state:V6VoyageState)=objectives(state).filter { o->
        o.id in state.scanned || o.id in state.completed || distance(state.x,state.y,o.x,o.y)<=scanRange(state)+15 }
    fun scanRange(state:V6VoyageState)=35+(if("scanner" in state.modules)30 else 0)+(if("qiqi" in state.companions)10 else 0)
    fun nearest(state:V6VoyageState)=objectives(state).filter { distance(state.x,state.y,it.x,it.y)<=22 }
        .minByOrNull { distance(state.x,state.y,it.x,it.y) }
    fun readyToReturn(state:V6VoyageState)=objectives(state).filterNot { it.optional }.all { it.id in state.completed }
    fun event(state:V6VoyageState):V6EventTemplate? {
        val operation=state.activeOperationId?.let{id->objectives(state).firstOrNull{it.id==id}}
        if(operation!=null) {
            val options=if(operation.kind==V6ObjectiveKind.POWER)listOf("接通生命维持","启用储能缓冲","联通通信输出") else listOf("卸去残余压力","固定结构支撑","执行复位校验")
            val sequence=operationSequence(state,operation)
            val orderText=sequence.joinToString(" → "){options[it]}
            val progress=state.work[operation.id]?:0
            return V6EventTemplate("operation:${operation.id}","设施操作",operation.title,
                "现场维护牌：$orderText。\n当前已完成 $progress / 3 步。错误操作会触发保护并保留当前进度，可安全重试。"+
                    if("maoding" in state.companions)"\n铆钉会在你完成第一步后协助处理下一接口。" else "",
                options.map { V6EventOption(it,"按维护牌顺序执行，保护其他仍在运行的设施。") })
        }
        return state.activeEventId?.let(V6Content::event)
    }
    fun operationSequence(state:V6VoyageState,objective:V6Objective):List<Int> =
        if(objective.kind==V6ObjectiveKind.POWER)listOf(0,1,2)
        else if(Math.floorMod(state.seed+objective.id.hashCode(),2L)==0L)listOf(0,1,2) else listOf(1,0,2)
    fun optionAvailable(state:V6VoyageState,option:V6EventOption)=
        (option.requiredModule==null||option.requiredModule in state.modules)&&
            (option.requiredCompanion==null||option.requiredCompanion in state.companions)
    fun canOccupy(state:V6VoyageState,x:Int,y:Int)=x in 8..232&&y in 8..132&&
        hazards(state).none { distance(x,y,it.x,it.y)<it.radius+5 }

    fun apply(state:V6VoyageState,input:V6AdventureInput):V6VoyageState {
        if(state.phase in setOf(V6VoyagePhase.COMPLETE,V6VoyagePhase.ABANDONED))return state
        if(input==V6AdventureInput.Abandon)return state.copy(phase=V6VoyagePhase.ABANDONED,message="行动已放弃；许可保留，本次补给不返还。")
        if(input==V6AdventureInput.Pause)return if(state.phase==V6VoyagePhase.PAUSED)state else state.copy(pausedFrom=state.phase,phase=V6VoyagePhase.PAUSED)
        if(input==V6AdventureInput.Resume)return if(state.phase==V6VoyagePhase.PAUSED)state.copy(phase=state.pausedFrom) else state
        if(state.phase==V6VoyagePhase.PAUSED)return state
        if(state.phase==V6VoyagePhase.ROUTE_SELECT)return if(input is V6AdventureInput.ChooseRoute&&input.index in V6Content.routeChoices.indices)
            state.copy(routeChoice=input.index,phase=V6VoyagePhase.DRIVING,message="第 ${state.segment+1} / ${segmentCount(state)} 段：${segmentTitle(state)}。扫描并完成本段目标，回左下接驳点${if(state.segment+1<segmentCount(state))"接续航路" else "返航"}。") else state
        if(state.phase==V6VoyagePhase.EVENT)return if(input is V6AdventureInput.ChooseEvent)chooseEvent(state,input.index) else state
        return when(input) {
            is V6AdventureInput.Move -> move(state,input.dx,input.dy)
            V6AdventureInput.Scan -> scan(state)
            V6AdventureInput.Interact -> interact(state)
            V6AdventureInput.Tow -> tow(state)
            V6AdventureInput.Dock -> dock(state)
            else -> state
        }
    }
    private fun move(s:V6VoyageState,dx:Int,dy:Int):V6VoyageState {
        if(abs(dx)+abs(dy)!=1)return s
        val speed=if(s.towingId!=null&&"tractor" !in s.modules)4 else 7
        val heading=when{dx>0->0;dy>0->1;dx<0->2;else->3}
        val drift=if(s.routeChoice==1&&"stabilizer" !in s.modules&&(s.steps+1)%6==0)3 else 0
        val nx=(s.x+dx*speed+drift).coerceIn(8,232)
        val ny=(s.y+dy*speed).coerceIn(8,132)
        if(!canOccupy(s,nx,ny)) {
            if("shield" in s.modules&&!s.shieldUsed)return s.copy(shieldUsed=true,steps=s.steps+1,heading=heading,message="防护罩吸收一次环境冲击，船体保持原位。换个方向可绕开。")
            return s.copy(impacts=s.impacts+1,steps=s.steps+1,heading=heading,
                message=if("stabilizer" in s.modules)"稳定器已稳住船体。沿碎片外缘绕行即可。" else "环境冲击已缓冲，货物与进度保留。沿碎片外缘绕行即可。")
        }
        // Movement never opens events or repeat inspection dialogs.
        return s.copy(x=nx,y=ny,heading=heading,steps=s.steps+1,
            message=if(drift!=0)"缓慢扰流使船体向右偏移；可手动修正，姿态稳定器能消除扰动。" else s.message)
    }
    private fun scan(s:V6VoyageState):V6VoyageState {
        val found=objectives(s).filter { distance(s.x,s.y,it.x,it.y)<=scanRange(s) }
        if(found.isEmpty())return s.copy(message="本次扫描没有发现新目标。沿航线继续前进，远处亮点为已知目标方向。")
        var result=s.copy(scanned=s.scanned+found.map{it.id})
        found.filter { it.kind==V6ObjectiveKind.SCAN&&it.id !in s.completed }.forEach { result=finishObjective(result,it) }
        val extra=if("scanner" in s.modules)" 广域扫描已标注备用航道。" else ""
        return result.copy(message="已扫描：${found.joinToString("、"){it.title}}。"+extra+
            if(found.any{it.id !in result.completed})"靠近后交互或牵引。" else "记录已保存。")
    }
    private fun interact(s:V6VoyageState):V6VoyageState {
        val target=nearest(s)?:return if(distance(s.x,s.y,DOCK_X,DOCK_Y)<=24)dock(s) else s.copy(message="附近没有可交互目标。靠近场景中的设施标记。")
        if(target.id in s.completed)return s.copy(message="${target.title}：${target.result}（已记录，无需再次操作）")
        if(target.id !in s.scanned)return s.copy(message="先扫描${target.title}，确认结构与操作接口。")
        return when(target.kind) {
            V6ObjectiveKind.SCAN -> finishObjective(s,target)
            V6ObjectiveKind.TOW,V6ObjectiveKind.ESCORT -> tow(s)
            V6ObjectiveKind.EVENT -> {
                val eid=if(V6Content.route(s.routeId)?.repeatable==true&&target.id!="last_record")selectedEvent(s,s.segment)else target.eventId
                s.copy(phase=V6VoyagePhase.EVENT,activeEventId=eid,activeObjectiveId=target.id,eventSelection=0,message="请选择现场处理方式。所有遭遇都有无需特殊装备的方案。")
            }
            V6ObjectiveKind.REPAIR,V6ObjectiveKind.POWER -> {
                if(target.kind==V6ObjectiveKind.POWER) {
                    val prerequisites=objectives(s).filter{it.kind==V6ObjectiveKind.SCAN}
                    if(prerequisites.any{it.id !in s.completed})return s.copy(message="先扫描航路上的信号目标，再确认供电。目标顺序已保存在任务栏。")
                }
                s.copy(phase=V6VoyagePhase.EVENT,activeOperationId=target.id,activeObjectiveId=target.id,
                    activeEventId=null,eventSelection=0,message="读取维护牌，按顺序执行三个不同的操作。错误会被保护系统拦截，可安全重试。")
            }
            V6ObjectiveKind.SAMPLE -> finishObjective(s.copy(samples=s.samples+if("sample_bay" in s.modules)2 else 1),target)
                .copy(message=target.result+if("sample_bay" in s.modules)" 样本舱保留活体，额外保存一份样本。" else " 已保存种子与观察数据。")
        }
    }
    private fun tow(s:V6VoyageState):V6VoyageState {
        if(s.towingId!=null)return if(distance(s.x,s.y,DOCK_X,DOCK_Y)<=24)dock(s) else s.copy(message="目标已挂接，前往左下接驳点停靠交付。途中扫描和交互仍可使用。")
        val target=objectives(s).filter{it.kind in cargoKinds&&it.id !in s.completed&&distance(s.x,s.y,it.x,it.y)<=22}
            .minByOrNull { distance(s.x,s.y,it.x,it.y) }?:return s.copy(message="附近没有待牵引目标。货箱与失去动力的飞船带有牵引环。")
        if(target.id !in s.scanned)return s.copy(message="先扫描目标，确认挂接点。")
        return s.copy(towingId=target.id,message=if("tractor" in s.modules)"牵引组件已挂接${target.title}，可正常速度拖带。" else "手动绞盘已挂接${target.title}，减速拖带仍可安全完成。")
    }
    private fun dock(s:V6VoyageState):V6VoyageState {
        if(distance(s.x,s.y,DOCK_X,DOCK_Y)>24)return s.copy(message="停靠入口在地图左下角。跟随青色返航线回到接驳环。")
        var next=s
        val cargo=s.towingId?.let{id->objectives(s).firstOrNull { it.id==id }}
        if(cargo!=null)next=finishObjective(next.copy(towingId=null,materials=next.materials+3),cargo)
        if(!readyToReturn(next))return next.copy(message=if(cargo!=null)"${cargo.title}已交付。剩余目标仍可继续完成。" else "接驳点已就绪。完成剩余目标后可返航，不会再次扣补给。")
        if(s.segment+1<segmentCount(s)) {
            val newSegment=s.segment+1
            val route=V6Content.route(s.routeId)
            val story=if(s.completedBefore&&route?.repeatable!=true)"原有修复设施继续运行。前往接驳区处理本次新委托。"
                else route?.let{V6Content.segments(it).getOrNull(newSegment)?.story}.orEmpty()
            return next.copy(segment=newSegment,phase=V6VoyagePhase.ROUTE_SELECT,x=DOCK_X,y=DOCK_Y,
                flags=next.flags+"segment:${s.segment}",message="本段完成，货物与现场进度已保存。接续第 ${newSegment+1} 段，不再扣费。\n$story")
        }
        return next.copy(phase=V6VoyagePhase.COMPLETE,flags=next.flags+"route:complete"+"segment:${s.segment}",message=V6Content.route(s.routeId)?.outcome.orEmpty())
    }
    private fun chooseEvent(s:V6VoyageState,index:Int):V6VoyageState {
        val operation=s.activeOperationId?.let{id->objectives(s).firstOrNull{it.id==id}}
        if(operation!=null) {
            val sequence=operationSequence(s,operation)
            val progress=(s.work[operation.id]?:0).coerceIn(0,2)
            if(index!=sequence[progress])return s.copy(operationErrors=s.operationErrors+1,
                message="保护系统已拦截：该操作顺序不符。维护牌要求第 ${progress+1} 步先执行对应接口；当前成果保留。")
            val advance=if("maoding" in s.companions&&progress==0)2 else 1
            val next=s.copy(work=s.work+(operation.id to (progress+advance)))
            return if(progress+advance>=3)finishObjective(next.copy(phase=V6VoyagePhase.DRIVING,
                activeOperationId=null,activeObjectiveId=null),operation)
            else next.copy(message=if(advance==2)"铆钉协作完成第二接口。请执行最后的校验或通信接续。" else "这一步已完成。按维护牌执行下一项操作。")
        }
        val template=event(s)?:return s.copy(phase=V6VoyagePhase.DRIVING,activeEventId=null,activeObjectiveId=null,message="此记录暂不可读，现场已恢复。")
        val option=template.options.getOrNull(index)?:return s
        if(!optionAvailable(s,option))return s.copy(message="此方案需要${option.requiredModule?.let{id->V6Content.modules.firstOrNull{it.id==id}?.title}?:if(option.requiredCompanion=="maoding")"铆钉同行" else "栖栖同行"}；也可使用前两种方案。")
        val target=objectives(s).firstOrNull { it.id==s.activeObjectiveId }?:return s
        var next=finishObjective(s.copy(phase=V6VoyagePhase.DRIVING,activeEventId=null,activeObjectiveId=null,
            eventHistory=s.eventHistory+"${template.id}:$index",flags=s.flags+option.flag+"log:${target.id}",
            logs=(s.logs+"${template.title}：${option.outcome}").distinct(),materials=s.materials+option.materials,
            samples=s.samples+option.samples),target)
        if("decoder" in s.modules)next=next.copy(logs=(next.logs+"译码附注：${template.story}").distinct())
        return next.copy(message=option.outcome)
    }
    private fun finishObjective(s:V6VoyageState,o:V6Objective):V6VoyageState = if(o.id in s.completed)s else
        s.copy(completed=s.completed+o.id,flags=s.flags+"site:${o.id}",message=o.result)
    private fun selectedEvent(s:V6VoyageState,offset:Int):String {
        val family=when{ s.routeId.startsWith("recovery")->"运输";s.routeId.startsWith("rescue")->"救援";s.routeId.startsWith("survey")->if(s.layout==2)"生态" else "遗迹";else->"故障" }
        val pool=V6Content.events.filter { it.category==family }
        return pool[Math.floorMod(s.seed+offset+s.routeChoice,pool.size.toLong()).toInt()].id
    }
    fun completion(s:V6VoyageState):V6VoyageResult? {
        if(s.phase!=V6VoyagePhase.COMPLETE||s.segment+1<segmentCount(s)||!readyToReturn(s))return null
        val route=V6Content.route(s.routeId)?:return null
        return V6VoyageResult(s.id,s.routeId,route.title,
            if(s.completedBefore&&!route.repeatable)"维护委托完成。原有设施继续运行，新增日志、材料与样本已送回基地。" else route.outcome,
            if(s.completedBefore)emptySet()else route.rewards,s.inheritedFlags+s.flags,s.logs,s.materials,s.samples,
            route.destination,!s.completedBefore)
    }
    private fun distance(x1:Int,y1:Int,x2:Int,y2:Int):Int = kotlin.math.sqrt(((x1-x2)*(x1-x2)+(y1-y2)*(y1-y2)).toDouble()).toInt()
}
