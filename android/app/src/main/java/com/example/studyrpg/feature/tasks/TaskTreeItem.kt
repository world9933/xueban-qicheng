package com.example.studyrpg.feature.tasks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable internal fun TaskTreeItem(
    row: TaskTreeRow, indentStep: Dp, flat: Boolean, trash: Boolean, busy: Boolean,
    auxiliary: String, rewardPending: Boolean,
    onToggle: () -> Unit, onOpen: () -> Unit, onComplete: (Boolean) -> Unit,
    onBatchComplete: (Boolean) -> Unit, onRestore: () -> Unit,
) {
    var menu by rememberSaveable(row.node.id) { mutableStateOf(false) }
    val levels=if(flat || trash) 0 else row.depth-1
    val guide=MaterialTheme.colorScheme.outlineVariant
    val expansion=if(row.expanded) "已展开" else "已折叠"
    val progress=row.childProgress?.let { "已完成子任务 ${it.completed} / ${it.total}" }
    Column(Modifier.fillMaxWidth().padding(top=if(row.rootGroupStart) 12.dp else 0.dp)) {
        Row(Modifier.fillMaxWidth().drawBehind {
            val step=indentStep.toPx()
            val stroke=1.dp.toPx()
            row.continuingAncestorLevels.forEach { level ->
                val x=(level+.5f)*step
                drawLine(guide,Offset(x,0f),Offset(x,size.height),stroke)
            }
            if(levels>0) {
                val x=(levels-.5f)*step
                val center=size.height/2
                drawLine(guide,Offset(x,0f),Offset(x,if(row.lastSibling) center else size.height),stroke)
                drawLine(guide,Offset(x,center),Offset(levels*step,center),stroke)
            }
        }.padding(start=indentStep*levels).testTag("task-row-${row.node.id}"),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).testTag("task-leading-${row.node.id}"),contentAlignment=Alignment.Center) {
                when {
                    trash -> IconButton(onClick=onRestore,enabled=!busy,modifier=Modifier.size(48.dp)) { Icon(Icons.Outlined.Restore,"恢复${row.title}") }
                    row.isParent -> IconButton(onClick=if(flat) onOpen else onToggle,modifier=Modifier.size(48.dp).testTag("task-status-${row.node.id}").semantics { stateDescription=if(flat) "父任务搜索结果" else expansion }) {
                        Icon(if(!flat && row.expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                            if(flat) "查看${row.title}详情" else "${if(row.expanded) "折叠" else "展开"}${row.title}子任务")
                    }
                    else -> Checkbox(row.completed,onCheckedChange=onComplete,enabled=!busy,modifier=Modifier.size(48.dp).testTag("task-status-${row.node.id}").semantics {
                        contentDescription="${row.title}完成状态"
                        stateDescription=if(row.completed) "已完成" else "未完成"
                    })
                }
            }
            Column(Modifier.weight(1f).heightIn(min=48.dp)
                .clickable(enabled=!trash,onClickLabel=if(row.isParent && !flat) "${if(row.expanded) "折叠" else "展开"}子任务" else "查看任务详情",onClick=if(row.isParent && !flat) onToggle else onOpen)
                .padding(vertical=10.dp).semantics { if(row.isParent && !flat) stateDescription="$expansion，$progress" },verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(row.title,Modifier.testTag("task-title-${row.node.id}"),style=MaterialTheme.typography.bodyLarge,
                    fontWeight=if(row.isParent) FontWeight.SemiBold else FontWeight.Normal,
                    color=if(row.isParent || !row.completed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines=2,overflow=TextOverflow.Ellipsis,textDecoration=if(row.completed && !row.isParent) TextDecoration.LineThrough else null)
                progress?.let { Text(it,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                row.breadcrumb?.let { Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                if(auxiliary.isNotEmpty()) Text(auxiliary,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(rewardPending) Text("已完成，奖励待核对",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.secondary)
            }
            Box(Modifier.size(48.dp),contentAlignment=Alignment.Center) {
                if(!trash) {
                    IconButton(onClick={menu=true},modifier=Modifier.size(48.dp).testTag("task-more-${row.node.id}")) { Icon(Icons.Outlined.MoreHoriz,"${row.title}的更多操作") }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        DropdownMenuItem(text={Text("查看详情")},onClick={menu=false;onOpen()})
                        if(row.isParent) DropdownMenuItem(text={Text(if(row.completed) "重新打开全部子任务" else "完成全部子任务")},enabled=!busy,
                            onClick={menu=false;onBatchComplete(!row.completed)})
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(start=indentStep*levels+48.dp),color=guide.copy(alpha=.55f))
    }
}
