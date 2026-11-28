package com.example.docopen.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.docopen.converter.DocxWriter
import com.example.docopen.converter.PdfToDocxConverter
import com.example.docopen.converter.WordToPdfConverter
import com.example.docopen.data.RecentDocument
import com.example.docopen.data.RecentDocumentsStore
import com.example.docopen.data.SampleDocumentItem
import com.example.docopen.data.SampleDocumentsGenerator
import com.example.docopen.model.DocumentCategory
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.parser.DocumentLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

sealed interface ViewerState {
    data object Closed : ViewerState
    data class Loading(val fileName: String) : ViewerState
    data class Ready(val document: ParsedDocument, val sourceUri: Uri?, val sourceFile: File?) : ViewerState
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
    val mimeType: String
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
    val recentDocuments: List<RecentDocument> = emptyList(),
    val samples: List<SampleDocumentItem> = emptyList()
)

class DocOpenViewModel(application: Application) : AndroidViewModel(application) {

    private val store = RecentDocumentsStore(application)
    private val selectedCategory = MutableStateFlow(DocumentCategory.ALL)
    private val searchQuery = MutableStateFlow("")
    private val samples = MutableStateFlow<List<SampleDocumentItem>>(emptyList())

    private val _viewerState = MutableStateFlow<ViewerState>(ViewerState.Closed)
    val viewerState: StateFlow<ViewerState> = _viewerState.asStateFlow()

    private val _conversionState = MutableStateFlow(ConversionUiState())
    val conversionState: StateFlow<ConversionUiState> = _conversionState.asStateFlow()

    val homeState: StateFlow<HomeUiState> = combine(
        selectedCategory,
        searchQuery,
        store.recentsFlow,
        samples
    ) { category, query, recents, sampleList ->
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
            recentDocuments = filteredRecents,
            samples = filteredSamples
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeUiState())

    init {
        viewModelScope.launch {
            samples.value = SampleDocumentsGenerator.ensureSamples(getApplication())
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
            runCatching {
                DocumentLoader.loadFromUri(context, uri)
            }.onSuccess { parsed ->
                _viewerState.value = ViewerState.Ready(parsed, sourceUri = uri, sourceFile = null)
                store.upsertRecent(
                    uriString = uri.toString(),
                    fileName = parsed.fileName,
                    documentType = parsed.documentType,
                    fileSizeBytes = parsed.fileSizeBytes
                )
            }.onFailure { err ->
                _viewerState.value = ViewerState.Error(
                    fileName = meta.displayName,
                    message = err.localizedMessage ?: "Gagal membuka dokumen"
                )
            }
        }
    }

    fun openSample(sample: SampleDocumentItem) {
        openLocalFile(sample.file, sample.title)
    }

    fun openLocalFile(file: File, displayTitle: String = file.name) {
        val context = getApplication<Application>()
        _viewerState.value = ViewerState.Loading(displayTitle)
        viewModelScope.launch {
            runCatching {
                DocumentLoader.loadFromFile(context, file)
            }.onSuccess { parsed ->
                _viewerState.value = ViewerState.Ready(parsed, sourceUri = null, sourceFile = file)
            }.onFailure { err ->
                _viewerState.value = ViewerState.Error(
                    fileName = displayTitle,
                    message = err.localizedMessage ?: "Gagal membuka file"
                )
            }
        }
    }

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
        val bytes = newText.toByteArray(StandardCharsets.UTF_8)
        val updatedDoc = doc.copy(
            lines = newText.replace("\r\n", "\n").replace('\r', '\n').split('\n'),
            fileSizeBytes = bytes.size.toLong(),
            encodingName = "UTF-8",
            isTruncated = false
        )

        viewModelScope.launch {
            if (!forceSaveAs) {
                val writtenDirect = withContext(Dispatchers.IO) {
                    writeToExistingTarget(context, ready.sourceUri, ready.sourceFile, bytes)
                }
                if (writtenDirect) {
                    _viewerState.value = ready.copy(document = updatedDoc)
                    _conversionState.update { it.copy(statusMessage = "Perubahan teks disimpan") }
                    return@launch
                }
            }
            _viewerState.value = ready.copy(document = updatedDoc)
            _conversionState.update {
                it.copy(
                    pendingSaveAs = PendingSaveAsRequest(
                        bytes = bytes,
                        suggestedName = ensureExt(doc.fileName, "txt"),
                        mimeType = "text/plain"
                    ),
                    statusMessage = if (forceSaveAs) null else "Pilih lokasi penyimpanan untuk menyimpan file teks"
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
                val outName = ensureExt(updatedWord.fileName, "docx")
                val refreshed = updatedWord.copy(
                    fileName = outName,
                    documentType = DocumentType.DOCX,
                    fileSizeBytes = docxBytes.size.toLong(),
                    note = null
                )
                val canOverwriteDirectly = !forceSaveAs && updatedWord.documentType == DocumentType.DOCX
                val writtenDirect = if (canOverwriteDirectly) {
                    withContext(Dispatchers.IO) {
                        writeToExistingTarget(context, ready.sourceUri, ready.sourceFile, docxBytes)
                    }
                } else false

                _viewerState.value = ready.copy(document = refreshed)
                if (writtenDirect) {
                    _conversionState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            statusMessage = "Perubahan dokumen Word disimpan"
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
                                mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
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
        val dir = convertedDir(context)
        val outName = ensureExt(sourceName, "docx")
        val outFile = uniqueTargetFile(dir, outName)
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
        val dir = convertedDir(context)
        val outName = ensureExt(wordDoc.fileName, "pdf")
        val outFile = uniqueTargetFile(dir, outName)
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

    fun closeViewer() {
        _viewerState.update { ViewerState.Closed }
    }

    private fun writeToExistingTarget(
        context: Application,
        sourceUri: Uri?,
        sourceFile: File?,
        bytes: ByteArray
    ): Boolean {
        if (sourceFile != null && sourceFile.canWrite()) {
            return runCatching {
                FileOutputStream(sourceFile, false).use { it.write(bytes) }
                true
            }.getOrDefault(false)
        }
        if (sourceUri != null) {
            return runCatching {
                context.contentResolver.openOutputStream(sourceUri, "wt")?.use { out ->
                    out.write(bytes)
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
        }
        return false
    }

    private fun convertedDir(context: Application): File {
        val dir = File(context.filesDir, "converted").apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(15)?.forEach { it.delete() }
        return dir
    }

    private fun uniqueTargetFile(dir: File, fileName: String): File {
        val clean = fileName.replace(Regex("[^a-zA-Z0-9._ -]"), "_")
        val candidate = File(dir, clean)
        if (!candidate.exists()) return candidate
        val base = clean.substringBeforeLast('.')
        val ext = clean.substringAfterLast('.', "")
        return File(dir, "${base}_${System.currentTimeMillis()}.$ext")
    }

    private fun ensureExt(name: String, newExt: String): String {
        val cleanBase = name.substringBeforeLast('.').ifBlank { "Dokumen" }
        return "$cleanBase.$newExt"
    }
}
