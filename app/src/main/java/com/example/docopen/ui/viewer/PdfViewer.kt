package com.example.docopen.ui.viewer

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.example.docopen.model.ParsedDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
fun PdfViewer(
    document: ParsedDocument.Pdf,
    modifier: Modifier = Modifier
) {
    val renderMutex = remember { Mutex() }
    var pfd by remember(document.localFile) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var renderer by remember(document.localFile) { mutableStateOf<PdfRenderer?>(null) }
    var openError by remember(document.localFile) { mutableStateOf<String?>(null) }

    DisposableEffect(document.localFile) {
        val opened = runCatching {
            val fd = ParcelFileDescriptor.open(document.localFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = PdfRenderer(fd)
            fd to r
        }
        opened.onSuccess { (fd, r) ->
            pfd = fd
            renderer = r
            openError = null
        }.onFailure { err ->
            openError = err.localizedMessage ?: "Gagal merender PDF"
        }

        onDispose {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            renderer = null
            pfd = null
        }
    }

    if (openError != null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = openError ?: "Gagal membuka PDF",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(24.dp)
            )
        }
        return
    }

    val pdfRenderer = renderer
    if (pdfRenderer == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val pageCount = remember(pdfRenderer) { pdfRenderer.pageCount }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var showJumpDialog by remember { mutableStateOf(false) }

    val currentPage by remember {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, pageCount.coerceAtLeast(1)) }
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newZoom = (zoom * zoomChange).coerceIn(1f, 4f)
        zoom = newZoom
        pan = if (newZoom <= 1.01f) {
            Offset.Zero
        } else {
            Offset(
                x = (pan.x + panChange.x).coerceIn(-800f, 800f),
                y = (pan.y + panChange.y).coerceIn(-600f, 600f)
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        val targetRenderWidthPx = with(LocalDensity.current) {
            (maxWidth.toPx() * 1.8f).toInt().coerceIn(720, 2000)
        }

        LazyColumn(
            state = listState,
            userScrollEnabled = zoom <= 1.05f,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .transformable(state = transformState, canPan = { zoom > 1.02f })
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoom > 1.05f) {
                                zoom = 1f
                                pan = Offset.Zero
                            } else {
                                zoom = 2f
                            }
                        }
                    )
                }
                .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = pan.x
                    translationY = pan.y
                }
        ) {
            items(count = pageCount, key = { it }) { pageIdx ->
                PdfPageCard(
                    renderer = pdfRenderer,
                    pageIndex = pageIdx,
                    targetWidthPx = targetRenderWidthPx,
                    mutex = renderMutex
                )
            }
        }

        // Page pill & zoom controls
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                onClick = { showJumpDialog = true },
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f),
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                tonalElevation = 4.dp
            ) {
                Text(
                    text = "Hal $currentPage / $pageCount",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }

            FilledTonalIconButton(
                onClick = {
                    zoom = (zoom - 0.5f).coerceAtLeast(1f)
                    if (zoom <= 1.01f) pan = Offset.Zero
                }
            ) {
                Icon(Icons.Default.Remove, contentDescription = "Perkecil")
            }

            FilledTonalIconButton(
                onClick = { zoom = (zoom + 0.5f).coerceAtMost(4f) }
            ) {
                Icon(Icons.Default.Add, contentDescription = "Perbesar")
            }

            if (zoom > 1.05f) {
                FilledTonalIconButton(
                    onClick = {
                        zoom = 1f
                        pan = Offset.Zero
                    }
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = "Reset Zoom")
                }
            }
        }
    }

    if (showJumpDialog) {
        var pageInput by remember { mutableStateOf(currentPage.toString()) }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text("Loncat ke Halaman") },
            text = {
                Column {
                    Text("Masukkan nomor halaman (1 - $pageCount)")
                    OutlinedTextField(
                        value = pageInput,
                        onValueChange = { pageInput = it.filter { ch -> ch.isDigit() } },
                        singleLine = true,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = pageInput.toIntOrNull()?.coerceIn(1, pageCount)
                        if (target != null) {
                            scope.launch { listState.scrollToItem(target - 1) }
                        }
                        showJumpDialog = false
                    }
                ) {
                    Text("Buka")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }
}

@Composable
private fun PdfPageCard(
    renderer: PdfRenderer,
    pageIndex: Int,
    targetWidthPx: Int,
    mutex: Mutex
) {
    val bitmapState by produceState<Bitmap?>(initialValue = null, renderer, pageIndex, targetWidthPx) {
        value = withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    renderer.openPage(pageIndex).use { page ->
                        val ratio = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                        val w = targetWidthPx
                        val h = (w * ratio).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }.getOrNull()
            }
        }
    }

    val bmp = bitmapState
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Halaman ${pageIndex + 1}",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.707f),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        }
    }
}
