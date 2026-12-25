package com.mobilecoder.ide.feature.signing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import com.mobilecoder.ide.core.storage.SigningKeyMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 证书导出动作：Base64 / 密码 / CI Secret 复制与 keystore 下载。
 * 所有方法返回 null 表示成功，否则返回中文错误提示（不抛异常、不写日志）。
 */
object SigningActions {

    private const val DOWNLOAD_SUBDIR = "Download/MobileCoder"

    suspend fun copyBase64(context: Context, id: String): String? = try {
        val text = SigningController.base64(context, id)
        copyText(context, "签名 Base64", text)
        null
    } catch (t: Throwable) {
        "读取失败：${t.message ?: "未知错误"}"
    }

    suspend fun copyPassword(context: Context, id: String): String? = try {
        val material = SigningController.store()?.material(id)
            ?: return "证书不存在或已损坏"
        copyText(context, "签名密码", material.storePassword)
        null
    } catch (t: Throwable) {
        "读取失败：${t.message ?: "未知错误"}"
    }

    /** GitHub Actions / CI 四个 Secret 的键值文本（含明文密码，UI 需二次确认）。 */
    suspend fun ciSecretsText(context: Context, id: String): String {
        val material = SigningController.store()?.material(id)
            ?: throw SigningKeyException("证书不存在或已损坏")
        val base64 = withContext(Dispatchers.Default) {
            SigningKeyGenerator.base64(material.keystoreBytes)
        }
        return listOf(
            "ANDROID_KEYSTORE_BASE64=$base64",
            "ANDROID_KEYSTORE_PASSWORD=${material.storePassword}",
            "ANDROID_KEY_ALIAS=${material.meta.alias}",
            "ANDROID_KEY_PASSWORD=${material.keyPassword}",
        ).joinToString("\n")
    }

    suspend fun copyCiSecrets(context: Context, id: String): String? = try {
        copyText(context, "CI 签名配置", ciSecretsText(context, id))
        null
    } catch (t: Throwable) {
        "读取失败：${t.message ?: "未知错误"}"
    }

    /** 导出 keystore 到 `Download/MobileCoder/<name>.jks`（MediaStore 免权限）。 */
    suspend fun exportKeystore(context: Context, meta: SigningKeyMeta): String? {
        val material = try {
            SigningController.store()?.material(meta.id)
        } catch (_: Throwable) {
            null
        } ?: return "证书不存在或已损坏"
        val fileName = safeName(meta.name).ifBlank { meta.alias }.let { "$it.jks" }
        return withContext(Dispatchers.IO) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$DOWNLOAD_SUBDIR/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext "导出失败：系统拒绝创建下载记录"
                val ok = runCatching {
                    resolver.openOutputStream(uri)?.use { it.write(material.keystoreBytes) }
                        ?: error("无法打开输出流")
                }.isSuccess
                if (!ok) {
                    runCatching { resolver.delete(uri, null, null) }
                    return@withContext "导出失败：写入中断"
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                runCatching { resolver.update(uri, values, null, null) }
                null
            } catch (t: Throwable) {
                "导出失败：${t.message ?: "未知错误"}"
            }
        }
    }

    private fun copyText(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun safeName(name: String): String =
        name.trim().replace(Regex("[\\\\/:*?\"<>|\\s]+"), "-").take(48)
}
