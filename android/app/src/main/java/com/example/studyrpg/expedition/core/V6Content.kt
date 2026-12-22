package com.example.studyrpg.expedition.core

/** Versioned, original Season One content. Prices include supplies on the first departure. */
object V6Content {
    const val VERSION = 6
    val modules = listOf(
        V6ModuleDefinition("scanner", "广域扫描", "扫描半径从 35 扩大到 65，远处目标及备用航道提前可见"),
        V6ModuleDefinition("tractor", "牵引组件", "拖带速度恢复正常；运输及救援开放牵引方案"),
        V6ModuleDefinition("stabilizer", "姿态稳定器", "消除环境侧向扰动，碰撞后就地稳定"),
        V6ModuleDefinition("shield", "防护罩", "每次出航吸收一次环境冲击"),
        V6ModuleDefinition("sample_bay", "样本舱", "生态采集保留活体，额外获得一份样本"),
        V6ModuleDefinition("decoder", "信号译码器", "解读完整日志并开放遗迹与船员事件选项"),
    )
    val routeChoices = listOf(
        V6RouteChoice("灯塔外缘", "沿已知航标绕行；先完成近端目标，再进入遗迹。", "低风险 · 稳定航道"),
        V6RouteChoice("碎星近道", "由碎片缝隙直达核心；环境会缓慢推移船体。", "中风险 · 狭窄航道"),
        V6RouteChoice("静海支流", "经生态浮岛接近侧翼，调查遗漏的日志与支线信号。", "低风险 · 额外调查"),
    )
    private fun o(id: String, title: String, instruction: String, kind: V6ObjectiveKind, x: Int, y: Int,
        result: String, event: String? = null, optional: Boolean = false) =
        V6Objective(id, title, instruction, kind, x, y, result, event, optional)
    private val free = V6VoyageCost()
    private fun price(e: Int, c: Int = 0) = V6VoyageCost(e, c)

    val routes: List<V6RouteDefinition> = listOf(
        V6RouteDefinition("prologue", "序章 · 星芽重启", "从一束灯光开始远航", free, price(5), chapter = 0,
            introduction = "停电后的第七夜，芽芽在旧机库找到一艘还能点亮仪表的飞船。沿蓝色航灯驶向外置电源，让星芽基地重新呼吸。",
            objectives = listOf(
                o("ignition", "检修启动器", "接近发光机架，扫描后交互完成启动。", V6ObjectiveKind.REPAIR, 45, 105, "旧飞船的主引擎重新点亮。"),
                o("flight", "读取近端航灯", "驾驶到圆环航灯旁进行扫描。", V6ObjectiveKind.SCAN, 110, 85, "找到了返航坐标，方向灯开始工作。"),
                o("power", "接回基地电源", "扫描电源台，再交互依次接通两组回路。", V6ObjectiveKind.POWER, 190, 45, "基地第一次通电，停泊位亮起。"),
                o("hello", "首次通话", "靠近通信浮标，与芽芽完成第一次协作。", V6ObjectiveKind.EVENT, 160, 105, "芽芽把归航灯留给了你。", "crew_1")),
            rewards = setOf("companion:yaya", "building:base_lights", "display:starter_ship"), outcome = "基地首次通电。飞船进入停泊位，芽芽打开了回声航路的第一张星图。", destination = "中央广场 / 停泊位", estimatedMinutes = "5–8 分钟"),
        V6RouteDefinition("ch1", "第一章 · 回声航标", "修复无人回应的灯塔", free, price(5), chapter = 1,
            introduction = "一串周期相同的弱信号从废弃航标传来。它不是求救信号，而是有人一直在等待的返航灯。",
            objectives = listOf(
                o("signal", "扫描断续回声", "扫描通信残骸，确认航标频率。", V6ObjectiveKind.SCAN, 55, 95, "信号来自失联船队的旧频道。"),
                o("relay", "修复回声航标", "扫描后分两次接回稳压器与光学镜组。", V6ObjectiveKind.REPAIR, 180, 35, "航标光束第一次穿过碎星带。"),
                o("archive", "读取航标留言", "与档案浮标交互，选择如何解释留言。", V6ObjectiveKind.EVENT, 140, 95, "找到船队留下的第一段接力日志。", "relic_1"),
                o("dock", "启用码头信号", "接通码头引导回路。", V6ObjectiveKind.POWER, 210, 110, "新码头的引航灯同步点亮。")),
            rewards = setOf("building:dock", "block:4", "display:echo_beacon"), outcome = "回声航标恢复工作。码头区开放，修复后的航标模型安置在入口。", destination = "码头区 / 航标纪念台"),
        V6RouteDefinition("ch2", "第二章 · 碎星补给", "一位还在守着工具箱的维修师", free, price(5), requiredChapter = 1, chapter = 2, color = 0xFFEAB779,
            introduction = "补给运输船卡在缓慢旋转的残骸之间。维修伙伴铆钉坚持先把最后一台工作机拖出来，才愿意离开。",
            objectives = listOf(
                o("cargo", "牵引补给箱", "扫描货箱并挂接，拖回左下方接驳点。", V6ObjectiveKind.TOW, 95, 35, "带回一套仍可使用的工坊设备。"),
                o("crew", "救援铆钉", "与逃生舱交互，商量救援顺序。", V6ObjectiveKind.EVENT, 185, 65, "铆钉带着工具箱加入星芽基地。", "rescue_1"),
                o("gantry", "释放维修台", "先扫描卡住的吊臂，再解除机械锁。", V6ObjectiveKind.REPAIR, 210, 105, "维修台已固定在货舱。"),
                o("route", "标记安全出口", "扫描远端航灯，留下下一艘船可用的路径。", V6ObjectiveKind.SCAN, 145, 120, "补给航道已标注。")),
            rewards = setOf("companion:maoding", "module:tractor", "building:workshop", "block:5"), outcome = "铆钉入驻工坊。可见维修台与牵引吊臂安装完成，牵引组件开放。", destination = "工坊 / 伙伴居住区"),
        V6RouteDefinition("ch3", "第三章 · 静默中继", "让每一度电都有去处", price(60), price(30), requiredChapter = 2, chapter = 3, color = 0xFF92BFEA,
            introduction = "中继站的能源只够维持一条线路。日志中写着：先让避难站呼吸，再让远方听见。船队似乎主动选择了静默。",
            objectives = listOf(
                o("matrix", "扫描供电矩阵", "标注中继的三组供电接口。", V6ObjectiveKind.SCAN, 60, 50, "生命维持线路仍在耗电。"),
                o("allocation", "分配船员工作", "与中控交互，让伙伴协助选择临时供电方案。", V6ObjectiveKind.EVENT, 110, 100, "船员开始分头维护线路。", "crew_2"),
                o("life", "维持避难站供电", "接通备份回路，保持生命维持在线。", V6ObjectiveKind.POWER, 190, 115, "避难站供电稳定。"),
                o("antenna", "恢复中继天线", "修复被冰尘卡住的天线驱动。", V6ObjectiveKind.REPAIR, 210, 35, "中继开始向下一个节点转发信号。")),
            rewards = setOf("building:navigation", "module:stabilizer", "hull:2", "block:6"), outcome = "导航设施投入运转。飞船增加侧舱并获得姿态稳定器改装。", destination = "导航区 / 飞船侧舱"),
        V6RouteDefinition("ch4", "第四章 · 漂流温室", "保存一小片会呼吸的世界", price(60), price(30), requiredChapter = 3, chapter = 4, color = 0xFFA9D69A,
            introduction = "一座温室随残骸漂流。水珠停在半空，回声蕨仍把根伸向最后一圈亮着的灯。这里保存着避难站最初的种子。",
            objectives = listOf(
                o("leak", "封闭冷却液泄漏", "扫描破口，再分段封闭管道。", V6ObjectiveKind.REPAIR, 70, 95, "冷却液不再流失。"),
                o("cycle", "恢复生态循环", "启动过滤及循环泵两组回路。", V6ObjectiveKind.POWER, 175, 35, "温室的水体开始缓慢循环。"),
                o("choice", "选择温室处理方式", "读取园艺记录，决定如何保护根系。", V6ObjectiveKind.EVENT, 145, 110, "找到了适合星芽土壤的养护方法。", "ecology_1"),
                o("sample", "采集回声蕨样本", "扫描样本后进行采集；样本舱可保存活体。", V6ObjectiveKind.SAMPLE, 215, 90, "带回种子与生态观察记录。")),
            rewards = setOf("building:greenhouse", "module:sample_bay", "block:7", "display:echo_fern"), outcome = "基地生态池注入清水，温室长出第一丛回声蕨。样本陈列开始记录来源。", destination = "温室区 / 生态池"),
        V6RouteDefinition("ch5", "第五章 · 封存船坞", "开启被主动封存的避风港", price(45, 3), price(45, 1), requiredChapter = 4, deepSpace = true, chapter = 5, color = 0xFFC7ABE5,
            introduction = "深空船坞的大门被从内部封住。门后的最后一份日志解释：关闭远程通信，是为了把核晶留给沿途避难站。",
            objectives = listOf(
                o("gate", "扫描船坞封印", "扫描门轴上的静默协议。", V6ObjectiveKind.SCAN, 60, 80, "封印来自船队自己的安全系统。"),
                o("stability", "稳定船坞结构", "维护两座相连的结构支撑。", V6ObjectiveKind.REPAIR, 125, 35, "漂移船坞停止扭转。"),
                o("protocol", "读取静默协议", "进入控制节点，选择开门方案。", V6ObjectiveKind.EVENT, 210, 65, "船队关闭通信的真相得到证实。", "relic_3"),
                o("blueprint", "拖带蓝图匣", "牵引密封蓝图匣回接驳点。", V6ObjectiveKind.TOW, 190, 115, "远航级船体蓝图已安全装船。")),
            rewards = setOf("building:shipyard", "module:shield", "hull:3", "block:8", "display:ship_blueprint"), outcome = "船坞开放，新船体拥有双引擎与展开式侧翼。静默协议陈列在档案台。", destination = "船坞区 / 蓝图陈列台"),
        V6RouteDefinition("ch6", "第六章 · 归航信标", "让沿途的灯再次彼此看见", price(45, 4), price(45, 1), requiredChapter = 5, deepSpace = true, chapter = 6, color = 0xFFECD88F,
            introduction = "所有接力点终于连成一线。最后一艘船还停在避难站外等待引航。把补给送到、把同伴带回，再让归航灯照亮整条航路。",
            objectives = listOf(
                o("mapping", "扫描归航走廊", "标记船队通过碎星带的走廊。", V6ObjectiveKind.SCAN, 65, 45, "船队收到第一组有效引航坐标。"),
                o("supplies", "送回生命维持组件", "挂接救生补给并运回接驳点。", V6ObjectiveKind.TOW, 130, 110, "避难站获得持续供电组件。"),
                o("escort", "护送失去导航的飞船", "靠近并挂接引航索，护送回接驳点。", V6ObjectiveKind.ESCORT, 200, 40, "最后一艘飞船驶入安全区。"),
                o("together", "全员接力协作", "在通信节点分配最后一轮协作。", V6ObjectiveKind.EVENT, 210, 110, "每位伙伴都认领了一段归航航路。", "crew_4"),
                o("beacon", "点亮归航信标", "接通最后两组回路，重建避难站联系。", V6ObjectiveKind.POWER, 145, 45, "失联的避难站相继回应：我们看见了。")),
            rewards = setOf("building:harbor", "block:9", "display:homeward_fleet"), outcome = "船队归航，六座接力航标同时亮起。基地进入繁荣阶段，并接收到通向下一片星域的邀请。", destination = "归航广场 / 船队停泊带"),
        side("side1", "支线 · 校准者的便笺", "航标校准", 1, "beacon_calibration", false, "一张夹在航灯里的便笺，记录了某位测绘员反复调整的坐标。", V6ObjectiveKind.REPAIR, "module:scanner", "校准后的广域扫描器扩大可观察范围。", "测绘阵列", "relic_2"),
        side("side2", "支线 · 根系里的水声", "样本复原", 2, "sample_restoration", false, "生态浮岛的根系在敲击管壁。它们指向一段还能恢复的清水循环。", V6ObjectiveKind.SAMPLE, "module:sample_bay", "带回活体根系与样本保存技术。", "温室样本架", "ecology_2"),
        side("side3", "支线 · 无人接听的频率", "信号解析", 3, "signal_analysis", false, "一个无人回答的频道，每隔一段时间就广播同一段不完整的问候。", V6ObjectiveKind.POWER, "module:decoder", "译码器恢复完整留言，信号档案馆开放。", "导航档案台", "crew_3"),
        side("side4", "支线 · 深空的栖栖", "深空回声", 4, "deep_echo", true, "伙伴栖栖在漂流观察站照顾最后的生态样本。她答应返航，前提是让这些种子一起回家。", V6ObjectiveKind.ESCORT, "companion:qiqi", "栖栖带着种子入驻基地，扫描时可辨认更远处的生态回声。", "生态观察区", "rescue_3"),
        side("side5", "支线 · 守夜人的港湾", "外环扩区", 5, null, true, "一座旧补给港仍在自动为陌生飞船留灯。维修它，就能把这份善意延伸到基地外环。", V6ObjectiveKind.TOW, "block:10", "外环补给区开放，旧港的夜灯成为基地永久纪念物。", "外环补给区", "transport_3"),
        side("side6", "支线 · 星纹花的来信", "生态远航", 6, null, true, "深空花园留下了一封没有收件人的信。信上记着避难站居民想再见一次的颜色。", V6ObjectiveKind.SAMPLE, "block:11", "星纹花园扩区开放，栖栖把花种种在归航路旁。", "星纹花园", "ecology_4"),
        repeat("recovery", "回收远征", "回收散落货物，修复沿途装卸设施。", V6ObjectiveKind.TOW, "transport_1", false),
        repeat("rescue", "救援远征", "调查求救源，拖带失去动力的目标。", V6ObjectiveKind.ESCORT, "rescue_2", false),
        repeat("survey", "调查远征", "测绘未登记遗迹，保存环境样本与日志。", V6ObjectiveKind.SAMPLE, "relic_4", false),
        repeat("recovery_deep", "深空回收远征", "在深空装卸站回收两组失散货物。", V6ObjectiveKind.TOW, "transport_2", true),
        repeat("rescue_deep", "深空救援远征", "保护遇险船只，护送它们通过深空扰流。", V6ObjectiveKind.ESCORT, "rescue_4", true),
        repeat("survey_deep", "深空调查远征", "测绘深空遗迹与原生生态。", V6ObjectiveKind.SAMPLE, "ecology_3", true),
    )
    private fun side(id: String, title: String, subtitle: String, chapter: Int, goal: String?, deep: Boolean,
        intro: String, kind: V6ObjectiveKind, reward: String, outcome: String, destination: String, event: String) =
        V6RouteDefinition(id, title, subtitle, if(deep) price(45,3) else price(30,1), if(deep) price(30,1) else price(20),
            requiredChapter = chapter, requiredGoal = goal, deepSpace = deep, introduction = intro,
            objectives = listOf(
                o("clue", "追踪专属线索", "接近信号源后扫描，确认目标。", V6ObjectiveKind.SCAN, 60, 70, "线索与专注航行的记录一致。"),
                o("story", subtitle, "靠近记录台，与伙伴讨论下一步。", V6ObjectiveKind.EVENT, 130, 35, "取得现场记录。", event),
                o("work", "完成现场委托", if(kind in setOf(V6ObjectiveKind.TOW,V6ObjectiveKind.ESCORT)) "扫描、挂接目标并拖回接驳点。" else "扫描目标后执行现场操作。", kind, 205, 90, outcome),
                o("exit", "留下返航标记", "接通侧翼航灯。", V6ObjectiveKind.POWER, 145, 115, "为后来的船留下安全方向。")),
            rewards = setOf(reward,"display:$id"), outcome = outcome, destination = destination)
    private fun repeat(id: String, title: String, intro: String, kind: V6ObjectiveKind, event: String, deep: Boolean) =
        V6RouteDefinition(id,title,"三种布局 · 可重复委托",if(deep) price(45,1) else price(30),if(deep) price(45,1) else price(30),
            requiredChapter=2,deepSpace=deep,repeatable=true,introduction=intro,
            objectives=listOf(o("survey","扫描委托坐标","扫描航路浮标。",V6ObjectiveKind.SCAN,55,80,"委托坐标已核实。"),
                o("cargo_a","处理首个目标","扫描后采集或挂接目标，拖带目标需要送回接驳点。",kind,110,35,"首个委托目标已安全保存。"),
                o("encounter","现场遭遇","靠近遇险信号后交互。",V6ObjectiveKind.EVENT,170,80,"现场遭遇已处理。",event),
                o("cargo_b","处理远端目标","扫描后采集或挂接目标，拖带目标需要送回接驳点。",kind,215,115,"全部委托物已就绪。")),
            rewards=emptySet(),outcome="本次委托完成。材料与样本进入工坊仓库，现场日志加入档案。",destination="工坊仓库 / 远征档案")

    fun route(id: String): V6RouteDefinition? = routes.firstOrNull { it.id == id }

    /** Linked, separately navigable scenes; a transit dock neither settles nor charges again. */
    fun segments(route:V6RouteDefinition):List<V6AdventureSegment> {
        if(route.id=="prologue")return listOf(
            V6AdventureSegment("旧机库外缘","检修旧飞船，在近端航灯确认返航坐标。停靠后进入主电站。",route.objectives.take(2)),
            V6AdventureSegment("星芽主电站","机库引导灯已恢复。接通基地电源，完成第一次船员协作，再安全归航。",route.objectives.drop(2)))
        val names=when(route.id) {
            "ch1"->listOf("弱信号回廊","回声灯塔","码头接力台")
            "ch2"->listOf("碎片补给带","维修师的工作臂","安全运输走廊")
            "ch3"->listOf("中继外置阵列","生命维持中枢","天线接力环")
            "ch4"->listOf("温室破损外壳","生态循环内环","种子接驳区")
            "ch5"->listOf("船坞封存门区","静默协议机房","蓝图运输架")
            "ch6"->listOf("船队引航走廊","避难站接力区","归航信标广场")
            "side1"->listOf("便笺观测点","校准者工作台","测绘器接驳台")
            "side2"->listOf("水声浮岛","根系循环区","活体样本接驳台")
            "side3"->listOf("无人频道阵列","问候档案室","译码器运输台")
            "side4"->listOf("深空回声外缘","栖栖的观察站","种子救援走廊")
            "side5"->listOf("港湾系泊带","守夜人工作站","外环补给节点")
            "side6"->listOf("星纹花园外壳","六站种子档案","花种归航平台")
            else->when {
                route.id.startsWith("recovery")->listOf("货物流散带","装卸中继站","集装接驳区")
                route.id.startsWith("rescue")->listOf("求救回波区","遇险船系泊带","护航交接走廊")
                else->listOf("异常观测带","遗迹与生态内环","调查样本接驳区")
            }
        }
        val entry=listOf(route.objectives.first(),
            o("entry_chart","测绘接续航道","扫描航灯中的下一段现场坐标。",V6ObjectiveKind.SCAN,200,45,"下一段现场坐标已写入导航。"),
            o("entry_service","修复临时接驳器","读取维护顺序，完成三个不同的检修动作。",V6ObjectiveKind.REPAIR,145,115,"临时接驳器恢复，可以安全接续航路。"))
        val middle=route.objectives.drop(1).dropLast(1)+listOf(
            o("mid_supply","运输接力电容","扫描后挂接电容，送回本段接驳点。",V6ObjectiveKind.TOW,55,120,"下一段的应急供电已准备就绪。"),
            o("mid_routing","切换安全供电","按现场提示顺序接通生命维持、储能与通信线路。",V6ObjectiveKind.POWER,75,40,"安全供电建立，各设施保持运行。"))
        val secondEvent=when {
            route.id=="ch6"->"rescue_4"
            route.id=="ch4"||route.id in setOf("side2","side6")->"ecology_3"
            route.id=="ch2"||route.id.startsWith("recovery")->"transport_4"
            route.id.startsWith("rescue")->"crew_3"
            route.id.startsWith("survey")->"ecology_2"
            else->"failure_2"
        }
        val finish=listOf(route.objectives.last(),
            o("last_record","处理归航前遭遇","与临时航标交互，选择适合本次装备及同行伙伴的方案。",V6ObjectiveKind.EVENT,60,40,"归航前遭遇已处理。",secondEvent),
            o("last_escort","护送接力维修机","扫描维修机并挂接引航索，带它回接驳点。",V6ObjectiveKind.ESCORT,100,115,"维修机接替了你的值守，归航后航路仍会运行。"))
        return listOf(
            V6AdventureSegment(names[0],"${route.introduction}\n完成近端测绘与接驳器检修后，停靠进入下一段现场。",entry),
            V6AdventureSegment(names[1],"已建立临时航路。深入核心设施，处理原始委托，再运回接力电容并安排安全供电。",middle),
            V6AdventureSegment(names[2],"核心设施已稳定。完成最终目标与归航前遭遇，护送维修机接替值守；本段停靠后一起返回基地。",finish))
    }

    private fun event(id:String,category:String,title:String,story:String,a:String,ar:String,b:String,br:String,
        special:String,sr:String,module:String?=null,companion:String?=null,samples:Boolean=false)=V6EventTemplate(id,category,title,story,listOf(
        V6EventOption(a,ar,materials=1,flag="$id:careful"),
        V6EventOption(b,br,materials=2,flag="$id:practical"),
        V6EventOption(special,sr,requiredModule=module,requiredCompanion=companion,materials=2,samples=if(samples)2 else 0,flag="$id:insight")))
    val events = listOf(
        event("failure_1","故障","结霜的稳压阀","稳压阀结了一层细霜。一次关断不会损伤飞船，但会让附近的航灯暗下来。","分段卸压","航灯保持微亮，阀门顺利解冻。","切换备用回路","备用回路接管，回收了失效的阀芯。","铆钉现场校正","铆钉用工具箱重整了阀芯，整个回路恢复额定效率。",companion="maoding"),
        event("failure_2","故障","偏航的镜组","太阳帆上的反射镜在慢慢偏转。调整必须保持船体平稳。","停船分步调整","镜组按标记逐片回到原位。","借助系泊索固定","系泊索固定了摇摆的架体，回收一段闲置导轨。","启动姿态稳定器","飞船悬停在镜组旁，一次完成精密校正。",module="stabilizer"),
        event("failure_3","故障","失压的货舱","无人货舱正在缓慢失压，里面只有工具和一卷珍贵的维护记录。","先保存维护记录","维护记录得到完整保存。","先封住裂口","裂口封闭，大部分工具得以回收。","展开防护罩隔离","防护罩暂时构成气密面，记录与工具全部取回。",module="shield"),
        event("failure_4","故障","干扰中的导航","残骸上的电磁线圈让导航标记重叠。手动辨认仍然可行。","依照实体航灯前进","重新校对出可靠的安全航向。","关闭线圈的外部电源","杂讯消失，回收了一组备用线圈。","广域扫描分离回波","扫描器从重叠回波中找到更短的备用航道。",module="scanner"),
        event("rescue_1","救援","铆钉的最后一箱工具","铆钉守在逃生舱边：人可以走，维修台不能丢。远处一座避难站还等着它。","先把铆钉接上船","铆钉登船后写下维修台的安全坐标。","用手动绞盘接回设备","你们合作牵回维修台，铆钉终于露出笑容。","牵引组件同步回收","设备与逃生舱平稳同行，铆钉把第一份维修计划交给了你。",module="tractor"),
        event("rescue_2","救援","慢慢闪烁的救生灯","一艘无人救生艇正在重复发送旧求救记录。艇内还有被保存的物资。","核对记录再接近","确认人员已获救，留下核验后的航路记录。","回收应急储备","应急储备重新进入补给循环。","译码原始求救时间","译码器找到了另一处仍需要补给的避难站坐标。",module="decoder"),
        event("rescue_3","救援","栖栖的种子箱","栖栖把种子箱挪到身后：只需要一点稳稳的温度，它们就能活着回家。","用保温布分层装载","种子和栖栖一起登船，她答应指导基地的生态观察。","腾空工具格安置箱子","种子箱固定完毕，栖栖开始记录返航环境。","用样本舱保留微气候","温湿度完整保留，栖栖带回了可立即种植的活体幼苗。",module="sample_bay",samples=true),
        event("rescue_4","救援","回不去的小维修机","维修机在失去动力的工作臂旁打转。它只认识旧船坞的引导标记。","重绘引导标记","维修机循着新标记驶回安全平台。","手动解除工作臂连接","工作臂解锁后，维修机自主返回。","请铆钉重设归属","铆钉为它设置了新的安全站点，维修机留下整套工具参数。",companion="maoding"),
        event("relic_1","遗迹","没有署名的留言","航标留下短句：如果我们保持安静，沿途的灯就不会熄灭。","保存原始记录","完整记录进入档案，等待下一座中继提供解释。","标注避难站坐标","你从留言背面的坐标恢复了一段接力航路。","译码隐藏的供电表","供电表证明通信能源被转给生命维持系统，静默是主动的选择。",module="decoder"),
        event("relic_2","遗迹","校准者的便笺","便笺上同一个坐标被改了七次，每次都把危险留给测绘船，把安全留给后来的船。","照便笺复核坐标","最后一次校准获得验证。","沿旧观测点补测","你补全了未完成的观测档案。","广域扫描交叉校准","扫描阵列交叉验证出一条长期稳定的备用航路。",module="scanner"),
        event("relic_3","遗迹","静默协议","屏幕最后一行写着：停止远程通信，确保六座避难站持续供电。所有船员均已同意。","保留原协议后恢复本地门禁","本地门禁开启，原始协议留在档案中。","以备用能源逐段解锁","各避难站供电不受影响，船坞依次开放。","译码完整签名与后续日志","完整签名证实船队并未失踪，他们一直留在航路上照顾避难站。",module="decoder"),
        event("relic_4","遗迹","空白星域的刻度","古老观测台上只有刻度和几条手绘轨道，没有任何可以直接驾驶的坐标。","记录刻度等待后续测绘","刻度成为新的观察资料，不会被误标为可出航地点。","回收外置观测片","观测片保存着当时的星光分布。","广域扫描复原观测方向","扫描器补全了观测角度，得到一份可供后续调查的异常记录。",module="scanner"),
        event("ecology_1","生态","向光的根系","回声蕨把根伸入一盏温暖的维修灯下，粗暴移动可能损坏新生根。","逐步调暗旧灯","根系平稳转向新光源。","保留旧灯一同运回","旧灯成为温室里的一件发光纪念物。","样本舱模拟原有光照","完整微环境让新根继续生长，活体样本保存成功。",module="sample_bay",samples=true),
        event("ecology_2","生态","根系里的水声","管道里的敲击来自根系，并非故障。它们在寻找流量更稳定的水源。","为根系增加旁路","水流稳定，根系不再敲击管壁。","清理过滤层并取样","取样记录帮助基地改善循环水质。","请栖栖辨认生态节律","栖栖让水泵跟随根系节律运行，保留两组健康样本。",companion="qiqi",samples=true),
        event("ecology_3","生态","发亮的薄雾","荧光藓的孢子形成一层柔和薄雾。无需穿越，也能从外缘收集观察资料。","停在外缘记录","薄雾的生长规律得到记录。","沿低密度区域取样","带回可用于照明养护的藓体。","样本舱保存孢子层","孢子层保持稳定，可在基地形成新的低亮度照明。",module="sample_bay",samples=true),
        event("ecology_4","生态","星纹花的来信","信上写着：我们想再看一次花开。这里保存的花种来自六个避难站。","把信和花种一起带回","来信被放在花园入口，花种准备播种。","先记录每包种子的来源","每株未来的花都能追溯到原来的避难站。","请栖栖唤醒休眠花种","栖栖找到合适的光照组合，花种在返航前萌出新芽。",companion="qiqi",samples=true),
        event("transport_1","运输","相互缠绕的货箱","两只货箱的系索缠在一起，箱体都保持完整。","逐条解开系索","货箱分开后逐一固定。","连同系索整体拖带","两箱货物作为一组安全回收。","牵引组件分离运输","双点牵引让货箱各自稳定，额外回收整套货架。",module="tractor"),
        event("transport_2","运输","反向漂移的补给架","补给架缓缓向远离码头的方向漂移，仍有足够时间处理。","固定在近端系泊点","补给架停在安全处，等待后续接驳。","用手动绞盘缓慢收回","补给架回到航路边缘。","姿态稳定器同步伴飞","飞船与补给架保持相对静止，全部物资平稳回收。",module="stabilizer"),
        event("transport_3","运输","守夜人的港湾","旧港的自动机始终留着一盏灯，却找不到仍在使用的补给清单。","建立新的补给登记","港口开始接收来自星芽基地的委托。","先修好公共系泊位","每艘后来抵达的船都有可用的停泊索。","请铆钉恢复装卸机","铆钉修好整组装卸设备，港湾重新具备补给能力。",companion="maoding"),
        event("transport_4","运输","写着轻放的箱子","箱子里是精细的导航镜片。手动慢速运输即可保证安全。","加装柔软衬垫","镜片在衬垫中平稳保存。","重新分配舱内重心","箱体固定后航行更加稳定。","开启防护罩缓冲","防护罩隔离微小碎片，连原包装上的署名都完整保留。",module="shield"),
        event("crew_1","船员互动","芽芽的归航灯","芽芽问：第一盏修好的灯，应该照向哪里？","照向基地","芽芽把灯转向停泊位：这样回来时就能看见。","照向尚未探索的航路","芽芽留下另一盏小灯守着基地。","扫描灯光覆盖范围","你们共同标注了两条方向，出发与归来都能找到光。",module="scanner"),
        event("crew_2","船员互动","每一度电的分工","天线与生命维持系统都在等待供电。伙伴提出分阶段接通，让任何一边都不被遗忘。","先维持生命回路，再接通天线","生命回路稳定后，备用电容支持天线重新启动。","轮换维护并记录每次切换","逐段切换顺利完成，中继保存了可复用的操作表。","铆钉架设临时并联回路","铆钉让两组设备同时稳定工作，留下新的改装能力。",companion="maoding"),
        event("crew_3","船员互动","无人接听的频率","频道里是一段断续问候：如果有人听见，请告诉花园，孩子们很想念它。","保存问候等待归航转交","问候被完整保存在导航档案。","把回复留在原频道","你告诉远方，花园会重新开放。","译码被噪声遮住的姓名","所有发信人的名字得到保存，星芽基地准备给他们逐一回复。",module="decoder"),
        event("crew_4","船员互动","我们看见了","接力频道接连响起回应。芽芽守着引航灯，铆钉校正设备，最后一段线路还在等待确认。","沿日志逐站确认","每座避难站都收到清晰的归航方向。","让船队按顺序互相转发","船队形成新的接力网，所有船只共享路线。","栖栖确认生命维持回声","栖栖听出每座站点稳定的生态节律：这次大家都能安心回家。",companion="qiqi",samples=true),
    )
    fun event(id: String) = events.firstOrNull { it.id == id }
}
