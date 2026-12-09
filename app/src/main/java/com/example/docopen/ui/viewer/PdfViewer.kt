package com.example.docopen.ui.viewer

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.docopen.model.ParsedDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Penampil PDF dengan cache bitmap LRU berbasis anggaran memori, re-render resolusi tinggi
 * saat pinch-zoom (teks tetap tajam sampai 450%), pencarian teks PDF, strip thumbnail halaman,
 * dan ekspor halaman menjadi gambar PNG.
 */
@Composable
fun PdfViewer(
    document: ParsedDocument.Pdf,
    searchQuery: String = "",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val renderMutex = remember { Mutex() }
    var pfd by remember(document.localFile) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var renderer by remember(document.localFile) { mutableStateOf<PdfRenderer?>(null) }
    var openError by remember(document.localFile) { mutableStateOf<String?>(null) }

    // Cache bitmap dibatasi ~1/8 heap agar bebas OOM namun geser bolak-balik seketika tanpa kedip.
    val bitmapCache = remember(document.localFile) {
        val maxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L).toInt().coerceIn(8 * 1024, 96 * 1024)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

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
            bitmapCache.evictAll()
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

    var zoom by remember(document.localFile) { mutableFloatStateOf(1f) }
    var pan by remember(document.localFile) { mutableStateOf(Offset.Zero) }
    var showJumpDialog by remember { mutableStateOf(false) }
    var showThumbnails by remember(document.localFile) { mutableStateOf(false) }
    var zoomMenuExpanded by remember { mutableStateOf(false) }
    var exportingPage by remember { mutableStateOf(false) }

    // Indeks teks halaman (dimuat malas hanya saat pengguna mulai mengetik pencarian)
    var pageTexts by remember(document.localFile) { mutableStateOf<List<String>?>(null) }
    var isIndexingText by remember(document.localFile) { mutableStateOf(false) }
    var matchCursor by remember(document.localFile, searchQuery) { mutableIntStateOf(0) }

    LaunchedEffect(document.localFile, searchQuery.isNotBlank()) {
        if (searchQuery.isNotBlank() && pageTexts == null && !isIndexingText) {
            isIndexingText = true
            pageTexts = withContext(Dispatchers.IO) {
                runCatching {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    PDDocument.load(document.localFile).use { pd ->
                        val stripper = PDFTextStripper()
                        val total = pd.numberOfPages
                        val texts = ArrayList<String>(total)
                        for (p in 1..total) {
                            stripper.startPage = p
                            stripper.endPage = p
                            texts.add(runCatching { stripper.getText(pd) }.getOrDefault(""))
                        }
                        texts
                    }
                }.getOrDefault(emptyList())
            }
            isIndexingText = false
        }
    }

    val matchedPages = remember(pageTexts, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty() || pageTexts == null) emptyList()
        else pageTexts!!.mapIndexedNotNull { idx, text ->
            if (text.contains(q, ignoreCase = true)) idx else null
        }
    }

    LaunchedEffect(matchedPages) {
        if (matchedPages.isNotEmpty()) {
            matchCursor = 0
            listState.animateScrollToItem(matchedPages[0])
        }
    }

    val currentPage by remember {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, pageCount.coerceAtLeast(1)) }
    }

    // Tingkat ketajaman render meningkat bertahap saat zoom agar teks tidak pecah
    val renderZoomFactor = when {
        zoom <= 1.25f -> 1.6f
        zoom <= 2.25f -> 2.4f
        else -> 3.2f
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        if (searchQuery.isNotBlank()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = when {
                            isIndexingText -> "Mengindeks teks PDF..."
                            matchedPages.isEmpty() -> "Tidak ditemukan di PDF"
                            else -> "Cocok di ${matchedPages.size} halaman (Hal ${matchedPages[matchCursor.coerceIn(0, matchedPages.lastIndex)] + 1})"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    if (matchedPages.size > 1) {
                        IconButton(
                            onClick = {
                                matchCursor = (matchCursor - 1 + matchedPages.size) % matchedPages.size
                                scope.launch { listState.animateScrollToItem(matchedPages[matchCursor]) }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Cocok sebelumnya")
                        }
                        IconButton(
                            onClick = {
                                matchCursor = (matchCursor + 1) % matchedPages.size
                                scope.launch { listState.animateScrollToItem(matchedPages[matchCursor]) }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Cocok berikutnya")
                        }
                    }
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val density = LocalDensity.current
            val containerWidthPx = with(density) { maxWidth.toPx() }
            val containerHeightPx = with(density) { maxHeight.toPx() }
            val targetRenderWidthPx = (containerWidthPx * renderZoomFactor).toInt().coerceIn(720, 3200)
            val previewWidthPx = (containerWidthPx * 1.15f).toInt().coerceIn(480, 1280)

            val transformState = rememberTransformableState { zoomChange, panChange, _ ->
                val newZoom = (zoom * zoomChange).coerceIn(1f, 4.5f)
                zoom = newZoom
                if (newZoom <= 1.02f) {
                    pan = Offset.Zero
                } else {
                    val maxPanX = (containerWidthPx * (newZoom - 1f) * 0.55f).coerceAtLeast(0f)
                    val maxPanY = (containerHeightPx * (newZoom - 1f) * 0.55f).coerceAtLeast(0f)
                    pan = Offset(
                        x = (pan.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                        y = (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY)
                    )
                }
            }

            LazyColumn(
                state = listState,
                userScrollEnabled = zoom <= 1.05f,
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
                                    pan = Offset.Zero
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
                    val isMatched = matchedPages.contains(pageIdx)
                    PdfPageCard(
                        renderer = pdfRenderer,
                        pageIndex = pageIdx,
                        previewWidthPx = previewWidthPx,
                        targetWidthPx = targetRenderWidthPx,
                        cache = bitmapCache,
                        mutex = renderMutex,
                        isSearchMatch = isMatched
                    )
                }
            }

            // Kontrol melayang: nomor halaman, zoom preset, thumbnail strip, simpan gambar halaman
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp, start = 12.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { showJumpDialog = true },
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.9f),
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    tonalElevation = 4.dp
                ) {
                    Text(
                        text = "Hal $currentPage / $pageCount",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                    )
                }

                FilledTonalIconButton(
                    onClick = {
                        zoom = (zoom - 0.5f).coerceAtLeast(1f)
                        if (zoom <= 1.02f) pan = Offset.Zero
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Perkecil", modifier = Modifier.size(18.dp))
                }

                Box {
                    Surface(
                        onClick = { zoomMenuExpanded = true },
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        tonalElevation = 4.dp
                    ) {
                        Text(
                            text = "${(zoom * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = zoomMenuExpanded,
                        onDismissRequest = { zoomMenuExpanded = false }
                    ) {
                        listOf(1f to "Pas Lebar (100%)", 1.5f to "150%", 2f to "200%", 3f to "300%", 4f to "400%")
                            .forEach { (lvl, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        zoom = lvl
                                        if (lvl <= 1.02f) pan = Offset.Zero
                                        zoomMenuExpanded = false
                                    }
                                )
                            }
                    }
                }

                FilledTonalIconButton(
                    onClick = { zoom = (zoom + 0.5f).coerceAtMost(4.5f) },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Perbesar", modifier = Modifier.size(18.dp))
                }

                FilledTonalIconButton(
                    onClick = { showThumbnails = !showThumbnails },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        Icons.Default.GridView,
                        contentDescription = "Thumbnail halaman",
                        tint = if (showThumbnails) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                FilledTonalIconButton(
                    enabled = !exportingPage,
                    onClick = {
                        exportingPage = true
                        scope.launch {
                            val outFile = withContext(Dispatchers.IO) {
                                renderMutex.withLock {
                                    runCatching {
                                        val dir = File(context.cacheDir, "pdf_pages").apply { mkdirs() }
                                        val target = File(dir, "${document.fileName.substringBeforeLast('.')}_hal_${currentPage}.png")
                                        pdfRenderer.openPage(currentPage - 1).use { p ->
                                            val ratio = p.height.toFloat() / p.width.toFloat().coerceAtLeast(1f)
                                            val w = 2000
                                            val h = (w * ratio).toInt().coerceAtLeast(1)
                                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                            bmp.eraseColor(AndroidColor.WHITE)
                                            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                            FileOutputStream(target).use { fos ->
                                                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                                            }
                                            bmp.recycle()
                                        }
                                        target
                                    }.getOrNull()
                                }
                            }
                            exportingPage = false
                            if (outFile != null) {
                                shareLocalFile(context, outFile, outFile.name, "image/png")
                            }
                        }
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(Icons.Default.Image, contentDescription = "Bagikan halaman sebagai gambar", modifier = Modifier.size(18.dp))
                }
            }
        }

        AnimatedVisibility(visible = showThumbnails) {
            Surface(tonalElevation = 4.dp, color = MaterialTheme.colorScheme.surface) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(count = pageCount, key = { "thumb_$it" }) { idx ->
                        val isCurrent = idx + 1 == currentPage
                        PdfThumbnailTile(
                            renderer = pdfRenderer,
                            pageIndex = idx,
                            cache = bitmapCache,
                            mutex = renderMutex,
                            selected = isCurrent,
                            onClick = {
                                scope.launch { listState.animateScrollToItem(idx) }
                            }
                        )
                    }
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
    previewWidthPx: Int,
    targetWidthPx: Int,
    cache: LruCache<String, Bitmap>,
    mutex: Mutex,
    isSearchMatch: Boolean
) {
    val hiKey = "${pageIndex}_$targetWidthPx"
    val loKey = "${pageIndex}_$previewWidthPx"
    val initialCached = remember(hiKey, loKey) { cache.get(hiKey) ?: cache.get(loKey) }

    val bitmapState by produceState<Bitmap?>(initialValue = initialCached, renderer, pageIndex, targetWidthPx) {
        val exact = cache.get(hiKey)
        if (exact != null) {
            value = exact
            return@produceState
        }
        // Tampilkan cache resolusi pratinjau seketika jika tersedia sambil merender resolusi tajam
        cache.get(loKey)?.let { value = it }
        val rendered = withContext(Dispatchers.IO) {
            mutex.withLock {
                cache.get(hiKey) ?: runCatching {
                    renderer.openPage(pageIndex).use { page ->
                        val ratio = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                        val w = targetWidthPx
                        val h = (w * ratio).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        cache.put(hiKey, bmp)
                        bmp
                    }
                }.getOrNull()
            }
        }
        if (rendered != null) value = rendered
    }

    val bmp = bitmapState
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isSearchMatch) Modifier.border(2.dp, Color(0xFFF59E0B), RoundedCornerShape(8.dp))
                else Modifier
            ),
        shape = RoundedCornerShape(8.dp),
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

@Composable
private fun PdfThumbnailTile(
    renderer: PdfRenderer,
    pageIndex: Int,
    cache: LruCache<String, Bitmap>,
    mutex: Mutex,
    selected: Boolean,
    onClick: () -> Unit
) {
    val thumbKey = "thumb_$pageIndex"
    val bmp by produceState<Bitmap?>(initialValue = cache.get(thumbKey), renderer, pageIndex) {
        val hit = cache.get(thumbKey)
        if (hit != null) {
            value = hit
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            mutex.withLock {
                cache.get(thumbKey) ?: runCatching {
                    renderer.openPage(pageIndex).use { page ->
                        val ratio = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                        val w = 160
                        val h = (w * ratio).toInt().coerceAtLeast(1)
                        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        b.eraseColor(AndroidColor.WHITE)
                        page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        cache.put(thumbKey, b)
                        b
                    }
                }.getOrNull()
            }
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .background(Color.White)
            .clickable(onClick = onClick)
            .padding(3.dp)
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp!!.asImageBitmap(),
                contentDescription = "Thumbnail halaman ${pageIndex + 1}",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .background(Color(0xFFF1F5F9))
            )
        }
        Text(
            text = "${pageIndex + 1}",
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF334155),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}
