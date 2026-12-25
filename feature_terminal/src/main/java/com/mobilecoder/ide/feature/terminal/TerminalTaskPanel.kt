package com.mobilecoder.ide.feature.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mobilecoder.ide.core.storage.TerminalTask

/**
 * 终端任务列表（位于终端渲染区与按键 / 输入区之间）：
 * 头部常驻显示条数，点击展开 / 收起；展开后限高滚动，终端区相应缩小。
 *
 * 每条任务展示预览与三个动作（发送 / 删除 / 更多），复制、取回编辑、上移、下移收进「更多」菜单，
 * 发送与排序都不自动触发其它任务；取回编辑会把任务移回输入框并聚焦；
 * 已发送任务带勾选标识，点击任务预览可查看全文（长命令不再只能看截断预览）。
 */
@Composable
internal fun TerminalTaskPanel(
    tasks: List<TerminalTask>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onMoveUp: (Int) -> Unit,
    onMoveDown: (Int) -> Unit,
    onEdit: (Int) -> Unit,
    onCopy: (Int) -> Unit,
    onSend: (Int) -> Unit,
    onDelete: (Int) -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxListHeight = (screenHeightDp * 0.3f).dp.coerceIn(120.dp, 240.dp)
    var viewingTaskText by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "任务列表",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = tasks.size.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = if (tasks.isNotEmpty()) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(modifier = Modifier.weight(1f))
            if (expanded && tasks.isNotEmpty()) {
                TextButton(
                    onClick = onClearAll,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) {
                    Text(
                        text = "清空",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起任务列表" else "展开任务列表",
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .size(20.dp)
                    .graphicsLayer { rotationZ = if (expanded) 180f else 0f },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            if (tasks.isEmpty()) {
                Text(
                    text = "暂无任务",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxListHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    tasks.forEachIndexed { index, task ->
                        TerminalTaskRow(
                            index = index,
                            task = task,
                            lastIndex = tasks.lastIndex,
                            onMoveUp = { onMoveUp(index) },
                            onMoveDown = { onMoveDown(index) },
                            onEdit = { onEdit(index) },
                            onCopy = { onCopy(index) },
                            onSend = { onSend(index) },
                            onDelete = { onDelete(index) },
                            onView = { viewingTaskText = task.text },
                        )
                        if (index < tasks.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 40.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }
        }
    }

    viewingTaskText?.let { text ->
        TerminalTaskDetailDialog(taskText = text, onDismiss = { viewingTaskText = null })
    }
}

@Composable
private fun TerminalTaskRow(
    index: Int,
    task: TerminalTask,
    lastIndex: Int,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onSend: () -> Unit,
    onDelete: () -> Unit,
    onView: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 1.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${index + 1}",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.End,
            modifier = Modifier.width(22.dp),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(onClickLabel = "查看全文", onClick = onView)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (task.sent) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "已发送",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(14.dp),
                )
            }
            Text(
                // 多行任务：换行符显示成 ⏎，单行预览里看清块结构（与历史命令下拉一致）
                text = task.text.replace("\n", " ⏎ "),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = if (task.sent) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        TaskActionButton(
            icon = Icons.AutoMirrored.Filled.Send,
            contentDescription = "发送第 ${index + 1} 条任务",
            tint = MaterialTheme.colorScheme.primary,
            onClick = onSend,
        )
        TaskActionButton(
            icon = Icons.Default.Delete,
            contentDescription = "删除第 ${index + 1} 条任务",
            onClick = onDelete,
        )
        Box {
            TaskActionButton(
                icon = Icons.Default.MoreVert,
                contentDescription = "更多操作第 ${index + 1} 条任务",
                onClick = { menuOpen = true },
            )
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                DropdownMenuItem(
                    text = { Text("复制") },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onCopy()
                    },
                )
                DropdownMenuItem(
                    text = { Text("编辑") },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onEdit()
                    },
                )
                DropdownMenuItem(
                    text = { Text("上移") },
                    leadingIcon = { Icon(Icons.Default.ArrowUpward, contentDescription = null) },
                    enabled = index > 0,
                    onClick = {
                        menuOpen = false
                        onMoveUp()
                    },
                )
                DropdownMenuItem(
                    text = { Text("下移") },
                    leadingIcon = { Icon(Icons.Default.ArrowDownward, contentDescription = null) },
                    enabled = index < lastIndex,
                    onClick = {
                        menuOpen = false
                        onMoveDown()
                    },
                )
            }
        }
    }
}

@Composable
private fun TaskActionButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(32.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(17.dp),
            tint = if (enabled) {
                tint
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
            },
        )
    }
}
