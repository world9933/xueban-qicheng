package com.example.studyrpg.app

import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.example.studyrpg.feature.device.AndroidBleDeviceGateway
import com.example.studyrpg.feature.device.ConnectionPhase
import kotlinx.serialization.json.jsonPrimitive
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.view.WindowCompat
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.DevicePage
import com.example.studyrpg.expedition.runtime.ExpeditionController
import com.example.studyrpg.expedition.ui.*
import com.example.studyrpg.feature.tasks.TaskLearningContext
import com.example.studyrpg.feature.tasks.TasksScreen

const val EXPEDITION_FIRST_PROFILE = "expedition-first"
val EXPEDITION_PRIMARY_TABS = listOf("基地", "星图", "任务", "设备")

fun initialDevelopmentProfile(_context: android.content.Context): String = EXPEDITION_FIRST_PROFILE

@Composable
fun ExpeditionProfile(profile: String, onProfile: (String) -> Unit): Boolean {
    if (profile != EXPEDITION_FIRST_PROFILE) return false
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (context as? android.app.Activity)?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        val oldStatus = insets?.isAppearanceLightStatusBars
        val oldNavigation = insets?.isAppearanceLightNavigationBars
        insets?.isAppearanceLightStatusBars = false
        insets?.isAppearanceLightNavigationBars = false
        onDispose {
            oldStatus?.let { insets?.isAppearanceLightStatusBars = it }
            oldNavigation?.let { insets?.isAppearanceLightNavigationBars = it }
        }
    }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = V4Teal,
            onPrimary = V4Background,
            primaryContainer = Color(0xFF24463F),
            secondary = Color(0xFFB6C9F0),
            tertiary = Amber,
            background = V4Background,
            surface = V4Background,
            surfaceContainer = V4Surface,
            surfaceContainerHigh = Color(0xFF203447),
            onSurface = V4Text,
            onSurfaceVariant = V4Muted,
            outline = V4Line,
            secondaryContainer = Color(0xFF233D4D),
            onSecondaryContainer = V4Text
        )
    ) {
        ExpeditionApp()
    }
    return true
}

@Composable
private fun ExpeditionApp() {
    val context = LocalContext.current
    val host: AppController = viewModel(
        key = "v3-tasks-$EXPEDITION_FIRST_PROFILE",
        factory = remember {
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AppController(context, EXPEDITION_FIRST_PROFILE) as T
            }
        }
    )
    if (host.state.error != null) {
        EmptyPanel("档案需要恢复", host.state.error!!)
        return
    }
    if (!host.state.loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val controller: ExpeditionController = viewModel(
        key = "v3-game-$EXPEDITION_FIRST_PROFILE",
        factory = remember {
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = ExpeditionController(host) as T
            }
        }
    )
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var routeOverlay by rememberSaveable { mutableStateOf(false) }
    var requestError by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(host.state.notice) {
        host.state.notice?.let { snackbar.showSnackbar(it); host.dismissNotice() }
    }

    fun handleBaseDeviceRequest() {
        requestError = null
        when (controller.deviceState?.page) {
            DevicePage.EXPLORE -> routeOverlay = true
            DevicePage.STUDY -> tab = 3
            else -> requestError = "设备请求尚未完成，请稍后重试。"
        }
    }

    BackHandler(routeOverlay) { routeOverlay = false }
    BackHandler(!routeOverlay && tab != 0) { tab = 0 }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = maxWidth >= 720.dp
        Row(Modifier.fillMaxSize()) {
            if (rail) {
                NavigationRail(containerColor = V4Surface) {
                    Spacer(Modifier.height(16.dp))
                    EXPEDITION_PRIMARY_TABS.forEachIndexed { index, label ->
                        val icon = listOf(Icons.Outlined.Home, Icons.Outlined.AutoAwesome, Icons.Outlined.Checklist, Icons.Outlined.DeveloperBoard)[index]
                        NavigationRailItem(tab == index, { tab = index }, icon = { Icon(icon, label) }, label = { Text(label) })
                    }
                }
            }
            Scaffold(
                modifier = Modifier.weight(1f),
                containerColor = V4Background,
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    if (!rail) NavigationBar(containerColor = V4Surface) {
                        EXPEDITION_PRIMARY_TABS.forEachIndexed { index, label ->
                            val icon = listOf(Icons.Outlined.Home, Icons.Outlined.AutoAwesome, Icons.Outlined.Checklist, Icons.Outlined.DeveloperBoard)[index]
                            NavigationBarItem(tab == index, { tab = index }, icon = { Icon(icon, label) }, label = { Text(label) })
                        }
                    }
                }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    requestError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
                    if (controller.error != null) {
                        EmptyPanel("档案需要恢复", controller.error!!)
                    } else if (controller.deviceState == null || controller.content == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        when (tab) {
                            0 -> V6BasePage(controller, ::handleBaseDeviceRequest, { tab = 2 })
                            1 -> V6ChartEntry(controller) { tab = 3 }
                            2 -> {
                                val snapshot = controller.mirror ?: controller.deviceState!!.snapshot
                                val v5 = snapshot.v5
                                TasksScreen(
                                    host,
                                    queueStatus = queueLabel(controller),
                                    deviceTaskIds = if (host.profile == "expedition-first") host.state.accessoryResult?.queue
                                        ?.takeIf { !it.deferred && it.revision == host.state.taskRevision }?.taskIds.orEmpty()
                                        else controller.deviceState!!.taskQueue.map { it.taskId }.toSet(),
                                    onOpenDevice = { controller.page(DevicePage.STUDY); tab = 3 },
                                    learningContext = TaskLearningContext(
                                        projects = if (snapshot.v6 != null) V6Rules.buildingNames.toList() + listOf("survey" to "测绘阵列") else V5Content.buildings.filter { it.id != "base_lights" }.map { it.id to it.name },
                                        companions = if (snapshot.v6 != null) snapshot.v6.companions.map { it to (V6Rules.companionNames[it] ?: it) } else V5Content.companions.filter { it.id in snapshot.base.companions }.map { it.id to it.name },
                                        currentProjectLabel = V6Rules.buildingNames[v5?.selectedProjectId] ?: V5Content.buildings.firstOrNull { it.id == v5?.selectedProjectId }?.name ?: "当前基地目标",
                                        currentCompanionLabel = V6Rules.companionNames[v5?.selectedCompanionId] ?: "独自航行"
                                    )
                                )
                            }
                            else -> ExpeditionDevicePage(controller)
                        }
                    }
                }
            }
        }
        if (routeOverlay) {
            Surface(Modifier.fillMaxSize(), color = V4Background) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("回声航路", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { routeOverlay = false }) { Text("返回") }
                    }
                    V6Terminal(controller)
                }
            }
        }
    }
}

@Composable
private fun ExpeditionDevicePage(controller: ExpeditionController) {
    val host = controller.tasksHost
    val state = host.state
    val context = LocalContext.current
    var permissionTick by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { permissionTick++ }
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) { permissionTick++ }
        }
        ContextCompat.registerReceiver(context, receiver, android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    val permissions = AndroidBleDeviceGateway.requiredPermissions()
    val permitted = permissionTick.let { permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } }
    val bluetoothOn = permitted && runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionTick++
        if (it.values.all { granted -> granted }) host.scan() else host.report("需要蓝牙权限才能查找和连接设备")
    }
    val connection = state.connection
    val hello = connection.hello
    val ready = connection.phase == ConnectionPhase.READY
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        V4PageHeading("DEVICE", "真实设备", "通过蓝牙连接实体终端；专注与结果在设备上完成。")
        Surface(color = V4Surface, shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (!permitted) "需要蓝牙权限" else if (!bluetoothOn) "请打开手机蓝牙" else "蓝牙已就绪")
                if (!permitted) Button(onClick = { launcher.launch(permissions) }, enabled = !state.busy) { Text("授予蓝牙权限") }
                Button(onClick = { host.scan() }, enabled = permitted && bluetoothOn && !state.busy, modifier = Modifier.fillMaxWidth()) { Text("扫描") }
                state.devices.forEach { found ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(found.name, Modifier.weight(1f))
                        Button(onClick = { host.connectAndBindAccessory(found) }, enabled = !state.busy) { Text("连接并绑定") }
                    }
                }
                Text("连接状态：" + when (connection.phase) {
                    ConnectionPhase.READY -> "已连接"
                    ConnectionPhase.DISCONNECTED -> "未连接"
                    ConnectionPhase.SCANNING -> "扫描中"
                    ConnectionPhase.BONDING -> "配对中"
                    ConnectionPhase.ERROR -> "连接失败"
                    ConnectionPhase.DIAGNOSTIC -> "设备不兼容"
                    else -> "连接中"
                })
                hello?.let {
                    Text(state.devices.firstOrNull { found -> found.id == it.deviceId }?.name ?: "学伴终端")
                    Text("设备 ID：${it.deviceId}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { host.disconnect() }, enabled = !state.busy) { Text("断开") }
                }
                Button(onClick = { host.syncNow() }, enabled = ready && !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.busy) "处理中…" else "同步任务与专注结果")
                }
                HorizontalDivider()
                val session = state.deviceState
                val phase = when (session?.get("state")?.jsonPrimitive?.content) {
                    "SETUP" -> "设置"; "TASK_PICKER" -> "选择任务"; "FOCUSING" -> "专注中"; "RESULT" -> "专注结束"; else -> "暂无"
                }
                Text("当前会话：$phase · ${session?.get("effectiveSeconds")?.jsonPrimitive?.content ?: "0"} 秒")
                Text("待收取记录：${state.accessoryResult?.events?.pendingCount ?: hello?.let { it.lastEventSeq - it.firstAvailableEventSeq + 1 } ?: 0}")
                Text("最后同步：" + (state.lastSync?.let { java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(it)) } ?: "尚未同步"))
                state.accessoryResult?.queue?.let { Text(if (it.deferred) "${it.itemCount} 项任务将在本次专注结束后切换" else "已同步 ${it.itemCount} 项任务") }
                (state.accessoryError ?: connection.detail)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}
