package com.mobilecoder.ide.feature.signing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilecoder.ide.core.common.ui.EmptyState
import com.mobilecoder.ide.core.storage.SigningKeyMeta
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * 「应用签名」主页面（二级路由，标题与返回条由 app 壳层统一渲染）。
 *
 * 列表 → 详情（内部二级页）→ 新建 / 导入弹窗；多证书 + 默认证书 + Base64 / CI 导出。
 */
@Composable
fun SigningScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keys by SigningController.keys.collectAsStateWithLifecycle()
    var detailId by rememberSaveable { mutableStateOf("") }
    var showGenerate by rememberSaveable { mutableStateOf(false) }
    var showImport by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val notify: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }

    LaunchedEffect(Unit) {
        SigningController.init(context)
        SigningController.refresh()
    }

    Box(modifier = modifier.fillMaxSize()) {
        val detail = keys.firstOrNull { it.id == detailId }
        if (detail != null) {
            SigningDetailPage(
                meta = detail,
                onBack = { detailId = "" },
                notify = notify,
                onChanged = { scope.launch { SigningController.refresh() } },
            )
        } else {
            SigningHome(
                keys = keys,
                onOpen = { detailId = it },
                onGenerate = { showGenerate = true },
                onImport = { showImport = true },
            )
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showGenerate) {
        GenerateSigningDialog(
            onDismiss = { showGenerate = false },
            onGenerated = { meta ->
                showGenerate = false
                detailId = meta.id
                notify("签名已生成并加密保存")
            },
        )
    }
    if (showImport) {
        ImportSigningDialog(
            onDismiss = { showImport = false },
            onImported = { meta ->
                showImport = false
                detailId = meta.id
                notify("签名已导入并加密保存")
            },
        )
    }
}

@Composable
private fun SigningHome(
    keys: List<SigningKeyMeta>,
    onOpen: (String) -> Unit,
    onGenerate: () -> Unit,
    onImport: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            OutlinedButton(
                onClick = onGenerate,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .heightIn(min = 40.dp),
            ) { Text("新建") }
            OutlinedButton(
                onClick = onImport,
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text("导入") }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (keys.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        title = "还没有签名证书",
                        subtitle = "新建用于 Release 打包或 CI 的签名文件",
                    )
                }
            } else {
                items(keys, key = { it.id }) { meta ->
                    SigningKeyCard(meta = meta, onOpen = { onOpen(meta.id) })
                }
            }
        }
    }
}

@Composable
private fun SigningKeyCard(meta: SigningKeyMeta, onOpen: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(
            containerColor = if (meta.isActive) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = meta.name.ifBlank { meta.alias },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (meta.isActive) {
                    Text(
                        text = "默认",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Text(
                text = "${SigningKeyGenerator.fileNameOf(meta)} · ${meta.alias} · ${meta.algorithm} ${meta.keyBits} · 有效期至 ${formatDate(meta.notAfter)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = meta.certSha256.take(47) + "…",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun formatDate(millis: Long): String =
    runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(millis)) }.getOrDefault("—")
