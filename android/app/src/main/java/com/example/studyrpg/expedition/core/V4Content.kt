package com.example.studyrpg.expedition.core

/** Stable content IDs are shared by free exploration, save migration, rendering, and tests. */
object V4Content {
    const val REGION_SECONDS = 1200L
    const val COMMISSION_SECONDS = 600L
    val plants = listOf(
        PlantDefinition("glow_moss", "荧光藓", 1800, "glow", "一次辅助照明，照亮本次现场暗区"),
        PlantDefinition("echo_fern", "回声蕨", 1800, "echo", "一次范围提示，标出目标附近区域"),
        PlantDefinition("star_flower", "星纹花", 2700, "pigment", "获得永久外观所需的星纹染料")
    )
    val cosmetics = listOf(
        CosmeticDefinition("vehicle_teal", "青航号", "vehicle"), CosmeticDefinition("vehicle_amber", "日曜号", "vehicle", 1), CosmeticDefinition("vehicle_night", "星夜号", "vehicle", 2, "TOWER"),
        CosmeticDefinition("companion_scarf", "探险围巾", "companion"), CosmeticDefinition("companion_goggles", "维修护目镜", "companion", 1), CosmeticDefinition("companion_star", "星纹领结", "companion", 2, "ANTENNA"),
        CosmeticDefinition("base_lantern", "应急小灯", "base"), CosmeticDefinition("base_hologram", "航迹投影", "base", 1), CosmeticDefinition("base_beacon", "回声纪念碑", "base", 2, "TOWER")
    )
    val commissions = listOf(
        CommissionDefinition(CommissionType.TRANSPORT, "运输回收", "牵引货箱至卸货标记，窄道需要调整先后次序", "把备用货箱也送到卸货点", Materials(alloy = 2, wire = 1)),
        CommissionDefinition(CommissionType.POWER, "设施供电", "电源最多同时带动两个系统，先架桥再启动接收器", "恢复旁路照明", Materials(wire = 2, lens = 1)),
        CommissionDefinition(CommissionType.SIGNAL, "信号调查", "在两个不同测量点取样，交叉定位隐藏的接收器", "记录第三个测量点", Materials(alloy = 1, lens = 2))
    )

    private fun map(id: Int, name: String, rows: List<String>, story: String, milestone: String, completion: String,
        loot: Map<String, SiteLoot> = mapOf("A" to SiteLoot(Materials(alloy = 2)), "B" to SiteLoot(Materials(wire = 1)), "C" to SiteLoot(Materials(lens = 1)))) =
        MapDefinition(id, name, rows, when (milestone) { "YAYA" -> "芽芽"; "POWER" -> "动力与牵引模块"; "TRACKS" -> "防滑履带"; "ANTENNA" -> "定向天线"; "TOWER" -> "信号耦合器"; else -> "委托目标" }, milestone, story, completion, loot, "A", listOf(1, 2, 3))

    val prologue = map(0, "停电的星芽基地", listOf("#########", "#S.e#g.G#", "#.#.#.###", "#.p...h.#", "#.###.#.#", "#...f...#", "#########"),
        "芽芽被困在右上的隔离间。找应急手柄修好手动开关，或取备用电芯恢复供电；门打开后，把芽芽带回返航点。", "YAYA", "芽芽安全了！工坊外灯亮起，基地终于有了第一个伙伴。", emptyMap())

    val regions = listOf(
        map(1, "废弃维修站", listOf("#########", "#S.p#.hA#", "#.#l#.#.#", "#B#e.X#G#", "#.#.#g#.#", "#..C....#", "#########"),
            "维修台需要供电。升降台和闸门共用电源；也可以从南边找应急旁路。修好车后，牵引障碍打开近路。", "POWER",
            "动力与牵引模块安装完毕。工坊升降架恢复运转，新的牵引结构留在车身上。"),
        map(2, "风蚀河岸", listOf("#########", "#S.vw..A#", "#.#ww.#.#", "#B.Gw.h.#", "#.#.l.M.#", "#C.e#..D#", "#########"),
            "先找到西岸的履带组件。水闸可以排水或架起桥梁；试用履带通过泥地，救回被困的维护机器人。", "TRACKS",
            "维护机器人回到基地，开始照料修复后的温室。履带可以通过泥地，也能帮你返回旧区域。",
            mapOf("A" to SiteLoot(Materials(alloy = 2)), "B" to SiteLoot(Materials(wire = 2)), "C" to SiteLoot(Materials(lens = 1)), "D" to SiteLoot(Materials(lens = 1), "河岸植物标本"))),
        map(3, "雾林中继站", listOf("#########", "#S.n1p#A#", "#.#.#.#.#", "#B.M.rG.#", "#.#.#.#.#", "#C.2.f.D#", "#########"),
            "接收器藏在雾里。可装上天线、比较两处距离后在测量台定位；或给定向中继供电，按照台座线索校准方向。林间还藏着植物标本。", "ANTENNA",
            "中继恢复，基地展开新的区域投影。回声植物与调查记录可以在基地再次查看。",
            mapOf("A" to SiteLoot(Materials(alloy = 2)), "B" to SiteLoot(Materials(wire = 1)), "C" to SiteLoot(Materials(lens = 2)), "D" to SiteLoot(Materials(wire = 1), "雾林夜间调查"))),
        map(4, "沉默的信号塔", listOf("#########", "#S.p#1.A#", "#.#l#.#.#", "#B.X...G#", "#.#.#o#.#", "#C.2MehD#", "#########"),
            "接收器有两条供电路线：先过升降桥再锁定供电，或把X拖到压力板o、在备用闸e合闸。随后用履带、测量和塔灯供电点亮塔体。", "TOWER",
            "信号塔与基地灯网同时点亮。北方观测站回复：谢谢你们没有放弃。",
            mapOf("A" to SiteLoot(Materials(alloy = 2)), "B" to SiteLoot(Materials(wire = 1)), "C" to SiteLoot(Materials(lens = 1)),
                "D" to SiteLoot(Materials(lens = 1), "塔基维护图")))
    )
    fun region(id: Int) = regions.single { it.id == id }

    fun commission(type: CommissionType, variant: Int, regionId: Int): MapDefinition {
        require(variant in 0..2)
        val rows = when (type) {
            CommissionType.TRANSPORT -> listOf(
                listOf("#########", "#S..X..G#", "#.#.#.#.#", "#...#...#", "#.#.#.#.#", "#Y..H...#", "#########"),
                listOf("#########", "#S.#...G#", "#..#.#..#", "#X...#..#", "#.#.##..#", "#..Y..H.#", "#########"),
                listOf("#########", "#S..#..G#", "#.#.#.#.#", "#...X...#", "#.###.#.#", "#H..Y...#", "#########")
            )[variant]
            CommissionType.POWER -> listOf(
                listOf("#########", "#S.p.l.G#", "#.#.#.#.#", "#...#...#", "#.#.#.#.#", "#h......#", "#########"),
                listOf("#########", "#S.#...G#", "#..#.##.#", "#p.l....#", "#.###.#.#", "#..h....#", "#########"),
                listOf("#########", "#S...#h.#", "#.##.#..#", "#..p.l..#", "#.#.###.#", "#......G#", "#########")
            )[variant]
            CommissionType.SIGNAL -> listOf(
                listOf("#########", "#S.1#..G#", "#.#.#.#.#", "#...n...#", "#.#.#.#.#", "#2...3..#", "#########"),
                listOf("#########", "#S..#2.G#", "#.#.#.#.#", "#1..n...#", "#.###.#.#", "#...3...#", "#########"),
                listOf("#########", "#S..1...#", "#.###.#.#", "#3..n.#G#", "#.#.#.#.#", "#...2...#", "#########")
            )[variant]
        }
        val definition = commissions.single { it.type == type }
        return map(regionId, "${definition.name} · ${variant + 1}", rows, definition.constraint, "COMMISSION", "委托目标已完成，收取奖励后可以结束或完成可选目标。", emptyMap())
    }

    fun initialMechanism(map: MapDefinition) = MechanismState(crates = buildMap {
        map.rows.forEachIndexed { y, row -> row.forEachIndexed { x, c -> if (c in "XY") put(c.toString(), GridPoint(x, y)) } }
    })

    /** New markers replace ordinary floor only: existing V4 coordinates and cargo remain valid. */
    fun targetVisible(run: ExpeditionRun?): Boolean = when {
        run == null -> true
        run.kind == RunKind.COMMISSION && run.commissionType == CommissionType.SIGNAL -> run.mechanism.measurements.size >= 2 || "commission_main" in run.claimedSites
        run.kind == RunKind.FREE && run.expeditionId == 3 -> "target_located" in run.mechanism.flags || "goal_complete" in run.mechanism.flags || run.status == ExpeditionStatus.REPAIRED
        else -> true
    }

    fun signalCandidates(map: MapDefinition): List<GridPoint> = listOf(GridPoint(5, 2), map.find('G'), GridPoint(7, 4)).distinct()

    fun relayDirection(mechanism: MechanismState): Direction = Direction.entries.firstOrNull { "relay:${it.name}" in mechanism.flags } ?: Direction.NORTH

    fun bypassPowered(run: ExpeditionRun, map: MapDefinition): Boolean = "bypass_latched" in run.mechanism.flags &&
        map.rows.any { 'o' in it } && run.mechanism.crates["X"] == map.find('o')

    fun objectLabel(tile: Char, kind: RunKind? = null): String = if (kind == RunKind.PROLOGUE && tile in "Ghf") when (tile) { 'G' -> "被困的芽芽"; 'h' -> "应急手柄"; else -> "备用电芯" } else when (tile) {
        'S' -> "返航点"; 'G' -> "当前目标"; 'A', 'B', 'C', 'D' -> "物资箱 $tile"; 'p' -> "配电控制台"; 'e' -> "应急旁路";
        'v' -> "水闸"; 'n' -> "信号测量台"; '1', '2', '3' -> "测量点 $tile"; 'h' -> "伙伴与记录"; 'f' -> "回声植物";
        'X', 'Y' -> "可牵引货箱"; 'H' -> "备用卸货点"; 'l' -> "升降桥"; 'g' -> "隔离门"; 'w' -> "积水"; 'M' -> "泥地";
        'r' -> "定向中继"; 'o' -> "备用供电压力板"; else -> ""
    }
}
