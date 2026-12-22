package com.example.studyrpg.expedition.ui

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.studyrpg.expedition.core.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Read-only presentation of the simulated hardware. Every game input goes through [onInput].
 * The parent owns vertical scrolling. The viewport initially fits the available width, with its
 * three buttons immediately beneath it; the optional enlarged view can be scrolled horizontally.
 */
@Composable
fun ExpeditionHardwareScreen(
    snapshot: ExpeditionSnapshot,
    content: ExpeditionContent,
    onInput: (GameButton, ButtonPhase) -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
) {
    val presenter = remember(content) { ExpeditionReducer(content) }
    val options = presenter.menuOptions(snapshot)
    val map = presenter.currentMap(snapshot)
    val pulse = celebrationPulse(!reduceMotion && (snapshot.chapterSouvenir || snapshot.scene == ExpeditionScene.ENDING))
    val wiringReveal = committedWiringReveal(snapshot, content, presenter.currentWiring(snapshot), reduceMotion)
    val gameAvailable = snapshot.focusState in setOf(ExpeditionFocusState.IDLE, ExpeditionFocusState.REST)
    var enlarged by rememberSaveable { mutableStateOf(false) }
    val wallCollision = committedWallFeedback(snapshot)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("三键探索", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(if (snapshot.visit != null) "只读观光" else content.chapterName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { enlarged = !enlarged }, modifier = Modifier.testTag("ExpeditionZoom")) {
                Text(if (enlarged) "全景" else "放大")
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val canvasWidth = if (enlarged) (maxWidth * 1.4f).coerceAtLeast(600.dp) else maxWidth
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (enlarged) Text("左右滑动查看；点击“全景”恢复完整地图。", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).clip(RoundedCornerShape(18.dp))) {
                    Canvas(Modifier.width(canvasWidth).height(canvasWidth * .6f)
                        .testTag("ExpeditionHardwareCanvas")
                        .semantics { contentDescription = hardwareDescription(snapshot, content, map, options) }) {
                        scale(size.width / 800f, size.height / 480f, pivot = Offset.Zero) {
                            drawHardware(snapshot, content, presenter, options, map, pulse, gameAvailable, wiringReveal)
                        }
                    }
                    if (wallCollision != null && gameAvailable) Box(Modifier.matchParentSize()
                        .border(3.dp, Amber, RoundedCornerShape(18.dp))
                        .testTag("ExpeditionCollisionFeedback")
                        .semantics { contentDescription = "碰到障碍，原地停留" }) {
                        Surface(Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                            shape = RoundedCornerShape(8.dp), color = Color(0xFF3E3420), contentColor = Amber) {
                            Text("碰到障碍，原地停留", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        val keyLabels = if (gameAvailable) keyLabels(snapshot.scene, snapshot.tutorial.wiring != null) else listOf("切换设备选项", "设备确认 / 继续", "切换设备选项")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GameButton.entries.forEachIndexed { index, button ->
                HardwareKey(button, keyLabels[index], if (gameAvailable) content.longPressMillis else 2000L, true, onInput, Modifier.weight(1f))
            }
        }
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(if (gameAvailable) snapshot.message else focusBlockingText(snapshot.focusState),
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("ExpeditionMessage"))
                if (gameAvailable && snapshot.scene == ExpeditionScene.BASE) {
                    Text("基地仓库：${materialText(snapshot.inventory)} · 当前${equipmentName(snapshot.equipped)}",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("ExpeditionBaseInventory"))
                }
                if (gameAvailable && options.isNotEmpty()) {
                    val choice = options[snapshot.menuIndex.coerceIn(0, options.lastIndex)]
                    Text("当前选择：${choice.label}${if (!choice.enabled) "（条件未满足）" else ""}",
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("ExpeditionSelectedOption"))
                    if (choice.detail.isNotBlank()) Text(choice.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(if (!gameAvailable) "当前三键控制专注设备。中键短按暂停确认 / 继续 / 结算；长按中键 2 秒进入结束确认。左右键选择取消或确认。" else when (snapshot.scene) {
            ExpeditionScene.MAP -> "左键 / 右键转向，中键前进并检查地块。长按中键 0.6 秒暂停。"
            ExpeditionScene.WIRING -> "左右键选择亮框零件，中键旋转。长按中键暂停，可查看接线提示。"
            ExpeditionScene.TUTORIAL -> "跟随芽芽的提示练习；接线时左右选择、中键旋转，长按左键跳过或返回。"
            else -> "左右键切换选项，中键确认；长按左键 0.6 秒返回。"
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HardwareKey(button: GameButton, label: String, longPressMillis: Long, enabled: Boolean,
                        onInput: (GameButton, ButtonPhase) -> Unit, modifier: Modifier) {
    val currentInput by rememberUpdatedState(onInput)
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    val keyName = when (button) { GameButton.K1 -> "左键"; GameButton.K2 -> "中键"; GameButton.K3 -> "右键" }
    Surface(modifier.heightIn(min = 76.dp)
        .testTag("ExpeditionKey${button.name}")
        .semantics {
            role = Role.Button
            contentDescription = "${button.name} $keyName，$label"
            if (!enabled) disabled()
            onClick(label = label) {
                if (!enabled) false else {
                    currentInput(button, ButtonPhase.DOWN)
                    currentInput(button, ButtonPhase.UP)
                    true
                }
            }
            onLongClick(label = if (button == GameButton.K1) "返回上一层" else "暂停并保存") {
                if (!enabled) false else {
                    scope.launch {
                        currentInput(button, ButtonPhase.DOWN)
                        awaitPhysicalHold(longPressMillis)
                        currentInput(button, ButtonPhase.TICK)
                        currentInput(button, ButtonPhase.UP)
                    }
                    true
                }
            }
        }
        .pointerInput(button, enabled, longPressMillis) {
            if (!enabled) return@pointerInput
            coroutineScope {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pressed = true
                    currentInput(button, ButtonPhase.DOWN)
                    val hold = launch { awaitPhysicalHold(longPressMillis); currentInput(button, ButtonPhase.TICK) }
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        hold.cancel()
                        pressed = false
                        currentInput(button, ButtonPhase.UP)
                    }
                }
            }
        },
        shape = RoundedCornerShape(16.dp),
        color = when { !enabled -> MaterialTheme.colorScheme.surfaceVariant; pressed -> MaterialTheme.colorScheme.primaryContainer; button == GameButton.K2 -> MaterialTheme.colorScheme.primary; else -> MaterialTheme.colorScheme.surfaceContainerHighest },
        contentColor = if (button == GameButton.K2 && !pressed && enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (pressed) 0.dp else 3.dp,
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 13.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text("${button.name} · $keyName", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Hardware duration is real monotonic time, independent of Compose's animation/test frame clock. */
private suspend fun awaitPhysicalHold(durationMillis: Long) = withContext(Dispatchers.Default) {
    val deadline = SystemClock.elapsedRealtime() + durationMillis
    var remaining = deadline - SystemClock.elapsedRealtime()
    while (remaining > 0) {
        delay(remaining)
        remaining = deadline - SystemClock.elapsedRealtime()
    }
}

@Composable
private fun celebrationPulse(enabled: Boolean): Float {
    if (!enabled) return 0f
    val transition = rememberInfiniteTransition(label = "信号塔呼吸光")
    val value by transition.animateFloat(0f, 1f,
        infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "已提交成果光波")
    return value
}

/** Only a committed false -> true completion transition animates; restored completed saves don't. */
@Composable
private fun committedWiringReveal(snapshot: ExpeditionSnapshot, content: ExpeditionContent, wiring: WiringState?,
                                   reduceMotion: Boolean): Set<Int>? {
    val key = "${snapshot.worldId}:${snapshot.active?.runId ?: snapshot.visit?.expeditionId ?: "tutorial"}:${wiring?.template}"
    var previousCompleted by remember(key) { mutableStateOf(wiring?.completed == true) }
    var visibleCount by remember(key) { mutableIntStateOf(6) }
    LaunchedEffect(key, wiring?.completed, reduceMotion) {
        val nowCompleted = wiring?.completed == true
        val animate = nowCompleted && !previousCompleted && !reduceMotion
        previousCompleted = nowCompleted
        if (animate) {
            visibleCount = 0
            repeat(6) { index -> delay(50); visibleCount = index + 1 }
        } else visibleCount = 6
    }
    return if (!reduceMotion && wiring?.completed == true && visibleCount < 6)
        content.template(wiring.template).pathCells.take(visibleCount).toSet() else null
}

/** A loaded snapshot is the baseline, not an instruction to replay its historical feedback. */
internal class CommittedWallCollisionTracker(initial: ExpeditionSnapshot) {
    private var identity = identity(initial)
    private var highWater = initial.lastActionSeq

    fun consume(snapshot: ExpeditionSnapshot): List<Long> {
        val currentIdentity = identity(snapshot)
        if (currentIdentity != identity) {
            identity = currentIdentity
            highWater = snapshot.lastActionSeq
            return emptyList()
        }
        if (snapshot.lastActionSeq <= highWater) return emptyList()
        val previousHighWater = highWater
        highWater = snapshot.lastActionSeq
        // The UI may skip intermediate frames. Inspect every new retained receipt, not just the last.
        return snapshot.receipts.asSequence().filter { receipt ->
            val result = receipt.result
            receipt.localActionSeq > previousHighWater && receipt.localActionSeq <= highWater &&
                result.localActionSeq == receipt.localActionSeq && result.actionId == receipt.actionId &&
                result.revision <= snapshot.revision && result.eventSeq <= snapshot.eventSeq &&
                !result.accepted && result.code in setOf("WALL_BLOCKED", "PATH_BLOCKED")
        }.map { it.localActionSeq }.distinct().sorted().toList()
    }

    private fun identity(snapshot: ExpeditionSnapshot) =
        listOf(snapshot.profile, snapshot.deviceId, snapshot.worldId, snapshot.worldEpoch.toString())
}

/** Each committed collision drives a visual pulse without animating the player's position. */
@Composable
internal fun committedWallFeedback(snapshot: ExpeditionSnapshot): Long? {
    val identity = listOf(snapshot.profile, snapshot.deviceId, snapshot.worldId, snapshot.worldEpoch.toString())
    val tracker = remember(identity) { CommittedWallCollisionTracker(snapshot) }
    val events = remember(identity) { Channel<Long>(Channel.UNLIMITED) }
    val gameAvailable by rememberUpdatedState(snapshot.focusState in setOf(ExpeditionFocusState.IDLE, ExpeditionFocusState.REST))
    var visible by remember(identity) { mutableStateOf<Long?>(null) }
    DisposableEffect(events) { onDispose { events.close() } }
    LaunchedEffect(tracker, snapshot.lastActionSeq, snapshot.revision) {
        tracker.consume(snapshot).forEach { events.send(it) }
    }
    // Kept separate from snapshot collection so a later key-down cannot cancel an earlier pulse.
    LaunchedEffect(events) {
        for (sequence in events) {
            if (!gameAvailable) continue
            visible = sequence
            delay(150)
            visible = null
            delay(40)
        }
    }
    return visible
}

private fun DrawScope.drawHardware(snapshot: ExpeditionSnapshot, content: ExpeditionContent, presenter: ExpeditionReducer,
                                   options: List<MenuOption>, map: MapDefinition?, pulse: Float, inputEnabled: Boolean,
                                   wiringReveal: Set<Int>?) {
    drawRoundRect(Color(0xFF102329), Offset.Zero, Size(800f, 480f), CornerRadius(20f))
    drawRoundRect(Color(0xFF29483F), Offset(16f, 12f), Size(768f, 38f), CornerRadius(11f))
    gameText(if (snapshot.visit != null) "观光 · ${map?.name.orEmpty()}" else sceneTitle(snapshot, content, map), 30f, 39f, 22f, Ink, true, 555f)
    gameText(if (snapshot.chapterSouvenir) "CH.01 完成" else "失联的信号", 630f, 38f, 18f, Mint, maxWidth = 142f)
    val features = vehicleFeatures(snapshot)
    val equipment = snapshot.active?.lockedEquipment.takeIf { snapshot.scene != ExpeditionScene.BASE } ?: snapshot.equipped
    val wiring = presenter.currentWiring(snapshot)
    when {
        snapshot.scene == ExpeditionScene.ENDING -> drawEnding(pulse)
        (snapshot.scene == ExpeditionScene.WIRING || snapshot.scene == ExpeditionScene.TUTORIAL && wiring != null || snapshot.scene == ExpeditionScene.PAUSE && snapshot.resumeScene == ExpeditionScene.WIRING) && wiring != null ->
            drawCircuit(wiring.orientations, wiring.rotatableCells,
                wiring.rotatableCells.getOrNull(wiring.selectedIndex) ?: -1, wiringReveal ?: presenter.poweredCells(wiring),
                wiring.template == "B", wiring.completed, wiring.highlightedCell, pulse, wiringReveal == null)
        map != null && snapshot.scene in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT, ExpeditionScene.PAUSE, ExpeditionScene.TUTORIAL) -> {
            val position = snapshot.visit?.position ?: if (snapshot.scene == ExpeditionScene.TUTORIAL) snapshot.tutorial.position else snapshot.active?.position ?: GridPoint(1, 1)
            val facing = snapshot.visit?.facing ?: if (snapshot.scene == ExpeditionScene.TUTORIAL) snapshot.tutorial.facing else snapshot.active?.facing ?: Direction.EAST
            val run = if (snapshot.visit != null) snapshot.history.lastOrNull { it.expeditionId == snapshot.visit.expeditionId } else snapshot.active
            drawMap(map.rows, map.id - 1, position.x, position.y, facing.ordinal, run?.claimedSites.orEmpty(),
                features.motor && snapshot.scene != ExpeditionScene.TUTORIAL, features.tracks, features.antenna,
                equipment == Equipment.SEARCHLIGHT, equipment == Equipment.RACK,
                run?.wiring?.completed == true || map.id in snapshot.completedExpeditions, pulse)
        }
        else -> drawBase(features.motor, features.tracks, features.antenna,
            equipment == Equipment.SEARCHLIGHT, equipment == Equipment.RACK,
            Equipment.NAMEPLATE in snapshot.ownedEquipment, snapshot.chapterSouvenir, pulse)
    }
    drawRoundRect(Panel, Offset(476f, 64f), Size(308f, 336f), CornerRadius(16f))
    when (snapshot.scene) {
        ExpeditionScene.MAP -> drawMapInformation(snapshot, content, presenter, map)
        ExpeditionScene.WIRING -> {
            gameText(if (wiring?.completed == true) "供能恢复" else "接线工作台", 494f, 98f, 24f, Ink, true)
            gameParagraph(snapshot.message, 494f, 134f, 269f, 21f, 31f, 4)
            if (wiring?.completed == true) {
                if (snapshot.active?.expeditionId == 4) drawTower(635f, 357f, .6f, true, pulse)
                else drawRover(621f, 334f, 1.05f, features.motor, features.tracks, features.antenna,
                    equipment == Equipment.SEARCHLIGHT, equipment == Equipment.RACK)
                gameText("长按左键：返回现场", 494f, 379f, 18f, Amber)
            } else {
                gameParagraph("亮线显示真实通电路径。\n左右键选择，中键旋转。\n带螺钉的零件不可转动。", 494f, 273f, 269f, 19f, 28f, 4)
                gameText("长按中键：暂停 / 提示", 494f, 379f, 18f, Amber)
            }
        }
        ExpeditionScene.TUTORIAL -> {
            gameText("芽芽的驾驶课", 494f, 97f, 24f, Ink, true)
            gameParagraph(snapshot.message, 494f, 134f, 269f, 21f, 31f, 5)
            if (options.isNotEmpty()) drawOptions(options, snapshot.menuIndex, top = 293f, availableRows = 2)
            else gameParagraph("免费练习，没有时间或物资损失。", 494f, 330f, 268f, 19f, 28f, 2, Mint)
        }
        ExpeditionScene.ENDING -> {
            gameText("第一章 · 已完成", 494f, 98f, 24f, Amber, true)
            gameParagraph(content.ending, 494f, 134f, 269f, 20f, 29f, 5)
            gameParagraph(content.nextChapter, 494f, 294f, 269f, 18f, 27f, 2, Mint)
            drawOptions(options, snapshot.menuIndex, top = 353f, availableRows = 1)
        }
        ExpeditionScene.INSPECT -> {
            val site = snapshot.inspectionSite.orEmpty()
            gameText(when (site) { "G" -> map?.goalPart ?: "主线现场"; "S" -> "返回基地"; else -> "回收点 $site" }, 494f, 98f, 24f, Ink, true, 270f)
            val loot = map?.loot?.get(site)
            if (loot != null) {
                gameParagraph(materialText(loot.materials), 494f, 135f, 269f, 22f, 32f, 2, Amber)
                gameText("整包 ${loot.materials.units} 格 · 货仓 ${snapshot.active?.cargo?.units ?: 0}/${capacity(snapshot, content)}", 494f, 199f, 18f, MutedInk)
                if (loot.archive != null) gameText("附带一份旧日档案", 494f, 227f, 18f, Mint)
                drawOptions(options, snapshot.menuIndex, 267f, 2)
            } else {
                gameParagraph(snapshot.message, 494f, 134f, 269f, 20f, 29f, 4)
                drawOptions(options, snapshot.menuIndex, 267f, 2)
            }
        }
        ExpeditionScene.INTRO -> {
            gameText("一段来自远方的信号", 494f, 98f, 23f, Ink, true, 270f)
            gameParagraph("芽芽听见断续的求助声。修好探索车，穿过河岸与雾林，寻找沉默的信号塔。", 494f, 134f, 269f, 21f, 32f, 5)
            drawOptions(options, snapshot.menuIndex, 306f, 2)
        }
        ExpeditionScene.PAUSE -> {
            gameText("现场已经保存", 494f, 98f, 24f, Ink, true)
            gameText("不扣时间，不刷新物资", 494f, 130f, 18f, MutedInk)
            drawOptions(options, snapshot.menuIndex, 159f, 4)
        }
        ExpeditionScene.BASE -> {
            gameText("下一步", 494f, 98f, 24f, Ink, true)
            gameParagraph(nextStep(snapshot, content), 494f, 131f, 269f, 19f, 27f, 2)
            gameText("仓库 合金${snapshot.inventory.alloy} / 铜线${snapshot.inventory.wire} / 透镜${snapshot.inventory.lens}", 494f, 190f, 17f, Mint, maxWidth = 269f)
            drawOptions(options, snapshot.menuIndex, 213f, 3)
        }
    }
    drawRoundRect(Color(0xFF203C39), Offset(24f, 411f), Size(752f, 51f), CornerRadius(12f))
    val labels = if (inputEnabled) keyLabels(snapshot.scene, snapshot.tutorial.wiring != null) else listOf("设备上一项", "设备确认", "设备下一项")
    labels.forEachIndexed { i, label ->
        val x = 48f + i * 248f
        gameText("K${i + 1}", x, 444f, 21f, Mint, true)
        gameText(label, x + 40f, 444f, 21f, Ink, maxWidth = 194f)
    }
    if (!inputEnabled) {
        drawRoundRect(Color(0xEE102329), Offset(70f, 157f), Size(660f, 140f), CornerRadius(18f))
        gameText("专注优先，旅程等待你", 105f, 208f, 31f, Ink, true)
        gameParagraph(focusBlockingText(snapshot.focusState), 105f, 248f, 591f, 21f, 30f, 2)
    }
}

private fun DrawScope.drawOptions(options: List<MenuOption>, selected: Int, top: Float, availableRows: Int) {
    if (options.isEmpty()) return
    val index = selected.coerceIn(0, options.lastIndex)
    val start = (index - availableRows / 2).coerceIn(0, (options.size - availableRows).coerceAtLeast(0))
    options.drop(start).take(availableRows).forEachIndexed { visible, option ->
        val chosen = start + visible == index
        val y = top + visible * 53f
        drawRoundRect(if (chosen) Color(0xFF426653) else Color(0xFF203A3E), Offset(488f, y), Size(284f, 45f), CornerRadius(9f))
        if (chosen) drawRoundRect(Mint, Offset(488f, y), Size(284f, 45f), CornerRadius(9f), style = Stroke(2f))
        gameText(if (chosen) "›" else "·", 497f, y + 30f, 25f, if (chosen) Mint else MutedInk, true)
        gameText(option.label, 518f, y + 29f, 20f, if (option.enabled) Ink else MutedInk.copy(alpha = .55f), chosen, 240f)
    }
    if (options.size > availableRows) gameText("${index + 1} / ${options.size} · 左右键切换", 496f, 394f, 15f, MutedInk)
}

private fun DrawScope.drawMapInformation(snapshot: ExpeditionSnapshot, content: ExpeditionContent, presenter: ExpeditionReducer, map: MapDefinition?) {
    val run = snapshot.active
    gameText(if (snapshot.visit != null) "旧地重游" else if (run?.wiring?.completed == true) "修复完成" else "寻找${map?.goalPart.orEmpty()}", 494f, 98f, 22f, Ink, true, 270f)
    val position = snapshot.visit?.position ?: run?.position
    val face = snapshot.visit?.facing ?: run?.facing
    gameText("坐标 ${(position?.x ?: 0) + 1}, ${(position?.y ?: 0) + 1} · 朝${directionName(face)}", 494f, 132f, 18f, MutedInk)
    gameText("货仓 ${run?.cargo?.units ?: 0} / ${capacity(snapshot, content)}", 494f, 177f, 23f, Amber, true)
    repeat(capacity(snapshot, content)) { n ->
        drawRoundRect(if (n < (run?.cargo?.units ?: 0)) Amber else Color(0xFF3D5959), Offset(495f + n * 42, 190f), Size(33f, 18f), CornerRadius(4f))
    }
    gameText("${run?.collectionsRemaining ?: 0} 次回收机会", 494f, 239f, 19f, MutedInk)
    gameText("装备：${equipmentName(run?.lockedEquipment ?: snapshot.equipped)}", 494f, 273f, 20f, Mint, maxWidth = 270f)
    if (vehicleFeatures(snapshot).antenna && map?.id == 4) gameText("信号：${presenter.signal(snapshot)}", 494f, 306f, 21f, Amber, true)
    gameParagraph(if (snapshot.visit != null) "只读观光，不产生物资或主线奖励。" else snapshot.message, 494f, 345f, 269f, 18f, 26f, 2)
}

/** App mirror: intentionally has no game action callback or editable field. */
@Composable
fun JourneyOverview(snapshot: ExpeditionSnapshot, content: ExpeditionContent, modifier: Modifier = Modifier) {
    val features = vehicleFeatures(snapshot)
    Column(modifier.fillMaxWidth().testTag("ExpeditionJourneyOverview"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("芽芽的旅程", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text("第一章 · ${content.chapterName}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary)
        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("下一步可以做什么", style = MaterialTheme.typography.labelLarge)
                Text(nextStep(snapshot, content), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                val active = snapshot.active
                if (active != null) {
                    LinearProgressIndicator(progress = { (active.allocatedSeconds.toFloat() / content.preparationSeconds).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text("${content.map(active.expeditionId).name} · ${statusName(active.status)} · ${duration(active.allocatedSeconds)} / ${duration(content.preparationSeconds)}", style = MaterialTheme.typography.bodySmall)
                }
                Text("专注储备 ${duration(snapshot.focus.reserveSeconds)} · 累计投入 ${duration(snapshot.focus.totalCreditedSeconds)}", style = MaterialTheme.typography.bodyMedium)
                Text("游戏操作在模拟硬件的三个按键完成。这里展示同一份已保存状态。", style = MaterialTheme.typography.bodySmall)
            }
        }
        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Canvas(Modifier.fillMaxWidth().aspectRatio(432f / 324f)
                    .semantics { contentDescription = "探索车：${if (features.motor) "动力已修复" else "等待修复"}，${if (features.tracks) "已安装防滑履带" else "未安装履带"}，${if (features.antenna) "已安装天线" else "未安装天线"}，${equipmentName(snapshot.equipped)}" }) {
                    scale(size.width / 432f, size.height / 324f, pivot = Offset.Zero) {
                        translate(-24f, -70f) {
                            drawBase(features.motor, features.tracks, features.antenna, snapshot.equipped == Equipment.SEARCHLIGHT,
                                snapshot.equipped == Equipment.RACK, Equipment.NAMEPLATE in snapshot.ownedEquipment, snapshot.chapterSouvenir, 0f)
                        }
                    }
                }
                Text("探索车 · ${if (features.motor) "动力已恢复" else "等待动力总成"}", fontWeight = FontWeight.SemiBold)
                Text("核心模块：${listOfNotNull("动力".takeIf { features.motor }, "防滑履带".takeIf { features.tracks }, "定向天线".takeIf { features.antenna }).joinToString(" / ").ifEmpty { "尚未安装" }}", style = MaterialTheme.typography.bodyMedium)
                Text("可选装备：${equipmentName(snapshot.equipped)}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text("四段远征", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        content.maps.forEach { map ->
            val run = snapshot.active?.takeIf { it.expeditionId == map.id } ?: snapshot.history.lastOrNull { it.expeditionId == map.id }
            val completed = map.id in snapshot.completedExpeditions
            val unlocked = map.id == 1 || map.id - 1 in snapshot.completedExpeditions
            Surface(shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("${map.id.toString().padStart(2, '0')} · ${map.name}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(when { completed -> "已完成 · ${map.completionText}"; run != null -> "${statusName(run.status)} · 目标：${map.goalPart}"; unlocked -> "已解锁 · ${map.story}"; else -> "完成上一段后开启 · ${map.goalPart}" }, style = MaterialTheme.typography.bodyMedium)
                    if (run != null) ContributionDetails(snapshot, run.runId)
                }
            }
        }
        Text("基地物资与改造", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(materialText(snapshot.inventory), style = MaterialTheme.typography.bodyLarge)
        content.recipes.forEach { recipe ->
            val owned = recipe.equipment in snapshot.ownedEquipment
            ListItem(headlineContent = { Text(recipe.name) }, supportingContent = {
                Text("${if (owned) "已拥有" else "制作需要：${materialText(recipe.cost)}"}\n${recipe.description}")
            }, trailingContent = { if (recipe.equipment == snapshot.equipped) Text("已装备", color = MaterialTheme.colorScheme.primary) })
        }
        if (snapshot.archives.isNotEmpty() || snapshot.chapterSouvenir) {
            Text("留下的旅程", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            snapshot.archives.sorted().forEach { archive ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(archive, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        content.archiveTexts[archive]?.takeIf { it.isNotBlank() }?.let { body ->
                            Text(body, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (snapshot.chapterSouvenir) Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("失联的信号 · 章节纪念物", fontWeight = FontWeight.SemiBold)
                    Text(content.ending)
                    Text(content.nextChapter, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ContributionDetails(snapshot: ExpeditionSnapshot, runId: String) {
    val contributions = snapshot.focus.allocations.filter { it.runId == runId }.groupBy { it.source }
        .map { (source, allocations) -> source to allocations.sumOf { it.seconds } }.filter { it.second > 0 }
    if (contributions.isEmpty()) return
    Text("这段旅程的专注来源", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
    contributions.forEach { (source, seconds) ->
        val path = source.taskPath.ifBlank { source.taskTitle }
        Text("$path · ${duration(seconds)}", style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("ExpeditionContribution"))
    }
}

private data class VehicleFeatures(val motor: Boolean, val tracks: Boolean, val antenna: Boolean)
private fun vehicleFeatures(snapshot: ExpeditionSnapshot): VehicleFeatures {
    fun repaired(id: Int) = id in snapshot.completedExpeditions || snapshot.active?.let { it.expeditionId == id && it.wiring?.completed == true } == true || snapshot.history.any { it.expeditionId == id && it.wiring?.completed == true }
    return VehicleFeatures("POWER" in snapshot.milestones || repaired(1), "TRACKS" in snapshot.milestones || repaired(2), "ANTENNA" in snapshot.milestones || repaired(3))
}
private fun capacity(snapshot: ExpeditionSnapshot, content: ExpeditionContent) =
    if ((snapshot.active?.lockedEquipment ?: snapshot.equipped) == Equipment.RACK) content.rackCapacity else content.baseCapacity
internal fun materialText(materials: Materials): String = listOfNotNull(
    "合金片 × ${materials.alloy}".takeIf { materials.alloy > 0 }, "铜线 × ${materials.wire}".takeIf { materials.wire > 0 }, "透镜 × ${materials.lens}".takeIf { materials.lens > 0 }
).joinToString(" · ").ifEmpty { "暂无普通物资" }
internal fun equipmentName(equipment: Equipment?) = when (equipment) { Equipment.RACK -> "扩展货架"; Equipment.SEARCHLIGHT -> "探照灯"; Equipment.NAMEPLATE -> "旅程铭牌"; null -> "基础货仓" }
internal fun duration(seconds: Long): String = if (seconds % 60 == 0L) "${seconds / 60} 分钟" else "${seconds / 60} 分 ${seconds % 60} 秒"
private fun directionName(direction: Direction?) = when (direction) { Direction.NORTH -> "北"; Direction.EAST -> "东"; Direction.SOUTH -> "南"; Direction.WEST -> "西"; null -> "东" }
private fun statusName(status: ExpeditionStatus) = when (status) { ExpeditionStatus.PREPARING -> "准备途中"; ExpeditionStatus.READY -> "已抵达，等待探索"; ExpeditionStatus.EXPLORING -> "现场探索中"; ExpeditionStatus.REPAIRED -> "修复完成，可继续回收"; ExpeditionStatus.COMPLETED -> "已返回基地" }
private fun keyLabels(scene: ExpeditionScene, tutorialWiring: Boolean = false): List<String> = when (scene) { ExpeditionScene.MAP -> listOf("左转", "前进 / 检查", "右转"); ExpeditionScene.WIRING -> listOf("上一零件", "旋转 90°", "下一零件"); ExpeditionScene.TUTORIAL -> if (tutorialWiring) listOf("上一零件", "旋转 90°", "下一零件") else listOf("左转", "前进 / 检查", "右转"); else -> listOf("上一项", "确认", "下一项") }
private fun focusBlockingText(state: ExpeditionFocusState) = when (state) { ExpeditionFocusState.PAUSED -> "专注已暂停，或正在等待设备确认。请按设备面板提示继续；当前不开放游戏操作。"; ExpeditionFocusState.RECOVERY -> "中断现场已保留。按中键完成设备恢复结算，再继续旅程。"; ExpeditionFocusState.RESULT -> "专注结果已保存。按中键确认结算、进入休息，再继续探索。"; else -> "专注正在进行；到达进度会自动保存，结束结算后再来探索。" }
internal fun nextStep(snapshot: ExpeditionSnapshot, content: ExpeditionContent): String {
    val active = snapshot.active
    return when {
        active?.status == ExpeditionStatus.PREPARING -> "再专注 ${duration((content.preparationSeconds - active.allocatedSeconds).coerceAtLeast(0))}，抵达${content.map(active.expeditionId).name}。"
        active?.status == ExpeditionStatus.READY -> "已抵达${content.map(active.expeditionId).name}，在设备上开始探索。"
        active?.status == ExpeditionStatus.REPAIRED || active?.wiring?.completed == true -> "${content.map(active.expeditionId).goalPart}已安装，可继续回收或返回基地。"
        active != null -> "在${content.map(active.expeditionId).name}继续寻找${content.map(active.expeditionId).goalPart}。"
        snapshot.chapterSouvenir -> "信号塔已经点亮。回基地看看这段旅程留下的成果。"
        else -> content.maps.firstOrNull { it.id !in snapshot.completedExpeditions }?.let { "选择${it.name}，为下一次远征准备 ${duration(content.preparationSeconds)}。" } ?: "第一章已完成，新的区域将在后续章节开放。"
    }
}
private fun sceneTitle(snapshot: ExpeditionSnapshot, content: ExpeditionContent, map: MapDefinition?): String = when (snapshot.scene) {
    ExpeditionScene.INTRO -> "星芽基地 · 第一次收到信号"
    ExpeditionScene.TUTORIAL -> "免费驾驶与接线教学"
    ExpeditionScene.BASE -> "星芽基地 · 芽芽和你的探索车"
    ExpeditionScene.MAP -> map?.name ?: "探索现场"
    ExpeditionScene.INSPECT -> "${map?.name.orEmpty()} · 检查现场"
    ExpeditionScene.WIRING -> "${map?.goalPart ?: "核心模块"} · 接线组装"
    ExpeditionScene.PAUSE -> "暂停 · 现场与物资已保留"
    ExpeditionScene.ENDING -> "${content.chapterName} · 信号恢复"
}
private fun hardwareDescription(snapshot: ExpeditionSnapshot, content: ExpeditionContent, map: MapDefinition?, options: List<MenuOption>): String {
    val location = snapshot.visit?.position ?: snapshot.active?.position ?: snapshot.tutorial.position
    val facing = snapshot.visit?.facing ?: snapshot.active?.facing ?: snapshot.tutorial.facing
    val features = vehicleFeatures(snapshot)
    val reducer = ExpeditionReducer(content)
    val wiring = reducer.currentWiring(snapshot)
    return "${sceneTitle(snapshot, content, map)}。${snapshot.message}。位置第 ${location.x + 1} 列，第 ${location.y + 1} 行，朝${directionName(facing)}。" +
        "探索车${if (features.motor) "动力已恢复" else "等待修复"}，${if (features.tracks) "履带已安装" else "履带未安装"}，${if (features.antenna) "天线已安装" else "天线未安装"}。" +
        (if ("TOWER" in snapshot.milestones || snapshot.chapterSouvenir) "信号塔已点亮。" else "") +
        wiring?.let { "接线板${if (it.completed) "已完成" else "待连接"}，${reducer.poweredCells(it).size}格通电。" }.orEmpty() +
        options.getOrNull(snapshot.menuIndex)?.let { "当前选择 ${it.label}。${it.detail}" }.orEmpty()
}
