package com.example.docopen.ui

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.docopen.converter.DocxWriter
import com.example.docopen.converter.PdfToDocxConverter
import com.example.docopen.converter.WordToPdfConverter
import com.example.docopen.data.DocumentFileOps
import com.example.docopen.data.DocumentTabStore
import com.example.docopen.data.OpenDocumentTab
import com.example.docopen.data.RecentDocument
import com.example.docopen.data.RecentDocumentsStore
import com.example.docopen.data.SampleDocumentItem
import com.example.docopen.data.SampleDocumentsGenerator
import com.example.docopen.model.DocumentCategory
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.parser.DocumentLoader
import dev.offlineoffice.office.OfficeClient
import dev.offlineoffice.office.OfficeEngineAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

sealed interface ViewerState {
    data object Closed : ViewerState
    data class Loading(val fileName: String) : ViewerState
    data class Ready(
        val document: ParsedDocument,
        val sourceUri: Uri?,
        val sourceFile: File?,
        val tabId: String? = null,
        val officeClient: OfficeClient? = null
    ) : ViewerState
    data class Error(val fileName: String, val message: String) : ViewerState
}

data class ConvertedFileResult(
    val file: File,
    val fileName: String,
    val documentType: DocumentType,
    val mimeType: String
)

data class PendingSaveAsRequest(
    val bytes: ByteArray,
    val suggestedName: String,
    val mimeType: String,
    val clearDirtyTabId: String? = null
)

data class ConversionUiState(
    val isBusy: Boolean = false,
    val progressMessage: String? = null,
    val completedResult: ConvertedFileResult? = null,
    val pendingSaveAs: PendingSaveAsRequest? = null,
    val statusMessage: String? = null
)

data class HomeUiState(
    val selectedCategory: DocumentCategory = DocumentCategory.ALL,
    val searchQuery: String = "",
    val openTabs: List<OpenDocumentTab> = emptyList(),
    val recentDocuments: List<RecentDocument> = emptyList(),
    val samples: List<SampleDocumentItem> = emptyList()
)

class DocOpenViewModel(application: Application) : AndroidViewModel(application) {

    private val store = RecentDocumentsStore(application)
    private val tabStore = DocumentTabStore(application)

    private val selectedCategory = MutableStateFlow(DocumentCategory.ALL)
    private val searchQuery = MutableStateFlow("")
    private val samples = MutableStateFlow<List<SampleDocumentItem>>(emptyList())

    private val _openTabs = MutableStateFlow<List<OpenDocumentTab>>(emptyList())
    val openTabs: StateFlow<List<OpenDocumentTab>> = _openTabs.asStateFlow()

    private val _viewerState = MutableStateFlow<ViewerState>(ViewerState.Closed)
    val viewerState: StateFlow<ViewerState> = _viewerState.asStateFlow()

    private val _conversionState = MutableStateFlow(ConversionUiState())
    val conversionState: StateFlow<ConversionUiState> = _conversionState.asStateFlow()

    private val tabsRestored = CompletableDeferred<Unit>()
    private val tabsLock = Any()
    private val tabsPersistMutex = Mutex()
    private var activeOfficeClient: OfficeClient? = null
    private var activeOfficeTabId: String? = null
    private var officeMonitorJob: Job? = null

    val homeState: StateFlow<HomeUiState> = combine(
        selectedCategory,
        searchQuery,
        _openTabs,
        store.recentsFlow,
        samples
    ) { category, query, tabs, recents, sampleList ->
        val trimmed = query.trim()
        val filteredRecents = recents.filter { doc ->
            val matchCat = category == DocumentCategory.ALL || doc.documentType.category == category
            val matchQuery = trimmed.isEmpty() || doc.fileName.contains(trimmed, ignoreCase = true)
            matchCat && matchQuery
        }
        val filteredSamples = sampleList.filter { sample ->
            val matchCat = category == DocumentCategory.ALL || sample.documentType.category == category
            val matchQuery = trimmed.isEmpty() || sample.title.contains(trimmed, ignoreCase = true)
            matchCat && matchQuery
        }
        HomeUiState(
            selectedCategory = category,
            searchQuery = query,
            openTabs = tabs,
            recentDocuments = filteredRecents,
            samples = filteredSamples
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeUiState())

    init {
        viewModelScope.launch {
            samples.value = SampleDocumentsGenerator.ensureSamples(getApplication())
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val restored = tabStore.loadTabs()
                val activeIds: Set<String>
                synchronized(tabsLock) {
                    val existing = _openTabs.value
                    val merged = if (existing.isEmpty()) {
                        restored
                    } else {
                        (existing + restored)
                            .distinctBy { it.id }
                            .sortedByDescending { it.lastActiveMillis }
                            .take(DocumentTabStore.MAX_OPEN_TABS)
                    }
                    _openTabs.value = merged
                    activeIds = merged.map { it.id }.toSet()
                }
                tabStore.pruneOrphanRecoveryDirs(activeIds)
            } finally {
                tabsRestored.complete(Unit)
            }
        }
    }

    fun selectCategory(category: DocumentCategory) {
        selectedCategory.value = category
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun openUri(uri: Uri, takePersistablePermission: Boolean = false) {
        val context = getApplication<Application>()
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File)
            if (file != null && file.exists()) {
                val knownTitle = homeState.value.recentDocuments
                    .firstOrNull { it.uriString == uri.toString() }
                    ?.fileName
                    ?: if (file.parentFile?.name == "recent_cache") file.name.substringAfter('_', file.name) else file.name
                openLocalFile(file, knownTitle, recordInRecents = true)
                return
            }
        }

        // Fokuskan tab yang sudah terbuka bila file yang sama dibuka kembali
        val existingTab = _openTabs.value.firstOrNull { it.matchesSource(uri.toString(), null) }
        if (existingTab != null && existingTab.recoveryFile.isFile) {
            selectTab(existingTab.id)
            return
        }

        if (takePersistablePermission) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.onFailure {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
        }

        val meta = DocumentLoader.queryMeta(context, uri)
        _viewerState.value = ViewerState.Loading(meta.displayName)

        viewModelScope.launch {
            tabsRestored.await()
            val restoredMatch = _openTabs.value.firstOrNull { it.matchesSource(uri.toString(), null) }
            if (restoredMatch != null && restoredMatch.recoveryFile.isFile) {
                openTabInternal(restoredMatch.copy(lastActiveMillis = System.currentTimeMillis()), forceLightweight = false)
                return@launch
            }

            val tabId = tabStore.reserveTabId()
            var tabRegistered = false
            try {
                val hintType = DocumentLoader.detectTypeHint(meta.displayName, meta.mimeType)
                val initialExt = meta.displayName.substringAfterLast('.', "").takeIf { it.isNotBlank() && it != meta.displayName }
                    ?: hintType?.extension
                    ?: "bin"
                val recoveryFile = withContext(Dispatchers.IO) {
                    val dest = tabStore.recoveryFileFor(tabId, initialExt)
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Tidak dapat membuka file: ${meta.displayName}")
                    input.use { ins -> dest.outputStream().use { outs -> ins.copyTo(outs) } }
                    if (!dest.isFile) {
                        throw FileNotFoundException("File kerja dokumen tidak ditemukan: ${meta.displayName}")
                    }
                    dest
                }
                val resolvedType = withContext(Dispatchers.IO) {
                    DocumentLoader.detectTypeFromFile(recoveryFile, meta.displayName, meta.mimeType)
                } ?: throw IllegalArgumentException("Format file tidak dikenali: ${meta.displayName}")

                val finalRecoveryFile = withContext(Dispatchers.IO) {
                    if (recoveryFile.extension.equals(resolvedType.extension, ignoreCase = true)) {
                        recoveryFile
                    } else {
                        val renamed = tabStore.recoveryFileFor(tabId, resolvedType.extension)
                        if (recoveryFile.renameTo(renamed)) renamed else recoveryFile
                    }
                }
                if (resolvedType == DocumentType.PDF) {
                    DocumentLoader.validatePdfFile(finalRecoveryFile)
                } else if (!finalRecoveryFile.isFile) {
                    throw FileNotFoundException("File kerja dokumen tidak ditemukan: ${meta.displayName}")
                }
                val finalSizeBytes = finalRecoveryFile.length()

                val persisted = hasPersistedReadPermission(context, uri)
                val cachedCopy = if (!persisted && uri.scheme == "content") {
                    withContext(Dispatchers.IO) {
                        DocumentFileOps.cacheEphemeralCopyFromFile(context, finalRecoveryFile, meta.displayName)
                    }
                } else null

                val recentUriString = if (cachedCopy != null) Uri.fromFile(cachedCopy).toString() else uri.toString()
                val tab = OpenDocumentTab(
                    id = tabId,
                    displayName = meta.displayName,
                    documentType = resolvedType,
                    sourceUriString = if (persisted) uri.toString() else null,
                    sourceFilePath = cachedCopy?.absolutePath,
                    recoveryFilePath = finalRecoveryFile.absolutePath,
                    fileSizeBytes = finalSizeBytes,
                    isDirty = false,
                    lastActiveMillis = System.currentTimeMillis()
                )
                upsertTab(tab, persistAsync = false)
                tabRegistered = true
                persistCurrentTabs()
                store.upsertRecent(
                    uriString = recentUriString,
                    fileName = meta.displayName,
                    documentType = resolvedType,
                    fileSizeBytes = finalSizeBytes
                )
                openTabInternal(tab, forceLightweight = false, updateTabTimestamp = false)
            } catch (err: CancellationException) {
                if (!tabRegistered) {
                    withContext(Dispatchers.IO) { tabStore.deleteRecoveryFor(tabId) }
                }
                throw err
            } catch (err: Throwable) {
                if (!tabRegistered) {
                    withContext(Dispatchers.IO) { tabStore.deleteRecoveryFor(tabId) }
                }
                val fallbackCached = withContext(Dispatchers.IO) {
                    DocumentFileOps.findCachedCopy(context, meta.displayName, meta.sizeBytes)
                }
                if (fallbackCached != null) {
                    openLocalFile(fallbackCached, meta.displayName, recordInRecents = true)
                    return@launch
                }
                val isExpiredGrant = DocumentFileOps.isEphemeralUriString(uri.toString()) ||
                    err is SecurityException ||
                    (err.message?.contains("No content provider", ignoreCase = true) == true) ||
                    (err.message?.contains("Permission", ignoreCase = true) == true)
                val friendlyMsg = if (isExpiredGrant) {
                    "Izin akses sementara dari aplikasi pengirim sudah berakhir. Silakan buka ulang file dari WhatsApp/Telegram atau tombol Pilih File."
                } else {
                    err.localizedMessage ?: "Gagal membuka dokumen"
                }
                _viewerState.value = ViewerState.Error(fileName = meta.displayName, message = friendlyMsg)
            } finally {
                tabStore.releaseTabId(tabId)
            }
        }
    }

    fun openSample(sample: SampleDocumentItem) {
        openLocalFile(sample.file, sample.title)
    }

    fun openLocalFile(file: File, displayTitle: String = file.name, recordInRecents: Boolean = false) {
        val existingTab = _openTabs.value.firstOrNull { it.matchesSource(null, file.absolutePath) }
        if (existingTab != null && existingTab.recoveryFile.isFile) {
            selectTab(existingTab.id)
            return
        }

        _viewerState.value = ViewerState.Loading(displayTitle)
        viewModelScope.launch {
            tabsRestored.await()
            val restoredMatch = _openTabs.value.firstOrNull { it.matchesSource(null, file.absolutePath) }
            if (restoredMatch != null && restoredMatch.recoveryFile.isFile) {
                openTabInternal(restoredMatch.copy(lastActiveMillis = System.currentTimeMillis()), forceLightweight = false)
                return@launch
            }

            val tabId = tabStore.reserveTabId()
            var tabRegistered = false
            try {
                val resolvedType = withContext(Dispatchers.IO) {
                    DocumentLoader.detectTypeFromFile(file, displayTitle, null)
                } ?: throw IllegalArgumentException("Format file tidak dikenali: $displayTitle")

                val recoveryFile = withContext(Dispatchers.IO) {
                    val dest = tabStore.recoveryFileFor(tabId, resolvedType.extension)
                    file.copyTo(dest, overwrite = true)
                    if (!dest.isFile) {
                        throw FileNotFoundException("File kerja dokumen tidak ditemukan: $displayTitle")
                    }
                    dest
                }
                if (resolvedType == DocumentType.PDF) {
                    DocumentLoader.validatePdfFile(recoveryFile)
                }
                val finalSizeBytes = recoveryFile.length()

                val tab = OpenDocumentTab(
                    id = tabId,
                    displayName = displayTitle,
                    documentType = resolvedType,
                    sourceUriString = null,
                    sourceFilePath = file.absolutePath,
                    recoveryFilePath = recoveryFile.absolutePath,
                    fileSizeBytes = finalSizeBytes,
                    isDirty = false,
                    lastActiveMillis = System.currentTimeMillis()
                )
                upsertTab(tab, persistAsync = false)
                tabRegistered = true
                persistCurrentTabs()
                if (recordInRecents) {
                    store.upsertRecent(
                        uriString = Uri.fromFile(file).toString(),
                        fileName = displayTitle,
                        documentType = resolvedType,
                        fileSizeBytes = finalSizeBytes
                    )
                }
                openTabInternal(tab, forceLightweight = false, updateTabTimestamp = false)
            } catch (err: CancellationException) {
                if (!tabRegistered) {
                    withContext(Dispatchers.IO) { tabStore.deleteRecoveryFor(tabId) }
                }
                throw err
            } catch (err: Throwable) {
                if (!tabRegistered) {
                    withContext(Dispatchers.IO) { tabStore.deleteRecoveryFor(tabId) }
                }
                _viewerState.value = ViewerState.Error(
                    fileName = displayTitle,
                    message = err.localizedMessage ?: "Gagal membuka file"
                )
            } finally {
                tabStore.releaseTabId(tabId)
            }
        }
    }

    fun selectTab(tabId: String, forceLightweight: Boolean = false) {
        val tab = _openTabs.value.firstOrNull { it.id == tabId } ?: return
        if (!tab.recoveryFile.isFile) {
            closeTab(tabId)
            return
        }
        val currentReady = _viewerState.value as? ViewerState.Ready
        if (!forceLightweight && currentReady != null && currentReady.tabId == tabId) {
            return
        }
        viewModelScope.launch {
            openTabInternal(tab.copy(lastActiveMillis = System.currentTimeMillis()), forceLightweight = forceLightweight)
        }
    }

    fun reloadActiveTab(forceLightweight: Boolean = false) {
        val current = _viewerState.value as? ViewerState.Ready ?: return
        val tabId = current.tabId ?: return
        val tab = _openTabs.value.firstOrNull { it.id == tabId } ?: return
        viewModelScope.launch {
            checkpointAndCloseActiveOfficeClient(saveIfDirty = false)
            openTabInternal(tab, forceLightweight = forceLightweight)
        }
    }

    fun closeTab(tabId: String) {
        viewModelScope.launch {
            tabsRestored.await()
            if (activeOfficeTabId == tabId) {
                checkpointAndCloseActiveOfficeClient(saveIfDirty = false)
            }
            val remaining = synchronized(tabsLock) {
                _openTabs.value.filterNot { it.id == tabId }.also { _openTabs.value = it }
            }
            withContext(Dispatchers.IO) {
                tabStore.deleteRecoveryFor(tabId)
            }
            persistCurrentTabs()
            val curReady = _viewerState.value as? ViewerState.Ready
            if (curReady?.tabId == tabId) {
                val next = remaining.maxByOrNull { it.lastActiveMillis }
                if (next != null) {
                    openTabInternal(next, forceLightweight = false)
                } else {
                    _viewerState.value = ViewerState.Closed
                }
            }
        }
    }

    /** Dipanggil saat aplikasi masuk latar belakang (`onStop`) untuk menyimpan salinan pemulihan. */
    fun checkpointOnBackground() {
        val client = activeOfficeClient ?: return
        val tabId = activeOfficeTabId ?: return
        viewModelScope.launch {
            if (client.state.value == OfficeClient.State.Ready && client.modified.value) {
                runCatching { client.save() }
                markTabDirty(tabId, true)
            }
        }
    }

    private suspend fun openTabInternal(
        tab: OpenDocumentTab,
        forceLightweight: Boolean,
        updateTabTimestamp: Boolean = true
    ) {
        val context = getApplication<Application>()
        _viewerState.value = ViewerState.Loading(tab.displayName)
        if (updateTabTimestamp) {
            upsertTab(tab.copy(lastActiveMillis = System.currentTimeMillis()))
        }

        // Tutup sesi Office sebelumnya (1 dokumen per proses :office) setelah menyimpan checkpoint
        checkpointAndCloseActiveOfficeClient(saveIfDirty = true)

        val useNativeOffice = !forceLightweight &&
            tab.documentType.isOfficeFormat &&
            OfficeEngineAvailability.isAvailable(context)

        if (useNativeOffice) {
            val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val client = OfficeClient(context)
            runCatching {
                client.open(tab.recoveryFile, darkTheme = dark, readOnly = false)
            }.onSuccess {
                activeOfficeClient = client
                activeOfficeTabId = tab.id
                startOfficeMonitors(client, tab.id)
                val nativeDoc = ParsedDocument.OfficeNative(
                    fileName = tab.displayName,
                    documentType = tab.documentType,
                    fileSizeBytes = tab.recoveryFile.length(),
                    workingFile = tab.recoveryFile,
                    readOnly = false
                )
                _viewerState.value = ViewerState.Ready(
                    document = nativeDoc,
                    sourceUri = tab.sourceUriString?.let(Uri::parse),
                    sourceFile = tab.sourceFilePath?.let(::File),
                    tabId = tab.id,
                    officeClient = client
                )
            }.onFailure { err ->
                runCatching { client.close() }
                // Jika format bisa dibuka oleh parser Kotlin DocOpen, otomatis jatuh kembali ke mode ringan
                if (canFallbackToKotlinParser(tab.documentType)) {
                    openWithKotlinParser(tab)
                } else {
                    _viewerState.value = ViewerState.Error(
                        fileName = tab.displayName,
                        message = err.localizedMessage ?: "Mesin LibreOffice gagal membuka dokumen"
                    )
                }
            }
        } else {
            openWithKotlinParser(tab)
        }
    }

    private suspend fun openWithKotlinParser(tab: OpenDocumentTab) {
        val context = getApplication<Application>()
        runCatching {
            DocumentLoader.loadFromFile(context, tab.recoveryFile)
        }.onSuccess { parsed ->
            val finalDoc = when (parsed) {
                is ParsedDocument.Pdf -> parsed.copy(fileName = tab.displayName)
                is ParsedDocument.Text -> parsed.copy(fileName = tab.displayName)
                is ParsedDocument.Word -> parsed.copy(fileName = tab.displayName)
                is ParsedDocument.Spreadsheet -> parsed.copy(fileName = tab.displayName)
                is ParsedDocument.Presentation -> parsed.copy(fileName = tab.displayName)
                is ParsedDocument.OfficeNative -> parsed.copy(fileName = tab.displayName)
            }
            _viewerState.value = ViewerState.Ready(
                document = finalDoc,
                sourceUri = tab.sourceUriString?.let(Uri::parse),
                sourceFile = tab.sourceFilePath?.let(::File),
                tabId = tab.id,
                officeClient = null
            )
        }.onFailure { err ->
            _viewerState.value = ViewerState.Error(
                fileName = tab.displayName,
                message = err.localizedMessage ?: "Gagal membuka dokumen"
            )
        }
    }

    private fun startOfficeMonitors(client: OfficeClient, tabId: String) {
        officeMonitorJob?.cancel()
        officeMonitorJob = viewModelScope.launch {
            launch {
                client.modified.collect { mod ->
                    if (mod) markTabDirty(tabId, true)
                }
            }
            // Auto-recovery berkala setiap 45 detik selama ada perubahan belum tersimpan
            launch {
                while (isActive) {
                    delay(45_000L)
                    if (client.state.value == OfficeClient.State.Ready && client.modified.value) {
                        runCatching { client.save() }
                        markTabDirty(tabId, true)
                    }
                }
            }
        }
    }

    private suspend fun checkpointAndCloseActiveOfficeClient(saveIfDirty: Boolean) {
        officeMonitorJob?.cancel()
        officeMonitorJob = null
        val client = activeOfficeClient ?: return
        val tabId = activeOfficeTabId
        activeOfficeClient = null
        activeOfficeTabId = null
        if (saveIfDirty && client.state.value == OfficeClient.State.Ready && client.modified.value) {
            runCatching { client.save() }
            if (tabId != null) markTabDirty(tabId, true)
        }
        runCatching { client.close() }
    }

    fun saveActiveOfficeDocument(forceSaveAs: Boolean = false) {
        val ready = _viewerState.value as? ViewerState.Ready ?: return
        val officeDoc = ready.document as? ParsedDocument.OfficeNative ?: return
        val client = ready.officeClient ?: return
        val context = getApplication<Application>()

        _conversionState.update { it.copy(isBusy = true, progressMessage = "Menyimpan dokumen Office...") }
        viewModelScope.launch {
            runCatching {
                if (client.modified.value) {
                    client.save()
                }
                val working = officeDoc.workingFile
                if (!working.isFile || working.length() == 0L) {
                    throw IllegalStateException("File kerja dokumen kosong")
                }
                val writtenDirect = if (!forceSaveAs && (ready.sourceUri != null || ready.sourceFile != null)) {
                    withContext(Dispatchers.IO) {
                        DocumentFileOps.backupOriginal(context, ready.sourceUri, ready.sourceFile, officeDoc.fileName)
                        DocumentTabStore.writeFileSafelyToTarget(context, working, ready.sourceUri, ready.sourceFile)
                    }
                } else false

                if (writtenDirect) {
                    ready.tabId?.let { markTabDirty(it, false) }
                    _conversionState.update {
                        it.copy(isBusy = false, progressMessage = null, statusMessage = "Perubahan dokumen disimpan")
                    }
                } else {
                    val bytes = withContext(Dispatchers.IO) { working.readBytes() }
                    val mime = officeDoc.documentType.mimeTypes.firstOrNull() ?: "application/octet-stream"
                    _conversionState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            pendingSaveAs = PendingSaveAsRequest(
                                bytes = bytes,
                                suggestedName = officeDoc.fileName,
                                mimeType = mime,
                                clearDirtyTabId = ready.tabId
                            ),
                            statusMessage = if (forceSaveAs) null else "Pilih lokasi penyimpanan dokumen"
                        )
                    }
                }
            }.onFailure { err ->
                _conversionState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = "Gagal menyimpan: ${err.localizedMessage}"
                    )
                }
            }
        }
    }

    fun convertCurrentOfficeToPdf() {
        val ready = _viewerState.value as? ViewerState.Ready ?: return
        val officeDoc = ready.document as? ParsedDocument.OfficeNative ?: return
        val client = ready.officeClient ?: return
        val context = getApplication<Application>()

        _conversionState.update {
            it.copy(isBusy = true, progressMessage = "Mengekspor ke PDF via LibreOffice...")
        }
        viewModelScope.launch {
            runCatching {
                val outName = DocumentFileOps.ensureExt(officeDoc.fileName, "pdf")
                val outFile = withContext(Dispatchers.IO) {
                    DocumentFileOps.uniqueTargetFile(DocumentFileOps.convertedDir(context), outName)
                }
                client.exportPdf(outFile)
                ConvertedFileResult(
                    file = outFile,
                    fileName = outName,
                    documentType = DocumentType.PDF,
                    mimeType = "application/pdf"
                )
            }.onSuccess { result ->
                _conversionState.update {
                    it.copy(isBusy = false, progressMessage = null, completedResult = result)
                }
            }.onFailure { err ->
                _conversionState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = "Gagal ekspor PDF: ${err.localizedMessage}"
                    )
                }
            }
        }
    }

    private fun upsertTab(tab: OpenDocumentTab, persistAsync: Boolean = true) {
        val droppedId: String?
        synchronized(tabsLock) {
            val current = _openTabs.value.toMutableList()
            val idx = current.indexOfFirst { it.id == tab.id }
            if (idx >= 0) current[idx] = tab else current.add(0, tab)
            droppedId = if (current.size > DocumentTabStore.MAX_OPEN_TABS) {
                val toDrop = current.filter { !it.isDirty && it.id != tab.id }
                    .minByOrNull { it.lastActiveMillis }
                toDrop?.also { current.remove(it) }?.id
            } else null
            _openTabs.value = current.take(DocumentTabStore.MAX_OPEN_TABS)
        }
        if (droppedId != null) {
            viewModelScope.launch(Dispatchers.IO) { tabStore.deleteRecoveryFor(droppedId) }
        }
        if (persistAsync) {
            viewModelScope.launch { persistCurrentTabs() }
        }
    }

    private fun markTabDirty(tabId: String, dirty: Boolean) {
        val changed = synchronized(tabsLock) {
            val updated = _openTabs.value.map { if (it.id == tabId) it.copy(isDirty = dirty) else it }
            if (updated != _openTabs.value) {
                _openTabs.value = updated
                true
            } else false
        }
        if (changed) {
            viewModelScope.launch { persistCurrentTabs() }
        }
    }

    private suspend fun persistCurrentTabs() {
        tabsPersistMutex.withLock {
            val snapshot = synchronized(tabsLock) { _openTabs.value }
            withContext(Dispatchers.IO) { tabStore.saveTabs(snapshot) }
        }
    }

    private fun canFallbackToKotlinParser(type: DocumentType): Boolean = when (type) {
        DocumentType.DOC, DocumentType.DOCX, DocumentType.XLS, DocumentType.XLSX, DocumentType.PPT, DocumentType.PPTX -> true
        else -> false
    }

    private fun hasPersistedReadPermission(context: Application, uri: Uri): Boolean =
        runCatching {
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }.getOrDefault(false)

    fun openConvertedResult(result: ConvertedFileResult) {
        _conversionState.update { it.copy(completedResult = null) }
        openLocalFile(result.file, result.fileName)
    }

    fun dismissConversionResult() {
        _conversionState.update { it.copy(completedResult = null) }
    }

    fun requestSaveAsConvertedResult(result: ConvertedFileResult) {
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) { result.file.readBytes() }
            _conversionState.update {
                it.copy(
                    pendingSaveAs = PendingSaveAsRequest(
                        bytes = bytes,
                        suggestedName = result.fileName,
                        mimeType = result.mimeType
                    )
                )
            }
        }
    }

    fun saveEditedText(newText: String, forceSaveAs: Boolean = false) {
        val ready = _viewerState.value as? ViewerState.Ready ?: return
        val doc = ready.document as? ParsedDocument.Text ?: return
        val context = getApplication<Application>()
        val (bytes, savedEncoding) = DocumentFileOps.encodeText(newText, doc.encodingName)
        val canOverwrite = !forceSaveAs && !doc.isTruncated
        val updatedDoc = doc.copy(
            lines = newText.replace("\r\n", "\n").replace('\r', '\n').split('\n'),
            fileSizeBytes = bytes.size.toLong(),
            encodingName = savedEncoding,
            isTruncated = false
        )

        viewModelScope.launch {
            // Selalu perbarui salinan pemulihan tab teks
            ready.tabId?.let { tid ->
                _openTabs.value.firstOrNull { it.id == tid }?.let { tab ->
                    withContext(Dispatchers.IO) {
                        runCatching { tab.recoveryFile.writeBytes(bytes) }
                    }
                }
            }
            if (canOverwrite) {
                val writtenDirect = withContext(Dispatchers.IO) {
                    DocumentFileOps.writeToExistingTarget(context, ready.sourceUri, ready.sourceFile, bytes)
                }
                if (writtenDirect) {
                    ready.tabId?.let { markTabDirty(it, false) }
                    _viewerState.value = ready.copy(document = updatedDoc)
                    _conversionState.update { it.copy(statusMessage = "Perubahan teks disimpan") }
                    return@launch
                }
            }
            ready.tabId?.let { markTabDirty(it, true) }
            _viewerState.value = ready.copy(document = updatedDoc)
            _conversionState.update {
                it.copy(
                    pendingSaveAs = PendingSaveAsRequest(
                        bytes = bytes,
                        suggestedName = DocumentFileOps.ensureExt(doc.fileName, "txt"),
                        mimeType = "text/plain",
                        clearDirtyTabId = ready.tabId
                    ),
                    statusMessage = when {
                        forceSaveAs -> null
                        doc.isTruncated -> "File hanya dimuat sebagian (4 MB pertama). Simpan sebagai salinan agar file asli tidak rusak"
                        else -> "Pilih lokasi penyimpanan untuk menyimpan file teks"
                    }
                )
            }
        }
    }

    fun saveEditedWord(updatedWord: ParsedDocument.Word, forceSaveAs: Boolean = false) {
        val ready = _viewerState.value as? ViewerState.Ready ?: return
        val context = getApplication<Application>()
        _conversionState.update { it.copy(isBusy = true, progressMessage = "Menyimpan dokumen Word...") }

        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    DocxWriter.writeToBytes(updatedWord)
                }
            }.onSuccess { docxBytes ->
                val outName = DocumentFileOps.ensureExt(updatedWord.fileName, "docx")
                val refreshed = updatedWord.copy(
                    fileName = outName,
                    documentType = DocumentType.DOCX,
                    fileSizeBytes = docxBytes.size.toLong(),
                    note = null
                )
                val canOverwriteDirectly = !forceSaveAs && updatedWord.documentType == DocumentType.DOCX
                val writtenDirect = if (canOverwriteDirectly) {
                    withContext(Dispatchers.IO) {
                        val backedUp = DocumentFileOps.backupOriginal(
                            context, ready.sourceUri, ready.sourceFile, outName
                        )
                        backedUp && DocumentFileOps.writeToExistingTarget(
                            context, ready.sourceUri, ready.sourceFile, docxBytes
                        )
                    }
                } else false

                _viewerState.value = ready.copy(document = refreshed)
                if (writtenDirect) {
                    ready.tabId?.let { markTabDirty(it, false) }
                    _conversionState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            statusMessage = "Perubahan dokumen Word disimpan (cadangan file asli tersimpan)"
                        )
                    }
                } else {
                    _conversionState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            pendingSaveAs = PendingSaveAsRequest(
                                bytes = docxBytes,
                                suggestedName = outName,
                                mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                clearDirtyTabId = ready.tabId
                            ),
                            statusMessage = if (forceSaveAs) null else "Pilih lokasi penyimpanan untuk file .docx"
                        )
                    }
                }
            }.onFailure { err ->
                _conversionState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = "Gagal menyimpan Word: ${err.localizedMessage}"
                    )
                }
            }
        }
    }

    fun convertCurrentPdfToWord() {
        val ready = _viewerState.value as? ViewerState.Ready ?: return
        val pdfDoc = ready.document as? ParsedDocument.Pdf ?: return
        convertPdfFileToWord(pdfDoc.localFile, pdfDoc.fileName)
    }

    fun convertCurrentWordToPdf() {
        val ready = _viewerState.value as? ViewerState.Ready ?: return
        if (ready.document is ParsedDocument.OfficeNative) {
            convertCurrentOfficeToPdf()
            return
        }
        val wordDoc = ready.document as? ParsedDocument.Word ?: return
        convertWordDocToPdf(wordDoc)
    }

    fun convertPickedUri(uri: Uri, targetType: DocumentType) {
        val context = getApplication<Application>()
        _conversionState.update {
            it.copy(
                isBusy = true,
                progressMessage = if (targetType == DocumentType.DOCX) "Membaca & mengonversi PDF ke Word..." else "Membaca & mengonversi Word ke PDF..."
            )
        }
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val loaded = DocumentLoader.loadFromUri(context, uri)
                    when (targetType) {
                        DocumentType.DOCX -> {
                            val pdf = loaded as? ParsedDocument.Pdf
                                ?: throw IllegalArgumentException("Pilih file berformat PDF (.pdf)")
                            performPdfToDocx(context, pdf.localFile, pdf.fileName)
                        }
                        DocumentType.PDF -> {
                            val word = loaded as? ParsedDocument.Word
                                ?: throw IllegalArgumentException("Pilih file berformat Word (.doc atau .docx)")
                            performWordToPdf(context, word)
                        }
                        else -> throw IllegalArgumentException("Target konversi tidak didukung")
                    }
                }
            }.onSuccess { result ->
                _conversionState.update {
                    it.copy(isBusy = false, progressMessage = null, completedResult = result)
                }
            }.onFailure { err ->
                _conversionState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = "Konversi gagal: ${err.localizedMessage}"
                    )
                }
            }
        }
    }

    private fun convertPdfFileToWord(pdfFile: File, displayName: String) {
        val context = getApplication<Application>()
        _conversionState.update {
            it.copy(isBusy = true, progressMessage = "Mengonversi PDF ke Word (.docx)...")
        }
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { performPdfToDocx(context, pdfFile, displayName) }
            }.onSuccess { result ->
                _conversionState.update {
                    it.copy(isBusy = false, progressMessage = null, completedResult = result)
                }
            }.onFailure { err ->
                _conversionState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = "Gagal mengubah PDF ke Word: ${err.localizedMessage}"
                    )
                }
            }
        }
    }

    private fun convertWordDocToPdf(wordDoc: ParsedDocument.Word) {
        val context = getApplication<Application>()
        _conversionState.update {
            it.copy(isBusy = true, progressMessage = "Mengonversi Word ke PDF...")
        }
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { performWordToPdf(context, wordDoc) }
            }.onSuccess { result ->
                _conversionState.update {
                    it.copy(isBusy = false, progressMessage = null, completedResult = result)
                }
            }.onFailure { err ->
                _conversionState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = "Gagal mengubah Word ke PDF: ${err.localizedMessage}"
                    )
                }
            }
        }
    }

    private fun performPdfToDocx(
        context: Application,
        pdfFile: File,
        sourceName: String
    ): ConvertedFileResult {
        val dir = DocumentFileOps.convertedDir(context)
        val outName = DocumentFileOps.ensureExt(sourceName, "docx")
        val outFile = DocumentFileOps.uniqueTargetFile(dir, outName)
        FileOutputStream(outFile).use { fos ->
            PdfToDocxConverter.convertToDocx(context, pdfFile, fos)
        }
        return ConvertedFileResult(
            file = outFile,
            fileName = outName,
            documentType = DocumentType.DOCX,
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
    }

    private fun performWordToPdf(
        context: Application,
        wordDoc: ParsedDocument.Word
    ): ConvertedFileResult {
        val dir = DocumentFileOps.convertedDir(context)
        val outName = DocumentFileOps.ensureExt(wordDoc.fileName, "pdf")
        val outFile = DocumentFileOps.uniqueTargetFile(dir, outName)
        FileOutputStream(outFile).use { fos ->
            WordToPdfConverter.convertToPdf(wordDoc, fos)
        }
        return ConvertedFileResult(
            file = outFile,
            fileName = outName,
            documentType = DocumentType.PDF,
            mimeType = "application/pdf"
        )
    }

    fun completePendingSaveAs(targetUri: Uri?) {
        val pending = _conversionState.value.pendingSaveAs ?: return
        _conversionState.update { it.copy(pendingSaveAs = null) }
        if (targetUri == null) return

        val context = getApplication<Application>()
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                        out.write(pending.bytes)
                    } ?: return@runCatching false
                    true
                }.getOrDefault(false)
            }
            if (ok && pending.clearDirtyTabId != null) {
                markTabDirty(pending.clearDirtyTabId, false)
            }
            _conversionState.update {
                it.copy(
                    statusMessage = if (ok) "File disimpan: ${pending.suggestedName}" else "Gagal menulis ke lokasi terpilih"
                )
            }
        }
    }

    fun clearStatusMessage() {
        _conversionState.update { it.copy(statusMessage = null) }
    }

    fun toggleFavorite(uriString: String) {
        viewModelScope.launch {
            store.toggleFavorite(uriString)
        }
    }

    fun removeRecent(uriString: String) {
        viewModelScope.launch {
            store.removeRecent(uriString)
        }
    }

    /** Kembali ke Home sambil menyimpan checkpoint tab aktif (tab tetap terbuka di daftar tab). */
    fun closeViewer() {
        viewModelScope.launch {
            checkpointAndCloseActiveOfficeClient(saveIfDirty = true)
            _viewerState.update { ViewerState.Closed }
        }
    }

    override fun onCleared() {
        super.onCleared()
        officeMonitorJob?.cancel()
        val client = activeOfficeClient
        activeOfficeClient = null
        activeOfficeTabId = null
        if (client != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launch {
                runCatching { client.close() }
            }
        }
    }
}
