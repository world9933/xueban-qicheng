package com.example.studyrpg.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.database.MetadataEntity
import com.example.studyrpg.core.model.*
import com.example.studyrpg.debug.deviceSimulator.*
import com.example.studyrpg.feature.device.*
import com.example.studyrpg.feature.home.HomeScene
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

fun createRuntime(context: Context, profile: String, content: GameContent, controllerId: String): DeviceRuntime {
    if (profile == "expedition-first" || profile == "real") return DeviceRuntime(AndroidBleDeviceGateway(context, controllerId, focusAccessory = profile == "expedition-first"))
    if (profile in setOf("expedition-simulator", "expedition-demo")) return DeviceRuntime(com.example.studyrpg.expedition.runtime.ExpeditionTaskGateway())
    val simulator = DeviceSimulator(content, AtomicJsonDeviceStore(File(context.filesDir, "device-$profile")), environment = if (profile == "demo") WorldEnvironment.DEMO else WorldEnvironment.SIMULATION, controllerId = controllerId)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    scope.launch { while (isActive) { delay(250); try { simulator.poll() } catch (_: Exception) { /* Fault stays in durable simulator state and is surfaced by next device operation. */ } } }
    return DeviceRuntime(SimulatorGateway(simulator), simulator) { scope.cancel() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun DevelopmentTools(controller: AppController, onProfile: (String) -> Unit) {
    val sim = controller.runtime?.debugHandle as? DeviceSimulator
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("开发工具", style = MaterialTheme.typography.titleMedium)
        Text("以下入口只存在于 .dev 包。每个档案拥有独立数据库与设备账本。", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("real" to "真实设备档案", "simulator" to "设备模拟器", "demo" to "演示档案", "expedition-simulator" to "探索 · 正常计时", "expedition-demo" to "探索 · 演示试玩").forEach { (key, label) -> FilterChip(controller.profile == key, onClick = { onProfile(key) }, label = { Text(label) }) }
        }
        if (sim != null) {
            var tick by remember { mutableIntStateOf(0) }
            LaunchedEffect(sim) { while (true) { delay(500); tick++ } }
            @Suppress("UNUSED_VARIABLE") val refresh = tick
            val phase = sim.phase; val active = sim.currentSession
            var minutes by rememberSaveable { mutableStateOf("25") }
            var locked by rememberSaveable { mutableStateOf(true) }
            var selected by rememberSaveable { mutableStateOf<String?>(null) }
            var endConfirmation by remember { mutableStateOf(false) }
            var resetConfirmation by remember { mutableStateOf(false) }
            val running = phase in setOf(DeviceSessionPhase.FOCUSING, DeviceSessionPhase.PAUSED, DeviceSessionPhase.WAIT_DRAWER, DeviceSessionPhase.PREPARING, DeviceSessionPhase.LOCKING)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("设备画面预览 · ${if (controller.profile == "demo") "演示" else "模拟"}", style = MaterialTheme.typography.labelMedium)
                    HomeScene(sim.world, sim.content, controller.state.art, controller.state.lowMotion, Modifier.widthIn(max = 640.dp).fillMaxWidth().aspectRatio(800f / 480f), action = when (phase) { DeviceSessionPhase.FOCUSING -> "study"; DeviceSessionPhase.RESULT -> "celebrate"; DeviceSessionPhase.REST -> "rest"; else -> null })
                    Text(when (phase) { DeviceSessionPhase.IDLE -> "准备好一件想做的事"; DeviceSessionPhase.FOCUSING -> "专注中 · 剩余 ${formatDuration((active!!.plannedSeconds - active.effectiveSeconds).coerceAtLeast(0))}"; DeviceSessionPhase.PAUSED -> "已暂停 · 最多累计 5 分钟"; DeviceSessionPhase.RESULT -> "本次投入 ${formatDuration(active?.effectiveSeconds ?: 0)}"; DeviceSessionPhase.WAIT_DRAWER -> "等待关闭抽屉"; else -> phase.name }, style = MaterialTheme.typography.titleLarge)
                    Text(active?.taskTitle ?: "自由专注")
                    sim.lastFailureMessage?.let { Text("存储故障：$it。已停止推进，请执行断电恢复。", color = MaterialTheme.colorScheme.error) }
                    if (phase == DeviceSessionPhase.REST) Text("休息剩余 ${formatDuration(sim.restRemainingSeconds)} · 不产生资源")
                    if (phase == DeviceSessionPhase.RESULT) Text("${active?.baseStardust ?: 0} 基础星砂 + ${active?.lockBonusStardust ?: 0} 锁盒加成 · ${active?.endReason}")
                }
            }
            if (controller.state.connection.phase != ConnectionPhase.READY) Button(onClick = { controller.action { val gateway = controller.runtime!!.gateway; gateway.connect(sim.world.deviceId) }; }) { Text("连接模拟设备") }
            Text("设备待学队列（先在任务页加入待学并同步）", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected == null, onClick = { selected = null }, label = { Text("自由专注") })
                sim.taskQueue.forEach { item -> val task = item.jsonObject; val id = task["occurrenceId"]!!.jsonPrimitive.content; FilterChip(selected == id, onClick = { selected = id }, label = { Text(task["title"]!!.jsonPrimitive.content) }) }
            }
            OutlinedTextField(minutes, { minutes = it }, label = { Text("预设分钟（1～120）") }, singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth())
            Row { Checkbox(locked, { locked = it }, enabled = !running); Text("锁盒模式（模拟抽屉与执行器）", Modifier.padding(top = 12.dp)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SimulationSpeed.entries.forEach { speed -> FilterChip(sim.speed == speed, onClick = { controller.action { sim.setSpeed(speed); tick++ } }, enabled = !running, label = { Text("${speed.multiplier}×速度") }) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { controller.action {
                    val task = sim.taskQueue.map { it.jsonObject }.firstOrNull { it["occurrenceId"]?.jsonPrimitive?.content == selected }
                    sim.start(plannedSeconds = (minutes.toLongOrNull() ?: 25) * 60, lockMode = if (locked) LockMode.LOCKBOX else LockMode.UNLOCKED, occurrenceId = task?.get("occurrenceId")?.jsonPrimitive?.content, taskId = task?.get("nodeId")?.jsonPrimitive?.content, taskTitle = task?.get("title")?.jsonPrimitive?.content ?: "自由专注", taskPath = task?.get("ancestorPath")?.jsonPrimitive?.content?.split(" / ")?.filter { it.isNotBlank() }.orEmpty(), listName = task?.get("listName")?.jsonPrimitive?.content, drawerClosed = !locked)
                    tick++
                } }, enabled = !running && !controller.state.busy) { Text("在模拟硬件上开始") }
                if (phase == DeviceSessionPhase.WAIT_DRAWER) Button(onClick = { controller.action { sim.confirmDrawerClosed(); tick++ } }) { Text("模拟关抽屉，开始专注") }
                if (phase == DeviceSessionPhase.FOCUSING) OutlinedButton(onClick = { controller.action { sim.pause(); tick++ } }) { Text("暂停") }
                if (phase == DeviceSessionPhase.PAUSED) OutlinedButton(onClick = { controller.action { sim.resume(); tick++ } }) { Text("继续") }
                if (running) TextButton(onClick = { endConfirmation = true }) { Text("提前结束") }
                if (phase == DeviceSessionPhase.RESULT) OutlinedButton(onClick = { controller.action { sim.rest(); tick++ } }) { Text("休息") }
                if (phase == DeviceSessionPhase.REST) OutlinedButton(onClick = { controller.action { sim.idle(); tick++ } }) { Text("结束休息") }
                OutlinedButton(onClick = { controller.syncNow() }, enabled = controller.state.connection.phase == ConnectionPhase.READY && !controller.state.busy) { Text("同步到 App") }
            }
            if (controller.profile == "demo") FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { controller.action { sim.advanceDemo(300); tick++ } }, enabled = phase == DeviceSessionPhase.FOCUSING) { Text("演示快进 5 分钟") }
                Button(onClick = { controller.action { sim.advanceDemo(1500); tick++ } }, enabled = phase == DeviceSessionPhase.FOCUSING) { Text("演示快进 25 分钟") }
                TextButton(onClick = { resetConfirmation = true }, enabled = !running) { Text("重置演示档案") }
            }
            Text("故障注入", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(SimulatorFault.DROP_NEXT_RESPONSE to "丢失下次响应", SimulatorFault.FAIL_BEFORE_COMMIT to "下次落盘失败", SimulatorFault.STORAGE_FULL to "日志已满", SimulatorFault.DRAWER_OPEN to "抽屉异常").forEach { (fault, label) -> OutlinedButton(onClick = { controller.action { sim.injectFault(fault); tick++ } }) { Text(label) } }
                OutlinedButton(onClick = { controller.action { sim.reboot(); tick++ } }) { Text("模拟断电重启") }
                OutlinedButton(onClick = { controller.disconnect() }) { Text("模拟 BLE 断线") }
                TextButton(onClick = { controller.action { sim.injectFault(SimulatorFault.NONE); sim.reconnect(); tick++ } }) { Text("清除故障") }
            }
            if (endConfirmation) AlertDialog(onDismissRequest = { endConfirmation = false }, title = { Text("提前结束本次模拟专注？") }, text = { Text("保留有效学习与基础收益，本次没有锁盒加成。") }, confirmButton = { TextButton(onClick = { controller.action { sim.end(); tick++; endConfirmation = false } }) { Text("确认结束") } }, dismissButton = { TextButton(onClick = { endConfirmation = false }) { Text("继续学习") } })
            if (resetConfirmation) AlertDialog(onDismissRequest = { resetConfirmation = false }, title = { Text("重置演示档案？") }, text = { Text("清空演示任务和演示世界，重新开始演示。真实设备档案和普通模拟档案不会改变。") }, confirmButton = { TextButton(onClick = { controller.action {
                check(controller.profile == "demo")
                controller.runtime!!.gateway.disconnect()
                sim.resetDemo()
                withContext(Dispatchers.IO) { controller.db.clearAllTables() }
                controller.db.dao().putMeta(MetadataEntity("controllerId", controller.controllerId))
                controller.tasks.initialize()
                controller.runtime!!.gateway.connect(sim.world.deviceId)
                resetConfirmation = false; tick++
                controller.report("演示档案已重置，请接收新的演示世界")
            } }) { Text("确认重置演示") } }, dismissButton = { TextButton(onClick = { resetConfirmation = false }) { Text("取消") } })
        }
    }
}
