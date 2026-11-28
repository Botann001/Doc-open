package com.example.docopen.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.SlideData
import com.example.docopen.model.SlideElement
import com.example.docopen.model.SlideShapeKind
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.VerticalAlignMode
import com.example.docopen.model.WordBlock
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class PresentationViewMode(val label: String) {
    SLIDE("Slide"),
    OUTLINE("Teks")
}

@Composable
fun PresentationViewer(
    document: ParsedDocument.Presentation,
    searchQuery: String,
    modifier: Modifier = Modifier
) {
    val slides = document.slides
    if (slides.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Presentasi tidak memiliki slide")
        }
        return
    }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var isLandscapeForced by remember { mutableStateOf(false) }

    DisposableEffect(activity) {
        onDispose {
            if (activity != null && !activity.isChangingConfigurations) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    var viewMode by remember { mutableStateOf(PresentationViewMode.SLIDE) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var showNotesExpanded by remember { mutableStateOf(false) }

    val pagerState = rememberPagerState(pageCount = { slides.size })
    val thumbListState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val bitmapCache = remember(document.media) {
        document.media.mapValuesNotNull { (_, bytes) -> decodeSampledBitmap(bytes, maxDimPx = 1600) }
    }

    // Reset zoom/pan when changing slide cleanly
    LaunchedEffect(pagerState.currentPage) {
        zoom = 1f
        pan = Offset.Zero
        showNotesExpanded = false
        thumbListState.animateScrollToItem((pagerState.currentPage - 1).coerceAtLeast(0))
    }

    // Auto-jump to matching slide when search query changes
    LaunchedEffect(searchQuery) {
        if (searchQuery.isNotBlank()) {
            val matchIdx = slides.indexOfFirst { slideMatchesQuery(it, searchQuery) }
            if (matchIdx >= 0 && matchIdx != pagerState.currentPage) {
                pagerState.animateScrollToPage(matchIdx)
            }
        }
    }

    val slideRatio = (document.slideWidthPt / document.slideHeightPt).coerceIn(0.6f, 2.5f)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141B29))
    ) {
        // Compact control bar
        Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PresentationViewMode.entries.forEach { mode ->
                    FilterChip(
                        selected = viewMode == mode,
                        onClick = {
                            viewMode = mode
                            zoom = 1f
                            pan = Offset.Zero
                        },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1}/${slides.size}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }

                if (viewMode == PresentationViewMode.SLIDE) {
                    IconButton(
                        onClick = {
                            zoom = (zoom - 0.5f).coerceAtLeast(1f)
                            if (zoom <= 1.02f) pan = Offset.Zero
                        },
                        enabled = zoom > 1.02f,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Remove, contentDescription = "Perkecil", modifier = Modifier.size(16.dp))
                    }
                    Text(
                        text = "${(zoom * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (zoom > 1.02f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = { zoom = (zoom + 0.5f).coerceAtMost(4f) },
                        enabled = zoom < 3.95f,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Perbesar", modifier = Modifier.size(16.dp))
                    }
                    if (zoom > 1.02f) {
                        IconButton(
                            onClick = {
                                zoom = 1f
                                pan = Offset.Zero
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = "Reset Zoom", modifier = Modifier.size(16.dp))
                        }
                    }
                }

                if (activity != null) {
                    IconButton(
                        onClick = {
                            isLandscapeForced = !isLandscapeForced
                            activity.requestedOrientation = if (isLandscapeForced) {
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                            }
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ScreenRotation,
                            contentDescription = "Putar Layar",
                            tint = if (isLandscapeForced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
        HorizontalDivider()

        if (viewMode == PresentationViewMode.SLIDE) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = zoom <= 1.02f,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                pageSpacing = 12.dp
            ) { pageIdx ->
                val slide = slides[pageIdx]
                SlideStagePage(
                    slide = slide,
                    slideWidthPt = document.slideWidthPt,
                    slideHeightPt = document.slideHeightPt,
                    slideRatio = slideRatio,
                    bitmapCache = bitmapCache,
                    searchQuery = searchQuery,
                    zoom = if (pageIdx == pagerState.currentPage) zoom else 1f,
                    pan = if (pageIdx == pagerState.currentPage) pan else Offset.Zero,
                    showNotesExpanded = showNotesExpanded,
                    onToggleNotes = { showNotesExpanded = !showNotesExpanded },
                    onZoomPanChange = { newZoom, newPan ->
                        zoom = newZoom
                        pan = newPan
                    }
                )
            }
        } else {
            OutlineSlideList(
                slides = slides,
                bitmapCache = bitmapCache,
                searchQuery = searchQuery,
                currentPage = pagerState.currentPage,
                onSelectSlide = { idx ->
                    viewMode = PresentationViewMode.SLIDE
                    scope.launch { pagerState.scrollToPage(idx) }
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        }

        // Mini slide thumbnail strip
        Surface(
            tonalElevation = 4.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            LazyRow(
                state = thumbListState,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(slides) { idx, slide ->
                    val isSelected = pagerState.currentPage == idx
                    val thumbHeight = 58.dp
                    val thumbWidth = (thumbHeight * slideRatio).coerceIn(72.dp, 120.dp)
                    Box(
                        modifier = Modifier
                            .size(width = thumbWidth, height = thumbHeight)
                            .clip(RoundedCornerShape(8.dp))
                            .border(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable {
                                scope.launch { pagerState.animateScrollToPage(idx) }
                            }
                    ) {
                        SlideCanvas(
                            slide = slide,
                            slideWidthPt = document.slideWidthPt,
                            slideHeightPt = document.slideHeightPt,
                            canvasWidth = thumbWidth,
                            canvasHeight = thumbHeight,
                            bitmapCache = bitmapCache,
                            searchQuery = ""
                        )
                        Surface(
                            shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.65f),
                            modifier = Modifier.align(Alignment.BottomEnd)
                        ) {
                            Text(
                                text = "${idx + 1}",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideStagePage(
    slide: SlideData,
    slideWidthPt: Float,
    slideHeightPt: Float,
    slideRatio: Float,
    bitmapCache: Map<String, ImageBitmap>,
    searchQuery: String,
    zoom: Float,
    pan: Offset,
    showNotesExpanded: Boolean,
    onToggleNotes: () -> Unit,
    onZoomPanChange: (Float, Offset) -> Unit
) {
    val hasNotes = !slide.notes.isNullOrBlank()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        val density = LocalDensity.current
        val notesReserve = if (hasNotes) (if (showNotesExpanded) 136.dp else 46.dp) else 0.dp
        val availW = maxWidth
        val availH = (maxHeight - notesReserve).coerceAtLeast(140.dp)

        val (slideW, slideH) = if (availW / availH > slideRatio) {
            val h = availH
            (h * slideRatio) to h
        } else {
            val w = availW
            w to (w / slideRatio)
        }

        val slideWPx = with(density) { slideW.toPx() }
        val slideHPx = with(density) { slideH.toPx() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = notesReserve)
                .clipToBounds()
                .pointerInput(zoom) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoom > 1.05f) {
                                onZoomPanChange(1f, Offset.Zero)
                            } else {
                                onZoomPanChange(2.2f, Offset.Zero)
                            }
                        }
                    )
                }
                .pointerInput(slideWPx, slideHPx) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var currentZoom = zoom
                        var currentPan = pan
                        do {
                            val event = awaitPointerEvent()
                            val activePointers = event.changes.count { it.pressed }
                            if (activePointers >= 2 || currentZoom > 1.02f) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (abs(zoomChange - 1f) > 0.001f || panChange != Offset.Zero) {
                                    currentZoom = (currentZoom * zoomChange).coerceIn(1f, 4f)
                                    val maxPanX = ((slideWPx * currentZoom) - slideWPx).coerceAtLeast(0f) / 2f + 40f
                                    val maxPanY = ((slideHPx * currentZoom) - slideHPx).coerceAtLeast(0f) / 2f + 40f
                                    currentPan = if (currentZoom <= 1.02f) {
                                        Offset.Zero
                                    } else {
                                        Offset(
                                            x = (currentPan.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                                            y = (currentPan.y + panChange.y).coerceIn(-maxPanY, maxPanY)
                                        )
                                    }
                                    onZoomPanChange(currentZoom, currentPan)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .size(width = slideW, height = slideH)
                    .graphicsLayer(
                        scaleX = zoom,
                        scaleY = zoom,
                        translationX = pan.x,
                        translationY = pan.y
                    ),
                shape = RoundedCornerShape(8.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = parseHexColor(slide.backgroundHex) ?: Color.White
                )
            ) {
                SlideCanvas(
                    slide = slide,
                    slideWidthPt = slideWidthPt,
                    slideHeightPt = slideHeightPt,
                    canvasWidth = slideW,
                    canvasHeight = slideH,
                    bitmapCache = bitmapCache,
                    searchQuery = searchQuery
                )
            }
        }

        if (hasNotes) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                tonalElevation = 3.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .heightIn(max = if (showNotesExpanded) 128.dp else 40.dp)
                    .clickable(onClick = onToggleNotes)
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Notes,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (showNotesExpanded) "Catatan Pembicara (ketuk untuk tutup)" else "Catatan: ${slide.notes}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = if (showNotesExpanded) 1 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (showNotesExpanded) {
                        Text(
                            text = highlightText(slide.notes ?: "", searchQuery),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideCanvas(
    slide: SlideData,
    slideWidthPt: Float,
    slideHeightPt: Float,
    canvasWidth: Dp,
    canvasHeight: Dp,
    bitmapCache: Map<String, ImageBitmap>,
    searchQuery: String
) {
    val bgColor = parseHexColor(slide.backgroundHex) ?: Color.White
    val scale = (canvasWidth.value / slideWidthPt).coerceAtLeast(0.01f)
    val hasPositionedElements = slide.elements.any { el ->
        when (el) {
            is SlideElement.Shape -> true
            is SlideElement.TextBox -> el.leftFraction != null && el.topFraction != null
            is SlideElement.ImageBox -> el.leftFraction != null && el.topFraction != null
        }
    }

    Box(
        modifier = Modifier
            .size(width = canvasWidth, height = canvasHeight)
            .background(bgColor)
            .clipToBounds()
    ) {
        if (!hasPositionedElements) {
            // Fallback for binary .ppt files that do not provide shape coordinates
            val defaultTextColor = if (bgColor.luminance() < 0.4f) Color.White else Color(0xFF0F172A)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding((18f * scale).coerceIn(6f, 24f).dp),
                verticalArrangement = Arrangement.spacedBy((8f * scale).coerceIn(3f, 12f).dp)
            ) {
                if (slide.elements.isEmpty()) {
                    Text(
                        text = "(Slide kosong)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = defaultTextColor.copy(alpha = 0.6f)
                    )
                } else {
                    slide.elements.forEach { el ->
                        when (el) {
                            is SlideElement.TextBox -> {
                                el.paragraphs.forEach { p ->
                                    SlideParagraphView(
                                        paragraph = p,
                                        scale = scale.coerceAtLeast(0.55f),
                                        fallbackColor = defaultTextColor,
                                        isTitleBox = el.isTitle,
                                        wrapText = true,
                                        searchQuery = searchQuery
                                    )
                                }
                            }
                            is SlideElement.ImageBox -> {
                                val bmp = bitmapCache[el.mediaId]
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = "Gambar slide ${slide.index}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            is SlideElement.Shape -> Unit
                        }
                    }
                }
            }
        } else {
            slide.elements.forEach { el ->
                when (el) {
                    is SlideElement.Shape -> {
                        val xDp = canvasWidth * el.leftFraction
                        val yDp = canvasHeight * el.topFraction
                        val wDp = (canvasWidth * el.widthFraction).coerceAtLeast(1.dp)
                        val hDp = (canvasHeight * el.heightFraction).coerceAtLeast(1.dp)
                        SlideShapeDraw(
                            shapeKind = el.shapeKind,
                            fillHex = el.fillHex,
                            strokeHex = el.strokeHex,
                            strokeWidthPt = el.strokeWidthPt,
                            cornerRadiusFraction = el.cornerRadiusFraction,
                            scale = scale,
                            modifier = Modifier
                                .offset(x = xDp, y = yDp)
                                .size(width = wDp, height = hDp)
                        )
                    }

                    is SlideElement.ImageBox -> {
                        val l = el.leftFraction ?: 0.08f
                        val t = el.topFraction ?: 0.12f
                        val w = el.widthFraction ?: 0.84f
                        val h = el.heightFraction ?: 0.72f
                        val bmp = bitmapCache[el.mediaId]
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Gambar Slide ${slide.index}",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier
                                    .offset(x = canvasWidth * l, y = canvasHeight * t)
                                    .size(
                                        width = (canvasWidth * w).coerceAtLeast(2.dp),
                                        height = (canvasHeight * h).coerceAtLeast(2.dp)
                                    )
                            )
                        }
                    }

                    is SlideElement.TextBox -> {
                        val l = el.leftFraction ?: 0.06f
                        val t = el.topFraction ?: 0.08f
                        val w = el.widthFraction ?: 0.88f
                        val h = el.heightFraction ?: 0f

                        val xDp = canvasWidth * l
                        val yDp = canvasHeight * t
                        val wDp = (canvasWidth * w).coerceAtLeast(8.dp)
                        val hDp = (canvasHeight * h).coerceAtLeast(0.dp)

                        val boxFill = parseHexColor(el.fillHex)
                        val effectiveBg = boxFill ?: bgColor
                        val defaultTextColor = if (effectiveBg.luminance() < 0.4f) Color.White else Color(0xFF0F172A)

                        val contentAlign = when (el.verticalAlign) {
                            VerticalAlignMode.CENTER -> Alignment.CenterStart
                            VerticalAlignMode.BOTTOM -> Alignment.BottomStart
                            VerticalAlignMode.TOP -> Alignment.TopStart
                        }

                        Box(
                            modifier = Modifier
                                .offset(x = xDp, y = yDp)
                                .width(wDp)
                                .heightIn(min = hDp),
                            contentAlignment = contentAlign
                        ) {
                            if (el.fillHex != null || el.strokeHex != null) {
                                SlideShapeDraw(
                                    shapeKind = el.shapeKind,
                                    fillHex = el.fillHex,
                                    strokeHex = el.strokeHex,
                                    strokeWidthPt = el.strokeWidthPt,
                                    cornerRadiusFraction = el.cornerRadiusFraction,
                                    scale = scale,
                                    modifier = Modifier.matchParentSize()
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = (el.paddingLeftPt * scale).coerceAtLeast(0f).dp,
                                        top = (el.paddingTopPt * scale).coerceAtLeast(0f).dp,
                                        end = (el.paddingRightPt * scale).coerceAtLeast(0f).dp,
                                        bottom = (el.paddingBottomPt * scale).coerceAtLeast(0f).dp
                                    )
                            ) {
                                el.paragraphs.forEach { p ->
                                    SlideParagraphView(
                                        paragraph = p,
                                        scale = scale,
                                        fallbackColor = defaultTextColor,
                                        isTitleBox = el.isTitle,
                                        wrapText = el.wrapText,
                                        searchQuery = searchQuery
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideShapeDraw(
    shapeKind: SlideShapeKind,
    fillHex: String?,
    strokeHex: String?,
    strokeWidthPt: Float,
    cornerRadiusFraction: Float?,
    scale: Float,
    modifier: Modifier = Modifier
) {
    val fillColor = parseHexColor(fillHex)
    val strokeColor = parseHexColor(strokeHex)
    val strokeWidthDp = (strokeWidthPt * scale).coerceAtLeast(if (strokeColor != null) 0.5f else 0f).dp

    when (shapeKind) {
        SlideShapeKind.RECT, SlideShapeKind.ROUND_RECT -> {
            Canvas(modifier = modifier) {
                val radiusPx = if (shapeKind == SlideShapeKind.ROUND_RECT) {
                    val frac = cornerRadiusFraction ?: 0.16667f
                    min(size.width, size.height) * frac
                } else 0f
                val corner = CornerRadius(radiusPx, radiusPx)
                if (fillColor != null) {
                    drawRoundRect(color = fillColor, cornerRadius = corner)
                }
                if (strokeColor != null && strokeWidthDp.value > 0f) {
                    drawRoundRect(
                        color = strokeColor,
                        cornerRadius = corner,
                        style = Stroke(width = strokeWidthDp.toPx())
                    )
                }
            }
        }
        SlideShapeKind.ELLIPSE -> {
            val shape = CircleShape
            Box(
                modifier = modifier
                    .clip(shape)
                    .then(if (fillColor != null) Modifier.background(fillColor, shape) else Modifier)
                    .then(if (strokeColor != null) Modifier.border(strokeWidthDp, strokeColor, shape) else Modifier)
            )
        }
        SlideShapeKind.CHEVRON -> {
            Canvas(modifier = modifier) {
                val w = size.width
                val h = size.height
                val depth = min(w * 0.35f, h * 0.45f)
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo((w - depth).coerceAtLeast(0f), 0f)
                    lineTo(w, h / 2f)
                    lineTo((w - depth).coerceAtLeast(0f), h)
                    lineTo(0f, h)
                    lineTo(depth, h / 2f)
                    close()
                }
                if (fillColor != null) drawPath(path, fillColor, style = Fill)
                if (strokeColor != null) drawPath(path, strokeColor, style = Stroke(width = strokeWidthDp.toPx()))
            }
        }
        SlideShapeKind.DOWN_ARROW -> {
            Canvas(modifier = modifier) {
                val w = size.width
                val h = size.height
                val shaftHalf = w * 0.22f
                val headTop = h * 0.52f
                val cx = w / 2f
                val path = Path().apply {
                    moveTo(cx - shaftHalf, 0f)
                    lineTo(cx + shaftHalf, 0f)
                    lineTo(cx + shaftHalf, headTop)
                    lineTo(w, headTop)
                    lineTo(cx, h)
                    lineTo(0f, headTop)
                    lineTo(cx - shaftHalf, headTop)
                    close()
                }
                if (fillColor != null) drawPath(path, fillColor, style = Fill)
                if (strokeColor != null) drawPath(path, strokeColor, style = Stroke(width = strokeWidthDp.toPx()))
            }
        }
        SlideShapeKind.RIGHT_ARROW -> {
            Canvas(modifier = modifier) {
                val w = size.width
                val h = size.height
                val shaftHalf = h * 0.22f
                val headLeft = w * 0.55f
                val cy = h / 2f
                val path = Path().apply {
                    moveTo(0f, cy - shaftHalf)
                    lineTo(headLeft, cy - shaftHalf)
                    lineTo(headLeft, 0f)
                    lineTo(w, cy)
                    lineTo(headLeft, h)
                    lineTo(headLeft, cy + shaftHalf)
                    lineTo(0f, cy + shaftHalf)
                    close()
                }
                if (fillColor != null) drawPath(path, fillColor, style = Fill)
                if (strokeColor != null) drawPath(path, strokeColor, style = Stroke(width = strokeWidthDp.toPx()))
            }
        }
        SlideShapeKind.LINE -> {
            Canvas(modifier = modifier) {
                val lineClr = strokeColor ?: fillColor ?: return@Canvas
                val strokePx = strokeWidthDp.toPx().coerceAtLeast(1f)
                if (size.width >= size.height) {
                    drawLine(lineClr, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = strokePx)
                } else {
                    drawLine(lineClr, Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), strokeWidth = strokePx)
                }
            }
        }
    }
}

@Composable
private fun SlideParagraphView(
    paragraph: WordBlock.Paragraph,
    scale: Float,
    fallbackColor: Color,
    isTitleBox: Boolean,
    wrapText: Boolean,
    searchQuery: String
) {
    val density = LocalDensity.current
    val baseFontPt = paragraph.defaultFontSizePt ?: if (isTitleBox) 22f else 13f
    val annotated = remember(paragraph, scale, fallbackColor, searchQuery, density) {
        buildAnnotatedString {
            val firstRun = paragraph.runs.firstOrNull()
            if (!paragraph.listPrefix.isNullOrEmpty()) {
                val pColor = parseHexColor(firstRun?.colorHex) ?: fallbackColor
                val pSizePt = firstRun?.fontSizeSp ?: baseFontPt
                val pSizeSp = with(density) { (pSizePt * scale).coerceAtLeast(0.4f).dp.toSp() }
                val start = length
                append(paragraph.listPrefix)
                addStyle(
                    SpanStyle(
                        color = pColor,
                        fontSize = pSizeSp,
                        fontWeight = if (firstRun?.bold == true) FontWeight.Bold else FontWeight.Normal
                    ),
                    start = start,
                    end = length
                )
            }
            for (run in paragraph.runs) {
                val start = length
                append(run.text)
                val end = length
                val runColor = parseHexColor(run.colorHex) ?: fallbackColor
                val runSizePt = run.fontSizeSp ?: baseFontPt
                val runSizeSp = with(density) { (runSizePt * scale).coerceAtLeast(0.4f).dp.toSp() }
                val decoration = when {
                    run.underline && run.strikethrough -> TextDecoration.combine(
                        listOf(TextDecoration.Underline, TextDecoration.LineThrough)
                    )
                    run.underline -> TextDecoration.Underline
                    run.strikethrough -> TextDecoration.LineThrough
                    else -> TextDecoration.None
                }
                val family = when (run.fontFamily) {
                    DocFontFamily.SERIF -> FontFamily.Serif
                    DocFontFamily.MONO -> FontFamily.Monospace
                    DocFontFamily.SANS -> FontFamily.SansSerif
                    DocFontFamily.DEFAULT -> FontFamily.SansSerif
                }
                addStyle(
                    SpanStyle(
                        color = runColor,
                        fontSize = runSizeSp,
                        fontWeight = if (run.bold) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                        textDecoration = decoration,
                        fontFamily = family
                    ),
                    start = start,
                    end = end
                )
            }
            if (searchQuery.isNotBlank()) {
                val full = toString().lowercase()
                val q = searchQuery.lowercase()
                var idx = 0
                while (true) {
                    val found = full.indexOf(q, idx)
                    if (found < 0) break
                    addStyle(
                        SpanStyle(background = Color(0xFFFACC15), color = Color(0xFF0F172A)),
                        start = found,
                        end = found + searchQuery.length
                    )
                    idx = found + searchQuery.length
                }
            }
        }
    }

    val textAlign = when (paragraph.alignment) {
        TextAlignMode.CENTER -> TextAlign.Center
        TextAlignMode.RIGHT -> TextAlign.End
        TextAlignMode.JUSTIFY -> TextAlign.Justify
        TextAlignMode.LEFT -> TextAlign.Start
    }

    val maxFontPt = paragraph.runs.maxOfOrNull { it.fontSizeSp ?: baseFontPt } ?: baseFontPt
    val lineHeightSp = with(density) {
        (maxFontPt * scale * paragraph.lineSpacingMultiplier).coerceAtLeast(0.5f).dp.toSp()
    }

    val topSpace = (paragraph.spaceBeforePt * scale).coerceAtLeast(0f).dp
    val bottomSpace = (paragraph.spaceAfterPt * scale).coerceAtLeast(0f).dp

    Text(
        text = annotated,
        textAlign = textAlign,
        softWrap = wrapText,
        overflow = TextOverflow.Visible,
        style = TextStyle(lineHeight = lineHeightSp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = topSpace, bottom = bottomSpace)
    )
}

@Composable
private fun OutlineSlideList(
    slides: List<SlideData>,
    bitmapCache: Map<String, ImageBitmap>,
    searchQuery: String,
    currentPage: Int,
    onSelectSlide: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(slides) { idx, slide ->
            val bgColor = parseHexColor(slide.backgroundHex) ?: Color.White
            val defaultInk = if (bgColor.luminance() < 0.4f) Color.White else Color(0xFF0F172A)
            val isSelected = idx == currentPage

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = bgColor, contentColor = defaultInk),
                elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 6.dp else 2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                        else Modifier
                    )
                    .clickable { onSelectSlide(idx) }
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Slide ${slide.index} / ${slides.size}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = defaultInk.copy(alpha = 0.7f)
                    )
                    slide.elements.forEach { el ->
                        when (el) {
                            is SlideElement.TextBox -> {
                                el.paragraphs.forEach { p ->
                                    ParagraphView(
                                        paragraph = p,
                                        textScale = if (el.isTitle) 1.15f else 1f,
                                        searchQuery = searchQuery,
                                        overrideDefaultColor = defaultInk,
                                        baseBodySizePt = 14f,
                                        respectWordSpacing = false
                                    )
                                }
                            }
                            is SlideElement.ImageBox -> {
                                val bmp = bitmapCache[el.mediaId]
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = "Gambar Slide ${slide.index}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 220.dp)
                                    )
                                }
                            }
                            is SlideElement.Shape -> Unit
                        }
                    }
                    if (!slide.notes.isNullOrBlank()) {
                        HorizontalDivider(color = defaultInk.copy(alpha = 0.2f))
                        Text(
                            text = "Catatan: ${slide.notes}",
                            style = MaterialTheme.typography.bodySmall,
                            color = defaultInk.copy(alpha = 0.75f)
                        )
                    }
                }
            }
        }
    }
}

private fun slideMatchesQuery(slide: SlideData, query: String): Boolean {
    if (slide.title?.contains(query, ignoreCase = true) == true) return true
    if (slide.notes?.contains(query, ignoreCase = true) == true) return true
    return slide.elements.any { el ->
        el is SlideElement.TextBox && el.paragraphs.any { p ->
            p.plainText.contains(query, ignoreCase = true)
        }
    }
}

private fun decodeSampledBitmap(bytes: ByteArray, maxDimPx: Int): ImageBitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > maxDimPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }.getOrNull()
}

private inline fun <K, V, R : Any> Map<K, V>.mapValuesNotNull(transform: (Map.Entry<K, V>) -> R?): Map<K, R> {
    val result = LinkedHashMap<K, R>()
    for (entry in this) {
        transform(entry)?.let { result[entry.key] = it }
    }
    return result
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
