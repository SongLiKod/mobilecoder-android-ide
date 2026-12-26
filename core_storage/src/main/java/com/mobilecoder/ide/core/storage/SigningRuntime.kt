package com.mobilecoder.ide.core.storage

import android.content.Context
import android.system.Os
import java.io.File
import org.json.JSONObject

/** 一次签名运行时租约：哪次构建 / 终端 / AI 命令在用哪个项目的证书。 */
data class SigningLease(
    val projectRoot: String,
    /** 证书展示名（只用于日志，不含任何密钥材料）。 */
    val certName: String,
)

/**
 * 签名运行时：把项目关联的证书临时物化给任意打包工具使用。
 *
 * 设计：
 *  - 活跃租约（构建 / 终端会话 / AI 命令）期间，解密 keystore 到
 *    `cache/mc-signing/<certId>.jks`（0600），并把「项目根 → 证书信息」写入
 *    `files/.signing/runtime.json`；
 *  - `files/.gradle/init.d/mobilecoder-signing.gradle` 在每次 Gradle 构建时读注册表，
 *    按 Gradle 项目根路径前缀匹配并自动注入 `signingConfigs`，因此构建页、终端、
 *    opencode 等 AI CLI 调用的 Gradle 打包全部命中同一证书；
 *  - 不做任何持久化：进程启动清掉上次残留，租约全部释放后移除注册表条目；
 *  - 临时 keystore 保留到下次启动统一清理，避免刷新绑定时删掉进行中构建正在读取的文件。
 */
object SigningRuntime {

    private const val SIGNING_DIR = ".signing"
    private const val REGISTRY_NAME = "runtime.json"
    private const val REGISTRY_TSV_NAME = "runtime.tsv"
    private const val RUNTIME_TMP_DIR = "mc-signing"
    private const val INIT_SCRIPT_NAME = "mobilecoder-signing.gradle"
    private const val WRAPPER_MARKER = "MobileCoder apksigner wrapper"

    private val lock = Any()
    private val leaseCounts = mutableMapOf<String, Int>()
    private val entries = mutableMapOf<String, Entry>()

    /** 活跃租约的证书材料（含明文密码），仅内存缓存，供 release 重写注册表。 */
    private val materialCache = mutableMapOf<String, SigningKeyMaterial>()

    private data class Entry(
        val certId: String,
        val certName: String,
    )

    /** App 启动清理：删除上次进程遗留的临时 keystore 与注册表。 */
    fun cleanupStale(context: Context) {
        synchronized(lock) {
            leaseCounts.clear()
            entries.clear()
            materialCache.clear()
            runCatching { File(context.cacheDir, RUNTIME_TMP_DIR).deleteRecursively() }
            runCatching { File(context.filesDir, "$SIGNING_DIR/$REGISTRY_NAME").delete() }
            runCatching { File(context.filesDir, "$SIGNING_DIR/$REGISTRY_TSV_NAME").delete() }
        }
    }

    /** 幂等写入全局 Gradle init script 与 apksigner 包装脚本。 */
    fun installGradleInit(context: Context) {
        runCatching {
            val dir = File(context.filesDir, ".gradle/init.d")
            if (!dir.exists() && !dir.mkdirs()) return
            val file = File(dir, INIT_SCRIPT_NAME)
            if (runCatching { file.readText() }.getOrNull() != INIT_SCRIPT) {
                file.writeText(INIT_SCRIPT)
            }
        }
        installApksignerWrapper(context)
    }

    /**
     * `files/bin/apksigner` 包装脚本：已关联证书的项目里直接调用 apksigner 时，
     * 自动追加运行时 keystore 参数（命令行已带 `--ks` 则原样透传）。
     */
    private fun installApksignerWrapper(context: Context) {
        runCatching {
            val bin = File(context.filesDir, "bin")
            if (!bin.exists() && !bin.mkdirs()) return
            val file = File(bin, "apksigner")
            val existing = if (file.exists()) runCatching { file.readText() }.getOrNull() else null
            if (existing != null && !existing.contains(WRAPPER_MARKER)) return
            if (existing != WRAPPER_SCRIPT) {
                file.writeText(WRAPPER_SCRIPT)
                file.setExecutable(true, false)
            }
        }
    }

    /**
     * 进入签名租约：解析 [projectDir] 所属项目当前生效的证书并物化到运行时注册表。
     * 未找到项目 / 未关联且无默认 / 项目禁用签名时返回 null。
     */
    suspend fun acquire(context: Context, projectDir: File): SigningLease? {
        val resolved = resolveEffective(context, projectDir) ?: return null
        writeRuntimeKeystore(context, resolved.keyId, resolved.material.keystoreBytes)
        val lease = SigningLease(resolved.projectRoot, resolved.certName)
        synchronized(lock) {
            materialCache[resolved.keyId] = resolved.material
            leaseCounts[resolved.projectRoot] = (leaseCounts[resolved.projectRoot] ?: 0) + 1
            entries[resolved.projectRoot] = Entry(resolved.keyId, resolved.certName)
            writeRegistryLocked(context)
        }
        return lease
    }

    /** 释放租约；该项目的租约归零后从注册表移除（临时 keystore 留待下次启动清理）。 */
    fun release(context: Context, lease: SigningLease) {
        synchronized(lock) {
            val count = (leaseCounts[lease.projectRoot] ?: 1) - 1
            if (count <= 0) {
                leaseCounts.remove(lease.projectRoot)
                entries.remove(lease.projectRoot)
            } else {
                leaseCounts[lease.projectRoot] = count
            }
            writeRegistryLocked(context)
        }
    }

    /**
     * 项目绑定 / 默认证书变更后刷新活跃租约的注册表（下一次 Gradle 调用即生效）。
     * 没有活跃租约时仅清理注册表。
     */
    suspend fun refreshActive(context: Context) {
        val roots = synchronized(lock) { leaseCounts.keys.toList() }
        if (roots.isEmpty()) {
            synchronized(lock) {
                entries.clear()
                materialCache.clear()
                writeRegistryLocked(context)
            }
            return
        }
        val next = LinkedHashMap<String, Entry>()
        val nextMaterials = LinkedHashMap<String, SigningKeyMaterial>()
        for (root in roots) {
            val resolved = resolveEffective(context, File(root)) ?: continue
            writeRuntimeKeystore(context, resolved.keyId, resolved.material.keystoreBytes)
            next[root] = Entry(resolved.keyId, resolved.certName)
            nextMaterials[resolved.keyId] = resolved.material
        }
        synchronized(lock) {
            entries.clear()
            entries.putAll(next)
            materialCache.clear()
            materialCache.putAll(nextMaterials)
            writeRegistryLocked(context)
        }
    }

    /** 当前运行时已物化的证书 id（供测试/调试）。 */
    internal fun activeCertIds(): List<String> = synchronized(lock) {
        entries.values.map { it.certId }.distinct()
    }

    // ------------------------------------------------------------------

    private data class Resolved(
        val projectRoot: String,
        val keyId: String,
        val certName: String,
        val material: SigningKeyMaterial,
    )

    /**
     * 解析项目生效证书：
     *  - 项目位于 [projectDir] 的祖先（终端 / AI 命令的 cwd 可能是项目子目录）；
     *  - 项目显式 `SIGNING_NONE` → 不签名；
     *  - 显式绑定 id 优先；空串跟随全局默认证书；两者都没有 → null。
     */
    private suspend fun resolveEffective(context: Context, projectDir: File): Resolved? {
        val dir = canonical(projectDir)
        val projects = runCatching { AppStorage.projects.list() }.getOrDefault(emptyList())
        val project = projects
            .map { meta -> meta to canonical(AppStorage.projects.projectDir(meta.relativePath)) }
            .filter { (_, root) -> dir == root || dir.startsWith(root + File.separator) }
            .maxByOrNull { (_, root) -> root.length }
            ?.first ?: return null
        if (project.signingKeyId == ProjectMeta.SIGNING_NONE) return null
        val keyId = project.signingKeyId.ifBlank { AppStorage.signingKeys.activeId() }
        if (keyId.isBlank()) return null
        val material = AppStorage.signingKeys.material(keyId) ?: return null
        val root = canonical(AppStorage.projects.projectDir(project.relativePath))
        return Resolved(root, keyId, material.meta.name.ifBlank { material.meta.alias }, material)
    }

    private fun writeRuntimeKeystore(context: Context, keyId: String, bytes: ByteArray) {
        val dir = File(context.cacheDir, RUNTIME_TMP_DIR)
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "$keyId.jks")
        file.writeBytes(bytes)
        runCatching { Os.chmod(file.absolutePath, 384) } // 0600
    }

    private fun writeRegistryLocked(context: Context) {
        runCatching {
            val dir = File(context.filesDir, SIGNING_DIR)
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, REGISTRY_NAME)
            val tsv = File(dir, REGISTRY_TSV_NAME)
            if (entries.isEmpty()) {
                if (target.exists()) target.delete()
                if (tsv.exists()) tsv.delete()
                return
            }
            val tmpDir = File(context.cacheDir, RUNTIME_TMP_DIR)
            val json = JSONObject()
            val lines = ArrayList<String>()
            entries.forEach { (root, entry) ->
                val store = File(tmpDir, "${entry.certId}.jks")
                val material = runBlockingMaterial(entry.certId) ?: return@forEach
                json.put(
                    root,
                    JSONObject()
                        .put("certId", entry.certId)
                        .put("name", entry.certName)
                        .put("storeFile", store.absolutePath)
                        .put("storePassword", material.storePassword)
                        .put("keyAlias", material.meta.alias)
                        .put("keyPassword", material.keyPassword),
                )
                lines.add(
                    listOf(
                        root,
                        store.absolutePath,
                        material.storePassword,
                        material.meta.alias,
                        material.keyPassword,
                    ).joinToString("\t"),
                )
            }
            if (json.length() == 0) {
                if (target.exists()) target.delete()
                if (tsv.exists()) tsv.delete()
                return
            }
            val tmp = File(dir, "$REGISTRY_NAME.tmp")
            tmp.writeText(json.toString())
            runCatching { Os.chmod(tmp.absolutePath, 384) }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(json.toString())
                tmp.delete()
            }
            val tsvText = lines.joinToString("\n", postfix = "\n")
            tsv.writeText(tsvText)
            runCatching { Os.chmod(tsv.absolutePath, 384) }
        }
    }

    private fun runBlockingMaterial(keyId: String): SigningKeyMaterial? =
        synchronized(materialCache) { materialCache[keyId] }

    private fun canonical(file: File): String =
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

    private val WRAPPER_SCRIPT = """
        #!/bin/sh
        # MobileCoder apksigner wrapper：项目关联证书时自动追加 --ks 参数（已有 --ks 则透传）
        SDK="${'$'}{ANDROID_HOME:-${'$'}HOME/sdk}"
        REAL=""
        for d in "${'$'}SDK"/build-tools/*; do
            if [ -x "${'$'}d/apksigner" ]; then REAL="${'$'}d/apksigner"; fi
        done
        if [ -z "${'$'}REAL" ]; then
            echo "apksigner: 未找到 Android SDK build-tools（请先在环境中心安装 SDK）" >&2
            exit 127
        fi
        for a in "${'$'}@"; do
            case "${'$'}a" in --ks|--ks=*) exec "${'$'}REAL" "${'$'}@" ;; esac
        done
        REG="${'$'}HOME/.signing/runtime.tsv"
        if [ -f "${'$'}REG" ]; then
            LINE=$(awk -F '\t' -v cwd="${'$'}PWD" 'BEGIN { best=""; bl=-1 } { p=${'$'}1; if (cwd == p || index(cwd, p "/") == 1) { if (length(p) > bl) { bl=length(p); best=${'$'}0 } } } END { print best }' "${'$'}REG")
            if [ -n "${'$'}LINE" ]; then
                OLDIFS="${'$'}IFS"
                IFS="$(printf '\t')"
                read -r _ MC_APK_STORE MC_APK_KS_PASS MC_APK_ALIAS MC_APK_KEY_PASS <<EOF
        ${'$'}LINE
        EOF
                IFS="${'$'}OLDIFS"
                export MC_APK_KS_PASS MC_APK_KEY_PASS
                exec "${'$'}REAL" --ks "${'$'}MC_APK_STORE" --ks-key-alias "${'$'}MC_APK_ALIAS" --ks-pass env:MC_APK_KS_PASS --key-pass env:MC_APK_KEY_PASS "${'$'}@"
            fi
        fi
        exec "${'$'}REAL" "${'$'}@"
    """.trimIndent() + "\n"

    private val INIT_SCRIPT = """
        // MobileCoder 自动生成：把项目关联的签名证书注入 Gradle 构建（构建页 / 终端 / AI 工具共用）。
        // 证书信息由 App 的 SigningRuntime 写入 ~/.signing/runtime.json，仅在活跃租约期间存在。
        import groovy.json.JsonSlurper

        def mcHome = System.getenv('MOBILECODER_HOME')
        if (!mcHome) { mcHome = System.getenv('HOME') }
        if (!mcHome) { return }
        def mcRegistry = new File(mcHome, '.signing/runtime.json')

        gradle.beforeProject { proj ->
            proj.afterEvaluate {
                try {
                    if (!mcRegistry.isFile()) { return }
                    def data = new JsonSlurper().parse(mcRegistry)
                    if (!(data instanceof Map) || data.isEmpty()) { return }
                    if (!proj.plugins.hasPlugin('com.android.application')) { return }
                    def root = proj.rootProject.projectDir.canonicalPath
                    def bestKey = null
                    def bestLen = -1
                    data.keySet().each { k ->
                        def kp = new File(k.toString()).canonicalPath
                        if (root == kp || root.startsWith(kp + File.separator)) {
                            if (kp.length() > bestLen) {
                                bestLen = kp.length()
                                bestKey = k
                            }
                        }
                    }
                    if (bestKey == null) { return }
                    def entry = data[bestKey]
                    def android = proj.extensions.findByName('android')
                    if (android == null) { return }
                    def signingConfigs = android.signingConfigs
                    def sc = signingConfigs.findByName('mobilecoder') ?: signingConfigs.create('mobilecoder')
                    sc.storeFile = new File(entry.storeFile.toString())
                    sc.storePassword = entry.storePassword.toString()
                    sc.keyAlias = entry.keyAlias.toString()
                    sc.keyPassword = entry.keyPassword.toString()
                    android.buildTypes.all { bt -> bt.signingConfig = sc }
                } catch (Throwable t) {
                    proj.logger.warn('mobilecoder-signing: ' + (t.message ?: t.toString()))
                }
            }
        }
    """.trimIndent() + "\n"
}
