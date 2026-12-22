package com.example.studyrpg.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.studyrpg.feature.home.HomeScreen
import com.example.studyrpg.feature.tasks.TasksScreen
import com.example.studyrpg.feature.journal.JournalScreen
import com.example.studyrpg.feature.device.DeviceScreen

@Composable fun StudyPalApp() {
    val context = LocalContext.current
    var profile by rememberSaveable { mutableStateOf(initialDevelopmentProfile(context)) }
    if (ExpeditionProfile(profile) { profile = it }) return
    val controller: AppController = viewModel(key = "v2-$profile", factory = remember(profile) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = AppController(context, profile) as T
    } })
    var tab by rememberSaveable(profile) { mutableIntStateOf(0) }
    val state = controller.state
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> controller.setUiActive(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        lifecycle.addObserver(observer)
        controller.setUiActive(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { lifecycle.removeObserver(observer); controller.setUiActive(false) }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); controller.dismissNotice() } }
    BackHandler(tab != 0) { tab = 0 }
    val pages = listOf("家园" to Icons.Outlined.Home, "任务" to Icons.Outlined.Checklist, "足迹" to Icons.Outlined.AutoAwesome, "设备" to Icons.Outlined.Bluetooth)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
            if (!wide) NavigationBar { pages.forEachIndexed { index, (title, icon) -> NavigationBarItem(tab == index, onClick = { tab = index }, icon = { Icon(icon, title) }, label = { Text(title) }) } }
        }) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                if (wide) NavigationRail { Spacer(Modifier.height(24.dp)); pages.forEachIndexed { index, (title, icon) -> NavigationRailItem(tab == index, onClick = { tab = index }, icon = { Icon(icon, title) }, label = { Text(title) }); Spacer(Modifier.height(12.dp)) } }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (profile != "real") Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text(if (profile == "demo") "演示档案 · 模拟成长，不计入真实记录" else "设备模拟器 · 开发验证数据", Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 7.dp), style = MaterialTheme.typography.labelMedium)
                    }
                    if (state.error != null) EmptyPanel("档案需要恢复", state.error!!, Icons.Outlined.ErrorOutline)
                    else if (!state.loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    else {
                        val holder = rememberSaveableStateHolder()
                        holder.SaveableStateProvider("$profile-$tab") {
                            when (tab) {
                                0 -> HomeScreen(controller, onTasks = { tab = 1 }, onDevice = { tab = 3 })
                                1 -> TasksScreen(controller)
                                2 -> JournalScreen(controller)
                                else -> DeviceScreen(controller) { profile = it }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable fun PageHeading(eyebrow: String, title: String, subtitle: String, trailing: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp)) {
        Text(eyebrow, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            trailing()
        }
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable fun EmptyPanel(title: String, text: String, icon: ImageVector = Icons.Outlined.Eco) {
    Column(Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.secondary)
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable fun ArtThumbnail(controller: AppController, id: String, modifier: Modifier = Modifier.size(68.dp)) {
    controller.state.art?.images?.get(id)?.let { Image(it, null, modifier) }
}
fun formatDuration(seconds: Long): String = when { seconds < 60 -> "${seconds}秒"; seconds < 3600 -> "${seconds / 60}分${if (seconds % 60 > 0) "${seconds % 60}秒" else ""}"; else -> "${seconds / 3600}小时${seconds % 3600 / 60}分" }
fun connectionLabel(state: AppState): String = when (state.connection.phase.name) {
    "READY" -> "设备已连接"; "SCANNING" -> "正在寻找设备"; "BONDING" -> "等待系统配对"; "CONNECTING", "DISCOVERING", "NEGOTIATING" -> "正在连接"
    "AWAITING_CONFIRMATION" -> "请确认设备档案"; "DIAGNOSTIC" -> "版本或能力不兼容"; "ERROR" -> "连接需要处理"
    else -> if (state.world.environment == com.example.studyrpg.core.model.WorldEnvironment.PREVIEW) "预览家园" else "离线 · 查看已确认记录"
}
