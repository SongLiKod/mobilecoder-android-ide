package com.mobilecoder.ide.core.storage

import java.io.File

/**
 * 存储结构（TECH.md 5. 存储结构设计）：
 * ```
 * /data/data/com.mobilecoder.ide/
 * ├── files/bin/         # CLI、Git、SSH 二进制工具
 * ├── files/projects/    # 用户所有项目源码
 * ├── files/ssh_keys/    # 加密密钥存储
 * ├── files/signing/     # 加密 Android 签名证书
 * ├── files/sdk/         # 编译环境
 * ├── files/snippets/    # 用户自定义代码片段（snippets.json）
 * ├── cache/tmp/         # 编译缓存
 * └── datastore/         # 主题、全局配置
 * ```
 */
data class StoragePaths(
    val files: File,
    val projects: File,
    val bin: File,
    val sshKeys: File,
    val signingKeys: File,
    val sdk: File,
    val snippets: File,
    val tmp: File,
) {
    /** 首次启动创建全部目录（幂等）。 */
    fun ensure() {
        listOf(files, projects, bin, sshKeys, signingKeys, sdk, snippets, tmp).forEach { dir ->
            if (!dir.exists()) dir.mkdirs()
        }
    }

    companion object {
        fun from(filesDir: File, cacheDir: File): StoragePaths = StoragePaths(
            files = filesDir,
            projects = File(filesDir, "projects"),
            bin = File(filesDir, "bin"),
            sshKeys = File(filesDir, "ssh_keys"),
            signingKeys = File(filesDir, "signing"),
            sdk = File(filesDir, "sdk"),
            snippets = File(filesDir, "snippets"),
            tmp = File(cacheDir, "tmp"),
        )
    }
}
