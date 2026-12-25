package com.mobilecoder.ide.core.storage

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** 任务列表中的一条待发送命令；[sent] 标记是否已从任务列表发送过。 */
data class TerminalTask(
    val text: String,
    val sent: Boolean = false,
)

/**
 * 终端任务列表：按项目保存的待发送命令清单（顺序 = 用户排定顺序）。
 *
 * - 列表只负责存放与排序，不自动执行；发送由终端页单条触发；
 * - 已发送任务带 [TerminalTask.sent] 标记，取回输入框重新加入后恢复未发送；
 * - 每项目独立，切换终端会话标签不丢失；持久化走 [AppPreferences] 单个 JSON 字段；
 * - 归一化 / 增删 / 上下移 / 标记已发送均为纯函数，JVM 单测直接覆盖；
 * - 写操作经 [Mutex] 串行化，避免连续点击时基于旧列表互相覆盖。
 */
object TerminalTaskStore {

    /** 单个项目最多保留的任务条数（超出拒绝新增）。 */
    const val MAX_TASKS = 100

    /** 单条任务文本长度上限（与终端输入框一致）。 */
    const val MAX_TASK_LENGTH = 4000

    private val _lists = MutableStateFlow<Map<String, List<TerminalTask>>>(emptyMap())

    /** 全部项目的任务列表：key = [projectKey]（规范化后的项目路径）。 */
    val lists: StateFlow<Map<String, List<TerminalTask>>> = _lists.asStateFlow()

    private val mutex = Mutex()

    @Volatile
    private var loaded = false

    /** 首次访问时从偏好加载（幂等、可并发）。 */
    suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val raw = runCatching { AppStorage.preferences.terminalTaskListsJson() }.getOrDefault("")
            _lists.value = parse(raw)
            loaded = true
        }
    }

    /** 读取某项目的任务列表（顺序即展示 / 排列顺序）。 */
    suspend fun tasks(projectPath: String): List<TerminalTask> {
        ensureLoaded()
        return _lists.value[projectKey(projectPath)].orEmpty()
    }

    /**
     * 原子读改写某项目的任务列表；结果与未改动时不会写盘。
     * 变换结果会再次归一化（空任务剔除、超长截断、总量截顶）。
     */
    suspend fun update(
        projectPath: String,
        transform: (List<TerminalTask>) -> List<TerminalTask>,
    ): List<TerminalTask> {
        ensureLoaded()
        val key = projectKey(projectPath)
        if (key.isEmpty()) return emptyList()
        return mutex.withLock {
            val current = _lists.value[key].orEmpty()
            val next = sanitize(transform(current))
            if (next == current) return@withLock current
            val all = if (next.isEmpty()) _lists.value - key else _lists.value + (key to next)
            _lists.value = all
            runCatching { AppStorage.preferences.setTerminalTaskListsJson(encode(all)) }
            next
        }
    }

    /** 追加一条未发送任务；空白或列表已满时返回 false。 */
    suspend fun addTask(projectPath: String, raw: String): Boolean {
        var added = false
        update(projectPath) { current ->
            val next = addTask(current, raw)
            added = next != null
            next ?: current
        }
        return added
    }

    // ------------------------------------------------------------------
    // 纯逻辑（JVM 单测直接覆盖）
    // ------------------------------------------------------------------

    /** 项目键：去首尾空白与末尾斜杠（与终端自动绑定项目路径口径一致）。 */
    fun projectKey(projectPath: String): String = projectPath.trim().trimEnd('/')

    /**
     * 归一化单条任务文本：剥 `\r`、截到 [MAX_TASK_LENGTH]；空白返回 null。
     * 保留首尾空白与多行换行（命令内容原样交给终端）。
     */
    fun normalizeTask(raw: String): String? =
        raw.filter { it != '\r' }.take(MAX_TASK_LENGTH).takeIf { it.isNotBlank() }

    /** 追加任务（入参先归一化）；非法或已满返回 null。 */
    fun addTask(tasks: List<TerminalTask>, raw: String): List<TerminalTask>? {
        val task = normalizeTask(raw) ?: return null
        if (tasks.size >= MAX_TASKS) return null
        return tasks + TerminalTask(task)
    }

    /** 删除指定下标；越界返回原列表。 */
    fun removeAt(tasks: List<TerminalTask>, index: Int): List<TerminalTask> {
        if (index !in tasks.indices) return tasks
        return tasks.filterIndexed { i, _ -> i != index }
    }

    /** 上移一位；已在首位或越界返回原列表。 */
    fun moveUp(tasks: List<TerminalTask>, index: Int): List<TerminalTask> {
        if (index !in 1 until tasks.size) return tasks
        return tasks.swap(index, index - 1)
    }

    /** 下移一位；已在末位或越界返回原列表。 */
    fun moveDown(tasks: List<TerminalTask>, index: Int): List<TerminalTask> {
        if (index < 0 || index >= tasks.lastIndex) return tasks
        return tasks.swap(index, index + 1)
    }

    /** 标记指定下标任务为已发送；越界或已标记时返回原列表。 */
    fun markSent(tasks: List<TerminalTask>, index: Int): List<TerminalTask> {
        if (index !in tasks.indices || tasks[index].sent) return tasks
        return tasks.toMutableList().also {
            it[index] = it[index].copy(sent = true)
        }
    }

    private fun List<TerminalTask>.swap(a: Int, b: Int): List<TerminalTask> =
        toMutableList().also {
            val tmp = it[a]
            it[a] = it[b]
            it[b] = tmp
        }

    /** 持久化归一化：剔除非法项、逐条归一化，最多 [MAX_TASKS] 条。 */
    internal fun sanitize(tasks: List<TerminalTask>): List<TerminalTask> =
        tasks.asSequence().mapNotNull { item ->
            val text = normalizeTask(item.text) ?: return@mapNotNull null
            TerminalTask(text = text, sent = item.sent)
        }.take(MAX_TASKS).toList()

    /**
     * 解析偏好里的 JSON 对象；坏数据 / 旧结构一律回落空，不抛给 UI。
     * 兼容旧版本纯字符串数组与当前对象数组两种形式。
     */
    internal fun parse(raw: String): Map<String, List<TerminalTask>> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val out = LinkedHashMap<String, List<TerminalTask>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val key = projectKey(rawKey)
                if (key.isEmpty()) continue
                val array = root.optJSONArray(rawKey) ?: continue
                val tasks = sanitize(
                    buildList {
                        for (i in 0 until array.length()) {
                            when (val value = array.opt(i)) {
                                is String -> add(TerminalTask(value))
                                is JSONObject -> add(
                                    TerminalTask(
                                        text = value.optString("text"),
                                        sent = value.optBoolean("sent", false),
                                    ),
                                )
                            }
                        }
                    },
                )
                if (tasks.isNotEmpty()) out[key] = tasks
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** 编码为 JSON 对象（空列表不落盘）。 */
    internal fun encode(lists: Map<String, List<TerminalTask>>): String {
        val root = JSONObject()
        lists.forEach { (path, tasks) ->
            val key = projectKey(path)
            val clean = sanitize(tasks)
            if (key.isEmpty() || clean.isEmpty()) return@forEach
            val array = JSONArray()
            clean.forEach { task ->
                array.put(
                    JSONObject()
                        .put("text", task.text)
                        .put("sent", task.sent),
                )
            }
            root.put(key, array)
        }
        return root.toString()
    }
}
