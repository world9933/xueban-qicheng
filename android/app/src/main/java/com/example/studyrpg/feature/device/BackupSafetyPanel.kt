package com.example.studyrpg.feature.device

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.studyrpg.app.AppController
import com.example.studyrpg.core.backup.BackupPreview
import com.example.studyrpg.core.backup.SafetyBackupFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Offers recovery without asking the Android document picker to expose app-private files. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun BackupSafetyPanel(controller: AppController) {
    val context=LocalContext.current
    var files by remember(controller) { mutableStateOf(emptyList<SafetyBackupFile>()) }
    var failure by remember(controller) { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable(controller.profile) { mutableStateOf(false) }
    var exportName by rememberSaveable(controller.profile) { mutableStateOf<String?>(null) }
    var selectedName by rememberSaveable(controller.profile) { mutableStateOf<String?>(null) }
    var preview by remember(controller) { mutableStateOf<BackupPreview?>(null) }
    val busy=controller.state.busy
    val formatter=remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()) }
    LaunchedEffect(controller,busy) {
        if(!busy) try { files=controller.backup.listSafetyBackups();failure=null }
        catch(e:CancellationException) { throw e }
        catch(e:Exception) { failure=e.message ?: "无法读取安全副本" }
    }
    LaunchedEffect(controller,selectedName) {
        preview=null
        selectedName?.let { name ->
            try { preview=controller.backup.preview(controller.backup.readSafetyBackup(name)) }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { selectedName=null;controller.report(e.message ?: "安全副本校验失败，当前档案未改变") }
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val name=exportName;exportName=null
        if(uri != null && name != null) controller.action("导入前安全副本已导出，可通过“导入备份”恢复") {
            val bytes=controller.backup.readSafetyBackup(name)
            withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")) { "无法打开所选文件" }.use { it.write(bytes);it.flush() }
            }
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        TextButton(onClick={expanded=!expanded},enabled=!busy) { Text("导入前安全副本（${files.size}）${if(expanded) " · 收起" else " · 查看"}") }
        if(expanded) {
            Text("每次替换档案前都会保留当前数据。可以导出保存，也可以先查看内容再确认恢复。",style=MaterialTheme.typography.bodySmall)
            failure?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            if(files.isEmpty() && failure == null) Text("当前档案还没有导入前安全副本。",style=MaterialTheme.typography.bodyMedium)
            files.forEach { file ->
                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(formatter.format(Instant.ofEpochMilli(file.createdAt)),style=MaterialTheme.typography.titleSmall)
                    Text("${(file.sizeBytes+1023)/1024} KB · 当前${when(controller.profile) { "real"->"真实";"simulator"->"模拟器";else->"演示" }}档案",style=MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick={exportName=file.name;export.launch("学伴启程_安全副本_${file.createdAt}.studypal.json")},enabled=!busy) { Text("导出副本") }
                        OutlinedButton(onClick={selectedName=file.name},enabled=!busy && selectedName==null) { Text("查看并恢复") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    preview?.let { snapshot ->
        AlertDialog(onDismissRequest={if(!busy) { selectedName=null;preview=null }},title={Text("恢复这份安全副本？")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(formatter.format(Instant.ofEpochMilli(snapshot.createdAt)))
                Text("${snapshot.taskCount} 项任务 · ${snapshot.occurrenceCount} 个实例 · ${snapshot.sessionCount} 条学习记录")
                Text("世界：${snapshot.worldIds.joinToString().ifBlank { "尚未关联设备世界" }}")
                Text("将替换当前档案，并先为现在的数据再创建一份安全副本。恢复的消费请求需要重新核对设备，不会自动扣费。")
            }
        },confirmButton={TextButton(onClick={
            val name=selectedName ?: return@TextButton
            controller.action("安全副本已恢复；连接设备后请核对最新状态") {
                val bytes=controller.backup.readSafetyBackup(name)
                controller.restoreBackup(bytes,snapshot.sha256)
                selectedName=null;preview=null
            }
        },enabled=!busy) { Text("备份当前并恢复") }},dismissButton={TextButton(onClick={selectedName=null;preview=null},enabled=!busy) { Text("取消") }})
    }
}
