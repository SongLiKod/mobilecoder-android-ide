package com.mobilecoder.ide.feature.signing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import com.mobilecoder.ide.core.storage.SigningKeyMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GenerateSigningDialog(
    onDismiss: () -> Unit,
    onGenerated: (SigningKeyMeta) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var name by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var validityText by remember { mutableStateOf("10000") }
    var keyBits by remember { mutableStateOf(2048) }
    var cn by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var ou by remember { mutableStateOf("") }
    var org by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    var state by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("新建签名证书", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称（备注）") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("keystore 文件名") },
                    placeholder = { Text("留空使用 别名.jks") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("别名 alias") },
                    placeholder = { Text("如 myapp-release") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码（store / key 共用）") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = if (showPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = { password = SigningKeyGenerator.randomPassword() },
                    enabled = !busy,
                ) { Text("生成随机密码", style = MaterialTheme.typography.labelMedium) }

                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = validityText,
                        onValueChange = { validityText = it.filter(Char::isDigit).take(5) },
                        label = { Text("有效期（天）") },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    listOf(2048 to "RSA 2048", 4096 to "RSA 4096").forEach { (bits, label) ->
                        FilterChip(
                            selected = keyBits == bits,
                            onClick = { if (!busy) keyBits = bits },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                OutlinedTextField(
                    value = cn,
                    onValueChange = { cn = it },
                    label = { Text("证书名称 CN（必填）") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { showAdvanced = !showAdvanced }, enabled = !busy) {
                    Text(
                        text = if (showAdvanced) "收起证书信息" else "更多证书信息（可选）",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                if (showAdvanced) {
                    OutlinedTextField(
                        value = org,
                        onValueChange = { org = it },
                        label = { Text("组织 O") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = ou,
                        onValueChange = { ou = it },
                        label = { Text("部门 OU") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = city,
                        onValueChange = { city = it },
                        label = { Text("城市 L") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = state,
                        onValueChange = { state = it },
                        label = { Text("省份 ST") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = country,
                        onValueChange = { country = it },
                        label = { Text("国家代码 C（2 位字母）") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = "正在生成密钥与证书…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (errorText.isNotBlank()) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    if (name.isBlank()) {
                        errorText = "请填写证书名称"
                        return@TextButton
                    }
                    if (alias.isBlank()) {
                        errorText = "请填写别名"
                        return@TextButton
                    }
                    if (cn.isBlank()) {
                        errorText = "请填写证书名称 CN"
                        return@TextButton
                    }
                    val days = validityText.toIntOrNull() ?: 0
                    busy = true
                    errorText = ""
                    scope.launch {
                        val result = runCatching {
                            SigningController.create(
                                context,
                                SigningGenerateRequest(
                                    name = name.trim(),
                                    alias = alias.trim(),
                                    fileName = fileName.trim(),
                                    password = password,
                                    validityDays = days,
                                    keyBits = keyBits,
                                    cn = cn.trim(),
                                    ou = ou.trim(),
                                    o = org.trim(),
                                    l = city.trim(),
                                    st = state.trim(),
                                    c = country.trim(),
                                ),
                            )
                        }
                        busy = false
                        result.fold(
                            onSuccess = { meta -> onGenerated(meta) },
                            onFailure = { t -> errorText = t.message ?: "生成失败" },
                        )
                    }
                },
            ) { Text("生成", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

@Composable
internal fun ImportSigningDialog(
    onDismiss: () -> Unit,
    onImported: (SigningKeyMeta) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var fileName by remember { mutableStateOf("") }
    var fileBytes by remember { mutableStateOf<ByteArray?>(null) }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取所选文件")
                    val label = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                        ?: "keystore"
                    bytes to label
                }
            }.fold(
                onSuccess = { (bytes, label) ->
                    fileBytes = bytes
                    fileName = label
                    if (name.isBlank()) name = label.substringBeforeLast('.')
                    errorText = ""
                },
                onFailure = { t -> errorText = t.message ?: "读取文件失败" },
            )
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("导入签名证书", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !busy,
                    ) { Text("选择 keystore") }
                    Text(
                        text = if (fileBytes == null) "未选择文件" else "已选择",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("keystore 文件名") },
                    placeholder = { Text("选择文件后自动带出") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称（备注）") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Keystore 密码（与 key 密码一致）") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("别名（留空自动选第一个私钥）") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (errorText.isNotBlank()) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    val bytes = fileBytes
                    if (bytes == null) {
                        errorText = "请先选择 keystore 文件"
                        return@TextButton
                    }
                    if (password.length < 6) {
                        errorText = "密码至少 6 位"
                        return@TextButton
                    }
                    busy = true
                    errorText = ""
                    scope.launch {
                        val result = runCatching {
                            SigningController.importKey(
                                context = context,
                                bytes = bytes,
                                name = name.trim(),
                                storePassword = password,
                                alias = alias.trim(),
                                fileName = fileName.trim(),
                            )
                        }
                        busy = false
                        result.fold(
                            onSuccess = { meta -> onImported(meta) },
                            onFailure = { t -> errorText = t.message ?: "导入失败" },
                        )
                    }
                },
            ) { Text("导入", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

/** 修改已有证书的 keystore 文件名（只改元信息，不动密钥/别名/证书）。 */
@Composable
internal fun EditSigningFileNameDialog(
    meta: SigningKeyMeta,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var fileName by remember(meta.id) { mutableStateOf(SigningKeyGenerator.fileNameOf(meta)) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("keystore 文件名", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("文件名") },
                    placeholder = { Text("如 flowget-release.jks") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (errorText.isNotBlank()) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    errorText = ""
                    scope.launch {
                        val result = runCatching {
                            SigningController.setFileName(context, meta.id, fileName)
                        }
                        busy = false
                        result.fold(
                            onSuccess = { normalized ->
                                onSaved(normalized)
                                onDismiss()
                            },
                            onFailure = { t -> errorText = t.message ?: "保存失败" },
                        )
                    }
                },
            ) { Text("保存", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}
