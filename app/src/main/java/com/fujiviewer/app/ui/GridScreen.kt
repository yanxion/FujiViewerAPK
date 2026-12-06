@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.fujiviewer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.fujiviewer.app.Conn
import com.fujiviewer.app.Photo
import com.fujiviewer.app.PhotoViewModel
import com.fujiviewer.app.UiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GridScreen(vm: PhotoViewModel, s: UiState, outerPad: PaddingValues, onOpen: (Int) -> Unit) {
    val selecting = s.selectMode || s.selected.isNotEmpty()
    var confirmDelete by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { vm.clearSelection() }

    // 依拍攝日期分組
    val groups = remember(s.photos) {
        val fmt = SimpleDateFormat("yyyy/MM/dd (E)", Locale.TAIWAN)
        s.photos.groupBy { fmt.format(Date(it.date)) }.toList()
    }

    Column(Modifier.fillMaxSize().padding(bottom = outerPad.calculateBottomPadding())) {
        TopAppBar(
            title = {
                if (selecting) Text("已選 ${s.selected.size}")
                else Column {
                    Text("${(s.conn as? Conn.Connected)?.name ?: "相機"}", style = MaterialTheme.typography.titleMedium)
                    Text("${s.photos.size} 個檔案", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            navigationIcon = {
                if (selecting) IconButton(onClick = vm::clearSelection) { Icon(Icons.Default.Close, "取消選取") }
            },
            actions = {
                if (selecting) {
                    IconButton(onClick = vm::selectAll) { Icon(Icons.Default.SelectAll, "全選") }
                    val any = s.selected.isNotEmpty()
                    IconButton(onClick = { vm.download(s.selected) }, enabled = any) { Icon(Icons.Default.Download, "下載") }
                    IconButton(onClick = { confirmDelete = true }, enabled = any) { Icon(Icons.Default.Delete, "刪除") }
                } else {
                    ColumnSwitcher(s.columns, vm::setColumns)
                    IconButton(onClick = vm::enterSelectMode) { Icon(Icons.Default.Checklist, "多選") }
                    IconButton(onClick = vm::refresh) { Icon(Icons.Default.Refresh, "重新整理") }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )

        if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (!s.loading && s.photos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("記憶卡中沒有照片") }
            return@Column
        }

        val gap = if (s.columns >= 4) 2.dp else 3.dp
        LazyVerticalGrid(
            columns = GridCells.Fixed(s.columns),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            groups.forEach { (day, photos) ->
                item(key = "h_$day", span = { GridItemSpan(maxLineSpan) }) {
                    DayHeader(day, photos.size, selecting,
                        allSelected = s.selected.containsAll(photos.map { it.handle }),
                        onToggle = { vm.toggleGroup(photos.map { it.handle }) })
                }
                items(photos, key = { it.handle }) { p ->
                    Thumb(
                        vm, p, selected = p.handle in s.selected, selecting = selecting,
                        modifier = Modifier.combinedClickable(
                            onClick = { if (selecting) vm.toggleSelect(p.handle) else onOpen(p.handle) },
                            onLongClick = { vm.toggleSelect(p.handle) },
                        )
                    )
                }
            }
        }
    }

    if (confirmDelete) ConfirmDeleteDialog(
        s.selected.size,
        onConfirm = { vm.delete(s.selected) },
        onDismiss = { confirmDelete = false })
}

@Composable
private fun ColumnSwitcher(current: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape).padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        listOf(2, 3, 4).forEach { n ->
            val on = n == current
            Box(
                Modifier.size(30.dp)
                    .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
                    .clickable { onChange(n) },
                contentAlignment = Alignment.Center
            ) {
                Text("$n", color = if (on) Color.Black else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun DayHeader(day: String, count: Int, selecting: Boolean, allSelected: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(day, style = MaterialTheme.typography.titleSmall)
        Text("  $count", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        if (selecting) TextButton(onClick = onToggle) { Text(if (allSelected) "取消這天" else "選取這天") }
    }
}

@Composable
private fun Thumb(vm: PhotoViewModel, p: Photo, selected: Boolean, selecting: Boolean, modifier: Modifier) {
    val bmp by produceState<ImageBitmap?>(vm.cachedThumb(p.handle)?.asImageBitmap(), p.handle) {
        if (value == null) value = vm.thumb(p)?.asImageBitmap()
    }
    Box(modifier.aspectRatio(1f).background(Color(0xFF26262B))) {
        bmp?.let {
            Image(it, p.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        p.kind.label?.let { Badge(it, Modifier.align(Alignment.BottomStart).padding(4.dp)) }
        if (selecting) {
            if (selected) Box(Modifier.fillMaxSize().background(Color(0x553DDC84)))
            Icon(
                if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                null,
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
                    .background(Color(0x66000000), CircleShape),
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White
            )
        }
    }
}
