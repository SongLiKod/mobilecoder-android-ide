package com.mobilecoder.ide.feature.build

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilecoder.ide.core.common.theme.LocalAppPalette
import com.mobilecoder.ide.core.common.ui.EmptyState
import com.mobilecoder.ide.core.common.ui.SectionHeader
import com.mobilecoder.ide.core.storage.AppStorage
import com.mobilecoder.ide.core.storage.ProjectMeta
import com.mobilecoder.ide.core.storage.SigningKeyMeta
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * PRD 2.7「构建与运行」页面 —— **多项目类型**：按 [detectProject] 识别的类型
 * 动态匹配语言 / 环境 / 构建命令（安卓 Gradle APK、纯 JVM JAR、npm dist、
 * 静态 HTML / 未识别类型源码打包），**所有项目都能产出可下载 / 分享的产物**。
 *
 * 布局（Column，不加 bottomBar，由 app 的 Scaffold 提供底部导航）：
 *  0. 项目头卡（工程名/路径 + 环境就绪徽标 → [onOpenEnvironment] + 类型/所需环境/产物摘要一行，
 *     合并原「环境状态条 + 工程信息 + 类型徽标」三块，环境信息只说一遍）
 *  1. 补充引导卡（Flutter / Python 等 hint，仅有提示时显示）
 *  2. 构建选项行（变体[仅安卓] + Clean + 高级选项[仅 Gradle]，可展开附加任务输入）
 *  3. 主按钮：开始/取消构建（满宽，构建中为警示色）
 *  4. 阶段进度 + 状态行 + 内存仪表（**仅构建中 / 有结果时显示**，空闲态不占位）
 *  5. 实时日志（自动滚动 / 暂停 / 清空 / 复制）
 *  6. 错误列表（可折叠，点击记录跳转）
 *  7. 构建产物（APK：安装 · 全部：分享 / 下载 / 复制路径 / 打开目录）
 *  8. 构建历史（可折叠）
 *
 * 本页是路由页（壳层统一渲染返回栏 + 「构建与运行」标题），因此**不自带**路由级
 * 返回栏 / 页面大标题；提示类反馈统一走页面内 [SnackbarHostState]（无 Toast）。
 *
 * 颜色全部取自 [LocalAppPalette] / MaterialTheme.colorScheme（PRD 2.1 日志高亮随主题）。
 */
@Composable
fun BuildScreen(
    projectPath: String,
    onOpenEnvironment: (startOnMarket: Boolean) -> Unit = {},
    onOpenSigning: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalAppPalette.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val projectDir = remember(projectPath) { File(projectPath) }
    val profile = remember(projectPath) { detectProject(projectDir) }
    val usesGradle = profile.usesGradle

    val state by BuildRunner.state.collectAsStateWithLifecycle()
    val logs by BuildRunner.logs.collectAsStateWithLifecycle()
    val phase by BuildRunner.phase.collectAsStateWithLifecycle()
    val progress by BuildRunner.progress.collectAsStateWithLifecycle()
    val memory by BuildRunner.memory.collectAsStateWithLifecycle()
    val errors by BuildRunner.errors.collectAsStateWithLifecycle()
    val artifacts by BuildRunner.artifacts.collectAsStateWithLifecycle()
    val history by BuildRunner.history.collectAsStateWithLifecycle()
    val envStatus by BuildEnvironment.status.collectAsStateWithLifecycle()
    val signingKeys by AppStorage.signingKeys.keys.collectAsStateWithLifecycle()
    var projectMeta by remember(projectPath) { mutableStateOf<ProjectMeta?>(null) }

    LaunchedEffect(projectPath, signingKeys) {
        runCatching { AppStorage.signingKeys.refresh() }
        projectMeta = runCatching { AppStorage.projects.findByAbsolutePath(projectPath) }.getOrNull()
    }

    var variant by rememberSaveable(projectPath) { mutableStateOf("debug") }
    var clean by rememberSaveable { mutableStateOf(false) }
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    var showErrors by rememberSaveable { mutableStateOf(true) }
    var showArtifacts by rememberSaveable { mutableStateOf(true) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var extraTasksText by rememberSaveable { mutableStateOf("") }
    var selectedError by remember { mutableStateOf<BuildError?>(null) }
    var elapsedMs by remember { mutableStateOf(0L) }

    // 页面内本地 Snackbar：所有 hint / 结果反馈统一走这里（不用 Toast）
    val snackbarHostState = remember { SnackbarHostState() }
    val showHint: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    LaunchedEffect(projectPath) {
        BuildRunner.init(context)
        BuildRunner.openProject(projectDir)
        runCatching { BuildEnvironment.refresh(context, projectDir) }
        runCatching { variant = AppStorage.preferences.buildVariant() }
    }

    val running = state is BuildState.Running || state is BuildState.Preparing

    // 计时：构建中每秒刷新一次耗时
    LaunchedEffect(state) {
        val task = (state as? BuildState.Running)?.task
        elapsedMs = 0L
        if (task != null) {
            while (true) {
                elapsedMs = System.currentTimeMillis() - task.startedAt
                delay(1000)
            }
        }
    }

    // 日志自动滚动到底部
    val listState = rememberLazyListState()
    LaunchedEffect(logs.size) {
        if (autoScroll && logs.isNotEmpty()) listState.animateScrollToItem(logs.size - 1)
    }

    Box(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {

            // ---------------- 项目头卡：工程信息 + 环境徽标（→ 环境中心）+ 类型/产物摘要 ----------------
            ProjectHeaderCard(
                projectName = projectDir.name.ifBlank { projectPath },
                projectPath = projectPath,
                profile = profile,
                status = envStatus,
                onOpenEnvironment = { onOpenEnvironment(false) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            profile.hint?.let { hint -> HintCard(hint = hint) }
            if (profile.kind == ProjectKind.ANDROID_APP) {
                BuildSigningRow(
                    projectMeta = projectMeta,
                    signingKeys = signingKeys,
                    onClick = onOpenSigning,
                )
            }

            // ---------------- 构建选项行：变体（仅安卓）+ Clean + 高级选项（仅 Gradle） ----------------
            if (usesGradle) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (profile.kind == ProjectKind.ANDROID_APP) {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                            listOf("debug" to "Debug", "release" to "Release").forEachIndexed { index, (value, label) ->
                                SegmentedButton(
                                    selected = variant == value,
                                    onClick = { if (!running) variant = value },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    } else {
                        // 纯 JVM：无变体概念，右侧对齐 Clean / 高级
                        Spacer(Modifier.weight(1f))
                    }
                    FilterChip(
                        selected = clean,
                        onClick = { if (!running) clean = !clean },
                        label = { Text("Clean") },
                    )
                    TextButton(onClick = { showAdvanced = !showAdvanced }) {
                        Text(
                            text = if (showAdvanced) "收起高级" else "高级选项",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                if (showAdvanced) {
                    OutlinedTextField(
                        value = extraTasksText,
                        onValueChange = { if (!running) extraTasksText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        enabled = !running,
                        singleLine = true,
                        label = { Text("附加 Gradle 任务（可选，空格分隔）") },
                        placeholder = { Text("例如：lint test") },
                        textStyle = MaterialTheme.typography.bodySmall,
                    )
                } else if (extraTasksText.isNotBlank()) {
                    Text(
                        text = "附加任务：${BuildRunner.parseExtraTasks(extraTasksText).joinToString(" ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }

            // ---------------- 主按钮：开始 / 取消（满宽易点按，构建中为警示色） ----------------
            Button(
                onClick = {
                    if (running) {
                        BuildRunner.cancel()
                    } else {
                        scope.launch {
                            runCatching { AppStorage.preferences.setBuildVariant(variant) }
                            val ok = BuildRunner.startBuild(
                                BuildRequest(
                                    projectDir = projectDir,
                                    variant = variant,
                                    clean = clean,
                                    extraTasks = BuildRunner.parseExtraTasks(extraTasksText),
                                ),
                            )
                            if (!ok) showHint("构建未能启动：请稍后重试（可能已有构建在进行）")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                colors = if (running) {
                    ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF000000 or palette.logError.rgb),
                        contentColor = Color.White,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Icon(
                    imageVector = if (running) Icons.Default.Close else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 4.dp),
                )
                Text(
                    text = when {
                        running && profile.kind == ProjectKind.ZIP_PACKAGE -> "取消打包"
                        running -> "取消构建"
                        profile.kind == ProjectKind.ZIP_PACKAGE -> "打包项目"
                        profile.kind == ProjectKind.NODE -> "开始构建"
                        else -> "开始构建"
                    },
                )
            }

            // ---------------- 阶段进度 + 状态 + 内存（仅构建中 / 有结果时显示，空闲不占位） ----------------
            if (state != BuildState.Idle) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    color = when (state) {
                        is BuildState.Success -> Color(0xFF000000 or palette.success.rgb)
                        is BuildState.Failed -> Color(0xFF000000 or palette.logError.rgb)
                        else -> MaterialTheme.colorScheme.primary
                    },
                )
                StatusLine(state = state, phase = phase, elapsedMs = elapsedMs)
                if (memory != null) {
                    MemoryGauge(
                        sample = memory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                    )
                }
            }

            // ---------------- 实时日志 ----------------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "实时日志（${logs.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { autoScroll = !autoScroll }) {
                    Icon(
                        imageVector = if (autoScroll) Icons.Default.Pause else Icons.Default.ArrowDownward,
                        contentDescription = if (autoScroll) "暂停自动滚动" else "恢复自动滚动",
                        tint = if (autoScroll) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(logs.joinToString("\n") { it.text }))
                        showHint("已复制全部日志（${logs.size} 行）")
                    },
                    enabled = logs.isNotEmpty(),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "复制全部日志")
                }
                IconButton(onClick = { BuildRunner.clearLogs() }, enabled = logs.isNotEmpty()) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "清空日志")
                }
            }

            LogPane(
                logs = logs,
                listState = listState,
                palette = palette,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )

            // ---------------- 底部：错误 / 产物 / 历史（可折叠，内部滚动） ----------------
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (errors.isNotEmpty()) {
                    SectionHeader(
                        title = "错误定位（${errors.size}）",
                        action = {
                            IconButton(onClick = { showErrors = !showErrors }) {
                                Icon(
                                    imageVector = if (showErrors) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (showErrors) "收起错误" else "展开错误",
                                )
                            }
                        },
                    )
                    if (showErrors) {
                        errors.takeLast(50).forEach { error ->
                            ErrorRow(
                                error = error,
                                selected = selectedError == error,
                                onClick = {
                                    selectedError = error
                                    BuildRunner.requestJump(error)
                                    showHint(
                                        if (error.inProject) {
                                            "已记录跳转目标：${error.location}"
                                        } else {
                                            "该文件不在工程内，无法跳转：${error.location}"
                                        },
                                    )
                                },
                            )
                        }
                    }
                    HorizontalDivider()
                }

                if (artifacts.isNotEmpty() || state is BuildState.Success) {
                    SectionHeader(
                        title = "构建产物（${artifacts.size}）",
                        action = {
                            IconButton(onClick = { showArtifacts = !showArtifacts }) {
                                Icon(
                                    imageVector = if (showArtifacts) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (showArtifacts) "收起产物" else "展开产物",
                                )
                            }
                        },
                    )
                    if (showArtifacts) {
                        if (artifacts.isEmpty()) {
                            Text(
                                text = "本次构建未发现产物" +
                                    if (profile.kind == ProjectKind.NODE) "（未找到 dist / out / build 目录）" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            artifacts.forEach { artifact ->
                                ArtifactRow(
                                    artifact = artifact,
                                    onHint = { showHint(it) },
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                }

                if (history.isNotEmpty()) {
                    SectionHeader(
                        title = "构建历史（${history.size}）",
                        action = {
                            IconButton(onClick = { showHistory = !showHistory }) {
                                Icon(
                                    imageVector = if (showHistory) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (showHistory) "收起历史" else "展开历史",
                                )
                            }
                        },
                    )
                    if (showHistory) {
                        history.forEach { entry -> HistoryRow(entry) }
                    }
                }

                Spacer(Modifier.height(8.dp))
            }
        }

        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

// ---------------------------------------------------------------------------
// 组件
// ---------------------------------------------------------------------------

/**
 * 项目头卡：工程名 / 路径 + 环境就绪徽标（[EnvBadge] + 箭头 → [onOpenEnvironment]）
 * + 类型 / 所需环境 / 产物一行摘要。
 *
 * 合并了原「环境状态条 + 工程信息行 + 项目类型徽标」三块，环境信息只出现一次；
 * 例：`测试` + `就绪 2/2 ›`，第二行 `Vue / Vite（Node.js） · Node.js✓ · Linux 环境✓ · 产物：dist 压缩包`。
 */
@Composable
private fun ProjectHeaderCard(
    projectName: String,
    projectPath: String,
    profile: ProjectProfile,
    status: EnvStatus?,
    onOpenEnvironment: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = projectName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = projectPath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // 徽标 + 箭头：整块可点，进入环境中心（≥40dp 触控高度）
                Row(
                    modifier = Modifier
                        .clickable(onClick = onOpenEnvironment)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EnvBadge(status = status)
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = "进入环境中心",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = profileSummary(profile = profile, status = status),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 头卡第二行摘要：`类型 · 所需环境就绪态 · 产物：xxx`（环境取实际体检项，含按需追加的 Linux）。 */
private fun profileSummary(profile: ProjectProfile, status: EnvStatus?): String = buildString {
    append(profile.displayName)
    append(" · ")
    // 已出体检结果 → 用实际体检项（含 withLinuxIfNeeded 追加的 Linux）；否则退回类型声明的需求
    val items = status?.items.orEmpty()
    val required = if (status != null) items.map { it.kind } else profile.requiredEnv
    when {
        required.isEmpty() -> append("无需编译环境")
        status == null -> {
            append("需要 ")
            append(required.joinToString(" · ") { it.title })
            append("（检测中）")
        }
        else -> append(items.joinToString(" · ") { "${it.kind.title}${if (it.ready) "✓" else "✗"}" })
    }
    append(" · 产物：")
    append(profile.artifactLabel)
}

/** 项目当前生效的 Android 签名（关联证书 > 跟随默认 > 不使用 / 未配置）。 */
@Composable
private fun BuildSigningRow(
    projectMeta: ProjectMeta?,
    signingKeys: List<SigningKeyMeta>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultKey = signingKeys.firstOrNull { it.isActive }
    val bound = projectMeta?.signingKeyId.orEmpty()
    val disabled = bound == ProjectMeta.SIGNING_NONE
    val effective: SigningKeyMeta? = when {
        disabled -> null
        bound.isNotBlank() -> signingKeys.firstOrNull { it.id == bound }
        else -> defaultKey
    }
    val status = when {
        disabled -> "不使用自动签名"
        effective != null -> "${effective.name.ifBlank { effective.alias }}（${if (bound.isNotBlank()) "项目关联" else "默认"}）"
        else -> "未配置签名"
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "签名：$status",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (effective != null) "Release / Debug 均使用此证书打包" else "点击管理签名证书",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = "管理签名证书",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 补充引导卡（Flutter / Python / 未识别类型等的完整构建提示）。 */
@Composable
private fun HintCard(hint: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "提示",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 环境就绪徽标：就绪绿 / 缺失红（随主题调色板），带就绪计数（如「就绪 4/4」）；
 * 纯打包类项目（无所需组件）显示绿色「无需环境」；尚未完成体检显示「检测中」。
 */
@Composable
private fun EnvBadge(status: EnvStatus?) {
    val palette = LocalAppPalette.current
    // 取一份非委托的局部引用，便于 null 判定后的智能转换
    val current: EnvStatus? = status
    val items = current?.items.orEmpty()
    val readyCount = items.count { it.ready }
    val noEnv = current != null && items.isEmpty()
    val color = when {
        current == null -> MaterialTheme.colorScheme.onSurfaceVariant
        noEnv || current.ready -> Color(0xFF000000 or palette.success.rgb)
        else -> Color(0xFF000000 or palette.logError.rgb)
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = when {
                    current == null -> "…"
                    noEnv || current.ready -> "●"
                    else -> "▲"
                },
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
            Text(
                text = when {
                    current == null -> "检测中"
                    noEnv -> "无需环境"
                    current.ready -> "就绪 $readyCount/${items.size}"
                    else -> "缺 ${items.size - readyCount}/${items.size}"
                },
                style = MaterialTheme.typography.labelMedium,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** 内存仪表：构建期增长 / 用户设定上限（PRD 内存管控）。 */
@Composable
private fun MemoryGauge(sample: MemorySample?, modifier: Modifier = Modifier) {
    val palette = LocalAppPalette.current
    val ratio = sample?.gauge ?: 0f
    val color = when {
        sample == null -> MaterialTheme.colorScheme.primary
        ratio >= 1f -> Color(0xFF000000 or palette.logError.rgb)
        ratio >= 0.8f -> Color(0xFF000000 or palette.logWarn.rgb)
        else -> Color(0xFF000000 or palette.success.rgb)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "内存",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (sample == null) {
                    "未采样 / 限制 — MB"
                } else {
                    "构建期 +${sample.buildUsedMb} MB / 限制 ${sample.limitMb} MB · 系统 ${(sample.usedRatio * 100).toInt()}%"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LinearProgressIndicator(
            progress = { ratio },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

/** 阶段状态行（待命 / 准备中 / 构建中耗时 / 成功 / 失败原因）。 */
@Composable
private fun StatusLine(state: BuildState, phase: String, elapsedMs: Long) {
    val palette = LocalAppPalette.current
    val (text, color) = when (state) {
        BuildState.Idle -> phase to MaterialTheme.colorScheme.onSurfaceVariant
        is BuildState.Preparing -> state.message to MaterialTheme.colorScheme.primary
        is BuildState.Running -> "${state.task.label} · 已用 ${formatDuration(elapsedMs)}" to
            MaterialTheme.colorScheme.primary
        is BuildState.Success ->
            "构建成功 · ${state.artifacts.size} 个产物 · 耗时 ${formatDuration(state.durationMs)}" to
                Color(0xFF000000 or palette.success.rgb)
        is BuildState.Failed -> state.message to Color(0xFF000000 or palette.logError.rgb)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

/** 日志面板：等宽字体 + 级别着色。 */
@Composable
private fun LogPane(
    logs: List<BuildLogLine>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    palette: com.mobilecoder.ide.core.common.theme.AppPalette,
    modifier: Modifier = Modifier,
) {
    if (logs.isEmpty()) {
        Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyState(
                title = "暂无构建日志",
                subtitle = "点击「开始构建」后实时输出编译日志",
            )
        }
        return
    }
    LazyColumn(state = listState, modifier = modifier) {
        items(logs, key = { it.id }) { line ->
            Text(
                text = line.text,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                ),
                color = logColor(line.level, palette, MaterialTheme.colorScheme.onSurface),
            )
        }
    }
}

private fun logColor(
    level: BuildLogLevel,
    palette: com.mobilecoder.ide.core.common.theme.AppPalette,
    fallback: Color,
): Color = when (level) {
    BuildLogLevel.ERROR -> Color(0xFF000000 or palette.logError.rgb)
    BuildLogLevel.WARN -> Color(0xFF000000 or palette.logWarn.rgb)
    BuildLogLevel.SUCCESS -> Color(0xFF000000 or palette.success.rgb)
    BuildLogLevel.INPUT -> Color(0xFF000000 or palette.primary.rgb)
    BuildLogLevel.INFO -> fallback
}

/** 错误条目：文件:行:消息，点击记录跳转目标。 */
@Composable
private fun ErrorRow(
    error: BuildError,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalAppPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(6.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = Color(0xFF000000 or palette.logError.rgb),
                modifier = Modifier.padding(top = 2.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = error.location,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (error.inProject) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = error.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 产物行：名称 / 模块 / 变体 / 大小 / 时间 + 按类型可用的动作（安装·分享·下载·路径·目录）。 */
@Composable
private fun ArtifactRow(
    artifact: BuildArtifact,
    onHint: (String) -> Unit,
) {
    val context = LocalContext.current
    val file = remember(artifact.path) { File(artifact.path) }
    val isApk = remember(artifact.name) { ApkActions.isApk(file) }
    val time = remember(artifact.modifiedAt) {
        SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(artifact.modifiedAt))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = artifact.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${artifact.variant} · ${humanSize(artifact.size)} · $time",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = if (artifact.module.isBlank()) artifact.path else "${artifact.module} · ${artifact.path}",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (artifact.unsigned) {
            Text(
                text = "未签名 APK：无法直接安装，请配置签名或改用 Debug 构建",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF000000 or LocalAppPalette.current.logWarn.rgb),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            if (isApk) {
                TextButton(onClick = {
                    onHint(ApkActions.install(context, file) ?: "已发起安装：${artifact.name}")
                }) { Text("安装") }
            }
            TextButton(onClick = {
                onHint(ApkActions.share(context, file) ?: "已打开分享面板：${artifact.name}")
            }) { Text("分享") }
            TextButton(onClick = {
                onHint(ApkActions.download(context, file) ?: "已保存到 下载/MobileCoder/${artifact.name}")
            }) { Text("下载") }
            TextButton(onClick = {
                onHint(ApkActions.copyPath(context, file) ?: "路径已复制")
            }) { Text("路径") }
            TextButton(onClick = {
                onHint(ApkActions.openDirectory(context, file.parentFile ?: file) ?: "已打开所在目录")
            }) { Text("目录") }
        }
    }
}

/** 历史行：时间 / 变体 / 耗时 / 结果 / APK。 */
@Composable
private fun HistoryRow(entry: BuildHistoryEntry) {
    val palette = LocalAppPalette.current
    val time = remember(entry.time) {
        SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(entry.time))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = time,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = entry.variant,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = formatDuration(entry.durationMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = if (entry.success) "成功" else "失败",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (entry.success) {
                Color(0xFF000000 or palette.success.rgb)
            } else {
                Color(0xFF000000 or palette.logError.rgb)
            },
        )
        Text(
            text = entry.apkPath.ifBlank { entry.message },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun humanSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
