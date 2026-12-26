package com.mobilecoder.ide.feature.signing

import android.content.Context
import com.mobilecoder.ide.core.storage.AppStorage
import com.mobilecoder.ide.core.storage.ProjectMeta
import com.mobilecoder.ide.core.storage.SigningKeyMeta
import com.mobilecoder.ide.core.storage.SigningKeyStore
import com.mobilecoder.ide.core.storage.SigningRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 签名模块进程级入口（Application.onCreate 调用 init）。
 *
 * 幂等、非阻塞、绝不崩溃（镜像 SshController）。
 */
object SigningController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _keys = MutableStateFlow<List<SigningKeyMeta>>(emptyList())

    /** 证书索引（不含 keystore / 密码），UI 直接订阅。 */
    val keys: StateFlow<List<SigningKeyMeta>> = _keys.asStateFlow()

    @Volatile
    private var started = false

    fun init(context: Context) {
        try {
            if (started) return
            synchronized(this) {
                if (started) return
                AppStorage.init(context.applicationContext)
                started = true
                scope.launch { runCatching { AppStorage.signingKeys.keys.collect { _keys.value = it } } }
                scope.launch { runCatching { AppStorage.signingKeys.refresh() } }
                runCatching { SigningRuntime.installGradleInit(context.applicationContext) }
            }
        } catch (_: Throwable) {
            // 启动阶段绝不崩溃
        }
    }

    val ready: Boolean get() = started

    internal fun store(): SigningKeyStore? {
        if (!started) return null
        return runCatching { AppStorage.signingKeys }.getOrNull()
    }

    suspend fun refresh() {
        val store = store() ?: return
        runCatching { store.refresh() }
        runCatching { _keys.value = store.keys.value }
    }

    /** 生成并保存一张新证书。 */
    suspend fun create(context: Context, request: SigningGenerateRequest): SigningKeyMeta {
        val store = store() ?: throw SigningKeyException("存储层未就绪，请稍后重试")
        val result = withContext(Dispatchers.Default) {
            runCatching { SigningKeyGenerator.generate(request) }
                .getOrElse { t -> throw SigningKeyException(t.message ?: "生成签名失败") }
        }
        val meta = SigningKeyGenerator.newStoredMeta(
            SigningKeyStore.newId(),
            request.name,
            result.certInfo,
            request.fileName,
        )
        val saved = store.save(meta, result.keystoreBytes, request.password, request.password)

        SigningRuntime.refreshActive(context.applicationContext)
        refresh()
        return saved
    }

    /** 导入已有 keystore（PKCS12；系统支持时也含 JKS）。 */
    suspend fun importKey(
        context: Context,
        bytes: ByteArray,
        name: String,
        storePassword: String,
        alias: String,
        fileName: String = "",
    ): SigningKeyMeta {
        val store = store() ?: throw SigningKeyException("存储层未就绪，请稍后重试")
        val result = withContext(Dispatchers.Default) {
            runCatching { SigningKeyGenerator.inspect(bytes, storePassword, alias) }
                .getOrElse { t -> throw SigningKeyException(t.message ?: "导入签名失败") }
        }
        val meta = SigningKeyGenerator.newStoredMeta(
            SigningKeyStore.newId(),
            name,
            result.certInfo,
            fileName,
        )
        val saved = store.save(meta, result.keystoreBytes, storePassword, storePassword)
        SigningRuntime.refreshActive(context.applicationContext)
        refresh()
        return saved
    }

    /** 消耗的进度：复制 Base64 / 导出文件。 */
    suspend fun base64(context: Context, id: String): String {
        val store = store() ?: throw SigningKeyException("存储层未就绪")
        val material = store.material(id) ?: throw SigningKeyException("证书不存在或已损坏")
        return withContext(Dispatchers.Default) { SigningKeyGenerator.base64(material.keystoreBytes) }
    }

    suspend fun setActive(context: Context, id: String) {
        val store = store() ?: return
        store.setActive(id)
        SigningRuntime.refreshActive(context.applicationContext)
        refresh()
    }

    /** 修改证书的 keystore 文件名（只改元信息，不动密钥/别名/证书）。 */
    suspend fun setFileName(context: Context, id: String, fileName: String): String {
        val store = store() ?: throw SigningKeyException("存储层未就绪，请稍后重试")
        val meta = store.metaOf(id) ?: throw SigningKeyException("证书不存在")
        val normalized = SigningKeyGenerator.normalizeFileName(
            fileName,
            meta.name.ifBlank { meta.alias },
        )
        store.updateFileName(id, normalized)
        refresh()
        return normalized
    }

    /** 删除证书并解除所有显式关联它的项目（回落跟随默认）。 */
    suspend fun delete(context: Context, id: String): Int {
        val store = store() ?: return 0
        var unbound = 0
        runCatching {
            AppStorage.projects.list().filter { it.signingKeyId == id }.forEach { meta ->
                AppStorage.projects.setSigningKey(meta.relativePath, "")
                unbound++
            }
        }
        store.delete(id)
        SigningRuntime.refreshActive(context.applicationContext)
        refresh()
        return unbound
    }

    /** 项目关联证书；[keyId] 空串跟随默认，[ProjectMeta.SIGNING_NONE] 不使用。 */
    suspend fun bindProject(context: Context, relativePath: String, keyId: String) {
        AppStorage.projects.setSigningKey(relativePath, keyId)
        SigningRuntime.refreshActive(context.applicationContext)
    }

    suspend fun reloadKeys(context: Context) {
        runCatching {
            AppStorage.signingKeys.refresh()
            _keys.value = AppStorage.signingKeys.keys.value
        }
    }
}
