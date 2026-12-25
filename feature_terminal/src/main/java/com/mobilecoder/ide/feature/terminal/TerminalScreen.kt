package com.mobilecoder.ide.feature.terminal

import android.app.Activity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilecoder.ide.core.common.theme.AppPalette
import com.mobilecoder.ide.core.common.theme.LocalAppPalette
import com.mobilecoder.ide.core.common.ui.AppAlertDialog
import com.mobilecoder.ide.core.common.ui.EmptyState
import com.mobilecoder.ide.core.common.ui.isImeVisible
import com.mobilecoder.ide.core.storage.AppStorage
import com.mobilecoder.ide.core.storage.HistoryStore
import com.mobilecoder.ide.core.storage.TerminalTask
import com.mobilecoder.ide.core.storage.TerminalTaskStore
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 手势长按阈值（ms，Android/Compose 默认值）：超过即视为选区拖动而非滚轮。 */
private const val LONG_PRESS_TIMEOUT_MS = 500L

/**
 * 内联瞬时提示（替代 Toast / 弹窗）：显示在命令输入行正上方，
 * [durationMs] 毫秒后自动消失；[seq] 只用于让重复文案也能重触发计时。
 */
private data class InlineHint(
    val text: String,
    val isError: Boolean,
    val durationMs: Long,
    val seq: Int,
)

/**
 * 程序化改写输入框（粘贴 / 历史回填 / 换行键）的统一出口：
 * 剥 `\r`、截 4000 字，并把光标钉在末尾。
 *
 * BasicTextField 外部改 String 值时内部光标不会跟着走（停在原位，多为 0），
 * 用户接着打字会插到最前面（真机反馈）。改成 [TextFieldValue] 后由这里
 * 显式指定 selection，保证粘贴 / 历史选择后光标在文本末尾。
 */
internal fun programmaticInput(next: String): TextFieldValue {
    val text = next.filter { it != '\r' }.take(4000)
    return TextFieldValue(text = text, selection = TextRange(text.length))
}

/**
 * PRD 2.3「内置终端」页面。
 *
 * 布局：会话标签行 → 终端渲染区（weight 1）→ 任务列表（可折叠）→ 按键行 → 命令输入框。
 * 不添加 bottomBar（外层 app 已有底部导航）。
 *
 *  - 多终端并行：标签切换（TerminalManager 进程级单例持有，导航切换不丢数据）；
 *  - 自动绑定项目路径：进入页面即把会话 cwd 建到 projectPath；
 *  - 终端配色全部来自 [LocalAppPalette] 的 terminal* 字段 / MaterialTheme（深浅色自动切换）；
 *  - 长按选中复制（SelectionContainer）、scrollback 竖向滚动 + 自动贴底；
 *  - 鼠标报告模式（TUI 开 `?1000/1002/1006`）下触摸转滚轮/点击发给程序，
 *    双指竖滑仍滚本地历史；未开启时手势行为不变；
 *  - 任务列表：按项目持久化多条待发送命令，可排序、单条发送、删除 / 清空；
 *  - 溢出菜单：重命名 / 清屏 / 导出日志 / 关闭全部 / 常亮屏幕（不熄屏不锁屏）/ 显示或隐藏按键行。
 */
@Composable
fun TerminalScreen(
    projectPath: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalAppPalette.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboardManager.current

    val sessions by TerminalManager.sessions.collectAsStateWithLifecycle()
    val activeId by TerminalManager.activeId.collectAsStateWithLifecycle()
    val errorMessage by TerminalManager.error.collectAsStateWithLifecycle()
    val noticeMessage by TerminalManager.notice.collectAsStateWithLifecycle()

    val active = sessions.firstOrNull { it.id == activeId } ?: sessions.firstOrNull()

    // OSC 10/11 查询应答色 + DEC mode 2031 颜色方案通知：随主题 / 会话变化同步。
    // 新开的 TUI 通过 OSC 11 选明暗；已运行的 TUI（opencode 等订阅 2031 的程序）
    // 收到 CSI ? 997 ; 1/2 n 后立即切换，不会停留在启动时的主题。
    LaunchedEffect(palette, sessions) {
        sessions.forEach { s ->
            s.emulator.updateThemeColors(
                foreground = palette.terminalForeground.rgb.toInt(),
                background = palette.terminalBackground.rgb.toInt(),
                dark = palette.isDark,
            )
        }
    }

    // ---- 字号（AppPreferences 持久化；修改入口在全局「设置」页） ----
    var fontSize by remember { mutableIntStateOf(13) }
    LaunchedEffect(Unit) {
        runCatching { fontSize = AppStorage.preferences.terminalFontSize() }
    }

    // ---- 常亮屏幕（AppPreferences 持久化；开关在溢出菜单）----
    // 开启：FLAG_KEEP_SCREEN_ON 不自动熄屏（也就不会超时进锁屏）；
    //      FLAG_DISMISS_KEYGUARD 尝试撤销非安全锁屏（滑动锁有效，PIN/图案系统不允许撤销）。
    // 标志打在 Activity 窗口上，离开终端页（DisposableEffect onDispose）必须清掉。
    var screenOn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { screenOn = AppStorage.preferences.terminalScreenOn() }
    }
    val screenOnFlags = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
    val context = LocalContext.current
    val hostView = LocalView.current
    DisposableEffect(screenOn) {
        val window = (context as? Activity)?.window
        if (screenOn) {
            hostView.keepScreenOn = true
            window?.addFlags(screenOnFlags)
        } else {
            hostView.keepScreenOn = false
            window?.clearFlags(screenOnFlags)
        }
        onDispose {
            hostView.keepScreenOn = false
            window?.clearFlags(screenOnFlags)
        }
    }

    // ---- 终端度量：字符宽 / 行高 → cols/rows ----
    val textMeasurer = rememberTextMeasurer()
    val termStyle = remember(fontSize) {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = fontSize.sp,
            lineHeight = (fontSize * 1.2f).sp,
        )
    }
    // 字符宽 / 统一行高 → cols/rows。
    // 行高取常见回退字体（英文 / 中文 / emoji）里的最大值：TUI 网格要求每行等高，
    // 若按基准 "M" 行高估算 rows，而中文 / emoji 行实际渲染更高，整屏会被撑高，
    // 底部 1–2 行就会超出视口被裁掉（opencode 的底部输入框看不全）。
    val metrics = remember(textMeasurer, termStyle) {
        val width = textMeasurer.measure("M", style = termStyle).size.width.coerceAtLeast(1)
        val height = listOf("M", "中", "\uD83D\uDE00")
            .maxOf { textMeasurer.measure(it, style = termStyle).size.height }
            .coerceAtLeast(1)
        Pair(width, height)
    }
    var areaSize by remember { mutableStateOf(IntSize.Zero) }
    val cols = if (areaSize.width > 0) {
        (areaSize.width / metrics.first).coerceIn(10, 400)
    } else {
        TerminalManager.DEFAULT_COLS
    }
    val rows = if (areaSize.height > 0) {
        (areaSize.height / metrics.second).coerceIn(4, 200)
    } else {
        TerminalManager.DEFAULT_ROWS
    }

    // ---- 自动绑定项目路径（PRD 2.3） ----
    LaunchedEffect(projectPath) {
        val target = projectPath.trim().trimEnd('/')
        if (target.isBlank()) return@LaunchedEffect
        val forPath = TerminalManager.sessions.value.filter { it.cwd.trimEnd('/') == target }
        val alive = forPath.firstOrNull { it.exitCode.value == null }
        when {
            alive != null -> TerminalManager.select(alive.id)
            forPath.isNotEmpty() -> TerminalManager.select(forPath.last().id)
            else -> TerminalManager.create(cols, rows, target)
        }
    }

    // ---- 尺寸变化 → TIOCSWINSZ ----
    LaunchedEffect(active?.id, cols, rows) { active?.resize(cols, rows) }

    // ---- 输入框状态 ----
    // TextFieldValue 承载光标/选区：程序化改值（粘贴 / 历史回填）时才能把光标钉到末尾
    var input by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    var ctrlOn by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    // 软键盘可见性：驱动按键行自动收起（④）+ 键盘图标方向
    val imeVisible = isImeVisible()
    // 按键行显隐：默认跟随键盘（弹出即收起，把终端渲染区让出来）；溢出菜单可手动固定，
    // 手动值用 rememberSaveable 持久化 —— 旋转 / 进程重建后仍然有效。
    var keysForced by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val showKeys = keysForced ?: !imeVisible

    // ---- 项目任务列表：按项目持久化；面板展开态仅本页记住 ----
    val taskLists by TerminalTaskStore.lists.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { runCatching { TerminalTaskStore.ensureLoaded() } }
    val projectKey = TerminalTaskStore.projectKey(projectPath)
    val tasks = taskLists[projectKey].orEmpty()
    var tasksExpanded by rememberSaveable { mutableStateOf(false) }
    var clearTasksConfirm by remember { mutableStateOf(false) }

    // ---- 内联瞬时提示：显示在输入行正上方，到时自动消失（不弹窗、不用 Toast） ----
    var inlineHint by remember { mutableStateOf<InlineHint?>(null) }
    var inlineHintSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(inlineHint) {
        val hint = inlineHint ?: return@LaunchedEffect
        delay(hint.durationMs)
        inlineHint = null
    }

    /** 触发一条内联提示：[isError] 用错误色，[durationMs] 后自动消失。 */
    fun showInlineHint(text: String, isError: Boolean = false, durationMs: Long = 2500L) {
        inlineHintSeq += 1
        inlineHint = InlineHint(
            text = text,
            isError = isError,
            durationMs = durationMs,
            seq = inlineHintSeq,
        )
    }

    /** 把文本按输入框提交语义送给指定会话：记入历史命令，再走拦截器 / 多行提交。 */
    fun deliverToTerminal(text: String, session: TerminalSession) {
        if (text.isNotBlank()) {
            val line = text
            scope.launch { runCatching { HistoryStore.add(line, HistoryStore.SOURCE_TERMINAL) } }
        }
        session.submitLine(text)
    }

    fun submitLine() {
        val session = active ?: return
        val text = input.text
        input = TextFieldValue("")
        val exit = session.exitCode.value
        if (exit != null) {
            showInlineHint("会话已退出（code=$exit），请先点击标签上的重启按钮。", isError = true)
            return
        }
        if (ctrlOn) {
            ctrlOn = false
            if (text.isNotEmpty()) {
                val c = text[0]
                val code = when {
                    c in 'a'..'z' -> c - 'a' + 1
                    c in 'A'..'Z' -> c - 'A' + 1
                    c == '[' -> 27
                    c == '\\' -> 28
                    c == ']' -> 29
                    c == '^' -> 30
                    c == ' ' || c == '@' || c == '_' -> 0
                    else -> c.code and 0x1F
                }
                session.sendControlChar(code)
            }
            val rest = if (text.isEmpty()) "" else text.substring(1)
            if (rest.isNotEmpty()) session.submitLine(rest)
            return
        }
        deliverToTerminal(text, session)
    }

    /** 任务列表单条发送：只发给当前活动会话，不影响其它任务与 Ctrl 临时态。 */
    fun sendTask(text: String): Boolean {
        val session = active
        if (session == null) {
            showInlineHint("没有可用的终端会话", isError = true)
            return false
        }
        val exit = session.exitCode.value
        if (exit != null) {
            showInlineHint("会话已退出（code=$exit），请先点击标签上的重启按钮。", isError = true)
            return false
        }
        deliverToTerminal(text, session)
        return true
    }

    fun addInputToTaskList() {
        val task = TerminalTaskStore.normalizeTask(input.text)
        if (task == null) {
            showInlineHint("输入为空，无法加入任务列表", isError = true, durationMs = 2000L)
            return
        }
        val fullHint = "任务列表已满（最多 ${TerminalTaskStore.MAX_TASKS} 条）"
        if (tasks.size >= TerminalTaskStore.MAX_TASKS) {
            showInlineHint(fullHint, isError = true)
            return
        }
        input = TextFieldValue("")
        scope.launch {
            val added = runCatching { TerminalTaskStore.addTask(projectKey, task) }.getOrDefault(false)
            if (!added) {
                if (input.text.isEmpty()) input = programmaticInput(task)
                showInlineHint(fullHint, isError = true)
            }
        }
    }

    fun updateTasks(transform: (List<TerminalTask>) -> List<TerminalTask>) {
        scope.launch { runCatching { TerminalTaskStore.update(projectKey, transform) } }
    }

    /** 复制任务全文到剪贴板。 */
    fun copyTask(text: String) {
        clipboard.setText(AnnotatedString(text))
        showInlineHint("已复制任务", durationMs = 2000L)
    }

    /** 任务取回输入框重新编辑：从列表移除，避免编辑后再加入时重复；重新加入后恢复未发送。 */
    fun editTask(index: Int) {
        val task = tasks.getOrNull(index)?.text ?: return
        updateTasks { TerminalTaskStore.removeAt(it, index) }
        input = programmaticInput(task)
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }

    // ---- 历史命令下拉：点 ↑ 展开最近命令列表，点选回填输入框（不自动发送） ----
    var historyOpen by remember { mutableStateOf(false) }
    var historyItems by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(historyOpen) {
        if (!historyOpen) return@LaunchedEffect
        runCatching { HistoryStore.ensureLoaded() }
        historyItems = HistoryStore.terminalCommands()
    }

    // ---- 粘贴：读剪贴板并追加到输入框（不自动发送）；空剪贴板给内联提示 ----
    fun pasteFromClipboard() {
        val text = clipboard.getText()?.text
        if (text.isNullOrEmpty()) {
            showInlineHint("剪贴板为空", durationMs = 2000L)
            return
        }
        // 换行保留（多行命令），只剥回车符
        input = programmaticInput(input.text + text)
    }

    // ---- 溢出菜单 / 弹窗状态 ----
    var menuOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by rememberSaveable { mutableStateOf("") }
    var closeAllConfirm by remember { mutableStateOf(false) }

    // 命令输入行实测宽度：历史下拉按整行宽度展开（≈ matchParent）
    var inputRowWidthPx by remember { mutableStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding(),
    ) {
        // ---------------- 会话标签行 ----------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                sessions.forEach { session ->
                    key(session.id) {
                        TerminalTab(
                            session = session,
                            selected = active?.id == session.id,
                            onSelect = { TerminalManager.select(session.id) },
                            onClose = { TerminalManager.close(session.id) },
                            onRestart = { TerminalManager.restart(session.id) },
                        )
                    }
                }
                IconButton(onClick = { TerminalManager.create(cols, rows, projectPath) }) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "新建会话",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            // 溢出菜单锚定在右上角按钮下方：DropdownMenu 必须与触发按钮同处一个 Box，
            // 否则直接挂在整行 Row 下会以行起点为锚点、弹到左侧
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        onClick = {
                            menuOpen = false
                            renameText = active?.title?.value ?: ""
                            renameOpen = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("清屏") },
                        onClick = {
                            menuOpen = false
                            active?.emulator?.clearAll()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("导出日志") },
                        onClick = {
                            menuOpen = false
                            val file = active?.let { TerminalManager.exportLog(it) }
                            if (file != null) {
                                TerminalManager.showNotice("日志已导出：\n${file.absolutePath}")
                            } else {
                                TerminalManager.showNotice("导出失败：没有可导出的终端日志或写入失败。")
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("关闭全部") },
                        onClick = {
                            menuOpen = false
                            closeAllConfirm = true
                        },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("常亮屏幕") },
                        trailingIcon = {
                            if (screenOn) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = "已开启",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        onClick = {
                            // 菜单保持展开：勾选状态即时可见（与「按键行」项一致）
                            screenOn = !screenOn
                            val next = screenOn
                            scope.launch { runCatching { AppStorage.preferences.setTerminalScreenOn(next) } }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (showKeys) "隐藏按键行" else "显示按键行") },
                        onClick = { keysForced = !showKeys },
                    )
                }
            }
        }

        // ---------------- 终端渲染区 ----------------
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { areaSize = it }
                .background(Color(0xFF000000 or palette.terminalBackground.rgb)),
        ) {
            val session = active
            if (session == null) {
                EmptyState(
                    title = "暂无终端会话",
                    subtitle = "点击上方 + 新建会话（最多 ${TerminalManager.MAX_SESSIONS} 个）",
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                TerminalViewport(
                    session = session,
                    palette = palette,
                    style = termStyle,
                    availableWidthPx = areaSize.width,
                    cellWidthPx = metrics.first,
                    cellHeightPx = metrics.second,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // ---------------- 任务列表 ----------------
        // 位于终端区与输入区之间：展开时终端区收缩，输入框始终可用
        TerminalTaskPanel(
            tasks = tasks,
            expanded = tasksExpanded,
            onToggle = { tasksExpanded = !tasksExpanded },
            onMoveUp = { index -> updateTasks { TerminalTaskStore.moveUp(it, index) } },
            onMoveDown = { index -> updateTasks { TerminalTaskStore.moveDown(it, index) } },
            onEdit = { index -> editTask(index) },
            onCopy = { index -> tasks.getOrNull(index)?.let { copyTask(it.text) } },
            onSend = { index ->
                val task = tasks.getOrNull(index)
                if (task != null && sendTask(task.text)) {
                    updateTasks { TerminalTaskStore.markSent(it, index) }
                }
            },
            onDelete = { index -> updateTasks { TerminalTaskStore.removeAt(it, index) } },
            onClearAll = { clearTasksConfirm = true },
        )

        // ---------------- 底部按键行 ----------------
        // ④ 键盘弹出时自动收起（终端渲染区立刻多出整行），溢出菜单可手动固定显隐
        AnimatedVisibility(
            visible = showKeys,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KeyButton("Esc") {
                        active?.sendSpecial(TerminalSpecialKey.ESC, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("Tab") {
                        active?.sendSpecial(TerminalSpecialKey.TAB, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("Ctrl", selected = ctrlOn) { ctrlOn = !ctrlOn }
                    KeyButton("←") {
                        active?.sendSpecial(TerminalSpecialKey.LEFT, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("↑") {
                        active?.sendSpecial(TerminalSpecialKey.UP, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("→") {
                        active?.sendSpecial(TerminalSpecialKey.RIGHT, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("↓") {
                        active?.sendSpecial(TerminalSpecialKey.DOWN, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("Home") {
                        active?.sendSpecial(TerminalSpecialKey.HOME, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("End") {
                        active?.sendSpecial(TerminalSpecialKey.END, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("PgUp") {
                        active?.sendSpecial(TerminalSpecialKey.PAGE_UP, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("PgDn") {
                        active?.sendSpecial(TerminalSpecialKey.PAGE_DOWN, ctrlOn)
                        ctrlOn = false
                    }
                    KeyButton("⌫") { active?.sendBackspace() }
                    // 换行：往输入框追加真实换行符（多行命令）。输入框不记录光标位置，
                    // 追加到末尾 —— 与粘贴多行、物理回车的行为一致。
                    KeyButton("换行") { input = programmaticInput(input.text + "\n") }
                }
            }
        }

        // ---------------- 命令输入框 ----------------
        val current = active
        if (current != null && current.cliRunning.collectAsStateWithLifecycle().value) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
            )
        }
        // 内联瞬时提示：紧贴输入行上方，到时自动消失（替代弹窗 / Toast）
        inlineHint?.let { hint ->
            Text(
                text = hint.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (hint.isError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)
                .onSizeChanged { inputRowWidthPx = it.width },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // ↑ 历史命令：展开最近命令列表，点选回填输入框（不自动发送）
            Box {
                IconButton(
                    onClick = { historyOpen = true },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = "历史命令",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = historyOpen,
                    onDismissRequest = { historyOpen = false },
                    // 菜单宽度 ≈ 整个输入行（首次布局前退化为最小宽度）
                    modifier = if (inputRowWidthPx > 0) {
                        Modifier.width(with(LocalDensity.current) { inputRowWidthPx.toDp() })
                    } else {
                        Modifier.widthIn(min = 280.dp)
                    },
                ) {
                    if (historyItems.isEmpty()) {
                        Text(
                            text = "暂无历史命令",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    } else {
                        // ⚠ 这里不能用 LazyColumn：DropdownMenu 打开时会按 IntrinsicSize 对菜单
                        // 内容做内在测量（intrinsic），LazyColumn 是 SubcomposeLayout 不支持
                        // intrinsic，一展开就抛 IllegalStateException（"Asking for intrinsic
                        // measurements of SubcomposeLayout layouts is not supported"）闪退。
                        // 换成普通 Column 自己滚（上限 280dp，与原 UX 一致）。
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            historyItems.forEach { command ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            // 多行记录：换行符显示成 ⏎，单行内看清块结构
                                            text = command.replace("\n", " ⏎ "),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    },
                                    onClick = {
                                        input = programmaticInput(command)
                                        historyOpen = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
            // 粘贴：剪贴板内容追加到输入框（不自动发送）
            IconButton(
                onClick = { pasteFromClipboard() },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = "粘贴",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BasicTextField(
                value = input,
                onValueChange = { value ->
                    // 多行命令：\n 保留（换行键 / 粘贴 / 物理回车），只剥 \r；
                    // 发送时整块交给 shell 逐行执行（见 TerminalSession.submitLine）。
                    // 保留用户光标/选区，只清理文本并按清理后的长度收敛选区。
                    val cleaned = value.text.filter { it != '\r' }.take(4000)
                    input = value.copy(
                        text = cleaned,
                        selection = TextRange(
                            value.selection.start.coerceIn(0, cleaned.length),
                            value.selection.end.coerceIn(0, cleaned.length),
                        ),
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    // 多行命令可视区：上限 120dp（约 6 行），超出在框内滚动，
                    // 不让输入框把上方终端区整个顶掉
                    .heightIn(max = 120.dp)
                    .verticalScroll(rememberScrollState()),
                // 关键：singleLine=true 会把文本压成一屏横向滚动，多行命令看不见全貌。
                // 换行来自「换行」键 / 粘贴 / 物理回车，onValueChange 只剥 \r，\n 保留；
                // 回车（ImeAction.Send）= 把整块（含换行）发给 shell 逐行执行。
                singleLine = false,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { submitLine() }),
                decorationBox = { inner ->
                    Box {
                        if (input.text.isEmpty()) {
                            Text(
                                text = "输入命令，发送（回车）执行…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            // 加入列表：当前输入框内容追加到项目任务列表末尾（不发送），
            // 清空输入框；队列已满时异步恢复文本并给内联提示
            TextButton(
                onClick = { addInputToTaskList() },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 36.dp),
            ) {
                Text(
                    text = "加入列表",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            IconButton(
                onClick = {
                    keyboard?.show()
                    submitLine()
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "发送",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    // ---------------- 弹窗 ----------------
    if (errorMessage != null) {
        AppAlertDialog(
            title = "终端错误",
            message = errorMessage.orEmpty(),
            onDismiss = { TerminalManager.clearError() },
            confirmLabel = "重试",
            onConfirm = { TerminalManager.retry() },
            dismissLabel = "关闭",
        )
    }
    if (noticeMessage != null) {
        AppAlertDialog(
            title = "提示",
            message = noticeMessage.orEmpty(),
            onDismiss = { TerminalManager.clearNotice() },
            confirmLabel = "确定",
        )
    }
    if (renameOpen) {
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            modifier = Modifier.imePadding(),
            title = { Text("重命名会话") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("标签名") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    active?.rename(renameText)
                    renameOpen = false
                }) {
                    Text("确定", color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameOpen = false }) {
                    Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }
    if (closeAllConfirm) {
        AppAlertDialog(
            title = "关闭全部会话",
            message = "确定关闭所有终端会话吗？正在运行的后台任务将被终止。",
            onDismiss = { closeAllConfirm = false },
            confirmLabel = "关闭全部",
            onConfirm = {
                closeAllConfirm = false
                TerminalManager.closeAll()
            },
            dismissLabel = "取消",
            destructive = true,
        )
    }
    if (clearTasksConfirm) {
        AppAlertDialog(
            title = "清空任务列表",
            message = "确定清空当前项目的全部任务吗？",
            onDismiss = { clearTasksConfirm = false },
            confirmLabel = "清空",
            onConfirm = {
                clearTasksConfirm = false
                tasksExpanded = false
                updateTasks { emptyList() }
            },
            dismissLabel = "取消",
            destructive = true,
        )
    }
}

// ---------------------------------------------------------------------------
// 会话标签
// ---------------------------------------------------------------------------

@Composable
private fun TerminalTab(
    session: TerminalSession,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onRestart: () -> Unit,
) {
    val title by session.title.collectAsStateWithLifecycle()
    val exitCode by session.exitCode.collectAsStateWithLifecycle()

    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier
                    .clickable(onClick = onSelect)
                    .padding(start = 10.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 120.dp),
                )
                if (exitCode != null) {
                    Text(
                        text = "已退出 code=$exitCode",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                    )
                }
            }
            if (exitCode != null) {
                IconButton(onClick = onRestart, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "重启会话",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭会话",
                    modifier = Modifier.size(16.dp),
                    tint = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 终端渲染区
// ---------------------------------------------------------------------------

/**
 * 终端视口：SelectionContainer（长按选中复制）+ LazyColumn（scrollback 竖向滚动）。
 *
 * 读取 [TerminalEmulator.version] 触发行级重绘；每帧最多重建一次可见行
 * （16ms 节流的解析在 TerminalSession 完成）。
 */
@Composable
private fun TerminalViewport(
    session: TerminalSession,
    palette: AppPalette,
    style: TextStyle,
    availableWidthPx: Int,
    cellWidthPx: Int,
    cellHeightPx: Int,
    modifier: Modifier = Modifier,
) {
    val emulator = session.emulator
    val version by emulator.version.collectAsStateWithLifecycle()
    val total = emulator.lineCount()
    val cursorLine = emulator.cursorLineIndex()
    val listState = rememberLazyListState()
    val textMeasurer = rememberTextMeasurer(cacheSize = 2048)

    // 鼠标报告模式：单指滑动改为发滚轮给 TUI，本地滚动（userScrollEnabled）停用
    val mouseOn = emulator.mouseMode.collectAsStateWithLifecycle().value.tracking

    // 贴底跟随：仅当用户本就在底部时自动滚到最新
    val followBottom = remember {
        androidx.compose.runtime.derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            // 必须真正看到最后一行才算贴底：旧容差 -2 在底部被裁掉 1–2 行时
            // 会误判「已在底部」，于是不再追底，缺口一直留着
            last < 0 || last >= info.totalItemsCount - 1
        }
    }
    var prevTotal by remember { mutableIntStateOf(total) }
    LaunchedEffect(version, total) {
        val delta = total - prevTotal
        prevTotal = total
        if (total <= 0) return@LaunchedEffect
        if (followBottom.value) {
            listState.scrollToItem(total - 1)
        } else if (delta != 0) {
            // scrollback 顶部新增/清空时保持视觉位置稳定
            listState.scrollToItem((listState.firstVisibleItemIndex + delta).coerceIn(0, total - 1))
        }
    }

    // 进入鼠标报告模式先对齐屏底：触点 → 字符格的换算才与屏幕行一一对应
    LaunchedEffect(mouseOn) {
        if (mouseOn) listState.scrollToItem(emulator.lineCount() - 1)
    }

    // 选中高亮色由 MobileCoderTheme 全局提供（LocalTextSelectionColors），
    // 这里不再局部覆盖，保证与 CLI 日志 / 输入框 / 编辑器是同一套颜色。
    SelectionContainer(
        modifier = modifier.background(Color(0xFF000000 or palette.terminalBackground.rgb)),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .terminalMouseGestures(session, mouseOn, listState, availableWidthPx),
            userScrollEnabled = !mouseOn,
        ) {
            items(total) { index ->
                val line = remember(version, index, palette) { emulator.lineAt(index) }
                TerminalLineText(
                    line = line,
                    isCursorLine = index == cursorLine,
                    palette = palette,
                    style = style,
                    availableWidthPx = availableWidthPx,
                    cellWidthPx = cellWidthPx,
                    cellHeightPx = cellHeightPx,
                    textMeasurer = textMeasurer,
                )
            }
        }
    }
}

/**
 * 鼠标报告模式（DECSET `?1000/1002/1003` 开启时）下的触摸手势。
 *
 * 手机上竖向滑动只有这一个手势，按桌面终端的约定分流：
 *  - 单指竖滑 → 滚轮事件发给 TUI（每滑过一行发一次），opencode / lazygit
 *    这类程序收到后自己滚动面板；
 *  - 双指竖滑 → 照旧滚本地 scrollback（TUI 运行期间回看 shell 历史的通道）；
 *  - 短按不移 → 左键点击（SGR 模式补发 release）。
 *
 * 全程不消费事件：长按选中复制（SelectionContainer）不受影响；
 * 起手静止超过长按阈值即判定为选区拖动，本手势不再发滚轮。
 */
private fun Modifier.terminalMouseGestures(
    session: TerminalSession,
    enabled: Boolean,
    listState: LazyListState,
    viewportWidthPx: Int,
): Modifier = this.pointerInput(enabled, session, listState, viewportWidthPx) {
    if (!enabled) return@pointerInput
    val emulator = session.emulator

    /** 行高（px）：相邻两个可视行的 offset 差；不足两行时返回 0。 */
    fun measuredRowHeight(): Int {
        val items = listState.layoutInfo.visibleItemsInfo
        return if (items.size >= 2) items[1].offset - items[0].offset else 0
    }

    /** 触点 → 1 基字符格（行索引 = firstVisible + 行内偏移，行高按可视行实测）。 */
    fun cellAt(x: Float, y: Float): Pair<Int, Int> {
        val rowH = measuredRowHeight()
        val index = if (rowH > 0) {
            listState.firstVisibleItemIndex +
                ((y + listState.firstVisibleItemScrollOffset) / rowH).toInt()
        } else {
            listState.firstVisibleItemIndex
        }
        val row = (index - emulator.scrollbackSize() + 1).coerceIn(1, emulator.rows)
        val col = if (viewportWidthPx > 0) {
            (x * emulator.cols / viewportWidthPx).toInt().coerceIn(0, emulator.cols - 1) + 1
        } else {
            1
        }
        return col to row
    }

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = down.position
        val startUptime = down.uptimeMillis
        var endPos = start
        var endUptime = startUptime
        var maxDist = 0f
        var multi = false
        var selectMode = false
        var prevAvgY = start.y
        var converted = 0f // 已换算成滚轮的位移（向下为正）

        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            endPos = change.position
            endUptime = change.uptimeMillis
            maxDist = maxOf(maxDist, abs(endPos.x - start.x), abs(endPos.y - start.y))
            if (!change.pressed) break

            // 起手静止超过长按阈值（Android 默认 500ms）= 长按选中已触发：
            // 本手势是选区拖动，不再发滚轮
            if (!selectMode && maxDist < viewConfiguration.touchSlop &&
                endUptime - startUptime >= LONG_PRESS_TIMEOUT_MS
            ) {
                selectMode = true
            }

            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                // 双指：滚本地 scrollback（手指上滑 → 内容上移 → delta 为正）
                val avgY = pressed.map { it.position.y }.average().toFloat()
                if (multi) listState.dispatchRawDelta(prevAvgY - avgY)
                multi = true
                prevAvgY = avgY
                continue
            }
            if (multi || selectMode) continue

            val rowH = measuredRowHeight().toFloat()
            if (rowH <= 0f) continue
            val dy = endPos.y - start.y
            var batch = 0
            while (dy - converted >= rowH && batch < 8) {
                val (col, row) = cellAt(endPos.x, endPos.y)
                session.sendMouseButton(TerminalMouse.WHEEL_DOWN, col, row)
                converted += rowH
                batch++
            }
            while (dy - converted <= -rowH && batch < 8) {
                val (col, row) = cellAt(endPos.x, endPos.y)
                session.sendMouseButton(TerminalMouse.WHEEL_UP, col, row)
                converted -= rowH
                batch++
            }
        }

        // 短按不移 → 左键点击（长按是选中复制，走不到这里）
        if (!multi && !selectMode && maxDist < viewConfiguration.touchSlop &&
            endUptime - startUptime < 300
        ) {
            val (col, row) = cellAt(start.x, start.y)
            session.sendMouseClick(col, row)
        }
    }
}

/** 一行终端文本的渲染分段：栅格定位 + 独立字形 + 网格对齐的背景块。 */
private class TerminalPiece(
    val text: String,
    val style: TextStyle,
    val startCol: Int,
    val cells: Int,
    val bg: Color?,
)

/**
 * 单行终端文本（**网格对齐渲染**）。
 *
 * 旧实现把整行拼成一条 [androidx.compose.ui.text.AnnotatedString] 交给单个 Text，
 * 背景色用 SpanStyle 画在字形上：字形实际推进宽度（中文 / emoji / 制表符回退字体）
 * 不等于测量基准 `M` 的列宽时，同一段背景在不同行就停在不同的像素上 ——
 * 表现为「opencode 回复块的背景右侧不整齐」。
 *
 * 现在按终端栅格绘制：每个样式分段摆在自己的起始列（`startCol × cellWidth`），
 * 背景块用 Canvas 按**整格**铺矩形（宽度 = 占格数 × cellWidth），与字形推进无关，
 * 任意两行的背景左右边界都严格对齐。
 *
 * 行整体放不下视口宽度时沿用旧策略：整体 `scaleX` 压到刚好铺满，一个字符不丢。
 */
@Composable
private fun TerminalLineText(
    line: TerminalLine,
    isCursorLine: Boolean,
    palette: AppPalette,
    style: TextStyle,
    availableWidthPx: Int,
    cellWidthPx: Int,
    cellHeightPx: Int,
    textMeasurer: TextMeasurer,
) {
    val pieces = remember(line, palette, isCursorLine, style) {
        buildTerminalLinePieces(line, palette, isCursorLine, style)
    }
    // 分段自然宽度：与 Text 同一套测量（TextMeasurer 自带缓存）；空段跳过测量
    val sizes = remember(pieces, textMeasurer, style) {
        pieces.map {
            if (it.text.isEmpty()) IntSize.Zero else textMeasurer.measure(it.text, it.style).size
        }
    }
    // 行高固定为网格行高（rows 就是用同一数值算出来的），不能用本行文本自然高度：
    // 中文 / emoji 回退字体会把某行撑高，累积后整屏超出视口、底部被裁
    val heightPx = cellHeightPx.coerceAtLeast(1)

    // 自然宽度：分段栅格末端 与 字形实际末端 取大者（超宽行整体压缩用）
    val gridEndPx = pieces.lastOrNull()?.let { (it.startCol + it.cells) * cellWidthPx } ?: 0
    val glyphEndPx = pieces.indices.maxOfOrNull { i -> pieces[i].startCol * cellWidthPx + sizes[i].width } ?: 0
    val lineNatural = maxOf(gridEndPx, glyphEndPx)
    val scale = if (availableWidthPx > 0 && lineNatural > availableWidthPx) {
        availableWidthPx.toFloat() / lineNatural
    } else {
        1f
    }

    val density = LocalDensity.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(with(density) { heightPx.toDp() })
            .clipToBounds(),
    ) {
        // 背景块：先画（Canvas 是第一个子节点，文本盖在其上）；按整格铺，右缘严格对齐
        Canvas(modifier = Modifier.matchParentSize()) {
            pieces.forEach { piece ->
                val color = piece.bg ?: return@forEach
                drawRect(
                    color = color,
                    topLeft = Offset(piece.startCol * cellWidthPx * scale, 0f),
                    size = Size(piece.cells * cellWidthPx * scale, size.height),
                )
            }
        }
        pieces.forEachIndexed { i, piece ->
            if (piece.text.isEmpty()) return@forEachIndexed
            Text(
                text = piece.text,
                style = piece.style,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier
                    .offset { IntOffset((piece.startCol * cellWidthPx * scale).roundToInt(), 0) }
                    .requiredWidth(with(density) { sizes[i].width.toDp().coerceAtLeast(0.dp) })
                    .graphicsLayer {
                        scaleX = scale
                        transformOrigin = TransformOrigin(0f, 0f)
                    },
            )
        }
    }
}

/**
 * 把一屏行转成渲染分段（SGR 样式 + 光标反色块），列号按**栅格**推进。
 *
 * 栅格里双宽字（中文 / emoji）占两格：字符 + 续格占位符 [CELL_CONTINUATION]。
 * 续格不进入分段文本（交给字形自然宽度），但栅格列号照常推进；分段按栅格
 * 摆放后，背景块宽度 = 占格数 × 列宽，右缘对齐不再依赖字形推进。
 *
 * 背景块规则：
 *  - 默认底色不画（容器已铺 terminalBackground，画了反而遮挡选中高亮）；
 *  - 显式 SGR / 反色背景按整格绘制。
 *
 * 光标：落在哪一格就把那一格（含双宽字整字）拆成独立分段，颜色与单元格底色互换。
 */
private fun buildTerminalLinePieces(
    line: TerminalLine,
    palette: AppPalette,
    isCursorLine: Boolean,
    baseStyle: TextStyle,
): List<TerminalPiece> {
    val out = ArrayList<TerminalPiece>(line.runs.size + 2)
    val cursorAt = if (isCursorLine) line.cursorCol else -1
    var col = 0
    line.runs.forEach { run ->
        val cells = run.text
        var fg = resolveColor(run.fg, palette, true)
        var bg = resolveColor(run.bg, palette, false)
        val inverse = run.attrs and Attr.INVERSE != 0
        if (inverse) {
            val swap = fg
            fg = bg
            bg = swap
        }
        // 默认底色分段：不画背景（见函数注释）；反色块用互换后的底色
        val normalBg: Color? =
            if (run.bg == COLOR_DEFAULT && !inverse) null else bg
        // 前景可读性兜底：反色块的颜色已互换、对比由块本身保证，不参与
        val shownFg = if (inverse) {
            fg
        } else {
            ensureReadableTextColor(fg, normalBg ?: defaultBg(palette), defaultFg(palette))
        }
        val pieceStyle = baseStyle.copy(
            color = if (run.attrs and Attr.DIM != 0) shownFg.copy(alpha = 0.72f) else shownFg,
            fontWeight = if (run.attrs and Attr.BOLD != 0) FontWeight.Bold else null,
            fontStyle = if (run.attrs and Attr.ITALIC != 0) FontStyle.Italic else null,
            textDecoration = when {
                run.attrs and Attr.UNDERLINE != 0 -> TextDecoration.Underline
                run.attrs and Attr.STRIKE != 0 -> TextDecoration.LineThrough
                else -> null
            },
        )

        fun add(from: Int, to: Int, style: TextStyle, rect: Color?) {
            val n = to - from
            if (n <= 0) return
            val text = buildString(n) {
                for (i in from until to) {
                    val ch = cells[i]
                    if (ch != CELL_CONTINUATION) append(ch)
                }
            }
            if (text.isEmpty() && rect == null) return
            out.add(TerminalPiece(text, style, col + from, n, rect))
        }

        if (cursorAt >= col && cursorAt < col + cells.length) {
            val off = cursorAt - col
            var glyphStart = off
            var glyphCells = 1
            val ch = cells[off]
            when {
                ch == CELL_CONTINUATION && off > 0 -> {
                    glyphStart = off - 1
                    glyphCells = 2
                }
                isHighSurrogate(ch) && off + 1 < cells.length && isLowSurrogate(cells[off + 1]) ->
                    glyphCells = 2
                isLowSurrogate(ch) && off > 0 && isHighSurrogate(cells[off - 1]) -> {
                    glyphStart = off - 1
                    glyphCells = 2
                }
                isWideChar(ch) -> glyphCells = 2
            }
            add(0, glyphStart, pieceStyle, normalBg)
            // 光标块：字色 = 单元格底色，背景 = 字色（互换），始终绘制
            add(glyphStart, glyphStart + glyphCells, pieceStyle.copy(color = bg), fg)
            add(glyphStart + glyphCells, cells.length, pieceStyle, normalBg)
        } else {
            add(0, cells.length, pieceStyle, normalBg)
        }
        col += cells.length
    }
    return out
}

/**
 * 文字前景可读性兜底：opencode 这类 TUI 按自己的主题输出字色，可能与当前终端
 * 底色低对比（浅色主题下输出为深色面板设计的浅色字最常见）。
 * 字色与其**实际所在底色**（画了背景块用块色，否则用终端底色）WCAG 对比度
 * 低于 3:1 时，向主题前景色混合 90%（保留一成原色相），保证可读又不至于
 * 整屏变成一种颜色。
 */
fun ensureReadableTextColor(fg: Color, surface: Color, themeFg: Color): Color =
    if (contrastRatio(fg, surface) >= 3.0) fg else lerp(fg, themeFg, 0.9f)

/** WCAG 相对亮度对比度（1..21）。 */
private fun contrastRatio(a: Color, b: Color): Double {
    val la = luminanceOf(a)
    val lb = luminanceOf(b)
    val hi = maxOf(la, lb)
    val lo = minOf(la, lb)
    return (hi + 0.05) / (lo + 0.05)
}

private fun luminanceOf(c: Color): Double {
    fun chan(v: Float): Double {
        val s = v.coerceIn(0f, 1f).toDouble()
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * chan(c.red) + 0.7152 * chan(c.green) + 0.0722 * chan(c.blue)
}

// ---------------------------------------------------------------------------
// 终端配色（全部派生自 LocalAppPalette 的 terminal* 字段，深浅色自动切换）
// ---------------------------------------------------------------------------

private fun defaultFg(palette: AppPalette): Color = Color(0xFF000000 or palette.terminalForeground.rgb)

private fun defaultBg(palette: AppPalette): Color = Color(0xFF000000 or palette.terminalBackground.rgb)

/** 颜色值 → Compose Color（-1 默认 / 0..255 ANSI-256 / >=TRUECOLOR_FLAG 真彩）。 */
private fun resolveColor(value: Int, palette: AppPalette, isFg: Boolean): Color = when {
    value == COLOR_DEFAULT -> if (isFg) defaultFg(palette) else defaultBg(palette)
    value >= TRUECOLOR_FLAG -> Color(0xFF000000L or (value and 0xFFFFFF).toLong())
    value in 0..255 -> indexedColor(value, palette)
    else -> if (isFg) defaultFg(palette) else defaultBg(palette)
}

/** ANSI-256 调色板：0..15 主题派生，16..231 6x6x6 立方，232..255 灰阶。 */
private fun indexedColor(index: Int, palette: AppPalette): Color {
    if (index <= 15) {
        val fg = defaultFg(palette)
        val bg = defaultBg(palette)
        val base = when (index) {
            0 -> lerp(bg, fg, 0.30f) // 黑：主题背景与前景之间派生
            1 -> Color(0xFF000000 or palette.terminalRed.rgb)
            2 -> Color(0xFF000000 or palette.terminalGreen.rgb)
            3 -> Color(0xFF000000 or palette.terminalYellow.rgb)
            4 -> Color(0xFF000000 or palette.terminalBlue.rgb)
            5 -> Color(0xFF000000 or palette.terminalMagenta.rgb)
            6 -> Color(0xFF000000 or palette.terminalCyan.rgb)
            7 -> Color(0xFF000000 or palette.terminalWhite.rgb)
            8 -> lerp(bg, fg, 0.50f) // 亮黑
            in 9..14 -> {
                val normal = when (index - 8) {
                    1 -> palette.terminalRed
                    2 -> palette.terminalGreen
                    3 -> palette.terminalYellow
                    4 -> palette.terminalBlue
                    5 -> palette.terminalMagenta
                    else -> palette.terminalCyan
                }
                lerp(Color(0xFF000000 or normal.rgb), fg, 0.35f)
            }
            else -> fg // 15：亮白 = 前景色
        }
        return base
    }
    if (index in 16..231) {
        val offset = index - 16
        val levels = intArrayOf(0, 95, 135, 175, 215, 255)
        val r = levels[offset / 36]
        val g = levels[(offset / 6) % 6]
        val b = levels[offset % 6]
        return Color(0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong())
    }
    val gray = (8 + (index - 232) * 10).coerceIn(0, 255)
    return Color(0xFF000000L or (gray.toLong() shl 16) or (gray.toLong() shl 8) or gray.toLong())
}

// ---------------------------------------------------------------------------
// 按键行
// ---------------------------------------------------------------------------

@Composable
private fun KeyButton(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
    }
}
