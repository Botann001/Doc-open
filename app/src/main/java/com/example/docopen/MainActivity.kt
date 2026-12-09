package com.example.docopen

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.docopen.model.DocumentType
import com.example.docopen.ui.DocOpenViewModel
import com.example.docopen.ui.HomeScreen
import com.example.docopen.ui.ViewerState
import com.example.docopen.ui.theme.DocOpenTheme
import com.example.docopen.ui.viewer.DocumentViewerScreen
import com.example.docopen.ui.viewer.shareLocalFile

class MainActivity : ComponentActivity() {

    private val viewModel: DocOpenViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            DocOpenTheme {
                val homeState by viewModel.homeState.collectAsStateWithLifecycle()
                val viewerState by viewModel.viewerState.collectAsStateWithLifecycle()
                val openTabs by viewModel.openTabs.collectAsStateWithLifecycle()
                val conversionState by viewModel.conversionState.collectAsStateWithLifecycle()

                var pendingSaveMime by remember { mutableStateOf("application/octet-stream") }

                val filePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    if (uri != null) {
                        viewModel.openUri(uri, takePersistablePermission = true)
                    }
                }

                val pdfToWordPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    if (uri != null) {
                        viewModel.convertPickedUri(uri, DocumentType.DOCX)
                    }
                }

                val wordToPdfPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    if (uri != null) {
                        viewModel.convertPickedUri(uri, DocumentType.PDF)
                    }
                }

                val createDocLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("*/*")
                ) { uri: Uri? ->
                    viewModel.completePendingSaveAs(uri)
                }

                LaunchedEffect(conversionState.pendingSaveAs) {
                    val req = conversionState.pendingSaveAs
                    if (req != null) {
                        pendingSaveMime = req.mimeType
                        createDocLauncher.launch(req.suggestedName)
                    }
                }

                LaunchedEffect(conversionState.statusMessage) {
                    val msg = conversionState.statusMessage
                    if (msg != null) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        viewModel.clearStatusMessage()
                    }
                }

                if (viewerState is ViewerState.Closed) {
                    HomeScreen(
                        state = homeState,
                        onPickFile = { filePicker.launch(arrayOf("*/*")) },
                        onConvertPdfToWord = {
                            pdfToWordPicker.launch(arrayOf("application/pdf"))
                        },
                        onConvertWordToPdf = {
                            wordToPdfPicker.launch(
                                arrayOf(
                                    "application/msword",
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                )
                            )
                        },
                        onSelectCategory = viewModel::selectCategory,
                        onSearchChange = viewModel::updateSearchQuery,
                        onSelectTab = { id -> viewModel.selectTab(id) },
                        onCloseTab = viewModel::closeTab,
                        onOpenRecent = { uri -> viewModel.openUri(uri, takePersistablePermission = false) },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onRemoveRecent = viewModel::removeRecent,
                        onOpenSample = viewModel::openSample
                    )
                } else {
                    DocumentViewerScreen(
                        state = viewerState,
                        openTabs = openTabs,
                        onBack = viewModel::closeViewer,
                        onPickAnotherFile = { filePicker.launch(arrayOf("*/*")) },
                        onSelectTab = { id -> viewModel.selectTab(id) },
                        onCloseTab = viewModel::closeTab,
                        onReloadTab = { lightweight -> viewModel.reloadActiveTab(forceLightweight = lightweight) },
                        onSaveOffice = { saveAs -> viewModel.saveActiveOfficeDocument(forceSaveAs = saveAs) },
                        onSaveText = viewModel::saveEditedText,
                        onSaveWord = viewModel::saveEditedWord,
                        onConvertPdfToWord = viewModel::convertCurrentPdfToWord,
                        onConvertWordToPdf = viewModel::convertCurrentWordToPdf
                    )
                }

                if (conversionState.isBusy) {
                    AlertDialog(
                        onDismissRequest = {},
                        title = { Text("Memproses Dokumen") },
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                Text(conversionState.progressMessage ?: "Mohon tunggu...")
                            }
                        },
                        confirmButton = {}
                    )
                }

                conversionState.completedResult?.let { result ->
                    AlertDialog(
                        onDismissRequest = viewModel::dismissConversionResult,
                        title = { Text("Konversi Selesai") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = result.fileName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Format: ${result.documentType.label} (${result.file.length() / 1024} KB)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Button(
                                    onClick = { viewModel.openConvertedResult(result) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Buka Hasil Sekarang")
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { viewModel.requestSaveAsConvertedResult(result) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Simpan")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            shareLocalFile(
                                                context = this@MainActivity,
                                                file = result.file,
                                                displayName = result.fileName,
                                                mimeType = result.mimeType
                                            )
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Bagikan")
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = viewModel::dismissConversionResult) {
                                Text("Tutup")
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.checkpointOnBackground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                viewModel.openUri(uri, takePersistablePermission = false)
            }
        }
    }
}
