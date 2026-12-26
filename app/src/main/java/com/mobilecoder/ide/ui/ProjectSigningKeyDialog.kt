package com.mobilecoder.ide.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mobilecoder.ide.core.storage.ProjectMeta
import com.mobilecoder.ide.core.storage.SigningKeyMeta

/**
 * 为单个项目关联 Android 签名证书：
 *  - 空串：跟随全局默认签名（未设默认时显示为「未配置」）；
 *  - [ProjectMeta.SIGNING_NONE]：显式不使用自动签名；
 *  - 具体证书 id：显式关联。
 */
@Composable
internal fun ProjectSigningKeyDialog(
    boundKeyId: String,
    keys: List<SigningKeyMeta>,
    defaultKeyName: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val followLabel = if (defaultKeyName.isNullOrBlank()) {
        "跟随默认签名（未设置默认）"
    } else {
        "跟随默认签名（$defaultKeyName）"
    }
    val options = listOf(
        "" to followLabel,
    ) + keys.sortedByDescending { it.isActive }.map {
        it.id to (it.name.ifBlank { it.alias } + if (it.isActive) "（默认）" else "")
    } + listOf(ProjectMeta.SIGNING_NONE to "不使用自动签名")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("签名证书", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (id, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = id == boundKeyId,
                                onClick = { onSelect(id) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = id == boundKeyId, onClick = null)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
