package com.mobilecoder.ide.core.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android 签名证书元信息（不含 keystore 明文字节与明文密码）。
 *
 * 与 [SshKeyMeta] 同构：`isActive` 必须放主构造器，保证激活状态变化时
 * StateFlow 能发射新列表（数据类 equals 只比较主构造器属性）。
 */
data class SigningKeyMeta(
    val id: String,
    val name: String,
    /** keystore 导出/CI 使用的文件名（与别名 alias 独立，可不同）。 */
    val fileName: String = "",
    val alias: String,
    val algorithm: String,
    val keyBits: Int,
    val validityDays: Int,
    val subjectDn: String,
    val createdAt: Long,
    val notBefore: Long,
    val notAfter: Long,
    val certSha256: String,
    val certSha1: String,
    val storeType: String = "PKCS12",
    val storePasswordBlob: String = "",
    val keyPasswordBlob: String = "",
    /** 是否为全局默认签名证书。 */
    val isActive: Boolean = false,
)

/** 解密后的签名材料（仅内存持有，不写日志）。 */
data class SigningKeyMaterial(
    val meta: SigningKeyMeta,
    val keystoreBytes: ByteArray,
    val storePassword: String,
    val keyPassword: String,
)

/**
 * Android 签名证书库：
 *  - keystore 明文字节经 [CryptoBox] 加密后存 `files/signing/<id>.keystore`；
 *  - 别名 / 主题 / 有效期 / 指纹等索引存 DataStore；
 *  - 密码以密文存索引，参与构建时才在内存解密。
 */
class SigningKeyStore(
    private val paths: StoragePaths,
    private val dataStore: DataStore<Preferences>,
    private val crypto: CryptoBox,
) {

    private val _keys = MutableStateFlow<List<SigningKeyMeta>>(emptyList())
    val keys: StateFlow<List<SigningKeyMeta>> = _keys.asStateFlow()

    suspend fun refresh() {
        _keys.value = loadAll()
    }

    suspend fun activeId(): String = dataStore.data.first()[KEY_ACTIVE] ?: ""

    suspend fun setActive(id: String) {
        dataStore.edit { it[KEY_ACTIVE] = id }
        refresh()
    }

    /** 写入（或覆盖）一张证书：keystore 加密落盘，索引进 DataStore。 */
    suspend fun save(
        meta: SigningKeyMeta,
        keystoreBytes: ByteArray,
        storePassword: String,
        keyPassword: String,
    ): SigningKeyMeta {
        paths.signingKeys.mkdirs()
        val blob = crypto.encrypt(keystoreBytes)
        File(paths.signingKeys, "${meta.id}.keystore").writeBytes(blob)
        val stored = meta.copy(
            storePasswordBlob = crypto.encryptToString(storePassword),
            keyPasswordBlob = crypto.encryptToString(keyPassword),
            isActive = false,
        )
        val all = loadAll().filterNot { it.id == meta.id } + stored
        persist(all)
        if (activeId().isBlank() || activeId() == meta.id) {
            dataStore.edit { it[KEY_ACTIVE] = meta.id }
        }
        refresh()
        return keys.value.firstOrNull { it.id == meta.id } ?: stored
    }

    suspend fun delete(id: String) {
        File(paths.signingKeys, "$id.keystore").delete()
        val remaining = loadAll().filterNot { it.id == id }
        persist(remaining)
        if (activeId() == id) {
            dataStore.edit { it[KEY_ACTIVE] = remaining.firstOrNull()?.id ?: "" }
        }
        refresh()
    }

    /** 仅更新 keystore 文件名元信息，不改动密钥/别名/证书。 */
    suspend fun updateFileName(id: String, fileName: String) {
        val metas = loadAll()
        if (metas.none { it.id == id }) return
        persist(metas.map { if (it.id == id) it.copy(fileName = fileName) else it })
        refresh()
    }

    /** 取出解密后的 keystore 与密码（Base64 导出 / 运行时签名 / 导出文件共用）。 */
    suspend fun material(id: String): SigningKeyMaterial? {
        val meta = loadAll().firstOrNull { it.id == id } ?: return null
        val file = File(paths.signingKeys, "$id.keystore")
        if (!file.exists()) return null
        val bytes = runCatching { crypto.decrypt(file.readBytes()) }.getOrNull() ?: return null
        val storePassword = runCatching { crypto.decryptToString(meta.storePasswordBlob) }
            .getOrDefault("")
        val keyPassword = runCatching { crypto.decryptToString(meta.keyPasswordBlob) }
            .getOrDefault(storePassword)
        return SigningKeyMaterial(meta, bytes, storePassword, keyPassword)
    }

    suspend fun activeMaterial(): SigningKeyMaterial? = material(activeId())

    suspend fun metaOf(id: String): SigningKeyMeta? = loadAll().firstOrNull { it.id == id }

    // ---------------- 内部 ----------------

    private suspend fun loadAll(): List<SigningKeyMeta> {
        val active = activeId()
        val raw = dataStore.data.first()[KEY_KEYS] ?: return emptyList()
        return runCatching { parse(raw, active) }.getOrDefault(emptyList())
    }

    private suspend fun persist(metas: List<SigningKeyMeta>) {
        val array = JSONArray()
        metas.forEach { meta ->
            array.put(
                JSONObject()
                    .put("id", meta.id)
                    .put("name", meta.name)
                    .put("fileName", meta.fileName)
                    .put("alias", meta.alias)
                    .put("algorithm", meta.algorithm)
                    .put("keyBits", meta.keyBits)
                    .put("validityDays", meta.validityDays)
                    .put("subjectDn", meta.subjectDn)
                    .put("createdAt", meta.createdAt)
                    .put("notBefore", meta.notBefore)
                    .put("notAfter", meta.notAfter)
                    .put("certSha256", meta.certSha256)
                    .put("certSha1", meta.certSha1)
                    .put("storeType", meta.storeType)
                    .put("storePasswordBlob", meta.storePasswordBlob)
                    .put("keyPasswordBlob", meta.keyPasswordBlob),
            )
        }
        dataStore.edit { it[KEY_KEYS] = array.toString() }
    }

    private fun parse(raw: String, activeId: String): List<SigningKeyMeta> {
        val array = JSONArray(raw)
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.getString("id")
                add(
                    SigningKeyMeta(
                        id = id,
                        name = obj.optString("name"),
                        fileName = obj.optString("fileName"),
                        alias = obj.optString("alias"),
                        algorithm = obj.optString("algorithm", "RSA"),
                        keyBits = obj.optInt("keyBits", 2048),
                        validityDays = obj.optInt("validityDays", 10000),
                        subjectDn = obj.optString("subjectDn"),
                        createdAt = obj.optLong("createdAt"),
                        notBefore = obj.optLong("notBefore"),
                        notAfter = obj.optLong("notAfter"),
                        certSha256 = obj.optString("certSha256"),
                        certSha1 = obj.optString("certSha1"),
                        storeType = obj.optString("storeType", "PKCS12"),
                        storePasswordBlob = obj.optString("storePasswordBlob"),
                        keyPasswordBlob = obj.optString("keyPasswordBlob"),
                        isActive = id == activeId,
                    ),
                )
            }
        }
    }

    companion object {
        private val KEY_KEYS = stringPreferencesKey("signing_keys_index")
        private val KEY_ACTIVE = stringPreferencesKey("signing_active_key")

        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)
    }
}
