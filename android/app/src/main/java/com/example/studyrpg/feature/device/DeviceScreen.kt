package com.example.studyrpg.feature.device

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.studyrpg.app.*
import com.example.studyrpg.core.backup.BackupPreview
import com.example.studyrpg.core.database.PendingPreviewEntity
import com.example.studyrpg.core.database.OutboxCommandEntity
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.WorldCommand
import com.example.studyrpg.core.model.WorldCommandKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable fun DeviceScreen(controller: AppController,onProfile:(String)->Unit) {
    val s=controller.state;val context=LocalContext.current;val connection=s.connection;val hello=connection.hello
    val ready=connection.phase == ConnectionPhase.READY && connection.identityConfirmed
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    var accepting by rememberSaveable { mutableStateOf(false) }
    var unbinding by rememberSaveable { mutableStateOf(false) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var restoredId by rememberSaveable { mutableStateOf<String?>(null) }
    var importUri by rememberSaveable { mutableStateOf<String?>(null) }
    var importPreview by remember { mutableStateOf<BackupPreview?>(null) }
    var safetyPath by rememberSaveable { mutableStateOf<String?>(null) }
    var brightness by rememberSaveable { mutableFloatStateOf(.7f) }
    var elapsedNow by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (isActive) { delay(1000); elapsedNow = SystemClock.elapsedRealtime() } }
    val pendingCommands = s.outbox.count { it.state in setOf("QUEUED", "SENDING", "SENT", "AWAITING_RESULT", "RECONCILE", "RECONFIRM") }
    val sessionPhase = s.deviceState?.get("phase")?.jsonPrimitive?.content
    val activeSession = sessionPhase in setOf("PREPARING", "WAIT_DRAWER", "LOCKING", "FOCUSING", "PAUSED", "SETTLING", "RECOVERY")
    val staleState = s.deviceStateElapsedRealtime == null || elapsedNow - s.deviceStateElapsedRealtime > 10_000 || connection.phase in setOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.ERROR)
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        permissionDenied=granted.values.any { !it }
        if(!permissionDenied) controller.scan() else controller.report("蓝牙权限未授予；任务和已有记录仍可使用。")
    }
    val enableBluetooth=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { controller.report("蓝牙设置已返回，可重新搜索设备。") }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri != null) controller.action("备份已导出") {
            val bytes=controller.backup.exportBytes()
            withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri,"wt")) { "无法打开所选文件" }.use { it.write(bytes);it.flush() } }
        }
    }
    val chooseImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) { runCatching { context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) };importPreview=null;importUri=uri.toString() }
    }
    LaunchedEffect(importUri) {
        val uri=importUri ?: return@LaunchedEffect
        controller.action {
            try {
                val bytes=withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))).use(::readBackupBytes) }
                importPreview=controller.backup.preview(bytes)
            } catch(e:Exception) { importUri=null;throw e }
        }
    }
    fun startScan() {
        val required=if(controller.runtime?.gateway is AndroidBleDeviceGateway) AndroidBleDeviceGateway.requiredPermissions() else emptyArray()
        if(required.all { ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED }) controller.scan() else permissions.launch(required)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=22.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
        PageHeading("DEVICE  /  学习留在桌面，成长随时回看","我的设备", "手机安排任务，硬件独立计时和保存成果。")
        if (s.historyIncomplete) Text("历史记录不完整：设备已压缩部分旧记录。当前家园来自设备确认快照，缺失学习可通过旧备份补齐。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.fillMaxWidth().padding(22.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Sensors,null,Modifier.size(32.dp));Text(connectionLabel(s),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                }
                Text(hello?.let { "${it.deviceId}\n世界版本 ${it.worldRevision} · 固件 ${it.firmwareVersion}" } ?: "连接后，任务会送到硬件；已确认的学习记录和家园变化会带回手机。")
                Text(s.lastSync?.let { "最近同步 ${deviceTimestamp(it)}" } ?: "尚无成功同步记录",style=MaterialTheme.typography.bodySmall)
                connection.detail?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
                if (s.reconnectAttempt > 0) Text("自动重连第 ${s.reconnectAttempt}/5 次${s.reconnectWaitSeconds?.let { " · 等待 ${it} 秒" } ?: " · 正在连接"}", style = MaterialTheme.typography.bodySmall)
                if (s.reconnectExhausted) Text("自动重连已暂停，请检查设备后手动重试。", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Button(onClick={startScan()},enabled=!s.busy) { Icon(Icons.Outlined.BluetoothSearching,null);Spacer(Modifier.width(6.dp));Text("搜索设备") }
                    if(ready) OutlinedButton(onClick=controller::syncNow,enabled=!s.busy) { Text("同步现在") }
                    if(connection.phase !in setOf(ConnectionPhase.DISCONNECTED,ConnectionPhase.SCANNING) || s.reconnectAttempt > 0) TextButton(onClick=controller::disconnect,enabled=!s.busy) { Text(if(s.reconnectAttempt > 0) "停止重连" else "断开连接") }
                    if(s.binding != null && connection.phase in setOf(ConnectionPhase.DISCONNECTED,ConnectionPhase.ERROR)) TextButton(onClick=controller::retryConnection,enabled=!s.busy) { Text("手动重试连接") }
                }
                if(s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        OutlinedCard {
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("设备学习状态",style=MaterialTheme.typography.titleMedium)
                Text(sessionPhase?.let(::sessionPhaseName) ?: "尚未收到设备状态")
                if(staleState) Text("状态待更新",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
                (s.deviceState?.get("session") as? JsonObject)?.let { session ->
                    Text(session["taskTitle"]?.jsonPrimitive?.content ?: "自由专注")
                    val effective=session["effectiveSeconds"]?.jsonPrimitive?.longOrNull
                    val planned=session["plannedSeconds"]?.jsonPrimitive?.longOrNull
                    effective?.let { Text("设备已记录 ${formatDuration(it)}${planned?.let { duration -> " · 预设 ${formatDuration(duration)}" } ?: ""}",style=MaterialTheme.typography.bodyMedium) }
                }
                Text(s.deviceStateAt?.let { "最后状态更新 ${deviceTimestamp(it)}" } ?: "等待设备上报会话状态",style=MaterialTheme.typography.bodySmall)
                val pendingEvents=hello?.let { (it.lastEventSeq-s.world.lastEventSeq).coerceAtLeast(0) }
                Text("待同步：${pendingEvents?.let { "设备记录 $it 条" } ?: "设备记录数量待连接核对"} · 操作 $pendingCommands 项",style=MaterialTheme.typography.bodyMedium)
                if(s.taskRevision>s.syncedTaskRevision) Text("任务队列有更新，等待同步到设备",style=MaterialTheme.typography.bodySmall)
                Text("这里显示设备最后上报的事实；手机不会自行结算学习时间。",style=MaterialTheme.typography.bodySmall)
            }
        }
        s.binding?.let { binding ->
            OutlinedCard { Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("已关联设备",style=MaterialTheme.typography.titleMedium)
                Text(binding.stableDeviceId,style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={unbinding=true},enabled=!s.busy) { Text("解除本地关联") }
            } }
        }
        if(connection.phase == ConnectionPhase.AWAITING_CONFIRMATION && hello != null) OutlinedCard {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("发现设备档案",style=MaterialTheme.typography.titleMedium)
                Text("世界 ${hello.worldId}\n纪元 ${hello.worldEpoch} · 已保存事件 ${hello.lastEventSeq}",style=MaterialTheme.typography.bodySmall)
                Button(onClick={accepting=true},enabled=!s.busy) { Text("查看并接收此档案") }
            }
        }
        if(permissionDenied || connection.errorCode != null) OutlinedCard {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("连接需要处理",style=MaterialTheme.typography.titleMedium)
                Text(if(permissionDenied) "如已永久拒绝权限，可在系统应用设置中允许附近设备/蓝牙权限。" else connection.detail ?: "请确认蓝牙已打开，硬件处于配对窗口。",style=MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick={ context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:${context.packageName}"))) }) { Text("应用权限设置") }
                    TextButton(onClick={
                        val required=AndroidBleDeviceGateway.requiredPermissions()
                        if(required.any { ContextCompat.checkSelfPermission(context,it)!=PackageManager.PERMISSION_GRANTED }) permissions.launch(required)
                        else runCatching { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.onFailure { controller.report(it.message ?: "无法打开系统蓝牙设置") }
                    }) { Text("打开蓝牙") }
                }
            }
        }
        if(s.devices.isNotEmpty()) Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("附近设备",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            s.devices.forEach { device -> OutlinedCard {
                ListItem(headlineContent={Text(device.name)},supportingContent={Text("${if(device.bonded) "已系统配对" else "待系统配对"} · 信号 ${device.rssi} dBm")},trailingContent={TextButton(onClick={controller.connect(device)},enabled=!s.busy) { Text("连接") }})
            } }
        }
        hello?.let { h ->
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("设备能力",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("专注计时" to h.capabilities.timer,"锁控" to h.capabilities.lockControl,"抽屉传感" to h.capabilities.drawerSensor,"锁舌反馈" to h.capabilities.lockFeedback,"屏幕" to h.capabilities.screen,"震动" to h.capabilities.vibration,"世界引擎" to h.capabilities.worldEngine).filter { it.second }.forEach { (label,_)-> SuggestionChip(onClick={controller.report("设备已声明支持：$label")},label={Text(label)}) }
                }
                Text("待学队列上限 ${h.capabilities.maxTaskItems} 项 · 协议 ${h.protocolMajor}.${h.protocolMinor} · 规则 ${h.rulesVersion} · 素材 ${h.assetVersion}",style=MaterialTheme.typography.bodySmall)
                if(h.capabilities.battery) Text("电量：${s.deviceState?.get("batteryPercent")?.jsonPrimitive?.intOrNull?.let { "$it%" } ?: "等待设备上报"}")
                if(h.capabilities.screen) OutlinedCard {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("选择屏幕亮度 · ${(brightness*100).toInt()}%",style=MaterialTheme.typography.titleSmall)
                        Slider(value=brightness,onValueChange={brightness=it},enabled=ready && !s.busy,valueRange=.1f..1f)
                        TextButton(onClick={controller.setting("brightness",JsonPrimitive((brightness*100).toInt()))},enabled=ready && !s.busy) { Text("应用到设备") }
                    }
                }
                if(h.capabilities.vibration) SettingActions("设备震动",ready && !s.busy) { controller.setting("vibration",JsonPrimitive(it)) }
            }
        }
        if(s.previews.isNotEmpty()) Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("待核对的家园草稿",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            Text("草稿不会改变确认余额；连接后逐项核对，再提交给设备。",style=MaterialTheme.typography.bodySmall)
            s.previews.forEach { preview -> OutlinedCard {
                ListItem(headlineContent={Text(commandName(preview.kind))},supportingContent={Text(deviceTimestamp(preview.updatedAt))},trailingContent={TextButton(onClick={previewId=preview.id},enabled=!s.busy) { Text("核对") }})
            } }
        }
        val restored = s.outbox.filter { it.state == "RECONFIRM" }.sortedBy { it.commandSeq }
        if(restored.isNotEmpty()) Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("恢复操作需要逐条核对",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            Text("还有 ${restored.size} 项。先核对较早的操作；设备已执行的只接收结果，未执行的由你确认继续或安全撤销。",style=MaterialTheme.typography.bodySmall)
            restored.take(20).forEach { command -> OutlinedCard {
                ListItem(headlineContent={Text(runCatching { commandName(GameContent.json.decodeFromString<WorldCommand>(command.payload).kind.name) }.getOrDefault("恢复的家园操作"))},
                    supportingContent={Text("操作序号 ${command.commandSeq}")},
                    trailingContent={TextButton(onClick={restoredId=command.commandId},enabled=ready && !s.busy) { Text("核对") }})
            } }
            if(!ready) Text("连接原设备后可以核对。未确认期间，后续经营操作暂停。",style=MaterialTheme.typography.bodySmall)
        }
        if(s.outbox.isNotEmpty()) Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("设备确认记录",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            s.outbox.asReversed().take(20).forEach { command ->
                OutlinedCard { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    val kind=runCatching { GameContent.json.decodeFromString<WorldCommand>(command.payload).kind.name }.getOrDefault("家园操作")
                    Text(commandName(kind),fontWeight=FontWeight.SemiBold);Text(commandStatus(command.state),style=MaterialTheme.typography.bodyMedium)
                    command.result?.let { result -> val message=runCatching { GameContent.json.parseToJsonElement(result).jsonObject["message"]?.jsonPrimitive?.content }.getOrNull();Text(message?.takeIf { it.isNotBlank() } ?: result,style=MaterialTheme.typography.bodySmall) }
                } }
            }
            if(s.outbox.size>20) Text("显示最近 20 次操作，其余记录保留在备份中。",style=MaterialTheme.typography.bodySmall)
        }
        Text("档案备份",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
        Text("导出任务、历史、确认家园与待确认操作。导入先校验并展示概要，替换前自动保留当前档案。",style=MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick={export.launch("学伴启程_${controller.profile}_${AppController.today()}.studypal.json")},enabled=!s.busy) { Icon(Icons.Outlined.FileUpload,null);Spacer(Modifier.width(6.dp));Text("导出备份") }
            OutlinedButton(onClick={chooseImport.launch(arrayOf("application/json","application/octet-stream","*/*"))},enabled=!s.busy) { Icon(Icons.Outlined.FileDownload,null);Spacer(Modifier.width(6.dp));Text("导入备份") }
        }
        safetyPath?.let { Text("导入前安全备份已保存：\n$it",style=MaterialTheme.typography.bodySmall) }
        BackupSafetyPanel(controller)
        HorizontalDivider()
        ListItem(headlineContent={Text("减少动态效果")},supportingContent={Text("使用清晰的静态阶段变化，仍保留学习反馈。")},trailingContent={Switch(checked=s.lowMotion,onCheckedChange=controller::lowMotion)})
        DevelopmentTools(controller,onProfile)
        Spacer(Modifier.height(24.dp))
    }
    if(accepting && hello != null) AlertDialog(onDismissRequest={accepting=false},title={Text("接收此设备世界？")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("设备 ${hello.deviceId}\n世界 ${hello.worldId}\n纪元 ${hello.worldEpoch} · 版本 ${hello.worldRevision}")
        Text("手机将接收设备已有家园和记录。本地任务保留；随后同步的待学队列会替换设备缓存，已开始的学习继续使用原快照。")
    }},confirmButton={TextButton(onClick={accepting=false;controller.acceptDevice()},enabled=!s.busy) { Text("接收并同步") }},dismissButton={TextButton(onClick={accepting=false}) { Text("取消") }})
    if(unbinding && s.binding != null) AlertDialog(onDismissRequest={unbinding=false},title={Text("解除此设备的本地关联？")},text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("仅移除此 App 的设备关联并停止重连。任务、学习历史、确认家园和控制档案序号都会保留；不会清空硬件，也不会删除系统蓝牙配对。")
        Text(if(ready) "解除前将先同步并核验设备会话状态。" else "当前离线，无法完成最终同步；设备上尚未同步的记录仍留在硬件。")
        if(activeSession) Text("最后状态显示设备会话尚未结束，请结束并同步后再操作。",color=MaterialTheme.colorScheme.error)
        if(pendingCommands>0) Text("仍有 $pendingCommands 项操作待设备确认，请先连接并核对结果。",color=MaterialTheme.colorScheme.error)
        Text("重新连接同一世界需要再次确认。当前档案不能直接替换为另一台设备的世界。")
    }},confirmButton={TextButton(onClick={unbinding=false;controller.unbindDevice()},enabled=!s.busy && !activeSession && pendingCommands==0) { Text("确认解除关联") }},dismissButton={TextButton(onClick={unbinding=false}) { Text("保留关联") }})
    s.previews.find { it.id == previewId }?.let { preview -> PreviewReview(controller,preview,ready,{previewId=null}) }
    s.outbox.find { it.commandId == restoredId && it.state == "RECONFIRM" }?.let { command ->
        RestoredCommandReview(controller,command,ready,hello?.capabilities?.commandAbandon == true) { restoredId=null }
    }
    importPreview?.let { preview -> AlertDialog(onDismissRequest={importUri=null;importPreview=null},title={Text("确认替换当前档案")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("${profileName(preview.profile)} · ${deviceTimestamp(preview.createdAt)}\n${preview.taskCount} 个任务 · ${preview.occurrenceCount} 个实例\n${preview.sessionCount} 条学习记录 · ${preview.pendingCommandCount} 条待确认操作")
        Text(if(preview.worldIds.isEmpty()) "无已绑定世界" else preview.worldIds.joinToString("\n"))
        Text("将先保存当前档案的安全备份，再替换本地内容。备份中的消费请求不会自动重放；重连后先核对设备版本和结果。")
    }},confirmButton={TextButton(enabled=!s.busy,onClick={
        val uri=importUri ?: return@TextButton
        controller.action {
            val bytes=withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))).use(::readBackupBytes) }
            val result=controller.restoreBackup(bytes,preview.sha256)
            safetyPath=result.safetyBackupPath;importUri=null;importPreview=null;controller.report("档案已恢复；设备重新连接后将核对最新世界。")
        }
    }) { Text("备份当前并替换") }},dismissButton={TextButton(onClick={importUri=null;importPreview=null}) { Text("取消") }}) }
}

@Composable private fun SettingActions(title:String,enabled:Boolean,apply:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f));TextButton(onClick={apply(true)},enabled=enabled) { Text("开启") };TextButton(onClick={apply(false)},enabled=enabled) { Text("关闭") }
    }
}
@Composable private fun PreviewReview(controller:AppController,preview:PendingPreviewEntity,ready:Boolean,close:()->Unit) {
    val command=remember(preview.payload) { runCatching { GameContent.json.decodeFromString<WorldCommand>(preview.payload) }.getOrNull() }
    val catalog=controller.state.content?.catalog
    val label=command?.targetId?.let { id -> catalog?.buildings?.find { it.id==id }?.name ?: catalog?.items?.find { it.id==id }?.name ?: catalog?.plants?.find { it.id==id }?.name ?: id }
    AlertDialog(onDismissRequest=close,title={Text(commandName(preview.kind))},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(label ?: command?.partnerName ?: if(command?.kind==WorldCommandKind.APPLY_LAYOUT) "完整布局：${command.placements.size} 件装饰" else "保存的家园操作")
        command?.targetId?.let { id -> val building=catalog?.buildings?.find { it.id==id };val item=catalog?.items?.find { it.id==id };if(building!=null || item!=null) Text("费用：${building?.stardust ?: item?.stardust ?: 0} 星砂 + ${building?.materials ?: item?.materials ?: 0} 材料") }
        if(preview.originalRevision!=controller.state.world.revision) Text("设备世界已更新；将使用最新确认状态重新核验条件和费用。")
        if(!ready) Text("请先连接设备，再确认提交。")
        if(command==null) Text("草稿格式无法读取，可以删除此草稿。")
    }},confirmButton={TextButton(onClick={controller.submitPreview(preview);close()},enabled=ready && command!=null && !controller.state.busy) { Text("确认提交") }},dismissButton={Row { TextButton(onClick={controller.action("草稿已删除") { controller.outbox.clearPreview(preview.id);close() }},enabled=!controller.state.busy) { Text("删除草稿") };TextButton(onClick=close) { Text("保留") } }})
}
@Composable private fun RestoredCommandReview(controller:AppController,row:OutboxCommandEntity,ready:Boolean,canAbandon:Boolean,close:()->Unit) {
    val command=remember(row.payload) { runCatching { GameContent.json.decodeFromString<WorldCommand>(row.payload) }.getOrNull() }
    val catalog=controller.state.content?.catalog
    val target=command?.targetId
    val building=catalog?.buildings?.find { it.id == target }
    val item=catalog?.items?.find { it.id == target }
    AlertDialog(onDismissRequest=close,title={Text("核对恢复的${command?.kind?.name?.let(::commandName) ?: "操作"}")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("操作序号 ${row.commandSeq} · 原家园版本 ${row.requestRevision}")
        Text(building?.name ?: item?.name ?: catalog?.plants?.find { it.id == target }?.name ?: command?.partnerName ?: if(command?.kind == WorldCommandKind.APPLY_LAYOUT) "家园布局：${command.placements.size} 件装饰" else target ?: "任务完成声明")
        if(building != null || item != null) Text("费用：${building?.stardust ?: item?.stardust ?: 0} 星砂 + ${building?.materials ?: item?.materials ?: 0} 材料")
        Text("先查询原设备。如果已执行，核对结果后保留设备现状，不能撤回已完成的消费。")
        Text("若尚未执行，确认原操作会保留原请求全部内容交给设备核验；家园版本已变化时可能被拒绝，并保留草稿供重新查看。")
        Text(if(canAbandon) "撤销原操作会让设备保存该序号的拒绝结果，不扣资源；只有设备确认后才算撤销完成。" else "当前固件未报告安全撤销能力。可以保留操作或更新固件，不能直接跳过序号。")
        Text("暂时保留不会执行此操作，后续经营操作继续暂停。")
    }},confirmButton={TextButton(onClick={controller.resolveRestoredCommand(row.commandId,false);close()},enabled=ready && command != null && !controller.state.busy) { Text("确认原操作") }},
        dismissButton={Row {
            TextButton(onClick={controller.resolveRestoredCommand(row.commandId,true);close()},enabled=ready && canAbandon && command != null && !controller.state.busy) { Text("撤销原操作") }
            TextButton(onClick=close) { Text("暂时保留") }
        }})
}
private fun readBackupBytes(input:InputStream):ByteArray {
    val output=ByteArrayOutputStream();val buffer=ByteArray(16*1024);var total=0
    while(true) { val count=input.read(buffer);if(count<0) break;total+=count;require(total<=100_000_000) { "备份超过 100 MB 上限" };output.write(buffer,0,count) }
    return output.toByteArray()
}
private fun deviceTimestamp(millis:Long)=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
private fun profileName(profile:String)=when(profile) { "real"->"真实档案";"simulator"->"模拟档案";else->"演示档案" }
private fun sessionPhaseName(phase:String)=when(phase) { "IDLE"->"待机";"PREPARING"->"准备专注";"WAIT_DRAWER"->"等待关闭抽屉";"LOCKING"->"正在准备锁盒";"FOCUSING"->"专注中";"PAUSED"->"已暂停";"SETTLING"->"正在保存成果";"RESULT"->"本次学习已结束";"REST"->"休息中";"RECOVERY"->"正在恢复中断会话";"ERROR"->"设备需要处理";else->"设备状态：$phase" }
private fun commandName(kind:String)=when(kind) { "START_BUILD"->"建设目标";"SET_NEXT_PLANT"->"下轮植物";"START_CRAFT"->"制作装饰";"BUY_DECOR"->"购买装饰";"APPLY_LAYOUT"->"家园布置";"EQUIP_PARTNER"->"伙伴外观";"RENAME_PARTNER"->"伙伴名称";"CLAIM_TASK_COMPLETION"->"任务完成奖励";else->kind }
private fun commandStatus(state:String)=when(state) { "QUEUED"->"等待发送";"SENDING","SENT","AWAITING_RESULT"->"等待设备结果";"RECONCILE"->"重新连接后查询原请求结果";"CONFIRMED"->"设备已确认";"REJECTED"->"设备未批准，确认余额未改变";"RECONFIRM"->"从备份恢复，需重新与设备核验";"RESULT_EXPIRED"->"原结果已压缩，请以最新设备快照核对";"BUSY_SESSION"->"设备正在专注，会话后再确认";else->state }
