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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.studyrpg.expedition.core.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import kotlin.math.*

private val V6Sky = Color(0xFF080F24)
private val V6Starlight = Color(0xFF8CE2EC)
private val V6PlanetPalette = listOf(0xFF89C7D4, 0xFFBD9277, 0xFF8CC6AB, 0xFF9DADDE, 0xFFDCB788, 0xFFBBC7AF, 0xFFB69BD5, 0xFF77B0CF).map { Color(it) }

/** A chart visit begins at the most recent earned system; live credits never steal navigation. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable fun V6StarChartPage(
    universe: V6UniverseState,
    lowMotion: Boolean,
    onDevice: () -> Unit,
    onUpgrade: () -> Unit
) {
    val current = remember(universe.surveyUnits, universe.seed) { V6ChartNavigation.current(universe) }
    val systems = remember(universe.surveyUnits, universe.seed) { V6ChartNavigation.appeared(universe) }
    var navigation by remember(universe.seed, universe.generatorVersion) {
        mutableStateOf<V6ChartView>(V6ChartView.System(current.address.copy(planet = 0)))
    }
    val overview = navigation is V6ChartView.Overview
    val parent = when (val nav = navigation) {
        is V6ChartView.System -> V6Universe.system(universe, nav.address.galaxy, nav.address.sector, nav.address.system)
        is V6ChartView.Overview -> systems.firstOrNull { it.body.id == nav.anchorId }?.body ?: current
    }
    val bodies = remember(overview, parent.id, systems, universe.seed) {
        if (overview) systems.map { it.body } else V6Universe.children(universe, parent)
    }
    var selected by remember { mutableStateOf<V6CelestialBody?>(null) }
    var chooserOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var directoryOpen by remember { mutableStateOf(false) }
    var upgradeOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var taskFilter by remember { mutableStateOf<String?>(null) }
    var dateFilter by remember { mutableStateOf<String?>(null) }
    var dateText by remember { mutableStateOf("") }
    var recentOpen by remember { mutableStateOf(false) }
    var localLowMotion by rememberSaveable { mutableStateOf(false) }
    var cameraReset by remember { mutableIntStateOf(0) }
    val filtered = taskFilter != null || dateFilter != null
    val matches = remember(bodies, universe.surveyUnits, taskFilter, dateFilter) {
        if (!filtered) emptySet() else bodies.filter { V6Universe.sources(universe, it, taskFilter, dateFilter).isNotEmpty() }.map { it.id }.toSet()
    }
    val upgrade = V6Universe.nextUpgrade(universe)
    val animationLow = lowMotion || localLowMotion
    fun enter(body: V6CelestialBody) {
        navigation = V6ChartView.System(body.address.copy(planet = 0))
        selected = null; chooserOpen = false; directoryOpen = false; cameraReset++
    }
    fun openBody(body: V6CelestialBody) {
        if (body.kind == V6BodyKind.SYSTEM) enter(body) else { directoryOpen = false; selected = body }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("V6StarChartPage"), contentPadding = PaddingValues(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("星图", Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { moreOpen = true }, modifier = Modifier.testTag("V6ChartMore")) { Text("更多") }
                }
                Text("累计投入 ${v6Duration(universe.totalRealSeconds.toDouble())}", color = V4Muted, style = MaterialTheme.typography.bodySmall)
                if (filtered) TextButton(onClick = { filterOpen = true }) { Text("来源筛选已启用") }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (overview) "群星总览" else parent.name, Modifier.weight(1f).padding(start = 8.dp).testTag("V6ChartRegion"), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { chooserOpen = true }, modifier = Modifier.testTag("V6ChartSwitch")) { Text("切换") }
                    IconButton(onClick = { enter(current) }, modifier = Modifier.testTag("V6ChartLocate")) { Icon(Icons.Outlined.MyLocation, "定位当前学习区域", tint = V6Starlight) }
                }
                V6UniverseCanvas(universe, parent, bodies, if (overview) 1 else 0, animationLow, matches.takeIf { filtered },
                    onBody = ::openBody, resetToken = cameraReset,
                    overviewSystems = if (overview) systems else emptyList())
            }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text("下一颗行星", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Text("${(universe.planetProgress * 100).toInt()}%", color = V6Starlight)
                }
                LinearProgressIndicator(progress = { universe.planetProgress }, Modifier.fillMaxWidth(), color = V6Starlight)
                Button(onClick = onDevice, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("V6ChartOpenVoyage")) { Text("开始专注") }
            }
        }
    }
    if (chooserOpen) V6ChartSheet(onDismissRequest = { chooserOpen = false }) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("切换区域", style = MaterialTheme.typography.headlineSmall) }
            item {
                OutlinedCard(onClick = { navigation = V6ChartView.Overview(current.id); chooserOpen = false; cameraReset++ }, modifier = Modifier.fillMaxWidth().testTag("V6ChooseOverview")) {
                    Column(Modifier.padding(16.dp)) { Text("群星总览"); if (overview) Text("正在查看", color = V6Starlight) }
                }
            }
            items(systems, key = { it.body.id }) { entry ->
                val body = entry.body
                OutlinedCard(onClick = { enter(body) }, modifier = Modifier.fillMaxWidth().testTag("V6Choose-${body.id}")) {
                    Column(Modifier.padding(16.dp)) {
                        Text(body.name)
                        val marks = listOfNotNull(if (!overview && body.id == parent.id) "正在查看" else null, if (body.id == current.id) "当前学习区域" else null)
                        if (marks.isNotEmpty()) Text(marks.joinToString(" · "), color = V6Starlight, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    if (moreOpen) V6ChartSheet(onDismissRequest = { moreOpen = false }) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("星图工具", style = MaterialTheme.typography.headlineSmall) }
            item { TextButton(onClick = { moreOpen = false; directoryOpen = true }, modifier = Modifier.fillMaxWidth().testTag("V6ChartDirectory")) { Text("天体目录") } }
            item { TextButton(onClick = { moreOpen = false; filterOpen = true }, modifier = Modifier.fillMaxWidth().testTag("V6ChartFilter")) { Text("来源筛选") } }
            item { TextButton(onClick = { moreOpen = false; recentOpen = true }, modifier = Modifier.fillMaxWidth()) { Text("最近成果") } }
            item { TextButton(onClick = { moreOpen = false; upgradeOpen = true }, modifier = Modifier.fillMaxWidth()) { Text("测绘阵列") } }
            item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("低动态", Modifier.weight(1f))
                Switch(checked = animationLow, onCheckedChange = { localLowMotion = it }, enabled = !lowMotion, modifier = Modifier.testTag("V6LowMotion"))
            } }
        }
    }
    if (directoryOpen) V6ChartSheet(onDismissRequest = { directoryOpen = false }) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("天体目录", style = MaterialTheme.typography.headlineSmall) }
            items(bodies, key = { it.id }) { body ->
                OutlinedCard(onClick = { openBody(body) }, modifier = Modifier.fillMaxWidth().testTag("V6Body-${body.id}")) {
                    Column(Modifier.padding(14.dp)) {
                        Text(body.name)
                        Text(if (body.isMapped(universe)) "已测绘" else if (body.progress(universe) > 0) "正在显现" else "尚未显现", color = V4Muted)
                    }
                }
            }
        }
    }
    if (upgradeOpen) V6ChartSheet(onDismissRequest = { upgradeOpen = false }) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("测绘阵列 · ${universe.arrayLevel + 1} 级", fontWeight = FontWeight.Bold)
                Text("测绘效率 ${universe.multiplier}× · 真实专注时长始终按实际记录", color = V6Starlight, style = MaterialTheme.typography.bodySmall)
                universe.construction?.let { job ->
                    Text("阵列施工中 · 完成后 ${V6Universe.multiplierNumerator(job.targetLevel) / 2.0}×", color = V4Muted)
                    Text("完成时间 ${Instant.ofEpochMilli(job.completesAtMillis).atZone(ZoneId.of(universe.timeZoneId)).toLocalDateTime().toString().replace('T', ' ')}", style = MaterialTheme.typography.bodySmall, color = V4Muted)
                }
                if (upgrade != null) {
                    Text("下一阶段 ${upgrade.multiplier}× · 需要累计 ${upgrade.requiredRealSeconds / 3600} 小时真实专注", style = MaterialTheme.typography.bodySmall, color = V4Muted)
                    Text("${upgrade.energyCost} 航能 · 施工 ${upgrade.durationMillis / 60000} 分钟 · 完工只提升后续投入", style = MaterialTheme.typography.bodySmall, color = V4Muted)
                    OutlinedButton(onClick = onUpgrade, enabled = universe.totalRealSeconds >= upgrade.requiredRealSeconds,
                        modifier = Modifier.fillMaxWidth().testTag("V6SurveyUpgrade")) { Text(if (universe.totalRealSeconds >= upgrade.requiredRealSeconds) "升级测绘阵列" else "继续积累真实专注") }
                }
            } }
        }
    }
    if (filterOpen) V6ChartSheet(onDismissRequest = { filterOpen = false }) {
        val taskSources = remember(universe.contributions) { universe.contributions.map { it.source }.distinctBy { it.taskId ?: "free" } }
        LazyColumn(Modifier.fillMaxHeight(.8f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("追溯每一份投入", style = MaterialTheme.typography.headlineSmall); Text("筛选突出相关天体，宇宙的轨道和位置保持不变。", color = V4Muted, style = MaterialTheme.typography.bodySmall) }
            item { OutlinedTextField(dateText, { dateText = it }, label = { Text("日期，例如 2026-09-13") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = dateFilter == dateText && dateText.isNotBlank(), onClick = { dateFilter = dateText.trim().takeIf { it.isNotBlank() } }, label = { Text("应用日期") })
                    FilterChip(selected = dateFilter == "unknown", onClick = { dateFilter = "unknown" }, label = { Text("历史日期未知") })
                    TextButton(onClick = { taskFilter = null; dateFilter = null; dateText = "" }) { Text("清除筛选") }
                }
            }
            item { Text("贡献任务", fontWeight = FontWeight.Bold) }
            items(taskSources, key = { it.taskId ?: "free" }) { source ->
                val key = source.taskId ?: "free"
                FilterChip(selected = taskFilter == key, onClick = { taskFilter = if (taskFilter == key) null else key }, label = { Text(source.taskTitle) }, modifier = Modifier.fillMaxWidth())
            }
            item { Button(onClick = { filterOpen = false }, modifier = Modifier.fillMaxWidth()) { Text("回到星图") }; Spacer(Modifier.height(25.dp)) }
        }
    }
    if (recentOpen) V6ChartSheet(onDismissRequest = { recentOpen = false }) {
        val recent = remember(universe.surveyUnits) { V6Universe.recent(universe) }
        LazyColumn(Modifier.fillMaxHeight(.78f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("最近成果", style = MaterialTheme.typography.headlineSmall) }
            items(recent, key = { it.id }) { body ->
                OutlinedCard(onClick = { recentOpen = false; selected = body }, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) { Text(body.name); Text("已测绘 · 点击查看形成来源", style = MaterialTheme.typography.bodySmall, color = V6Starlight) } }
            }
            if (universe.completedAsteroids > 0) item {
                TextButton(onClick = { recentOpen = false; selected = V6Universe.asteroid(universe, universe.completedAsteroids - 1) }) { Text("查看最近一颗航迹陨石") }
            }
            item { Text("每段专注都有自己的航迹", fontWeight = FontWeight.Bold) }
            items(universe.contributions.takeLast(24).reversed(), key = { it.id }) { contribution ->
                Column { Text(contribution.source.taskTitle); Text("${contribution.localDate ?: "历史日期未知"} · ${v6Duration(contribution.realSeconds.toDouble())} · ${contribution.multiplier}×${if (contribution.historical) " · 历史迁移" else ""}", style = MaterialTheme.typography.bodySmall, color = V4Muted) }
            }
            if (universe.contributions.isEmpty()) item { Text("开始第一段专注航行，航迹会从太阳旁显现。", color = V4Muted) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    selected?.let { body ->
        val shares = remember(body.id, universe.surveyUnits, taskFilter, dateFilter) { V6Universe.sources(universe, body, taskFilter, dateFilter) }
        val allShares = remember(body.id, universe.surveyUnits) { V6Universe.sources(universe, body) }
        val formation = allShares.lastOrNull()?.contribution?.localDate
        V6ChartSheet(onDismissRequest = { selected = null }) {
            LazyColumn(Modifier.fillMaxHeight(.86f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(body.name, style = MaterialTheme.typography.headlineSmall)
                    Text(if (body.isMapped(universe)) "已测绘 · ${formation ?: if (body.kind == V6BodyKind.STAR) "初始定位" else "历史形成日期未知"}" else "正在显现 · ${(body.progress(universe) * 100).toInt()}%", color = V6Starlight)
                }
                if (body.kind == V6BodyKind.PLANET) item {
                    V6UniverseCanvas(universe, body, listOf(body) + V6Universe.moons(universe, body), -1, animationLow, null, onBody = { selected = it })
                    Text("固定轨道 ${body.address.planet + 1} · ${if (body.hasRing) "拥有环带" else "无环带"} · ${V6Universe.moons(universe, body).size} 颗代表卫星", style = MaterialTheme.typography.bodySmall, color = V4Muted)
                }
                if (body.kind in listOf(V6BodyKind.SYSTEM)) item {
                    Button(onClick = { enter(body) }, modifier = Modifier.fillMaxWidth()) { Text("浏览${body.name}") }
                }
                item {
                    Text("这是专注形成的测绘成果。这里尚未配置可出航关卡；故事航线在基地选择。", style = MaterialTheme.typography.bodySmall, color = V4Muted)
                    Text("累计真实投入 ${v6Duration(allShares.sumOf { it.realSeconds })}", fontWeight = FontWeight.SemiBold)
                    Text("贡献任务与当时效率", fontWeight = FontWeight.Bold)
                }
                if (shares.isEmpty()) item { Text(if (filtered) "当前筛选没有与这颗天体重叠的贡献。" else "等待新的专注贡献。", color = V4Muted) }
                items(shares, key = { it.contribution.id }) { share ->
                    val c = share.contribution
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(c.source.taskTitle, fontWeight = FontWeight.Medium)
                        Text("${c.localDate ?: "历史日期未知"} · ${v6Duration(share.realSeconds)} · ${c.multiplier}×${if (c.historical) " · 历史迁移" else ""}", style = MaterialTheme.typography.bodySmall, color = V4Muted)
                        if (c.source.listName.isNotBlank() || c.source.taskPath.isNotBlank()) Text(listOf(c.source.listName, c.source.taskPath).filter { it.isNotBlank() }.joinToString(" / "), color = V4Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
                item { Text("天体身份 ${body.id}", color = V4Muted, style = MaterialTheme.typography.labelSmall); Spacer(Modifier.height(30.dp)) }
            }
        }
    }
}

@Composable private fun V6UniverseCanvas(
    state: V6UniverseState, parent: V6CelestialBody, bodies: List<V6CelestialBody>, view: Int,
    lowMotion: Boolean, highlighted: Set<String>?, onBody: (V6CelestialBody) -> Unit, resetToken: Int = 0,
    overviewSystems: List<V6ChartSystem> = emptyList()
) {
    var zoom by remember(parent.id, view, resetToken) { mutableFloatStateOf(1f) }
    var pan by remember(parent.id, view, resetToken) { mutableStateOf(Offset.Zero) }
    var time by remember { mutableFloatStateOf(0f) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    LaunchedEffect(lowMotion, lifecycle) {
        if (!lowMotion && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
            var previous = 0L
            while (true) {
                withFrameNanos { tick ->
                    if (previous != 0L) time = (time + ((tick - previous) / 1_000_000_000f).coerceAtMost(.1f)) % 3600f
                    previous = tick
                }
                delay(32)
            }
        }
    }
    val phase = if (lowMotion) 0f else time
    val localAsteroids = remember(parent.id, state.completedAsteroids, view) {
        if (view != 0) emptyList() else {
            val first = parent.firstPlanetIndex * 6
            val end = minOf(state.completedAsteroids, (parent.firstPlanetIndex + parent.planetCount) * 6)
            (first until end).map { V6Universe.asteroid(state, it) }
        }
    }
    val localTrails = remember(parent.id, state.surveyUnits, view) {
        if (view == 0) V6Universe.sources(state, parent).takeLast(30) else emptyList()
    }
    val overviewPositions = remember(overviewSystems) { overviewSystems.associate { it.body.id to V6ChartNavigation.position(it.ordinal) } }
    val anchor = overviewPositions[parent.id] ?: V6ChartPoint(0f, 0f)
    fun logicalPosition(body: V6CelestialBody): Offset {
        overviewPositions[body.id]?.let { return Offset(400f + it.x - anchor.x, 300f + it.y - anchor.y) }
        if (view == -1 && body.kind == V6BodyKind.PLANET) return Offset(400f, 300f)
        if (body.kind == V6BodyKind.STAR) return Offset(400f, 300f)
        val orbitTime = if (body.kind == V6BodyKind.ASTEROID) phase * .001f else if (view <= 0) phase * .007f / (body.orbitRadius + .25f) else 0f
        val angle = body.orbitAngle + orbitTime
        val radius = if (body.kind == V6BodyKind.ASTEROID) body.orbitRadius * 330f else if (view == -1) body.orbitRadius * 310f + 50 else body.orbitRadius * 340f
        return Offset(400f + cos(angle) * radius, 300f + sin(angle) * radius * .67f)
    }
    val hitPositions by rememberUpdatedState((bodies + localAsteroids).map { it to logicalPosition(it) })
    Canvas(Modifier.fillMaxWidth().height(if (view == -1) 260.dp else 340.dp).clip(RoundedCornerShape(22.dp)).clipToBounds()
        .background(V6Sky).testTag("V6UniverseCanvas")
        .semantics { contentDescription = "${if (view == 1) "群星总览" else parent.name}动态星图，支持双指缩放拖动，更多中的天体目录提供等效操作" }
        .pointerInput(parent.id, view) { detectTransformGestures { _, move, scale, _ -> zoom = (zoom * scale).coerceIn(if (view == 1) .25f else .65f, 3.5f); pan = if (view == 1) pan + move else Offset((pan.x + move.x).coerceIn(-size.width.toFloat(), size.width.toFloat()), (pan.y + move.y).coerceIn(-size.height.toFloat(), size.height.toFloat())) } }
        .pointerInput(parent.id, view, bodies, zoom, pan) {
            detectTapGestures { tap ->
                val scale = size.width / 800f
                val origin = Offset(size.width / 2f, size.height / 2f)
                val point = (tap - origin - pan) / (scale * zoom) + Offset(400f, 300f)
                hitPositions.minByOrNull { (it.second - point).getDistance() }?.takeIf { (it.second - point).getDistance() < if (view == -1) 90f else 44f }?.first?.let(onBody)
            }
        }) {
        val densityScale = size.width / 800f
        val center = Offset(size.width / 2, size.height / 2)
        drawRect(Brush.radialGradient(listOf(Color(0xFF193250), Color(0xFF0B162E), V6Sky), center = Offset(size.width * .38f, size.height * .35f), radius = size.width))
        repeat(110) { i ->
            val sx = ((i * 127 + 31) % 797) / 800f * size.width
            val sy = ((i * 193 + 17) % 593) / 600f * size.height
            drawCircle(Color.White.copy(alpha = .13f + (i % 5) * .055f), if (i % 9 == 0) 1.7f else .85f, Offset(sx, sy))
        }
        translate(center.x + pan.x, center.y + pan.y) {
            scale(densityScale * zoom, Offset.Zero) {
                translate(-400f, -300f) {
                    if (view <= 0) bodies.filter { it.kind != V6BodyKind.STAR && !(view == -1 && it.kind == V6BodyKind.PLANET) }.forEach { body ->
                        val radius = if (view == -1) body.orbitRadius * 310f + 50 else body.orbitRadius * 340f
                        drawOval(V6Starlight.copy(alpha = if (body.isMapped(state)) .21f else .07f), Offset(400 - radius, 300 - radius * .67f), Size(radius * 2, radius * 1.34f), style = Stroke(1.1f))
                    }
                    // Render a bounded local asteroid belt; all historic rocks remain queryable by ID.
                    if (view == 0) {
                        for (asteroid in localAsteroids) {
                            drawCircle(Color(0xFF9EABBA).copy(alpha = .5f), 1.7f + asteroid.size, logicalPosition(asteroid))
                        }
                        // Every contribution has a stable arc; only local, recent arcs are drawn together.
                        localTrails.forEachIndexed { i, share ->
                            val radius = 60f + i * 6.4f
                            drawArc(V6Starlight.copy(alpha = .12f), (share.contribution.startUnit % 360).toFloat(), 8f + minOf(share.realSeconds / 60, 28.0).toFloat(), false,
                                Offset(400 - radius, 300 - radius * .67f), Size(radius * 2, radius * 1.34f), style = Stroke(1.4f))
                        }
                    }
                    bodies.forEach { body ->
                        val point = logicalPosition(body)
                        val mapped = body.isMapped(state)
                        val progress = body.progress(state)
                        val alpha = if (highlighted != null && body.id !in highlighted) .18f else if (mapped) 1f else .2f + progress * .7f
                        val radius = when {
                            view == -1 && body.kind == V6BodyKind.PLANET -> 73f * body.size
                            body.kind == V6BodyKind.STAR -> 20f
                            body.kind == V6BodyKind.MOON -> 9f
                            body.kind == V6BodyKind.SYSTEM -> 12f + body.size * 4
                            else -> 9f + body.size * 6
                        }
                        val color = if (body.kind == V6BodyKind.STAR) Color(0xFFFFD492) else V6PlanetPalette[body.colorIndex]
                        if (mapped) drawCircle(Brush.radialGradient(listOf(color.copy(alpha = .25f * alpha), Color.Transparent), point, radius * 2.5f), radius * 2.5f, point)
                        if (body.hasRing) rotate(-25f, point) { drawOval(color.copy(alpha = .38f * alpha), point - Offset(radius * 1.8f, radius * .45f), Size(radius * 3.6f, radius * .9f), style = Stroke(if (view == -1) 8f else 3f)) }
                        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * .75f), Color(0xFF182438).copy(alpha = alpha)), point - Offset(radius * .35f, radius * .3f), radius * 1.8f), radius, point)
                        if (body.kind == V6BodyKind.PLANET && mapped) rotate(phase * .9f + body.orbitAngle * 20, point) {
                            drawArc(Color.White.copy(alpha = alpha * .17f), 130f, 180f, false, point - Offset(radius * .75f, radius * .38f), Size(radius * 1.5f, radius * .76f), style = Stroke(radius * .14f))
                        }
                        if (!mapped && progress > 0) drawArc(V6Starlight.copy(alpha = alpha), -90f, progress * 360, false, point - Offset(radius + 5, radius + 5), Size((radius + 5) * 2, (radius + 5) * 2), style = Stroke(2f))
                        if (view == 1) {
                            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                this.color = android.graphics.Color.rgb(220, 238, 240); textSize = 27f; textAlign = android.graphics.Paint.Align.CENTER
                            }
                            drawContext.canvas.nativeCanvas.drawText(body.name, point.x, point.y + radius + 34f, paint)
                        }
                        if (highlighted != null && body.id in highlighted) drawCircle(V6Starlight, radius + 8f, point, style = Stroke(2f))
                    }
                }
            }
        }
    }
}

private fun v6Duration(seconds: Double): String {
    val whole = seconds.toLong().coerceAtLeast(0)
    return when { whole >= 3600 -> "${whole / 3600} 小时 ${(whole % 3600) / 60} 分钟"; whole >= 60 -> "${whole / 60} 分钟 ${whole % 60} 秒"; else -> "${"%.1f".format(seconds.coerceAtLeast(0.0))} 秒" }
}

/** Window-bounded chart details also work in scaled preview hosts and enlarged fonts. */
@Composable private fun V6ChartSheet(onDismissRequest:()->Unit,content:@Composable ColumnScope.()->Unit) {
    Dialog(onDismissRequest=onDismissRequest,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.92f).padding(horizontal=12.dp).testTag("V6ChartSheet"),
            shape=RoundedCornerShape(20.dp),color=V4Background,contentColor=V4Text) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.End) {
                    TextButton(onClick=onDismissRequest,modifier=Modifier.heightIn(min=48.dp)) { Text("关闭") }
                }
                content()
            }
        }
    }
}
