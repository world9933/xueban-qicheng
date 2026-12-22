package com.example.studyrpg.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.studyrpg.app.*
import com.example.studyrpg.core.model.*
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalLayoutApi::class)
@Composable fun HomeScreen(controller: AppController, onTasks: () -> Unit, onDevice: () -> Unit) {
    val s = controller.state; val content = s.content ?: return; val w = s.world
    var panel by rememberSaveable { mutableStateOf<String?>(null) }
    var guide by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeading("STUDYPAL  /  每一点投入，都在生长", "星芽基地", connectionLabel(s)) {
            IconButton(onClick = onDevice) { Icon(Icons.Outlined.Sensors, "查看设备连接") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val expanded = maxWidth >= 760.dp
            @Composable fun landscape(modifier: Modifier) {
                Column(modifier) {
                    Surface(shape = RoundedCornerShape(28.dp), tonalElevation = 1.dp) {
                        HomeScene(w, content, s.art, s.lowMotion, Modifier.fillMaxWidth().aspectRatio(800f / 480f).clip(RoundedCornerShape(28.dp)),
                            action = if (s.connection.phase.name != "READY") null else when (s.deviceState?.get("phase")?.jsonPrimitive?.content) { "FOCUSING" -> "study"; "PAUSED", "REST" -> "rest"; else -> null },
                            onSelect = { panel = if (it == "partner") "partner" else "build" })
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("和${w.partnerName}一起 · ${partnerStageLabel(w.partnerStage)}", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        TextButton(onClick = { panel = "partner" }) { Text("认识伙伴") }
                    }
                    if (w.harvestCount > 0) Text("已自动收获 ${w.harvestCount} 轮 · 新一轮正在生长", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            @Composable fun goal(modifier: Modifier) {
                Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("下一份期待", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                            val project = w.build
                            val target = content.catalog.buildings.firstOrNull { it.id == project?.targetId }
                            val next = content.catalog.buildings.filter { definition -> definition.durationSeconds > 0 && (w.buildings[definition.buildingId] ?: 0) == definition.level - 1 && (definition.prerequisite?.let { id -> content.catalog.buildings.firstOrNull { it.id == id } }?.let { previous -> (w.buildings[previous.buildingId] ?: 0) >= previous.level } != false) }.minByOrNull { it.requiredSeconds }
                            Text(target?.name?.let { "让${it}成为家的一部分" } ?: next?.name?.let { "下一步，期待${it}" } ?: "家园与我们，一起成长", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text(if (target != null && project != null) "还需 ${formatDuration((target.durationSeconds - project.progressSeconds).coerceAtLeast(0))} 有效学习" else if (w.environment == WorldEnvironment.PREVIEW) "先安排一件想做的事。连接设备后，每一分钟都会留下变化。" else if (next != null && w.totalEffectiveSeconds < next.requiredSeconds) "再累计 ${formatDuration(next.requiredSeconds - w.totalEffectiveSeconds)}，即可选择${next.name}。" else if (next != null) "建设条件已解锁，准备 ${next.stardust} 星砂与 ${next.materials} 材料即可开始。" else "所有建筑已建成。下一次学习仍会让植物成长，也会留下新的足迹。", style = MaterialTheme.typography.bodyMedium)
                            if (target != null && project != null) LinearProgressIndicator(progress = { (project.progressSeconds.toFloat() / target.durationSeconds).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                            Button(onClick = { if (w.build != null) onTasks() else panel = "build" }, modifier = Modifier.fillMaxWidth()) { Text(if (w.build != null) "安排下一次学习" else "选择建设目标") }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Resource("星砂", w.stardust.toString(), Modifier.weight(1f))
                        Resource("生态材料", w.materials.toString(), Modifier.weight(1f))
                    }
                    if (w.environment == WorldEnvironment.PREVIEW) Text("连接设备后开始积累 · 当前资源为 0", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (expanded) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) { landscape(Modifier.weight(1.55f)); goal(Modifier.weight(1f)) }
            else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { landscape(Modifier.fillMaxWidth()); goal(Modifier.fillMaxWidth()) }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple("build", "建设", Icons.Outlined.Cottage), Triple("plant", "种植", Icons.Outlined.Eco), Triple("craft", "工坊", Icons.Outlined.Handyman), Triple("layout", "布置", Icons.Outlined.DashboardCustomize)).forEach { (key, label, icon) ->
                OutlinedButton(onClick = { panel = key }) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(label) }
            }
        }
        if (s.previews.isNotEmpty()) Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
            Column(Modifier.padding(16.dp)) { Text("${s.previews.size} 项经营草稿待确认", fontWeight = FontWeight.Medium); Text("连接设备后，在设备页核对资源与操作。", style = MaterialTheme.typography.bodySmall); TextButton(onClick = onDevice) { Text("查看待确认操作") } }
        }
        if (w.environment == WorldEnvironment.PREVIEW) TextButton(onClick = { guide = true }) { Text("了解三步启程") }
        Text("最近的生长", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (s.sessions.isEmpty()) Text("这里会记住第一次收获、亮起的窗灯，还有认真投入的你。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else s.sessions.take(3).forEach { session ->
            ListItem(headlineContent = { Text(session.taskTitle) }, supportingContent = { Text("${formatDuration(session.effectiveSeconds)} · ${session.baseStardust} 星砂${if (session.lockBonusStardust > 0) " + ${session.lockBonusStardust} 锁盒加成" else ""}") }, leadingContent = { Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.secondary) })
        }
        Spacer(Modifier.height(14.dp))
    }
    panel?.let { HomeActionPanel(controller, it) { panel = null } }
    if (guide) AlertDialog(onDismissRequest = { guide = false }, title = { Text("从一件小事开始") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("1 · 安排任务\n写下想做的事，需要时拆成更小的步骤。")
            Text("2 · 用设备学习\n从设备选择任务和时长。手机记录设备确认的结果。")
            Text("3 · 建设家园\n积累星砂，选择建设和装饰。下一次学习让家园继续生长。")
        }
    }, confirmButton = { TextButton(onClick = { guide = false; onTasks() }) { Text("安排第一件事") } }, dismissButton = { TextButton(onClick = { guide = false }) { Text("先自己看看") } })
}
@Composable private fun Resource(label: String, value: String, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) { Column(Modifier.padding(16.dp)) { Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold); Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
}
