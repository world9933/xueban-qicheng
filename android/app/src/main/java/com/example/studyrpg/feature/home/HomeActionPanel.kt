package com.example.studyrpg.feature.home

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.studyrpg.app.*
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.database.TaskDraftEntity
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable fun HomeActionPanel(controller: AppController, panel: String, onDismiss: () -> Unit) {
    val s = controller.state; val w = s.world; val content = s.content ?: return
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var layoutClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    ModalBottomSheet(onDismissRequest = { if (panel == "layout") layoutClose?.invoke() ?: onDismiss() else onDismiss() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(mapOf("build" to "建造明天的家园", "plant" to "慢慢生长的植物", "craft" to "小小工坊", "layout" to "把家布置成喜欢的样子", "partner" to "你好，${w.partnerName}")[panel].orEmpty(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("星砂 ${w.stardust} · 生态材料 ${w.materials} · 累计 ${formatDuration(w.totalEffectiveSeconds)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (panel) {
                "build" -> content.catalog.buildings.filter { it.durationSeconds > 0 }.forEach { target ->
                    val level = w.buildings[target.buildingId] ?: 0
                    val prerequisite = target.prerequisite?.let { id -> content.catalog.buildings.firstOrNull { it.id == id } }
                    val prereqMet = prerequisite == null || (w.buildings[prerequisite.buildingId] ?: 0) >= prerequisite.level
                    val available = level == target.level - 1 && prereqMet && w.totalEffectiveSeconds >= target.requiredSeconds
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Row { ArtThumbnail(controller, "building.${target.buildingId}.level$level", Modifier.size(88.dp)); Icon(Icons.Outlined.ArrowForward, null, Modifier.padding(top = 32.dp)); ArtThumbnail(controller, "building.${target.buildingId}.level${target.level}", Modifier.size(88.dp)) }
                            Text(target.name, style = MaterialTheme.typography.titleMedium)
                            Text("${target.stardust} 星砂 · ${target.materials} 材料 · 启动后学习 ${formatDuration(target.durationSeconds)}")
                            if (w.totalEffectiveSeconds < target.requiredSeconds) Text("还需累计 ${formatDuration(target.requiredSeconds - w.totalEffectiveSeconds)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!prereqMet) Text("先建成${prerequisite?.name}")
                            if (w.stardust < target.stardust || w.materials < target.materials) Text("还差 ${(target.stardust - w.stardust).coerceAtLeast(0)} 星砂、${(target.materials - w.materials).coerceAtLeast(0)} 材料", style = MaterialTheme.typography.bodySmall)
                            Button(onClick = { controller.queueCommand(WorldCommandKind.START_BUILD, target.id) }, enabled = available && w.build == null && !s.busy && w.stardust >= target.stardust && w.materials >= target.materials) { Text(if (level >= target.level) "已经建成" else if (w.build?.targetId == target.id) "正在建设" else if (w.build != null) "完成当前工程后可选择" else "确认开启建设") }
                        }
                    }
                }
                "plant" -> {
                    Text("所有植物自动收获并续种。更换品种在下一轮生效，无需定时回来。")
                    w.plants.forEachIndexed { index, plot ->
                        val current = content.catalog.plants.first { it.id == plot.plantId }
                        Text("种植位 ${index + 1} · ${current.name}", style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { plot.progressSeconds.toFloat() / current.cycleSeconds }, modifier = Modifier.fillMaxWidth())
                        Text("本轮还需 ${formatDuration(current.cycleSeconds - plot.progressSeconds)}${plot.nextPlantId?.let { id -> " · 下轮：${content.catalog.plants.first { it.id == id }.name}" } ?: ""}", style = MaterialTheme.typography.bodySmall)
                        content.catalog.plants.forEach { plant ->
                            ListItem(headlineContent = { Text(plant.name) }, supportingContent = { Text("${plant.cycleSeconds / 60} 分钟 / ${plant.materials} 材料" + if (w.totalEffectiveSeconds < plant.requiredSeconds) " · 累计 ${plant.requiredSeconds / 60} 分钟解锁" else "") }, leadingContent = { ArtThumbnail(controller, "plant.${plant.id}.stage3", Modifier.size(54.dp)) }, trailingContent = { TextButton(onClick = { controller.queueCommand(WorldCommandKind.SET_NEXT_PLANT, plant.id, plot.plotId) }, enabled = !s.busy && w.totalEffectiveSeconds >= plant.requiredSeconds) { Text(if ((plot.nextPlantId ?: plot.plantId) == plant.id) "已选" else "下轮种植") } })
                        }
                    }
                }
                "craft" -> {
                    Text("固定目录 · 外观装饰不提高学习收入。制作只推进一个槽位，完成后自动入库。")
                    w.craft?.let { project -> val def = content.catalog.items.first { it.id == project.targetId }; Text("正在制作${def.name}，还需 ${formatDuration(def.durationSeconds - project.progressSeconds)}", color = MaterialTheme.colorScheme.secondary) }
                    content.catalog.items.forEach { item ->
                        val owned = w.inventory.count { it.itemId == item.id }
                        val placed = w.placements.count { p -> w.inventory.any { it.instanceId == p.instanceId && it.itemId == item.id } }
                        val prerequisite = item.prerequisite?.let { id -> content.catalog.buildings.firstOrNull { it.id == id } }
                        val enabled = prerequisite == null || (w.buildings[prerequisite.buildingId] ?: 0) >= prerequisite.level
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp)) {
                                ArtThumbnail(controller, if (item.outfit) "partner.${item.id}" else "decor.${item.id}")
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(item.name, fontWeight = FontWeight.SemiBold)
                                    Text("拥有 $owned · 摆放 $placed", style = MaterialTheme.typography.bodySmall)
                                    when (item.acquisition) {
                                        "BUY", "CRAFT" -> {
                                            Text("${item.stardust} 星砂${if (item.materials > 0) " + ${item.materials} 材料" else ""}${if (item.durationSeconds > 0) " · 学习${item.durationSeconds / 60}分钟" else ""}", style = MaterialTheme.typography.bodySmall)
                                            if (!enabled) Text("需要${prerequisite?.name}", style = MaterialTheme.typography.bodySmall)
                                            Button(onClick = { controller.queueCommand(if (item.acquisition == "BUY") WorldCommandKind.BUY_DECOR else WorldCommandKind.START_CRAFT, item.id) }, enabled = enabled && !s.busy && (item.acquisition != "CRAFT" || w.craft == null) && w.stardust >= item.stardust && w.materials >= item.materials) { Text(if (item.acquisition == "BUY") "购买装饰" else "开始制作") }
                                        }
                                        else -> Text(if (owned > 0) "已解锁" else if (item.acquisition == "FIRST_CRAFT") "首次完成制作后解锁" else "累计学习 ${item.requiredSeconds / 60} 分钟解锁", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
                "layout" -> LayoutEditor(controller, onDismiss) { layoutClose = it }
                "partner" -> {
                    var name by rememberSaveable { mutableStateOf(w.partnerName) }
                    ArtThumbnail(controller, w.partnerOutfit?.let { "partner.$it" } ?: "partner.idle.0", Modifier.size(110.dp))
                    val stages = listOf("初遇", "熟悉", "默契", "同行")
                    Text("${stages[w.partnerStage.coerceIn(0, 3)]} · 我们一起投入了 ${formatDuration(w.totalEffectiveSeconds)}")
                    content.rules.partnerStageSeconds.getOrNull(w.partnerStage + 1)?.let { Text("下一阶段还需 ${formatDuration((it - w.totalEffectiveSeconds).coerceAtLeast(0))}") }
                    OutlinedTextField(name, { name = it }, label = { Text("伙伴名字") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Button(onClick = { controller.queueCommand(WorldCommandKind.RENAME_PARTNER, partnerName = name) }, enabled = !s.busy && name.isNotBlank()) { Text("确认名字") }
                    TextButton(onClick = { controller.queueCommand(WorldCommandKind.EQUIP_PARTNER, targetId = null) }) { Text("原本的样子") }
                    content.catalog.items.filter { it.outfit }.forEach { outfit ->
                        val owned = w.inventory.any { it.itemId == outfit.id }
                        ListItem(headlineContent = { Text(outfit.name) }, leadingContent = { ArtThumbnail(controller, "partner.${outfit.id}", Modifier.size(58.dp)) }, trailingContent = { TextButton(onClick = { controller.queueCommand(WorldCommandKind.EQUIP_PARTNER, outfit.id) }, enabled = owned && !s.busy) { Text(if (w.partnerOutfit == outfit.id) "已穿戴" else if (owned) "穿戴" else "未解锁") } })
                    }
                    Text("点击与换装只改变陪伴表现，不产生资源。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun LayoutEditor(controller: AppController, onDismiss: () -> Unit, registerClose: ((() -> Unit) -> Unit)) {
    val w = controller.state.world; val content = controller.state.content ?: return
    val draftKey = "layout:${w.worldId}:${w.worldEpoch}"
    var draftJson by rememberSaveable(draftKey) { mutableStateOf(GameContentJson.encodeToString(w.placements)) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var rotation by rememberSaveable { mutableIntStateOf(0) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var loaded by remember(draftKey) { mutableStateOf(false) }
    var exitPrompt by remember { mutableStateOf(false) }
    var restored by remember { mutableStateOf(false) }
    val pendingSave = remember { arrayOfNulls<Job>(1) }
    val placements = remember(draftJson) { GameContentJson.decodeFromString<List<Placement>>(draftJson) }
    val items = w.inventory.filter { item -> content.catalog.items.any { it.id == item.itemId && !it.outfit } }
    suspend fun persist() = controller.tasks.saveDraft(TaskDraftEntity(draftKey, originalRevision = w.revision, payload = GameContentJson.encodeToString(LayoutDraft(placements)), updatedAt = System.currentTimeMillis()))
    LaunchedEffect(draftKey) {
        controller.db.dao().drafts().firstOrNull { it.id == draftKey }?.let { row ->
            runCatching { GameContentJson.decodeFromString<LayoutDraft>(row.payload) }.onSuccess { draft ->
                draftJson = GameContentJson.encodeToString(draft.placements); restored = true
            }.onFailure { error = "旧布局草稿无法读取，已保留原记录。" }
        }
        loaded = true
    }
    LaunchedEffect(draftKey, draftJson, loaded) {
        pendingSave[0] = currentCoroutineContext().job
        if (loaded) { delay(200); try { persist() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = "布局草稿尚未保存：${e.message}" } }
    }
    val closeHandler by rememberUpdatedState<() -> Unit> { if (placements != w.placements) exitPrompt = true else onDismiss() }
    DisposableEffect(Unit) { registerClose { closeHandler() }; onDispose { } }
    if (!loaded) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    if (exitPrompt) AlertDialog(onDismissRequest = { exitPrompt = false }, title = { Text("保留这次布置？") }, text = { Text("草稿不会改变设备已确认的家园。下次打开布置面板可继续编辑。") }, confirmButton = { TextButton(onClick = { controller.action { pendingSave[0]?.cancelAndJoin(); persist(); exitPrompt = false; onDismiss() } }) { Text("保留草稿并返回") } }, dismissButton = { TextButton(onClick = { controller.action { pendingSave[0]?.cancelAndJoin(); controller.tasks.clearDraft(draftKey); exitPrompt = false; onDismiss() } }) { Text("放弃修改") } })
    fun place(x: Int, y: Int) {
        val id = selected ?: return
        val next = placements.filterNot { it.instanceId == id } + Placement(id, x, y, rotation)
        val cells = mutableSetOf<Pair<Int, Int>>()
        val valid = next.all { p ->
            val inventory = items.firstOrNull { it.instanceId == p.instanceId } ?: return@all false
            val item = content.catalog.items.first { it.id == inventory.itemId }
            val width = if (p.rotation % 180 == 0) item.width else item.height
            val height = if (p.rotation % 180 == 0) item.height else item.width
            p.gridX >= 0 && p.gridY >= 0 && p.gridX + width <= 10 && p.gridY + height <= 3 && (0 until width).all { dx -> (0 until height).all { dy -> cells.add((p.gridX + dx) to (p.gridY + dy)) } }
        }
        if (valid) { draftJson = GameContentJson.encodeToString(next); error = null } else error = "物品需要完整放在网格内，且不能重叠。"
    }
    Text("点选物品，再点目标格子。已摆放物品也可拖动；左右滑动查看完整网格。")
    if (restored) Text("已恢复上次布局草稿，请核对后提交。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
    HomeScene(w.copy(placements = placements), content, controller.state.art, true, Modifier.fillMaxWidth().aspectRatio(800f / 480f))
    if (items.isEmpty()) EmptyPanel("还没有可摆放物品", "累计学习 5 分钟会获得启程纪念灯，也可以在工坊选择装饰。")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items.forEach { item -> FilterChip(selected == item.instanceId, onClick = { selected = item.instanceId; rotation = placements.firstOrNull { it.instanceId == item.instanceId }?.rotation ?: 0 }, label = { Text(content.catalog.items.first { it.id == item.itemId }.name + if (placements.any { it.instanceId == item.instanceId }) " · 已摆放" else "") }) } }
    var dragX by remember { mutableFloatStateOf(0f) }; var dragY by remember { mutableFloatStateOf(0f) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Column(Modifier.pointerInput(selected, draftJson, rotation) {
            val cell = 54.dp.toPx()
            detectDragGestures(onDragStart = { p -> dragX = p.x; dragY = p.y; placements.firstOrNull { placement ->
                val definition = items.firstOrNull { it.instanceId == placement.instanceId }?.let { item -> content.catalog.items.firstOrNull { it.id == item.itemId } }
                val width = if (placement.rotation % 180 == 0) definition?.width ?: 1 else definition?.height ?: 1
                val height = if (placement.rotation % 180 == 0) definition?.height ?: 1 else definition?.width ?: 1
                (p.x / cell).toInt() in placement.gridX until placement.gridX + width && (p.y / cell).toInt() in placement.gridY until placement.gridY + height
            }?.let { selected = it.instanceId; rotation = it.rotation } }, onDragEnd = { place((dragX / cell).toInt(), (dragY / cell).toInt()) }) { change, amount -> change.consume(); dragX += amount.x; dragY += amount.y }
        }) {
            repeat(3) { y -> Row { repeat(10) { x ->
                val item = placements.firstOrNull { it.gridX == x && it.gridY == y }
                val placedName = item?.let { placement -> items.firstOrNull { it.instanceId == placement.instanceId } }?.let { inventory -> content.catalog.items.firstOrNull { it.id == inventory.itemId }?.name }
                OutlinedButton(onClick = { place(x, y) }, modifier = Modifier.size(54.dp).padding(2.dp).semantics { contentDescription = "第${x + 1}列，第${y + 1}行，${placedName ?: "空格"}" }, contentPadding = PaddingValues(0.dp)) {
                    if (item != null) items.firstOrNull { it.instanceId == item.instanceId }?.let { inventory -> ArtThumbnail(controller, "decor.${inventory.itemId}", Modifier.size(42.dp)) }
                    else Text("${x + 1},${y + 1}", style = MaterialTheme.typography.labelSmall)
                }
            } } }
        }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { rotation = (rotation + 90) % 360 }, enabled = selected != null) { Text("旋转 $rotation°") }
        OutlinedButton(onClick = { draftJson = GameContentJson.encodeToString(placements.filterNot { it.instanceId == selected }) }, enabled = selected != null) { Text("收回库存") }
    }
    Button(onClick = { controller.queueCommand(WorldCommandKind.APPLY_LAYOUT, placements = placements) }, enabled = !controller.state.busy) { Text("提交完整布置，等待设备确认") }
    TextButton(onClick = { if (placements != w.placements) exitPrompt = true else onDismiss() }) { Text("返回") }
}
@Serializable private data class LayoutDraft(val placements: List<Placement>)
private val GameContentJson = com.example.studyrpg.core.game.GameContent.json
