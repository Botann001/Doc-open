package com.example.docopen.ui.viewer

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.docopen.data.OpenDocumentTab
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.ui.ViewerState
import com.example.docopen.ui.theme.badgeColor
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    state: ViewerState,
    openTabs: List<OpenDocumentTab>,
    onBack: () -> Unit,
    onPickAnotherFile: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onReloadTab: (Boolean) -> Unit,
    onSaveOffice: (Boolean) -> Unit,
    onSaveText: (String, Boolean) -> Unit,
    onSaveWord: (ParsedDocument.Word, Boolean) -> Unit,
    onConvertPdfToWord: () -> Unit,
    onConvertWordToPdf: () -> Unit
) {
    val context = LocalContext.current
    val docIdentityKey = when (state) {
        is ViewerState.Ready -> state.tabId
            ?: state.sourceUri?.toString()
            ?: state.sourceFile?.absolutePath
            ?: state.document.fileName
        is ViewerState.Loading -> "loading:${state.fileName}"
        is ViewerState.Error -> "error:${state.fileName}"
        ViewerState.Closed -> "closed"
    }
    var searchOpen by remember(docIdentityKey) { mutableStateOf(false) }
    var searchQuery by remember(docIdentityKey) { mutableStateOf("") }
    var showControls by remember(docIdentityKey) { mutableStateOf(false) }
    var overflowOpen by remember(docIdentityKey) { mutableStateOf(false) }
    var isEditing by remember(docIdentityKey) { mutableStateOf(false) }
    var tabSwitcherOpen by remember { mutableStateOf(false) }

    BackHandler(onBack = {
        if (isEditing) isEditing = false else onBack()
    })

    val readyState = state as? ViewerState.Ready
    val readyDoc = readyState?.document
    val activeTab = openTabs.firstOrNull { it.id == readyState?.tabId }
    val isOfficeNative = readyDoc is ParsedDocument.OfficeNative
    val supportsInlineSearch = readyDoc != null && !isOfficeNative && !isEditing
    val supportsControls = (readyDoc is ParsedDocument.Text || readyDoc is ParsedDocument.Word) && !isEditing
    val supportsLegacyEdit = readyDoc is ParsedDocument.Text || readyDoc is ParsedDocument.Word
    val canFallbackLightweight = readyDoc is ParsedDocument.OfficeNative && readyDoc.documentType in setOf(
        DocumentType.DOC, DocumentType.DOCX, DocumentType.XLS, DocumentType.XLSX, DocumentType.PPT, DocumentType.PPTX
    )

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
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                                text = if (activeTab?.isDirty == true) "• $title" else title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    },
                    actions = {
                        // Chip jumlah tab terbuka ala Libreon untuk berpindah dokumen cepat
                        if (openTabs.isNotEmpty() && !isEditing) {
                            Surface(
                                onClick = { tabSwitcherOpen = true },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.outline),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.padding(end = 2.dp)
                            ) {
                                Text(
                                    text = "${openTabs.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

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

                        if ((readyDoc is ParsedDocument.Word || readyDoc is ParsedDocument.OfficeNative) && !isEditing) {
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

                        if (isOfficeNative) {
                            val currentReady = readyState!!
                            IconButton(onClick = { onSaveOffice(false) }) {
                                Icon(
                                    imageVector = Icons.Default.Save,
                                    contentDescription = "Simpan dokumen",
                                    tint = if (activeTab?.isDirty == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Box {
                                IconButton(onClick = { overflowOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Opsi lainnya")
                                }
                                DropdownMenu(
                                    expanded = overflowOpen,
                                    onDismissRequest = { overflowOpen = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(if (searchOpen) "Tutup Pencarian" else "Cari di Dokumen") },
                                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            searchOpen = !searchOpen
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Simpan Sebagai...") },
                                        leadingIcon = { Icon(Icons.Default.SaveAs, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            onSaveOffice(true)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Bagikan") },
                                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            shareDocument(context, currentReady)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Muat Ulang Mesin") },
                                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            onReloadTab(false)
                                        }
                                    )
                                    if (canFallbackLightweight) {
                                        DropdownMenuItem(
                                            text = { Text("Buka Mode Ringan (A4)") },
                                            leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null) },
                                            onClick = {
                                                overflowOpen = false
                                                onReloadTab(true)
                                            }
                                        )
                                    }
                                }
                            }
                        } else if (readyDoc is ParsedDocument.Word && !isEditing) {
                            val currentReady = readyState!!
                            IconButton(onClick = {
                                isEditing = true
                                searchOpen = false
                                showControls = false
                            }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit teks")
                            }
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
                                    DropdownMenuItem(
                                        text = { Text("Bagikan") },
                                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            shareDocument(context, currentReady)
                                        }
                                    )
                                }
                            }
                        } else {
                            if (supportsLegacyEdit) {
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
                            if (supportsInlineSearch) {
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
                            if (readyState != null && !isEditing) {
                                IconButton(onClick = { shareDocument(context, readyState) }) {
                                    Icon(Icons.Default.Share, contentDescription = "Bagikan")
                                }
                            }
                        }
                    }
                )
                AnimatedVisibility(visible = searchOpen && supportsInlineSearch) {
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
                        is ParsedDocument.OfficeNative -> OfficeViewer(
                            document = doc,
                            officeClient = state.officeClient,
                            searchOpen = searchOpen,
                            onCloseSearch = { searchOpen = false },
                            onSaveRequested = { onSaveOffice(false) },
                            onReload = { onReloadTab(false) },
                            onFallbackLightweight = if (canFallbackLightweight) {
                                { onReloadTab(true) }
                            } else null
                        )
                        is ParsedDocument.Pdf -> PdfViewer(
                            document = doc,
                            searchQuery = searchQuery
                        )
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

    if (tabSwitcherOpen) {
        ModalBottomSheet(onDismissRequest = { tabSwitcherOpen = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Tab Dokumen (${openTabs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(onClick = {
                        tabSwitcherOpen = false
                        onPickAnotherFile()
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Buka File")
                    }
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(openTabs, key = { it.id }) { tab ->
                        val isCurrent = tab.id == readyState?.tabId
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            border = if (isCurrent) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    tabSwitcherOpen = false
                                    onSelectTab(tab.id)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = tab.documentType.badgeColor()
                                ) {
                                    Text(
                                        text = tab.documentType.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tab.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (tab.isDirty) {
                                        Text(
                                            text = "Ada perubahan belum disimpan (terjaga di pemulihan)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onCloseTab(tab.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Tutup tab", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun shareDocument(context: Context, state: ViewerState.Ready) {
    // Jika OfficeNative, bagikan salinan kerja terbaru (termasuk perubahan) via FileProvider
    val officeFile = (state.document as? ParsedDocument.OfficeNative)?.workingFile?.takeIf { it.isFile }
    val shareUri = officeFile?.let { file ->
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }.getOrNull()
    } ?: state.sourceUri ?: state.sourceFile?.let { file ->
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
