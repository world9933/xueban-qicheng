package com.example.studyrpg.expedition.core

object V5Content {
    val starChartRules = StarChartRules()
    const val CRYSTAL_SECONDS = 1500L
    val buildings = listOf(
        BuildingDefinition("base_lights", "基地第一盏灯", 8, 0, V5Cost(), V5Cost(), "照亮入口，留下首次救援成果"),
        BuildingDefinition("workshop", "工坊", 300, 1800, V5Cost(Materials(2, 1)), V5Cost(Materials(3, 2), plants = mapOf("glow" to 1)), "初建可制作装备；二级出发货仓增加1格"),
        BuildingDefinition("greenhouse", "温室", 600, 3600, V5Cost(Materials(1, 1), plants = mapOf("glow" to 1)), V5Cost(Materials(wire = 2, lens = 1), plants = mapOf("echo" to 1)), "一级开放第二培育位；二级开放第三培育位"),
        BuildingDefinition("warp", "跃迁台", 900, 0, V5Cost(Materials(2, 2, 1), 2), V5Cost(), "永久开启后两个主线区域与盒锁支线的导航"),
        BuildingDefinition("signal", "信号设施", 0, 5400, V5Cost(), V5Cost(Materials(lens = 2), 1, mapOf("echo" to 1)), "初级保存测量成果；二级远距扫描范围增加1格"),
        BuildingDefinition("companions", "伙伴生活区", 0, 7200, V5Cost(), V5Cost(Materials(1, 1), 1, mapOf("pigment" to 1)), "初级支持同行培养；二级阶段培养少用1份植物食材，最低1份")
    )
    val companions = listOf(
        CompanionDefinition("yaya", "芽芽", "glow", "机器人伙伴；60/180/360分钟同行后培养，逐步改变配件、动作并开放现场线索辅助"),
        CompanionDefinition("maintenance", "维护机器人", "glow", "照料温室，进阶后可协助检查环境与运输路线"),
        CompanionDefinition("lingling", "零零", "glow", "维修站信号中发现的小型侦察机器人；最高阶段扩展远距扫描范围"),
        CompanionDefinition("lanlan", "澜澜", "echo", "折光温室中的生态伙伴；最高阶段提供一次现场范围辅助")
    )
    val tools = listOf(V5ToolDefinition("long_scanner", "远距扫描器", "在3格内直接测量信号点，仍需玩家判断与定位，不自动完成目标"),
        V5ToolDefinition("cargo_train", "双节牵引架", "将相邻两只货箱连接成拖车列，移动时依次跟随；可分开卸载"))
    val sideQuests = listOf(
        SideQuestDefinition("lost_scout", "维修站里的微弱应答", 1, 1, 'h', "恢复动力后，带着工具台电源或应急旁路去h校准求救机器人", "伙伴零零、1份工程补给"),
        SideQuestDefinition("river_blueprint", "河床里的扫描图纸", 2, 2, 'D', "改变水闸并试用履带，再照亮D取出封存蓝图", "远距扫描器、1份工程补给"),
        SideQuestDefinition("glass_garden", "折光温室的呼吸", 4, 5, 'h', "在专属温室排水、恢复照明，修复生态舱后救出伙伴", "伙伴澜澜、生态记录、1份工程补给", true),
        SideQuestDefinition("cargo_beacon", "坠星货港的双节试运", 6, 6, 'h', "使用现场临时双节架，实际把两只货箱送到H周围，再到G修复货港", "永久双节牵引架、货港记录、1份工程补给", true)
    )
    val landings = listOf(
        MapDefinition(5, "折光温室", listOf("#########", "#S.vw..A#", "#.#w#.#.#", "#B.p..G.#", "#.#.M.#.#", "#C...h..#", "#########"),
            "生态舱", "GLASS_GARDEN", "排水恢复通道，给生态照明供电，确认泥地可安全通过，再修复生态舱。", "温室重新呼吸，澜澜从生态舱旁醒来。",
            mapOf("A" to SiteLoot(Materials(alloy = 1)), "B" to SiteLoot(Materials(wire = 1)), "C" to SiteLoot(Materials(lens = 1))), "A", listOf(1,2,3)),
        MapDefinition(6, "坠星货港", listOf("#########", "#S...p..#", "#..XY...#", "#.......#", "#..H.G..#", "#...h...#", "#########"),
            "货港接收台", "CARGO_PORT", "现场借用双节牵引架：先连第一只货箱，再接第二只，实际将两箱停到H本格或邻格，最后修复G。", "双节运输试验成功，货港恢复接收。",
            emptyMap(), "A", listOf(1,2,3))
    )
    fun landing(id: Int) = if (id in 1..4) V4Content.region(id) else landings.single { it.id == id }
    fun plantUses(itemId: String): List<String> = when (itemId) {
        "glow", "glow_moss" -> listOf("探索照明", "温室初建", "工坊升级", "机器人阶段培养")
        "echo", "echo_fern" -> listOf("探索范围提示", "温室与信号设施升级", "澜澜阶段培养")
        "pigment", "star_flower" -> listOf("永久外观", "伙伴阶段培养", "伙伴生活区升级")
        else -> emptyList()
    }
}
