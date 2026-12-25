package com.mobilecoder.ide.feature.git

import android.content.Context
import com.mobilecoder.ide.core.nativebridge.GitNative
import com.mobilecoder.ide.core.nativebridge.GitProgressCallback
import com.mobilecoder.ide.core.nativebridge.NativeRuntime
import com.mobilecoder.ide.core.storage.AppStorage
import com.mobilecoder.ide.core.storage.GitCredentialEntry
import com.mobilecoder.ide.core.storage.GitUrlCreds
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 冲突某一侧的内容（side: 1=祖先 2=我方 3=对方）。 */
data class ConflictSide(
    val path: String,
    val side: Int,
    /** 文本内容（binary 时为空串）。 */
    val text: String,
    val binary: Boolean,
    val bytes: Int,
) {
    val label: String
        get() = when (side) {
            1 -> "祖先"
            3 -> "对方"
            else -> "我方"
        }
}

/**
 * Git 会话控制器（PRD 2.5 全功能可视化的数据源，进程级单例）。
 *
 * 约定：
 *  - 所有 GitNative/JNI 调用都在 [Dispatchers.IO] + 互斥锁内串行执行（native 全局只有一个仓库句柄）
 *  - UI 通过 `collectAsStateWithLifecycle` 订阅各 StateFlow（回调线程 → StateFlow → 主线程重组）
 *  - 网络操作前注入凭据（HTTPS 账号口令 / SSH 内存私钥），结束后 `clearCredentials()` 清除
 *  - 任何失败都转成中文提示写入 [message]，绝不向调用方抛异常
 */
object GitController {

    private const val MAX_PROGRESS_LOG = 120
    private const val LOG_STEP = 50

    /** scp 风格 SSH 地址：`git@host:path`。 */
    private val SCP_URL = Regex("""^[A-Za-z0-9._-]+@[A-Za-z0-9._-]+:.+""")

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var started = false

    @Volatile
    private var logLimit = LOG_STEP

    // ---------------- 对外状态 ----------------

    private val _repo = MutableStateFlow(GitRepoUiState())
    val repo: StateFlow<GitRepoUiState> = _repo.asStateFlow()

    private val _status = MutableStateFlow<List<GitStatusEntry>>(emptyList())
    val status: StateFlow<List<GitStatusEntry>> = _status.asStateFlow()

    private val _commits = MutableStateFlow<List<GitCommit>>(emptyList())
    val commits: StateFlow<List<GitCommit>> = _commits.asStateFlow()

    private val _logHasMore = MutableStateFlow(false)
    val logHasMore: StateFlow<Boolean> = _logHasMore.asStateFlow()

    private val _branches = MutableStateFlow<List<GitBranch>>(emptyList())
    val branches: StateFlow<List<GitBranch>> = _branches.asStateFlow()

    private val _head = MutableStateFlow<GitHead?>(null)
    val head: StateFlow<GitHead?> = _head.asStateFlow()

    private val _tags = MutableStateFlow<List<GitTag>>(emptyList())
    val tags: StateFlow<List<GitTag>> = _tags.asStateFlow()

    private val _remotes = MutableStateFlow<List<GitRemote>>(emptyList())
    val remotes: StateFlow<List<GitRemote>> = _remotes.asStateFlow()

    private val _conflicts = MutableStateFlow<List<GitConflict>>(emptyList())
    val conflicts: StateFlow<List<GitConflict>> = _conflicts.asStateFlow()

    private val _diffStats = MutableStateFlow<GitDiffStats?>(null)
    val diffStats: StateFlow<GitDiffStats?> = _diffStats.asStateFlow()

    private val _identity = MutableStateFlow(GitIdentity())
    val identity: StateFlow<GitIdentity> = _identity.asStateFlow()

    private val _message = MutableStateFlow<GitMessage?>(null)
    val message: StateFlow<GitMessage?> = _message.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _merging = MutableStateFlow(false)
    val merging: StateFlow<Boolean> = _merging.asStateFlow()

    private val _progress = MutableStateFlow<GitProgress?>(null)
    val progress: StateFlow<GitProgress?> = _progress.asStateFlow()

    private val _progressLog = MutableStateFlow<List<String>>(emptyList())
    val progressLog: StateFlow<List<String>> = _progressLog.asStateFlow()

    private val _ignoreRules = MutableStateFlow<List<String>>(emptyList())
    val ignoreRules: StateFlow<List<String>> = _ignoreRules.asStateFlow()

    private val _authChallenge = MutableStateFlow<GitAuthChallenge?>(null)
    /** 服务器要求登录（401）时非空；UI 订阅它弹账号密码对话框（全局唯一）。 */
    val authChallenge: StateFlow<GitAuthChallenge?> = _authChallenge.asStateFlow()

    private val _credentials = MutableStateFlow<List<GitCredentialEntry>>(emptyList())
    /** 已保存的服务器登录凭据（「Git 页 → 仓库设置」里查看 / 删除）。 */
    val credentials: StateFlow<List<GitCredentialEntry>> = _credentials.asStateFlow()

    // ---------------- 生命周期 ----------------

    /** native 进度回调（可能在任意线程；仅写 StateFlow，由 UI 在主线程订阅）。 */
    private val progressCallback = GitProgressCallback { stage, message, current, total ->
        try {
            val msg = message.orEmpty()
            _progress.value = GitProgress(stage.orEmpty(), msg.trim(), current, total)
            val line = buildString {
                append(stageLabel(stage.orEmpty()))
                if (msg.isNotBlank()) {
                    append("：")
                    append(msg.trim())
                }
                if (total > 0) {
                    append("（").append(current).append('/').append(total).append('）')
                }
            }
            val next = _progressLog.value.toMutableList()
            next.add(line)
            if (next.size > MAX_PROGRESS_LOG) {
                next.removeAt(0)
            }
            _progressLog.value = next
        } catch (_: Throwable) {
            // 进度回调绝不允许影响宿主
        }
    }

    /**
     * 进程启动时调用（app 的 Application.onCreate）：幂等、非阻塞、绝不崩溃。
     * 真正的 JNI 初始化在 IO 协程里完成。
     */
    fun init(context: Context) {
        try {
            if (started) return
            synchronized(this) {
                if (started) return
                appContext = context.applicationContext
                started = true
            }
            ioScope.launch {
                runCatching {
                    val ctx = appContext ?: return@runCatching
                    NativeRuntime.ensureGitReady(ctx)
                    GitNative.registerProgressCallback(progressCallback)
                }
            }
            // 终端 `git` 命令拦截（Android 无 git 可执行文件，进程内用 libgit2 实现）
            runCatching { GitCli.register() }
        } catch (_: Throwable) {
            // 契约：init 不允许抛出任何异常
        }
    }

    /** 清除顶部提示。 */
    fun clearMessage() {
        _message.value = null
    }

    // ---------------- 打开 / 刷新 ----------------

    /** 绑定项目路径：关闭旧句柄 → 识别并打开仓库 → 刷新全部数据。 */
    suspend fun bind(projectPath: String) {
        if (projectPath.isBlank()) return
        withRepo(Unit) { bindLocked(projectPath) }
    }

    /** 顶部刷新按钮：已打开则刷新数据，未打开则重新识别目录。 */
    suspend fun refresh() {
        withRepo(Unit) {
            if (!ensureEngine()) return@withRepo
            val path = _repo.value.path
            if (_repo.value.opened) {
                refreshLocked(all = true)
            } else if (path.isNotBlank()) {
                bindLocked(path)
            }
        }
    }

    /**
     * 终端 `git` 命令入口（由 GitCli 调用）：与 UI 共用同一把互斥锁（native 全局只有一个仓库
     * 句柄），把句柄切换到 [repoRoot]（向上自动查找 .git）后再执行 [block]，
     * 结束后把句柄还原回执行前的仓库，避免终端操作顶掉 Git 页的绑定。
     *
     * @param opened false 表示 [repoRoot] 所在目录不是 Git 仓库，或引擎不可用
     */
    suspend fun <T> runExclusiveAt(repoRoot: String, fallback: T, block: suspend (opened: Boolean) -> T): T =
        withRepo(fallback) {
            val ctx = appContext
            val ready = ctx != null &&
                runCatching { NativeRuntime.ensureGitReady(ctx) }.getOrDefault(false)
            if (!ready) return@withRepo block(false)
            val prev = runCatching { GitNative.workdirPath() }.getOrDefault("")
            val opened = runCatching {
                val root = discoverRepoRoot(repoRoot) ?: return@runCatching false
                val current = GitNative.workdirPath()
                val currentRoot = if (current.isBlank()) null else discoverRepoRoot(current)
                if (currentRoot != null && samePath(currentRoot, root)) return@runCatching true
                GitNative.closeRepo()
                GitNative.openRepository(root)
            }.getOrDefault(false)
            try {
                block(opened)
            } finally {
                restoreHandle(prev)
            }
        }

    /**
     * 不要求已存在仓库的排他执行（`git init` / `git clone` 用）：引擎就绪 + 串行 + 还原句柄。
     * init / clone 会把 native 全局句柄指向新仓库，因此必须在 finally 里还原给 Git 页。
     */
    suspend fun <T> runExclusive(fallback: T, block: suspend () -> T): T = withRepo(fallback) {
        if (!ensureEngine()) return@withRepo fallback
        val prev = runCatching { GitNative.workdirPath() }.getOrDefault("")
        try {
            block()
        } finally {
            restoreHandle(prev)
        }
    }

    /**
     * 网络操作前注入凭据（HTTPS 账号口令 / SSH 内存私钥），由 GitCli 在持有锁时调用；
     * 无论成败都会清理。返回 [fallback] 表示凭据缺失（已写入中文提示）。
     */
    suspend fun <T> withCredentials(
        url: String,
        fallback: T,
        projectPath: String? = null,
        block: suspend () -> T,
    ): T {
        if (!prepareCredentials(url, projectPath)) return fallback
        return try {
            block()
        } finally {
            runCatching { GitNative.clearCredentials() }
        }
    }

    /** 提交身份（姓名 / 邮箱，来自应用设置）。 */
    suspend fun currentIdentity(): GitIdentity = loadIdentity()

    /**
     * 终端写操作完成后同步 Git 页数据：仅当 Git 页绑定的仓库与 [path] 属于同一仓库时刷新。
     * （须在 `runExclusive*` 之外调用——内部会重新加锁。）
     */
    suspend fun syncUiIfSame(path: String) {
        withRepo(Unit) {
            val bound = _repo.value
            if (!bound.opened) return@withRepo
            val boundRoot = discoverRepoRoot(bound.workdir.ifBlank { bound.path }) ?: return@withRepo
            val targetRoot = discoverRepoRoot(path) ?: return@withRepo
            if (!samePath(boundRoot, targetRoot)) return@withRepo
            refreshLocked(all = true)
        }
    }

    /** 把 native 句柄还原到 [prevWorkdir]（空串 = 关闭）；失败只忽略，绝不影响宿主。 */
    private fun restoreHandle(prevWorkdir: String) {
        runCatching {
            val now = runCatching { GitNative.workdirPath() }.getOrDefault("")
            if (prevWorkdir.isBlank()) {
                if (now.isNotBlank()) GitNative.closeRepo()
                return
            }
            if (samePath(now, prevWorkdir)) return
            GitNative.closeRepo()
            GitNative.openRepository(prevWorkdir)
        }
    }

    /** 两个路径是否指向同一目录（canonical 化后比较）。 */
    private fun samePath(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        val ca = runCatching { File(a).canonicalPath }.getOrDefault(a)
        val cb = runCatching { File(b).canonicalPath }.getOrDefault(b)
        return ca == cb
    }

    /** 从 [start] 逐级向上查找 `.git`，返回仓库根目录；找不到返回 null。 */
    private fun discoverRepoRoot(start: String): String? {
        if (start.isBlank()) return null
        var dir = runCatching { File(start).canonicalFile }.getOrNull() ?: File(start)
        while (true) {
            if (File(dir, ".git").exists()) return dir.path
            val parent = dir.parentFile ?: return null
            if (parent.path == dir.path) return null
            dir = parent
        }
    }

    /** [path] 是否位于已打开仓库 [workdir] 之内（含其自身）。 */
    private fun isWithin(workdir: String, path: String): Boolean {
        val w = runCatching { File(workdir).canonicalFile }.getOrNull() ?: return false
        var p = runCatching { File(path).canonicalFile }.getOrNull() ?: return false
        while (true) {
            if (p == w) return true
            val parent = p.parentFile ?: return false
            if (parent.path == p.path) return false
            p = parent
        }
    }

    /**
     * 解析待删除的未跟踪路径（纯函数，JVM 单测覆盖）：
     * 以 [workdir] 为根拼接 [path] 并 canonical 化，越出仓库根
     * （`..` 逃逸 / 空路径 / 指向根自身）一律返回 null。
     */
    internal fun deleteTarget(workdir: String, path: String): File? {
        if (workdir.isBlank() || path.isBlank()) return null
        val root = runCatching { File(workdir).canonicalFile }.getOrNull() ?: return null
        val target = runCatching { File(root, path).canonicalFile }.getOrNull() ?: return null
        // 必须严格位于根之下（前缀比较天然排除根自身）
        return if (target.path.startsWith(root.path + File.separator)) target else null
    }

    private suspend fun bindLocked(projectPath: String) {
        _loading.value = true
        try {
            clearRepoData()
            _repo.value = GitRepoUiState(path = projectPath, opening = true)
            if (!ensureEngine()) return
            GitNative.closeRepo()
            if (!openRepoLocked(projectPath)) {
                _repo.value = GitRepoUiState(path = projectPath, isRepo = false, opened = false)
                return
            }
            _repo.value = GitRepoUiState(
                path = projectPath,
                isRepo = true,
                opened = true,
                workdir = runCatching { GitNative.workdirPath() }.getOrDefault(""),
            )
            refreshLocked(all = true)
        } finally {
            _loading.value = false
        }
    }

    /**
     * 打开仓库：优先 `<path>/.git`（避免 libgit2 向上发现到父级仓库），
     * 否则要求打开结果的工作区就是 path 本身。
     */
    private fun openRepoLocked(path: String): Boolean {
        runCatching { GitNative.closeRepo() }
        val dotGit = File(path, ".git")
        val hasDotGit = runCatching { dotGit.exists() }.getOrDefault(false)
        return try {
            if (hasDotGit) {
                if (GitNative.openRepository(dotGit.path)) {
                    true
                } else {
                    GitNative.openRepository(path)
                }
            } else if (GitNative.isRepository(path)) {
                if (GitNative.openRepository(path)) {
                    val wd = runCatching { GitNative.workdirPath() }.getOrDefault("")
                    val same = wd.isBlank() || File(wd).canonicalPath == File(path).canonicalPath
                    if (!same) {
                        runCatching { GitNative.closeRepo() }
                    }
                    same
                } else {
                    false
                }
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun refreshLocked(all: Boolean) {
        _head.value = parseHead(runCatching { GitNative.headInfo() }.getOrDefault(""))
        _status.value = parseStatus(runCatching { GitNative.statusList() }.getOrDefault(""))
        _diffStats.value = parseDiffStats(runCatching { GitNative.diffStats() }.getOrDefault(""))
        _conflicts.value = parseConflicts(runCatching { GitNative.conflicts() }.getOrDefault(""))
        if (_conflicts.value.isNotEmpty()) {
            _merging.value = true
        }
        val wd = runCatching { GitNative.workdirPath() }.getOrDefault("")
        _repo.value = _repo.value.copy(
            head = _head.value,
            workdir = wd.ifBlank { _repo.value.workdir },
            isRepo = _repo.value.isRepo,
            opened = _repo.value.opened,
        )
        if (!all) return

        _commits.value = parseLog(runCatching { GitNative.log(logLimit) }.getOrDefault(""))
        _logHasMore.value = _commits.value.size >= logLimit
        _branches.value = autoAssociateUpstreams(
            parseBranches(runCatching { GitNative.branches() }.getOrDefault("")),
        )
        _tags.value = parseTags(runCatching { GitNative.tags() }.getOrDefault(""))
        _remotes.value = parseRemotes(runCatching { GitNative.remotes() }.getOrDefault(""))
        _identity.value = loadIdentity()
    }

    /**
     * 自动关联上游：未配置上游的本地分支，若远程恰有唯一同名分支，
     * 按 `git checkout` DWIM 的规则写 branch.<n>.remote / .merge（真实 git
     * 检出远程分支时就是这么做的），写完重读一帧拿准确的领先落后。
     */
    private fun autoAssociateUpstreams(list: List<GitBranch>): List<GitBranch> {
        val candidates = autoTrackCandidates(list)
        if (candidates.isEmpty()) return list
        var wrote = false
        for ((name, remote) in candidates) {
            if (GitNative.configSet("branch.$name.remote", remote) == 0 &&
                GitNative.configSet("branch.$name.merge", "refs/heads/$name") == 0
            ) {
                wrote = true
            }
        }
        return if (wrote) {
            parseBranches(runCatching { GitNative.branches() }.getOrDefault(""))
        } else {
            list
        }
    }

    /** 找出「本地无上游 && 远程恰好唯一同名分支」的自动关联候选：(本地名, 远程名)。 */
    internal fun autoTrackCandidates(list: List<GitBranch>): List<Pair<String, String>> {
        val remotePairs: List<Pair<String, String>> = list.mapNotNull { b ->
            if (!b.isRemote) return@mapNotNull null
            val tail = b.name.removePrefix("remotes/")
            if (tail == b.name || !tail.contains('/')) return@mapNotNull null
            val remote = tail.substringBefore('/')
            val branch = tail.substringAfter('/')
            if (remote.isBlank() || branch.isBlank() || branch == "HEAD") null else branch to remote
        }
        val remoteIndex: Map<String, List<String>> =
            remotePairs.groupBy({ it.first }, { it.second }).mapValues { it.value.distinct() }
        return list.filter { !it.isRemote && it.upstream.isBlank() }.mapNotNull { b ->
            remoteIndex[b.name]?.singleOrNull()?.let { b.name to it }
        }
    }

    /**
     * 终端 git 命令遇到「无上游」时的自愈关联：远程恰有唯一同名分支时按
     * DWIM 规则补写配置（与分支列表自动关联同源逻辑），成功返回 (远程名, 分支名)。
     * 须在仓库互斥区内调用（repoOp / withRepo 内）。
     */
    internal fun autoAssociateBranch(branch: String): Pair<String, String>? {
        val list = parseBranches(runCatching { GitNative.branches() }.getOrDefault(""))
        val (name, remote) = autoTrackCandidates(list).firstOrNull { it.first == branch }
            ?: run {
                runCatching {
                    android.util.Log.d(
                        "GITPULL",
                        "heal($branch): no candidate; localRow=${list.firstOrNull { !it.isRemote && it.name == branch }?.upstream} " +
                            "remoteRows=${list.filter { it.isRemote }.map { it.name }.take(30)}",
                    )
                }
                return null
            }
        val rc1 = GitNative.configSet("branch.$name.remote", remote)
        val rc2 = GitNative.configSet("branch.$name.merge", "refs/heads/$name")
        runCatching { android.util.Log.d("GITPULL", "heal($branch): rc1=$rc1 rc2=$rc2") }
        if (rc1 != 0 || rc2 != 0) return null
        _branches.value = parseBranches(runCatching { GitNative.branches() }.getOrDefault(""))
        return remote to name
    }

    private fun clearRepoData() {
        _status.value = emptyList()
        _commits.value = emptyList()
        _branches.value = emptyList()
        _tags.value = emptyList()
        _remotes.value = emptyList()
        _conflicts.value = emptyList()
        _diffStats.value = null
        _head.value = null
        _logHasMore.value = false
        _merging.value = false
        _ignoreRules.value = emptyList()
    }

    // ---------------- 仓库：初始化 / 克隆 ----------------

    /** 初始化当前目录为 Git 仓库。 */
    suspend fun initRepository(path: String): Boolean = withRepo(false) {
        if (!ensureEngine()) return@withRepo false
        if (path.isBlank()) {
            postError("缺少仓库路径")
            return@withRepo false
        }
        GitNative.closeRepo()
        val ok = runCatching { GitNative.initRepository(path) }.getOrDefault(false)
        if (!ok) {
            postError("初始化仓库失败：" + nativeError("未知错误"))
            return@withRepo false
        }
        val opened = openRepoLocked(path)
        _repo.value = GitRepoUiState(
            path = path,
            isRepo = opened,
            opened = opened,
            workdir = if (opened) runCatching { GitNative.workdirPath() }.getOrDefault("") else "",
        )
        if (opened) {
            refreshLocked(all = true)
            postInfo("仓库初始化完成，可以开始提交了")
        }
        opened
    }

    /** 克隆仓库（带凭据与进度），成功后自动打开。 */
    suspend fun clone(url: String, targetPath: String, branch: String): Boolean =
        withRepo(false) {
            withBusy(false) {
                if (!ensureEngine()) return@withBusy false
                if (url.isBlank() || targetPath.isBlank()) {
                    postError("克隆地址与目标目录不能为空")
                    return@withBusy false
                }
                _progressLog.value = emptyList()
                _progress.value = GitProgress("clone", url, -1, -1)
                // 地址里内嵌的 用户名:密码 先入库、再用干净地址克隆（密码不进 .git/config）
                val cleanUrl = adoptUrlCredentials(url.trim())
                if (!prepareCredentials(cleanUrl, targetPath.trim())) return@withBusy false
                val rc = try {
                    GitNative.clone(cleanUrl, targetPath.trim(), branch.trim())
                } finally {
                    runCatching { GitNative.clearCredentials() }
                    _progress.value = null
                }
                if (rc != 0) {
                    if (rc == GitNative.RC_NEED_AUTH) {
                        // 不带 retry：登记项目是在 clone 返回之后才做的，
                        // 由调用方（Git 页 / 首页克隆流程）等凭据对话框结束再整体重跑
                        postAuthRequired(cleanUrl, null)
                    } else {
                        postError("克隆失败：" + nativeError("请检查地址与网络"))
                    }
                    false
                } else {
                    val opened = openRepoLocked(targetPath)
                    _repo.value = GitRepoUiState(
                        path = targetPath,
                        isRepo = opened,
                        opened = opened,
                        workdir = if (opened) {
                            runCatching { GitNative.workdirPath() }.getOrDefault("")
                        } else {
                            ""
                        },
                    )
                    if (opened) {
                        refreshLocked(all = true)
                        postInfo("克隆完成：" + targetPath)
                    } else {
                        postError("克隆完成，但打开仓库失败")
                    }
                    opened
                }
            }
        }

    /**
     * 纯克隆（首页「克隆为新项目」入口用）：只下载工作区，**不打开仓库、不刷新 Git 页数据**，
     * 并在结束时把 native 句柄还原回执行前的仓库。
     *
     * 相比 [clone]，去掉了克隆完成后的 openRepo / 全量 refresh（大仓库上开销与风险最高），
     * 克隆成功后由调用方自行登记项目；失败原因写入 [message]。
     */
    suspend fun cloneOnly(url: String, targetPath: String, branch: String): Boolean =
        withRepo(false) {
            withBusy(false) {
                if (!ensureEngine()) return@withBusy false
                if (url.isBlank() || targetPath.isBlank()) {
                    postError("克隆地址与目标目录不能为空")
                    return@withBusy false
                }
                val prev = runCatching { GitNative.workdirPath() }.getOrDefault("")
                _progressLog.value = emptyList()
                _progress.value = GitProgress("clone", url, -1, -1)
                try {
                    // 地址里内嵌的 用户名:密码 先入库、再用干净地址克隆（密码不进 .git/config）
                    val cleanUrl = adoptUrlCredentials(url.trim())
                    if (!prepareCredentials(cleanUrl, targetPath.trim())) return@withBusy false
                    val rc = try {
                        GitNative.clone(cleanUrl, targetPath.trim(), branch.trim())
                    } finally {
                        runCatching { GitNative.clearCredentials() }
                    }
                    if (rc != 0) {
                        if (rc == GitNative.RC_NEED_AUTH) {
                            // 不带 retry：调用方（首页克隆流程）在凭据对话框结束后
                            // 会重跑“登记 + 克隆 + 打开”的完整流程
                            postAuthRequired(cleanUrl, null)
                        } else {
                            postError("克隆失败：" + nativeError("请检查地址与网络"))
                        }
                        false
                    } else {
                        true
                    }
                } finally {
                    // git_clone 会替换全局句柄，必须还原给 Git 页
                    restoreHandle(prev)
                }
            }
        }

    /** 供 feature 页面发一条横幅提示（成功/失败）。 */
    fun notify(text: String, error: Boolean = false) {
        if (error) postError(text) else postInfo(text)
    }

    // ---------------- 变更：状态 / 暂存 / 提交 ----------------

    suspend fun stage(path: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.stage(path) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
        } else {
            postError("暂存失败：" + nativeError("未知错误"))
        }
        ok
    }

    suspend fun stageAll(): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.stageAll() }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
            postInfo("已暂存全部变更")
        } else {
            postError("暂存失败：" + nativeError("未知错误"))
        }
        ok
    }

    suspend fun unstage(path: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.unstage(path) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
        } else {
            postError("取消暂存失败：" + nativeError("未知错误"))
        }
        ok
    }

    suspend fun unstageAll(): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.unstageAll() }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
            postInfo("已取消全部暂存")
        } else {
            postError("取消暂存失败：" + nativeError("未知错误"))
        }
        ok
    }

    /**
     * 还原工作区改动（等价 `git restore <path>`）：把文件恢复为暂存区内容，
     * 只丢弃未暂存的工作区改动，已暂存的部分保留。
     */
    suspend fun restoreWorktree(path: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.restoreWorktree(path) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
            postInfo("已还原工作区改动：" + path)
        } else {
            postError("还原失败：" + nativeError("未知错误"))
        }
        ok
    }

    /**
     * 还原到最近一次提交（等价 `git reset --hard -- <path>`）：
     * 丢弃该路径的**全部**改动，包括已暂存的部分。
     */
    suspend fun restoreToHead(path: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.restoreToHead(path) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
            postInfo("已还原到最近一次提交：" + path)
        } else {
            postError("还原失败：" + nativeError("尚无首次提交，无法还原"))
        }
        ok
    }

    /**
     * 删除未跟踪文件（变更页「未跟踪」组的删除操作）：新增文件不在索引与
     * 对象库中，直接从工作区物理移除即可，无需任何 git 写操作；目录整棵递归删除。
     *
     * 路径经 [deleteTarget] 规范化并校验必须位于工作区内（防 `..` 逃逸），
     * 越界 / 不存在 / 删除失败都会转成中文提示，不抛异常。
     */
    suspend fun deleteUntracked(path: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val workdir = runCatching { GitNative.workdirPath() }.getOrDefault("")
        val target = deleteTarget(workdir, path)
        if (target == null) {
            postError("删除失败：路径不在仓库工作区内")
            return@withRepo false
        }
        if (!target.exists()) {
            postError("文件不存在：" + path)
            return@withRepo false
        }
        val ok = runCatching { target.deleteRecursively() }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = false)
            postInfo("已删除：" + path)
        } else {
            postError("删除失败：" + path)
        }
        ok
    }

    /**
     * 提交暂存区。
     *
     * @return 0 成功 / 2 没有已暂存的变更 / -1 失败
     */
    suspend fun commit(message: String): Int = withRepo(-1) {
        if (!ensureOpen()) return@withRepo -1
        if (message.isBlank()) {
            postError("提交信息不能为空")
            return@withRepo -1
        }
        val identity = loadIdentity()
        val rc = try {
            GitNative.commit(message.trim(), identity.name, identity.email)
        } catch (t: Throwable) {
            postError("提交失败：" + (t.message ?: "未知错误"))
            return@withRepo -1
        }
        when (rc) {
            0 -> {
                postInfo("提交成功")
                refreshLocked(all = true)
            }
            2 -> postInfo("没有已暂存的变更，请先暂存文件")
            else -> postError("提交失败：" + nativeError("未知错误"))
        }
        rc
    }

    /** 读取指定文件的差异（已解析）。 */
    suspend fun fileDiff(path: String, staged: Boolean): DiffFilePatch? = withRepo(null) {
        if (!ensureOpen()) return@withRepo null
        val patch = runCatching { GitNative.diffPatch(staged) }.getOrDefault("")
        if (patch.isBlank()) return@withRepo null
        DiffParser.forPath(patch, path)
    }

    // ---------------- 历史 ----------------

    /**
     * 变更页「提交信息 → 历史」按需补拉最近提交：历史列表已有数据时直接复用，
     * 为空才读一批（不影响日志页已加载的分页长度）。
     */
    suspend fun ensureRecentCommits() {
        withRepo(Unit) {
            if (!ensureOpen() || _commits.value.isNotEmpty()) return@withRepo
            val list = parseLog(runCatching { GitNative.log(LOG_STEP) }.getOrDefault(""))
            _commits.value = list
            _logHasMore.value = list.size >= LOG_STEP
        }
    }

    /** 加载更多提交。 */
    suspend fun loadMoreLog() {
        withRepo(Unit) {
            if (!ensureOpen()) return@withRepo
            logLimit += LOG_STEP
            _commits.value = parseLog(runCatching { GitNative.log(logLimit) }.getOrDefault(""))
            _logHasMore.value = _commits.value.size >= logLimit
        }
    }

    // ---------------- 分支 ----------------

    /**
     * 创建分支。
     *
     * @param start 起始点 revspec（本地 / 远程分支、标签、提交号）；null / 空表示从
     *   HEAD 创建（HEAD 游离时即从游离提交创建）。
     */
    suspend fun createBranch(name: String, start: String? = null): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        if (name.isBlank()) {
            postError("分支名不能为空")
            return@withRepo false
        }
        val from = start?.trim()?.takeIf { it.isNotEmpty() }
        val ok = runCatching { GitNative.createBranch(name.trim(), from) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo(
                if (from != null) "已创建分支 ${name.trim()}（从 $from）"
                else "已创建分支 ${name.trim()}"
            )
        } else {
            postError("创建分支失败：" + nativeError("分支可能已存在"))
        }
        ok
    }

    /**
     * 切换分支。UI 选中远程跟踪分支（`remotes/` 前缀）时走「本地分支 + 上游关联」：
     * 本地不存在则从远程引用创建，并写 branch.<n>.remote / .merge 后切换——
     * 等价终端 `git checkout <分支名>` 的 DWIM，不再分离 HEAD。
     *
     * @return 0 已切换 / 2 已在该分支 / 3 DWIM 新建跟踪分支 / 4 分离头指针 /
     *   -1 失败 / -2 引用不存在 / -3 多个远程存在同名分支
     */
    suspend fun checkoutBranch(name: String): Int = withRepo(-1) {
        if (!ensureOpen()) return@withRepo -1
        remoteTrackingName(name)?.let { (remote, localName) ->
            val rc = checkoutAsTracking(remote, localName)
            when (rc) {
                0 -> {
                    postInfo("已切换到分支 $localName（上游 $remote/$localName）")
                    refreshLocked(all = true)
                }
                2 -> postInfo("已经在分支 $localName")
                -2 -> postError("远程分支不存在：$remote/$localName")
                else -> postError("切换分支失败：" + nativeError("工作区可能有冲突改动"))
            }
            return@withRepo rc
        }
        val rc = try {
            GitNative.checkoutBranch(name)
        } catch (t: Throwable) {
            postError("切换分支失败：" + (t.message ?: "未知错误"))
            return@withRepo -1
        }
        when (rc) {
            0 -> {
                postInfo("已切换到分支 $name")
                refreshLocked(all = true)
            }
            2 -> postInfo("已经在分支 $name")
            3 -> {
                postInfo("已创建并切换到分支 $name（已设置上游）")
                refreshLocked(all = true)
            }
            4 -> {
                postInfo("已检出 $name（分离头指针）")
                refreshLocked(all = true)
            }
            -2 -> postError("分支不存在：$name")
            -3 -> postError(nativeError("多个远程存在同名分支"))
            else -> postError("切换分支失败：" + nativeError("工作区可能有冲突改动"))
        }
        rc
    }

    /** 把远程分支 $remote/$localName 检出为本地分支（需要时创建 + 写上游），返回原生切换码。 */
    private fun checkoutAsTracking(remote: String, localName: String): Int {
        val branches = parseBranches(runCatching { GitNative.branches() }.getOrDefault(""))
        val local = branches.firstOrNull { !it.isRemote && it.name == localName }
        if (local == null) {
            val created = runCatching {
                GitNative.createBranch(localName, "remotes/$remote/$localName")
            }.getOrDefault(false)
            if (!created) {
                postError("创建分支 $localName 失败：" + nativeError("远程分支不存在"))
                return -1
            }
        }
        if (local == null || local.upstream.isBlank()) {
            GitNative.configSet("branch.$localName.remote", remote)
            GitNative.configSet("branch.$localName.merge", "refs/heads/$localName")
        }
        return try {
            GitNative.checkoutBranch(localName)
        } catch (t: Throwable) {
            postError("切换分支失败：" + (t.message ?: "未知错误"))
            -1
        }
    }

    /** UI 远程行名（remotes/<远程>/<分支>）→ (远程名, 本地分支名)；非远程行与 HEAD 符号引用返回 null。 */
    internal fun remoteTrackingName(name: String): Pair<String, String>? {
        if (!name.startsWith("remotes/")) return null
        val tail = name.removePrefix("remotes/")
        if (!tail.contains('/')) return null
        val remote = tail.substringBefore('/')
        val branch = tail.substringAfter('/')
        if (remote.isBlank() || branch.isBlank() || branch == "HEAD") return null
        return remote to branch
    }

    /**
     * 删除分支。远程项（remotes/ 前缀）删除远程跟踪引用；本地分支按 -d 语义
     * 检查（未合并或正在检出的分支会给出 git 同款拒绝原因）。
     */
    suspend fun deleteBranch(name: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.deleteBranch(name, false) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo("已删除分支 $name")
        } else {
            postError(nativeError("删除分支失败（当前分支不可删除）"))
        }
        ok
    }

    /**
     * 合并分支。
     *
     * @return 0 成功 / 1 有冲突 / 2 已是最新 / -1 失败
     */
    suspend fun merge(name: String): Int = withRepo(-1) {
        if (!ensureOpen()) return@withRepo -1
        mergeLocked(name)
    }

    /** 放弃合并。 @return 0 成功 / -1 失败 */
    suspend fun mergeAbort(): Int = withRepo(-1) {
        if (!ensureOpen()) return@withRepo -1
        val rc = try {
            GitNative.mergeAbort()
        } catch (t: Throwable) {
            postError("中止合并失败：" + (t.message ?: "未知错误"))
            return@withRepo -1
        }
        if (rc == 0) {
            _merging.value = false
            postInfo("已中止合并")
            refreshLocked(all = true)
        } else {
            postError("中止合并失败：" + nativeError("未知错误"))
        }
        rc
    }

    /** 冲突全部解决后生成合并提交。 @return 0 成功 / -1 失败 */
    suspend fun finishMerge(): Int = withRepo(-1) {
        if (!ensureOpen()) return@withRepo -1
        val rc = try {
            GitNative.finishMerge()
        } catch (t: Throwable) {
            postError("完成合并失败：" + (t.message ?: "未知错误"))
            return@withRepo -1
        }
        if (rc == 0) {
            _merging.value = false
            postInfo("合并完成，已生成合并提交")
            refreshLocked(all = true)
        } else {
            postError("完成合并失败：" + nativeError("可能仍有未解决的冲突"))
        }
        rc
    }

    // ---------------- 冲突 ----------------

    /** 读取冲突三方内容（字节 → 文本，二进制识别）。 */
    suspend fun conflictSide(path: String, side: Int): ConflictSide? = withRepo(null) {
        if (!ensureOpen()) return@withRepo null
        val bytes = try {
            GitNative.conflictContent(path, side)
        } catch (t: Throwable) {
            postError("读取冲突内容失败：" + (t.message ?: "未知错误"))
            null
        } ?: return@withRepo null

        val probe = if (bytes.size > 4096) bytes.copyOf(4096) else bytes
        val binary = probe.any { it == 0.toByte() }
        ConflictSide(
            path = path,
            side = side,
            text = if (binary) "" else String(bytes, Charsets.UTF_8),
            binary = binary,
            bytes = bytes.size,
        )
    }

    /** 采用某一侧（祖先 / 我方 / 对方）作为解决方案。 */
    suspend fun resolveSide(path: String, side: Int): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.resolveConflict(path, side) }.getOrDefault(false)
        afterResolved(ok, path)
        ok
    }

    /** 手动编辑后的解决内容。 */
    suspend fun resolveText(path: String, text: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val bytes = text.toByteArray(Charsets.UTF_8)
        val ok = runCatching { GitNative.resolveConflictContent(path, bytes) }
            .getOrDefault(false)
        afterResolved(ok, path)
        ok
    }

    private suspend fun afterResolved(ok: Boolean, path: String) {
        if (ok) {
            refreshLocked(all = true)
            _conflicts.value = parseConflicts(runCatching { GitNative.conflicts() }.getOrDefault(""))
            postInfo(
                if (_conflicts.value.isEmpty()) {
                    "冲突已全部解决，可以点「完成合并」"
                } else {
                    "已解决：$path（剩余 ${_conflicts.value.size} 个）"
                },
            )
        } else {
            postError("解决冲突失败：" + nativeError("未知错误"))
        }
    }

    // ---------------- 标签 ----------------

    suspend fun createTag(name: String, message: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        if (name.isBlank()) {
            postError("标签名不能为空")
            return@withRepo false
        }
        val ok = runCatching { GitNative.createTag(name.trim(), message.trim()) }
            .getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo("已创建标签 " + name.trim())
        } else {
            postError("创建标签失败：" + nativeError("标签可能已存在"))
        }
        ok
    }

    suspend fun deleteTag(name: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.deleteTag(name) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo("已删除标签 $name")
        } else {
            postError("删除标签失败：" + nativeError("未知错误"))
        }
        ok
    }

    // ---------------- 远程 ----------------

    suspend fun addRemote(name: String, url: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        if (name.isBlank() || url.isBlank()) {
            postError("远程名称与地址不能为空")
            return@withRepo false
        }
        val ok = runCatching { GitNative.addRemote(name.trim(), url.trim()) }
            .getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo("已添加远程仓库 " + name.trim())
        } else {
            postError("添加远程仓库失败：" + nativeError("名称可能已存在"))
        }
        ok
    }

    suspend fun removeRemote(name: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        val ok = runCatching { GitNative.removeRemote(name) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo("已删除远程仓库 $name")
        } else {
            postError("删除远程仓库失败：" + nativeError("未知错误"))
        }
        ok
    }

    suspend fun setRemoteUrl(name: String, url: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        if (url.isBlank()) {
            postError("地址不能为空")
            return@withRepo false
        }
        val ok = runCatching { GitNative.setRemoteUrl(name, url.trim()) }.getOrDefault(false)
        if (ok) {
            refreshLocked(all = true)
            postInfo("已修改远程地址：" + name.trim())
        } else {
            postError("修改远程地址失败：" + nativeError("未知错误"))
        }
        ok
    }

    /** @return 0 成功 / -1 失败 */
    suspend fun fetch(remote: String): Int = withRepo(-1) {
        withBusy(-1) { fetchLocked(remote) { fetch(remote) } }
    }

    /** 拉取 = fetch + merge(当前分支)。 @return 0 成功 / 1 冲突 / 2 已是最新 / -1 失败 */
    suspend fun pull(remote: String): Int = withRepo(-1) {
        withBusy(-1) {
            if (!ensureEngine() || !ensureOpen()) return@withBusy -1
            val rc = fetchLocked(remote) { pull(remote) }
            if (rc != 0) return@withBusy rc
            val branchName = _head.value?.branch.orEmpty()
            if (branchName.isBlank()) {
                postInfo("拉取完成（当前没有可合并的分支）")
                refreshLocked(all = true)
                return@withBusy 0
            }
            val merged = mergeLocked(branchName)
            if (merged == 2) {
                postInfo("拉取完成：已是最新，本地分支没有需要合并的提交")
            }
            merged
        }
    }

    /** @return 0 成功 / -1 失败 */
    suspend fun push(remote: String, branch: String): Int = withRepo(-1) {
        withBusy(-1) {
            if (!ensureEngine() || !ensureOpen()) return@withBusy -1
            val url = remoteUrlLocked(remote) ?: run {
                postError("远程仓库不存在：$remote")
                return@withBusy -1
            }
            if (!prepareCredentials(url, _repo.value.path)) return@withBusy -1
            _progressLog.value = emptyList()
            val rc = try {
                GitNative.push(remote, branch)
            } finally {
                runCatching { GitNative.clearCredentials() }
                _progress.value = null
            }
            if (rc == 0) {
                /* IDE 语义等价 `git push -u`：成功即写上游，之后终端 `git pull` 无需配置 */
                runCatching {
                    GitNative.configSet("branch.$branch.remote", remote) == 0 &&
                        GitNative.configSet("branch.$branch.merge", "refs/heads/$branch") == 0
                }
                refreshLocked(all = true)
                postInfo("推送成功：$branch → $remote（已设置上游）")
            } else if (rc == GitNative.RC_NEED_AUTH) {
                postAuthRequired(url) { push(remote, branch) }
            } else {
                postError("推送失败：" + nativeError("请检查凭据与权限"))
            }
            rc
        }
    }

    // ---------------- 身份 / 忽略规则 ----------------

    suspend fun saveIdentity(name: String, email: String) {
        withRepo(Unit) {
            val n = name.trim()
            val e = email.trim()
            if (n.isBlank() || e.isBlank()) {
                postError("姓名与邮箱不能为空")
                return@withRepo
            }
            runCatching { AppStorage.preferences.setGitUserName(n) }
            runCatching { AppStorage.preferences.setGitUserEmail(e) }
            _identity.value = GitIdentity(n, e)
            postInfo("Git 身份已保存（提交时使用）")
        }
    }

    /** 添加忽略规则（native 层为内存态，仅本次会话生效）。 */
    suspend fun addIgnoreRule(rule: String): Boolean = withRepo(false) {
        if (!ensureOpen()) return@withRepo false
        if (rule.isBlank()) {
            postError("忽略规则不能为空")
            return@withRepo false
        }
        val ok = runCatching { GitNative.addIgnoreRule(rule.trim()) }.getOrDefault(false)
        if (ok) {
            _ignoreRules.value = _ignoreRules.value + rule.trim()
            refreshLocked(all = false)
            postInfo("已添加忽略规则（仅本次会话生效）")
        } else {
            postError("添加忽略规则失败：" + nativeError("未知错误"))
        }
        ok
    }

    suspend fun clearIgnoreRules() {
        withRepo(Unit) {
            if (!ensureOpen()) return@withRepo
            runCatching { GitNative.clearIgnoreRules() }
            _ignoreRules.value = emptyList()
            refreshLocked(all = false)
            postInfo("已清空忽略规则")
        }
    }

    // ---------------- 服务器凭据（HTTP(S) 账号密码，按主机保存） ----------------

    /**
     * 把地址里内嵌的 `协议://用户名:密码@主机/…` 存进凭据库，返回剥掉凭据的地址。
     *
     * 这样密码不进 `.git/config`，同一主机的其它仓库 / 后续 fetch、push 都能复用，
     * 也才能在「Git 页 → 仓库设置 → 服务器凭据」里统一删除；地址里没写凭据时原样返回。
     */
    suspend fun adoptUrlCredentials(url: String): String {
        val trimmed = url.trim()
        val parsed = GitUrlCreds.parse(trimmed) ?: return trimmed
        if (parsed.username.isBlank()) return trimmed
        val saved = runCatching {
            AppStorage.gitCredentials.save(trimmed, parsed.username, parsed.password)
        }.getOrNull()
        if (saved != null) refreshCredentials()
        return parsed.cleanUrl
    }

    /** 保存服务器账号密码（凭据对话框提交 / 地址内嵌凭据入库）。 */
    suspend fun saveCredential(url: String, username: String, password: String) {
        val saved = runCatching {
            AppStorage.gitCredentials.save(url, username.trim(), password)
        }.getOrNull()
        if (saved != null) refreshCredentials()
    }

    /** 读取已保存凭据列表（「仓库设置」页打开时刷新一次）。 */
    suspend fun loadCredentials() = refreshCredentials()

    /** 删除一条已保存凭据（该主机下次操作会重新要求登录）。 */
    suspend fun removeCredential(origin: String) {
        runCatching { AppStorage.gitCredentials.remove(origin) }
        refreshCredentials()
    }

    /** 清空全部已保存凭据。 */
    suspend fun clearSavedCredentials() {
        runCatching { AppStorage.gitCredentials.clear() }
        refreshCredentials()
    }

    private suspend fun refreshCredentials() {
        _credentials.value =
            runCatching { AppStorage.gitCredentials.list() }.getOrDefault(emptyList())
    }

    /** 凭据对话框「保存并重试」：入库后重跑当初失败的那次操作。 */
    suspend fun submitAuthChallenge(username: String, password: String) {
        val challenge = _authChallenge.value ?: return
        _authChallenge.value = null
        if (username.isNotBlank()) saveCredential(challenge.origin, username, password)
        challenge.retry?.invoke()
    }

    /** 凭据对话框「取消」：不保存，本次操作保持失败。 */
    fun cancelAuthChallenge() {
        _authChallenge.value = null
    }

    /**
     * 网络操作因“服务器要求登录”结束（终端 `git pull/push` 等用）：弹凭据对话框。
     * 终端命令无法自动重跑，凭据保存后由用户重新执行命令即可。
     */
    fun notifyAuthRequired(url: String) = postAuthRequired(url, null)

    /** 弹凭据对话框；[retry] 非空时保存凭据后自动重跑（在互斥锁之外执行）。 */
    private fun postAuthRequired(url: String, retry: (suspend () -> Unit)?) {
        postError("服务器要求登录：请在弹出的窗口输入账号密码")
        val origin = GitUrlCreds.originOf(url).ifBlank { url.trim() }
        _authChallenge.value = GitAuthChallenge(origin, retry)
    }

    // ---------------- 内部工具 ----------------

    /** native 层只维护一个仓库句柄，所有调用串行化。 */
    private suspend fun <T> withRepo(fallback: T, block: suspend () -> T): T =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    postError("操作失败：" + (t.message ?: t.javaClass.simpleName))
                    fallback
                }
            }
        }

    /** 网络等耗时操作的 busy 标记（不加锁，须在 [withRepo] 内使用）。 */
    private suspend fun <T> withBusy(fallback: T, block: suspend () -> T): T {
        _busy.value = true
        try {
            return block()
        } finally {
            _busy.value = false
            _progress.value = null
        }
    }

    private fun ensureEngine(): Boolean {
        val ctx = appContext
        if (ctx == null) {
            postError("Git 引擎尚未初始化")
            return false
        }
        val ok = runCatching { NativeRuntime.ensureGitReady(ctx) }.getOrDefault(false)
        if (!ok) {
            postError("Git 引擎初始化失败：" + nativeError("未知错误"))
        }
        return ok
    }

    private fun ensureOpen(): Boolean {
        if (_repo.value.opened) return true
        postError("尚未打开仓库")
        return false
    }

    private suspend fun mergeLocked(name: String): Int {
        if (!ensureEngine()) return -1
        if (name.isBlank()) {
            postError("分支名不能为空")
            return -1
        }
        val rc = try {
            GitNative.merge(name)
        } catch (t: Throwable) {
            postError("合并失败：" + (t.message ?: "未知错误"))
            return -1
        }
        when (rc) {
            0 -> {
                _merging.value = false
                postInfo("合并完成：$name")
            }
            1 -> {
                _merging.value = true
                postInfo("合并产生冲突，请到「冲突」页处理")
            }
            2 -> postInfo("已是最新，无需合并")
            else -> postError("合并失败：" + nativeError("未知错误"))
        }
        refreshLocked(all = true)
        return rc
    }

    /**
     * 拉取核心。[authRetry] 为服务器要求登录时凭据保存后的重跑动作
     * （fetch / pull 各自传入自己的公开入口，以便在互斥锁之外重跑）。
     */
    private suspend fun fetchLocked(remote: String, authRetry: (suspend () -> Unit)? = null): Int {
        if (!ensureEngine()) return -1
        if (!ensureOpen()) return -1
        if (remote.isBlank()) {
            postError("请先选择远程仓库")
            return -1
        }
        val url = remoteUrlLocked(remote) ?: run {
            postError("远程仓库不存在：$remote")
            return -1
        }
        if (!prepareCredentials(url, _repo.value.path)) return -1
        _progressLog.value = emptyList()
        val rc = try {
            GitNative.fetch(remote)
        } finally {
            runCatching { GitNative.clearCredentials() }
            _progress.value = null
        }
        if (rc == 0) {
            refreshLocked(all = true)
            postInfo("拉取完成：$remote")
        } else if (rc == GitNative.RC_NEED_AUTH) {
            postAuthRequired(url, authRetry)
        } else {
            postError("拉取失败：" + nativeError("请检查地址、网络与凭据"))
        }
        return rc
    }

    /** 网络操作前注入凭据；返回 false 表示中止（已给出中文提示）。 */
    private suspend fun prepareCredentials(url: String, projectPath: String? = null): Boolean {
        val lower = url.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> {
                val prefs = AppStorage.preferences
                // ① 凭据库：401 弹窗输入 / 地址内嵌凭据入库，按 origin（主机）取
                val saved = runCatching {
                    AppStorage.gitCredentials.credentialsFor(url)
                }.getOrNull()
                // ② 远程地址里仍带凭据的情况（如用终端 clone 的仓库、旧配置）
                val embedded = GitUrlCreds.parse(url)
                // ③ 旧版全局单凭据（无 UI 入口，仅兜底）
                val legacyUser = runCatching { prefs.httpsUser() }.getOrDefault("")
                val legacyPass = runCatching { prefs.httpsPassword() }.getOrDefault("")
                val user = saved?.first ?: embedded?.username ?: legacyUser
                val pass = saved?.second ?: embedded?.password ?: legacyPass
                runCatching { GitNative.setCredentials(user, pass, "", "", "", "") }
                true
            }

            lower.startsWith("ssh://") || SCP_URL.matches(url.trim()) -> {
                // 项目显式绑定优先；未绑定或绑定的密钥已失效时回落到全局激活密钥
                val boundId = projectPath?.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching { AppStorage.projects.findByAbsolutePath(path) }
                        .getOrNull()
                        ?.sshKeyId
                        .orEmpty()
                }.orEmpty()
                val boundMaterial = if (boundId.isNotBlank()) {
                    runCatching { AppStorage.sshKeys.material(boundId) }.getOrNull()
                } else {
                    null
                }
                val material = boundMaterial
                    ?: runCatching { AppStorage.sshKeys.activeMaterial() }.getOrNull()
                if (material == null) {
                    postError("尚未配置 SSH 密钥：请先到「SSH」页生成并激活密钥后重试")
                    false
                } else {
                    runCatching {
                        GitNative.setCredentials(
                            "",
                            "",
                            material.username,
                            material.privateKeyPem,
                            material.publicKey,
                            material.passphrase,
                        )
                    }
                    true
                }
            }

            else -> {
                // 本地路径 / file:// 等无需凭据
                runCatching { GitNative.setCredentials("", "", "", "", "", "") }
                true
            }
        }
    }

    private fun remoteUrlLocked(name: String): String? {
        _remotes.value.firstOrNull { it.name == name }?.let { return it.url }
        val list = parseRemotes(runCatching { GitNative.remotes() }.getOrDefault(""))
        _remotes.value = list
        return list.firstOrNull { it.name == name }?.url
    }

    private suspend fun loadIdentity(): GitIdentity = GitIdentity(
        name = runCatching { AppStorage.preferences.gitUserName() }
            .getOrDefault("MobileCoder"),
        email = runCatching { AppStorage.preferences.gitUserEmail() }
            .getOrDefault("mobilecoder@local"),
    )

    private fun nativeError(fallback: String): String = runCatching {
        GitNative.lastError().trim()
    }.getOrDefault("").ifBlank { fallback }

    private fun postError(text: String) {
        _message.value = GitMessage(text, true)
    }

    private fun postInfo(text: String) {
        _message.value = GitMessage(text, false)
    }
}
