package com.mobilecoder.ide.feature.git

import java.io.File

/** 项目远程仓库的认证协议分类（决定项目卡片显示 SSH 密钥还是 HTTP(S) 认证）。 */
enum class ProjectRemoteProtocol {
    /** `ssh://…` 或 SCP 风格 `git@host:path`（使用 SSH 密钥）。 */
    SSH,

    /** `http://…` / `https://…`（使用 HTTPS 凭据，不使用 SSH 密钥）。 */
    HTTPS,

    /** 本地路径 / `file://` 远程。 */
    LOCAL,

    /** 其他未识别协议。 */
    OTHER,

    /** 非 Git 仓库或没有配置远程。 */
    NONE,
}

/** 项目远程摘要（只读 `.git/config`，不触碰 native 仓库句柄）。 */
data class ProjectRemoteInfo(
    val protocol: ProjectRemoteProtocol,
    val url: String = "",
) {
    companion object {
        val NONE = ProjectRemoteInfo(ProjectRemoteProtocol.NONE)
    }
}

/**
 * 项目卡片展示用的远程协议探测：
 * 直接读取项目 `.git/config` 里远程的 `url`（优先 `origin`，否则取首个远程），
 * 与 [GitController] 的 SSH / HTTPS 分支判定口径保持一致。
 */
object ProjectRemoteInspector {

    /** scp 风格 SSH 地址：`git@host:path`（与 GitController 的匹配规则一致）。 */
    private val SCP_URL = Regex("""^[A-Za-z0-9._-]+@[A-Za-z0-9._-]+:.+""")
    private val REMOTE_SECTION = Regex("""^remote\s+"(.+)"$""", RegexOption.IGNORE_CASE)

    /** 探测项目目录的远程协议；非 Git 仓库、无远程或读取失败均回落 [ProjectRemoteProtocol.NONE]。 */
    fun inspect(projectDir: File): ProjectRemoteInfo {
        val url = readRemoteUrl(projectDir) ?: return ProjectRemoteInfo.NONE
        return ProjectRemoteInfo(protocolOf(url), url)
    }

    /** 判断远程 URL 的认证协议（空串 → NONE）。 */
    fun protocolOf(url: String?): ProjectRemoteProtocol {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return ProjectRemoteProtocol.NONE
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> ProjectRemoteProtocol.HTTPS
            lower.startsWith("ssh://") || SCP_URL.matches(trimmed) -> ProjectRemoteProtocol.SSH
            lower.startsWith("file://") || trimmed.startsWith("/") || trimmed.startsWith("./") ||
                trimmed.startsWith("../") -> ProjectRemoteProtocol.LOCAL
            else -> ProjectRemoteProtocol.OTHER
        }
    }

    private fun readRemoteUrl(projectDir: File): String? {
        val gitDir = resolveGitDir(projectDir) ?: return null
        val config = File(gitDir, "config")
        if (!config.isFile) return null
        val text = runCatching { config.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return parseRemoteUrl(text)
    }

    /** `.git` 目录或 `.git` 文件（worktree / submodule：`gitdir: ...`）。 */
    private fun resolveGitDir(projectDir: File): File? {
        val dotGit = File(projectDir, ".git")
        if (dotGit.isDirectory) return dotGit
        if (!dotGit.isFile) return null
        val line = runCatching { dotGit.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.lineSequence()
            ?.firstOrNull { it.trim().startsWith("gitdir:", ignoreCase = true) }
            ?: return null
        val raw = line.substringAfter(':').trim()
        if (raw.isEmpty()) return null
        val target = if (File(raw).isAbsolute) File(raw) else File(projectDir, raw)
        return runCatching { target.canonicalFile }.getOrNull() ?: target
    }

    /** 解析 `.git/config`：优先 `[remote "origin"]` 的 `url`，否则首个远程的 `url`。 */
    internal fun parseRemoteUrl(configText: String): String? {
        var inRemote = false
        var remoteName = ""
        var originUrl: String? = null
        var firstUrl: String? = null
        for (rawLine in configText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                val section = line.substring(1, line.length - 1).trim()
                val match = REMOTE_SECTION.matchEntire(section)
                inRemote = match != null
                remoteName = match?.groupValues?.get(1).orEmpty()
                continue
            }
            if (!inRemote) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            if (!line.substring(0, eq).trim().equals("url", ignoreCase = true)) continue
            val value = line.substring(eq + 1).trim()
            if (value.isEmpty()) continue
            if (firstUrl == null) firstUrl = value
            if (originUrl == null && remoteName.equals("origin", ignoreCase = true)) {
                originUrl = value
            }
        }
        return originUrl ?: firstUrl
    }
}
