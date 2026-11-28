package com.example.docopen.ui.viewer

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.docopen.model.ParsedDocument
import com.example.docopen.ui.ViewerState
import com.example.docopen.ui.theme.badgeColor
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    state: ViewerState,
    onBack: () -> Unit,
    onSaveText: (String, Boolean) -> Unit,
    onSaveWord: (ParsedDocument.Word, Boolean) -> Unit,
    onConvertPdfToWord: () -> Unit,
    onConvertWordToPdf: () -> Unit
) {
    val context = LocalContext.current
    var searchOpen by remember(state) { mutableStateOf(false) }
    var searchQuery by remember(state) { mutableStateOf("") }
    var showControls by remember(state) { mutableStateOf(false) }
    var overflowOpen by remember(state) { mutableStateOf(false) }
    var isEditing by remember(state is ViewerState.Loading) { mutableStateOf(false) }

    BackHandler(onBack = {
        if (isEditing) isEditing = false else onBack()
    })

    val readyDoc = (state as? ViewerState.Ready)?.document
    val supportsSearch = readyDoc != null && readyDoc !is ParsedDocument.Pdf && !isEditing
    val supportsControls = (readyDoc is ParsedDocument.Text || readyDoc is ParsedDocument.Word) && !isEditing
    val supportsEdit = readyDoc is ParsedDocument.Text || readyDoc is ParsedDocument.Word

    val title = when (state) {
        is ViewerState.Loading -> state.fileName
        is ViewerState.Ready -> state.document.fileName
        is ViewerState.Error -> state.fileName
        ViewerState.Closed -> ""
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { if (isEditing) isEditing = false else onBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (readyDoc != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = readyDoc.documentType.badgeColor()
                                ) {
                                    Text(
                                        text = readyDoc.documentType.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    },
                    actions = {
                        if (readyDoc is ParsedDocument.Pdf) {
                            FilledTonalButton(
                                onClick = onConvertPdfToWord,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.padding(end = 2.dp)
                            ) {
                                Icon(Icons.Default.Transform, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("ke Word", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                            }
                        }
                        if (readyDoc is ParsedDocument.Word && !isEditing) {
                            FilledTonalButton(
                                onClick = onConvertWordToPdf,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.padding(end = 2.dp)
                            ) {
                                Icon(Icons.Default.Transform, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("ke PDF", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                            }
                        }
                        if (supportsEdit) {
                            IconButton(onClick = {
                                isEditing = !isEditing
                                if (isEditing) {
                                    searchOpen = false
                                    showControls = false
                                }
                            }) {
                                Icon(
                                    imageVector = if (isEditing) Icons.Default.Close else Icons.Default.Edit,
                                    contentDescription = if (isEditing) "Tutup editor" else "Edit teks",
                                    tint = if (isEditing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (readyDoc is ParsedDocument.Word && !isEditing) {
                            Box {
                                IconButton(onClick = { overflowOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Opsi lainnya")
                                }
                                DropdownMenu(
                                    expanded = overflowOpen,
                                    onDismissRequest = { overflowOpen = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(if (searchOpen) "Tutup Pencarian" else "Cari Teks") },
                                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            searchOpen = !searchOpen
                                            if (!searchOpen) searchQuery = ""
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Pengaturan Tampilan") },
                                        leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            showControls = !showControls
                                        }
                                    )
                                    if (state is ViewerState.Ready) {
                                        DropdownMenuItem(
                                            text = { Text("Bagikan") },
                                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                            onClick = {
                                                overflowOpen = false
                                                shareDocument(context, state)
                                            }
                                        )
                                    }
                                }
                            }
                        } else {
                            if (supportsSearch) {
                                IconButton(onClick = {
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                }) {
                                    Icon(Icons.Default.Search, contentDescription = "Cari dalam dokumen")
                                }
                            }
                            if (supportsControls) {
                                IconButton(onClick = { showControls = !showControls }) {
                                    Icon(Icons.Default.Tune, contentDescription = "Pengaturan tampilan")
                                }
                            }
                            if (state is ViewerState.Ready && !isEditing) {
                                IconButton(onClick = { shareDocument(context, state) }) {
                                    Icon(Icons.Default.Share, contentDescription = "Bagikan")
                                }
                            }
                        }
                    }
                )
                AnimatedVisibility(visible = searchOpen && supportsSearch) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Cari kata dalam dokumen...") },
                        singleLine = true,
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Hapus pencarian")
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (state) {
                is ViewerState.Loading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text("Membuka ${state.fileName}...")
                    }
                }
                is ViewerState.Error -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Gagal Membuka Dokumen",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onBack) {
                            Text("Kembali")
                        }
                    }
                }
                is ViewerState.Ready -> {
                    when (val doc = state.document) {
                        is ParsedDocument.Pdf -> PdfViewer(document = doc)
                        is ParsedDocument.Text -> TextViewer(
                            document = doc,
                            searchQuery = searchQuery,
                            showControls = showControls,
                            isEditing = isEditing,
                            onSaveText = { newText ->
                                onSaveText(newText, false)
                                isEditing = false
                            },
                            onSaveAsText = { newText ->
                                onSaveText(newText, true)
                            },
                            onCancelEdit = { isEditing = false }
                        )
                        is ParsedDocument.Word -> WordViewer(
                            document = doc,
                            searchQuery = searchQuery,
                            showControls = showControls,
                            isEditing = isEditing,
                            onSaveWord = { updatedWord ->
                                onSaveWord(updatedWord, false)
                                isEditing = false
                            },
                            onSaveAsWord = { updatedWord ->
                                onSaveWord(updatedWord, true)
                            },
                            onCancelEdit = { isEditing = false }
                        )
                        is ParsedDocument.Spreadsheet -> SpreadsheetViewer(
                            document = doc,
                            searchQuery = searchQuery
                        )
                        is ParsedDocument.Presentation -> PresentationViewer(
                            document = doc,
                            searchQuery = searchQuery
                        )
                    }
                }
                ViewerState.Closed -> Unit
            }
        }
    }
}

private fun shareDocument(context: Context, state: ViewerState.Ready) {
    val shareUri = state.sourceUri ?: state.sourceFile?.let { file ->
        runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    } ?: return

    val mime = state.document.documentType.mimeTypes.firstOrNull() ?: "*/*"
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, shareUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan ${state.document.fileName}"))
}

internal fun shareLocalFile(context: Context, file: File, displayName: String, mimeType: String) {
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan $displayName"))
}
