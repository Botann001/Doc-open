package com.example.docopen.ui.viewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.isVisible
import com.example.docopen.model.DocumentCategory
import com.example.docopen.model.ParsedDocument
import dev.offlineoffice.office.OfficeClient
import kotlinx.coroutines.delay

/**
 * Penampil & editor dokumen Office (Word, Excel, PowerPoint, ODF, RTF) berbasis mesin
 * LibreOfficeKit + Collabora Online yang berjalan di proses terpisah `:office`
 * melalui `SurfaceControlViewHost` (diadaptasi dari arsitektur Libreon).
 */
@Composable
fun OfficeViewer(
    document: ParsedDocument.OfficeNative,
    officeClient: OfficeClient?,
    searchOpen: Boolean,
    onCloseSearch: () -> Unit,
    onSaveRequested: () -> Unit,
    onReload: () -> Unit,
    onFallbackLightweight: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (officeClient == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator()
                Text("Menyiapkan mesin LibreOffice...", style = MaterialTheme.typography.bodyMedium)
            }
        }
        return
    }

    val state by officeClient.state.collectAsState()
    val wordCount by officeClient.wordCount.collectAsState()
    val page by officeClient.page.collectAsState()
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val currentOnSave by rememberUpdatedState(onSaveRequested)

    LaunchedEffect(officeClient) {
        officeClient.saveRequests.collect { currentOnSave() }
    }
    LaunchedEffect(officeClient) {
        officeClient.linkRequests.collect { url -> openExternalLinkSafely(context, url) }
    }
    LaunchedEffect(officeClient, dark) {
        officeClient.setDarkTheme(dark)
    }

    var showEditHint by remember(officeClient) { mutableStateOf(false) }
    LaunchedEffect(officeClient) {
        officeClient.viewTaps.collect { showEditHint = true }
    }
    LaunchedEffect(showEditHint) {
        if (showEditHint) {
            delay(5_000L)
            showEditHint = false
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (document.readOnly) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(
                    text = "Mode hanya-baca: format ini dapat dilihat dengan presisi penuh namun tidak disimpan langsung.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
        }

        if (showEditHint && state == OfficeClient.State.Ready) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Sedang dalam mode baca. Ketuk tombol pensil di kanan bawah halaman untuk mengedit.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                    TextButton(onClick = { showEditHint = false }) { Text("OK") }
                }
            }
        }

        if (searchOpen && state == OfficeClient.State.Ready) {
            OfficeFindBar(
                client = officeClient,
                onClose = {
                    officeClient.clearFind()
                    onCloseSearch()
                }
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        setZOrderOnTop(true)
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) = officeClient.attach(this@apply)
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                                officeClient.resize(this@apply, width, height)
                            override fun surfaceDestroyed(holder: SurfaceHolder) = officeClient.detach(this@apply)
                        })
                    }
                },
                update = { view ->
                    view.alpha = if (state == OfficeClient.State.Ready) 1f else 0f
                    view.isVisible = state !is OfficeClient.State.Failed
                },
                modifier = Modifier.fillMaxSize()
            )

            when (val current = state) {
                OfficeClient.State.Loading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Membuka ${document.fileName}...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                is OfficeClient.State.Failed -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = current.message,
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.error
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(top = 16.dp)
                        ) {
                            Button(onClick = onReload) {
                                Text("Muat Ulang")
                            }
                            if (onFallbackLightweight != null) {
                                OutlinedButton(onClick = onFallbackLightweight) {
                                    Text("Mode Ringan")
                                }
                            }
                        }
                    }
                }
                OfficeClient.State.Ready -> Unit
            }
        }

        if (document.documentType.category == DocumentCategory.WORD && state == OfficeClient.State.Ready) {
            val pageLine = page?.let { (cur, total) -> "Hal $cur / $total" }
            val statusText = listOfNotNull(pageLine, wordCount).joinToString("  •  ")
            if (statusText.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OfficeFindBar(
    client: OfficeClient,
    onClose: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searched by remember { mutableStateOf<String?>(null) }
    var count by remember { mutableStateOf<Int?>(null) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(client) { client.found.collect { count = it } }

    fun triggerFind(backward: Boolean = false) {
        val q = query.trim()
        if (q.isEmpty()) return
        if (q != searched) {
            searched = q
            count = null
            client.find(q, all = true)
            client.find(q)
        } else {
            client.find(q, backward = backward)
        }
    }

    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Tutup pencarian")
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Cari di dokumen...") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { triggerFind() }),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Hapus")
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus)
            )
            val matchLabel = when (val c = count) {
                null -> ""
                0 -> "0"
                else -> "$c"
            }
            if (matchLabel.isNotEmpty()) {
                Text(
                    text = matchLabel,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }
            val canStep = searched != null && count != 0
            IconButton(onClick = { triggerFind(backward = true) }, enabled = canStep) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Sebelumnya")
            }
            IconButton(onClick = { triggerFind(backward = false) }, enabled = canStep) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Berikutnya")
            }
            TextButton(onClick = { searched = null; triggerFind() }) {
                Text("Cari")
            }
        }
    }
}

private fun openExternalLinkSafely(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
