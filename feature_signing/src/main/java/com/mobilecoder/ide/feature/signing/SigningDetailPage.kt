package com.mobilecoder.ide.feature.signing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobilecoder.ide.core.common.ui.AppAlertDialog
import com.mobilecoder.ide.core.storage.SigningKeyMeta
import kotlinx.coroutines.launch

/**
 * 证书详情页（模块内二级页）：证书信息 + Base64 预览 + 复制/导出/设为默认/删除。
 * 密码与 CI 配置含敏感信息，复制前均二次确认。
 */
@Composable
internal fun SigningDetailPage(
    meta: SigningKeyMeta,
    onBack: () -> Unit,
    notify: (String) -> Unit,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var base64Preview by remember(meta.id) { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf(false) }
    var confirmCi by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showEditFileName by remember { mutableStateOf(false) }

    LaunchedEffect(meta.id) {
        base64Preview = runCatching { SigningController.base64(context, meta.id) }.getOrDefault("")
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = meta.name.ifBlank { meta.alias },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (meta.isActive) {
                Text(
                    text = "默认",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            ),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InfoLine("文件名", SigningKeyGenerator.fileNameOf(meta))
                InfoLine("别名", meta.alias)
                InfoLine("算法", "${meta.algorithm} ${meta.keyBits} 位")
                InfoLine("有效期", "${formatDate(meta.notBefore)} ~ ${formatDate(meta.notAfter)}")
                InfoLine("主题", meta.subjectDn)
                InfoLine("SHA-256", meta.certSha256)
                InfoLine("SHA-1", meta.certSha1)
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))

        Text(
            text = "Base64（ANDROID_KEYSTORE_BASE64）",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            SelectionContainer {
                Text(
                    text = if (base64Preview.isBlank()) {
                        "正在读取…"
                    } else if (base64Preview.length > 180) {
                        base64Preview.take(180) + "…（点击复制完整内容）"
                    } else {
                        base64Preview
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    scope.launch {
                        val err = SigningActions.copyBase64(context, meta.id)
                        busy = false
                        notify(err ?: "已复制 Base64（含私钥，注意保管）")
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("复制 Base64") }

            OutlinedButton(
                onClick = { confirmPassword = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("复制密码") }

            OutlinedButton(
                onClick = { confirmCi = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("复制 CI 配置（4 项 Secret）") }

            OutlinedButton(
                onClick = {
                    if (busy) return@OutlinedButton
                    busy = true
                    scope.launch {
                        val err = SigningActions.exportKeystore(context, meta)
                        busy = false
                        notify(err ?: "已导出 keystore 到 下载/MobileCoder/")
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("导出 keystore 文件") }

            OutlinedButton(
                onClick = { showEditFileName = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("修改文件名") }

            if (!meta.isActive) {
                OutlinedButton(
                    onClick = {
                        if (busy) return@OutlinedButton
                        busy = true
                        scope.launch {
                            runCatching { SigningController.setActive(context, meta.id) }
                            busy = false
                            onChanged()
                            notify("已设为默认签名")
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("设为默认签名") }
            }

            TextButton(
                onClick = { confirmDelete = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("删除证书", color = MaterialTheme.colorScheme.error)
            }
        }
        Text(
            text = "签名文件和密码丢失后无法更新已发布应用，请及时导出备份。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }

    if (confirmPassword) {
        AppAlertDialog(
            title = "复制签名密码",
            message = "将把 keystore 密码复制到剪贴板，并保存到已安装的签名文件与 CI 中使用。注意不要在公共设备上泄露。",
            confirmLabel = "复制",
            onConfirm = {
                confirmPassword = false
                scope.launch {
                    val err = SigningActions.copyPassword(context, meta.id)
                    notify(err ?: "已复制密码")
                }
            },
            onDismiss = { confirmPassword = false },
        )
    }
    if (confirmCi) {
        AppAlertDialog(
            title = "复制 CI 配置",
            message = "将复制 ANDROID_KEYSTORE_BASE64、ANDROID_KEYSTORE_PASSWORD、ANDROID_KEY_ALIAS、ANDROID_KEY_PASSWORD 四项，内容包含明文密码，请勿提交到仓库。",
            confirmLabel = "复制",
            onConfirm = {
                confirmCi = false
                scope.launch {
                    val err = SigningActions.copyCiSecrets(context, meta.id)
                    notify(err ?: "已复制 CI 配置（4 项 Secret）")
                }
            },
            onDismiss = { confirmCi = false },
        )
    }
    if (showEditFileName) {
        EditSigningFileNameDialog(
            meta = meta,
            onDismiss = { showEditFileName = false },
            onSaved = { fileName ->
                onChanged()
                notify("文件名已改为 $fileName")
            },
        )
    }
    if (confirmDelete) {
        AppAlertDialog(
            title = "删除证书",
            message = "确认删除「${meta.name.ifBlank { meta.alias }}」？关联项目将回落为跟随默认签名，删除后不可恢复。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                confirmDelete = false
                busy = true
                scope.launch {
                    val unbound = runCatching { SigningController.delete(context, meta.id) }.getOrDefault(0)
                    busy = false
                    onChanged()
                    notify(if (unbound > 0) "已删除，并解除 $unbound 个项目关联" else "已删除")
                    onBack()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectionContainer {
            Text(
                text = value.ifBlank { "—" },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
