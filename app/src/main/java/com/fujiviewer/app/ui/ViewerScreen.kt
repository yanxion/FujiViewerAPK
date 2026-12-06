@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fujiviewer.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fujiviewer.app.Kind
import com.fujiviewer.app.Photo
import com.fujiviewer.app.PhotoViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ViewerScreen(vm: PhotoViewModel, photos: List<Photo>, startHandle: Int, onClose: () -> Unit) {
    val startIndex = remember { photos.indexOfFirst { it.handle == startHandle }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = startIndex) { photos.size }
    var chrome by remember { mutableStateOf(true) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(photos.size) { if (photos.isEmpty()) onClose() }
    val current = photos.getOrNull(pager.currentPage.coerceAtMost(photos.lastIndex)) ?: return

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1,   // 預先載入左右各一張
            key = { photos[it].handle },
            modifier = Modifier.fillMaxSize(),
        ) { i ->
            ZoomableImage(vm, photos[i], onTap = { chrome = !chrome })
        }

        // 上方列
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(
                Modifier.fillMaxWidth().background(Color(0x99000000)).statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(current.name, color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${pager.currentPage + 1} / ${photos.size}   ·   ${fmtDate(current.date)}   ·   ${fmtSize(current.size)}",
                        color = Color(0xCCFFFFFF), style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 下方列
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Row(
                Modifier.fillMaxWidth().background(Color(0x99000000)).navigationBarsPadding().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                ActionButton(Icons.Default.Download, "下載") { vm.download(listOf(current.handle)) }
                ActionButton(Icons.Default.Delete, "刪除") { confirmDelete = true }
            }
        }
    }

    if (confirmDelete) ConfirmDeleteDialog(1,
        onConfirm = { vm.delete(listOf(current.handle)) },
        onDismiss = { confirmDelete = false })
}

@Composable
private fun ActionButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, label, tint = Color.White)
            Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** 先顯示縮圖，背景下載高解析預覽；雙指縮放、雙擊放大、縮放後可拖曳 */
@Composable
private fun ZoomableImage(vm: PhotoViewModel, p: Photo, onTap: () -> Unit) {
    val thumb = remember(p.handle) { vm.cachedThumb(p.handle)?.asImageBitmap() }
    var loading by remember(p.handle) { mutableStateOf(vm.cachedPreview(p.handle) == null && p.kind != Kind.VIDEO) }
    val full by produceState<ImageBitmap?>(vm.cachedPreview(p.handle)?.asImageBitmap(), p.handle) {
        if (value == null && p.kind != Kind.VIDEO) value = vm.preview(p)?.asImageBitmap()
        loading = false
    }
    val img = full ?: thumb

    var scale by remember(p.handle) { mutableFloatStateOf(1f) }
    var offset by remember(p.handle) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val mx = box.width * (s - 1) / 2f
        val my = box.height * (s - 1) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    val tState = rememberTransformableState { zoom, pan, _ ->
        val ns = (scale * zoom).coerceIn(1f, 6f)
        offset = clamp(offset + pan, ns)
        scale = ns
    }

    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(p.handle) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        if (scale > 1f) { scale = 1f; offset = Offset.Zero }
                        else {
                            scale = 2.5f
                            val c = Offset(box.width / 2f, box.height / 2f)
                            offset = clamp((c - tap) * 1.5f, 2.5f)
                        }
                    }
                )
            }
            // 未放大時不攔截水平拖曳，讓 Pager 可以左右滑換照片
            .transformable(tState, canPan = { scale > 1f }),
        contentAlignment = Alignment.Center
    ) {
        if (img != null) {
            Image(
                img, p.name,
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale
                    translationX = offset.x; translationY = offset.y
                },
                contentScale = ContentScale.Fit
            )
        }
        if (loading) CircularProgressIndicator(Modifier.size(36.dp), color = Color.White)
        if (p.kind == Kind.VIDEO) Text("影片僅顯示縮圖，可下載後播放", color = Color.White,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp))
    }
}

private fun fmtDate(t: Long) = if (t <= 0) "" else SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.TAIWAN).format(Date(t))
private fun fmtSize(b: Long) = when {
    b >= 1 shl 20 -> "%.1f MB".format(b / 1048576.0)
    b >= 1 shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}
