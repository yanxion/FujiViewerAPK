@file:OptIn(ExperimentalMaterial3Api::class)

package com.fujiviewer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.fujiviewer.app.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun GridScreen(vm: PhotoViewModel, s: UiState, outerPad: PaddingValues, onOpen: (Int) -> Unit) {
    val selecting = s.selectMode || s.selected.isNotEmpty()
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { vm.clearSelection() }

    val cells = remember(s.photos, s.burstMode) { detectBursts(s.photos, s.burstMode) }
    val model = remember(cells, s.expanded) { buildGrid(cells, s.expanded) }
    val burstCount = remember(cells) { cells.count { it is BurstCell } }

    Column(Modifier.fillMaxSize().padding(bottom = outerPad.calculateBottomPadding())) {
        TopAppBar(
            title = {
                if (selecting) Text("已選 ${s.selected.size}")
                else Column {
                    Text((s.conn as? Conn.Connected)?.name ?: "相機", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${s.photos.size} 個檔案" + if (s.burstMode && burstCount > 0) " · $burstCount 組連拍" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            navigationIcon = {
                if (selecting) IconButton(onClick = vm::clearSelection) { Icon(Icons.Default.Close, "取消選取") }
            },
            actions = {
                if (selecting) {
                    val any = s.selected.isNotEmpty()
                    IconButton(onClick = { vm.fillRange(model.units) }, enabled = s.selected.size >= 2) {
                        Icon(Icons.Default.UnfoldMore, "選取區間")
                    }
                    IconButton(onClick = vm::selectAll) { Icon(Icons.Default.SelectAll, "全選") }
                    IconButton(onClick = { vm.download(s.selected) }, enabled = any) { Icon(Icons.Default.Download, "下載") }
                    IconButton(onClick = { confirmDelete = true }, enabled = any) { Icon(Icons.Default.Delete, "刪除") }
                } else {
                    ColumnSwitcher(s.columns, vm::setColumns)
                    IconButton(onClick = vm::enterSelectMode) { Icon(Icons.Default.Checklist, "多選") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("連拍堆疊") },
                                leadingIcon = { Icon(Icons.Default.BurstMode, null) },
                                trailingIcon = { Checkbox(s.burstMode, onCheckedChange = null) },
                                onClick = { vm.setBurstMode(!s.burstMode); menu = false })
                            DropdownMenuItem(
                                text = { Text("重新整理") },
                                leadingIcon = { Icon(Icons.Default.Refresh, null) },
                                onClick = { vm.refresh(); menu = false })
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )

        if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (!s.loading && s.photos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("記憶卡中沒有照片") }
            return@Column
        }

        if (selecting) {
            Text(
                "提示：長按後直接滑動可連續選取；選好頭尾後按 ⇕ 可選取中間全部",
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        PhotoGrid(vm, s, model, selecting, onOpen)
    }

    if (confirmDelete) ConfirmDeleteDialog(
        s.selected.size,
        onConfirm = { vm.delete(s.selected) },
        onDismiss = { confirmDelete = false })
}

@Composable
private fun PhotoGrid(vm: PhotoViewModel, s: UiState, model: GridModel, selecting: Boolean, onOpen: (Int) -> Unit) {
    val gridState = rememberLazyGridState()
    val haptic = LocalHapticFeedback.current
    val autoScroll = remember { mutableFloatStateOf(0f) }
    val dragPos = remember { mutableStateOf<Offset?>(null) }

    val unitAt: (Offset) -> Int? = { pos -> findUnit(gridState, model, pos) }
    val onTap: (Int) -> Unit = { i ->
        val c = model.units[i]
        when {
            selecting -> vm.toggleGroup(c.photos.map { it.handle })
            c is BurstCell -> vm.toggleExpanded(c.id)
            else -> onOpen(c.cover.handle)
        }
    }
    val onLongPress: (Int) -> Unit = { i ->
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        vm.dragStart(model.units, i)
    }
    val onDragTo: (Int) -> Unit = { i -> vm.dragTo(model.units, i) }

    // 拖曳到上下邊緣時自動捲動，並持續更新選取範圍
    val speed = autoScroll.floatValue
    LaunchedEffect(speed) {
        if (speed == 0f) return@LaunchedEffect
        while (isActive) {
            gridState.scrollBy(speed)
            dragPos.value?.let(unitAt)?.let(onDragTo)
            delay(16)
        }
    }

    val gap = if (s.columns >= 4) 2.dp else 3.dp
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(s.columns),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
        contentPadding = PaddingValues(bottom = 24.dp),
        modifier = Modifier.fillMaxSize().selectionGestures(unitAt, onTap, onLongPress, onDragTo, autoScroll, dragPos),
    ) {
        items(
            model.entries,
            key = { it.key },
            span = { if (it is CellEntry) GridItemSpan(1) else GridItemSpan(maxLineSpan) },
            contentType = { it::class.simpleName },
        ) { e ->
            when (e) {
                is HeaderEntry -> DayHeader(
                    e.day, e.photos.size,
                    allSelected = s.selected.containsAll(e.photos.map { it.handle }),
                    onToggle = { vm.toggleGroup(e.photos.map { it.handle }) })
                is BurstHeaderEntry -> BurstHeader(
                    e.burst, selecting,
                    allSelected = s.selected.containsAll(e.burst.photos.map { it.handle }),
                    onToggle = { vm.toggleGroup(e.burst.photos.map { it.handle }) },
                    onCollapse = { vm.toggleExpanded(e.burst.id) })
                is BurstEndEntry -> Spacer(Modifier.height(6.dp))
                is CellEntry -> {
                    val hs = e.cell.photos
                    val n = hs.count { it.handle in s.selected }
                    val state = when { n == 0 -> 0; n == hs.size -> 2; else -> 1 }
                    Thumb(vm, e.cell, state, selecting)
                }
            }
        }
    }
}

private fun findUnit(state: LazyGridState, model: GridModel, pos: Offset): Int? {
    val x = pos.x.toInt(); val y = pos.y.toInt()
    val hit = state.layoutInfo.visibleItemsInfo.firstOrNull {
        x >= it.offset.x && x < it.offset.x + it.size.width &&
            y >= it.offset.y && y < it.offset.y + it.size.height
    } ?: return null
    return model.unitOfKey[hit.key as? String]
}

/**
 * 整個網格共用一個手勢偵測：
 *  - 輕點：開啟 / 勾選 / 展開連拍
 *  - 長按：開始選取；不放開直接滑動 → 連續選取（拖到上下邊緣會自動捲動）
 *  - 一般滑動：交給網格捲動
 */
private fun Modifier.selectionGestures(
    unitAt: (Offset) -> Int?,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    onDragTo: (Int) -> Unit,
    autoScroll: MutableFloatState,
    dragPos: MutableState<Offset?>,
): Modifier = composed {
    val unitAtS by rememberUpdatedState(unitAt)
    val onTapS by rememberUpdatedState(onTap)
    val onLongS by rememberUpdatedState(onLongPress)
    val onDragS by rememberUpdatedState(onDragTo)
    pointerInput(Unit) {
        val edge = 72.dp.toPx()
        val maxSpeed = 28.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = unitAtS(down.position)
            var tapped = false
            // 在長按時間內：放開 = 點擊；移動超過門檻或被子元件吃掉 = 取消（交給捲動 / 按鈕）
            val finished = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (c.isConsumed) break
                    if (c.changedToUp()) { tapped = true; break }
                    if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }
            }
            if (finished != null) {
                if (tapped && start != null) onTapS(start)
                return@awaitEachGesture
            }
            if (start == null) return@awaitEachGesture

            // 長按成立 → 拖曳連選。在 Initial 階段吃掉事件，網格就不會同時捲動
            onLongS(start)
            dragPos.value = down.position
            var last = start
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                c.consume()
                if (!c.pressed) break
                dragPos.value = c.position
                unitAtS(c.position)?.let { if (it != last) { last = it; onDragS(it) } }
                val y = c.position.y
                autoScroll.floatValue = when {
                    y < edge -> -maxSpeed * ((edge - y) / edge).coerceIn(0f, 1f)
                    y > size.height - edge -> maxSpeed * ((y - (size.height - edge)) / edge).coerceIn(0f, 1f)
                    else -> 0f
                }
            }
            autoScroll.floatValue = 0f
            dragPos.value = null
        }
    }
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
private fun DayHeader(day: String, count: Int, allSelected: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(day, style = MaterialTheme.typography.titleSmall)
        Text("  $count", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        // 一鍵選取 / 取消這一天全部照片（不在多選模式時按下也會直接進入多選）
        IconButton(onClick = onToggle) {
            Icon(
                if (allSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                "選取這天",
                tint = if (allSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BurstHeader(b: BurstCell, selecting: Boolean, allSelected: Boolean, onToggle: () -> Unit, onCollapse: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.BurstMode, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text("  連拍 ${b.shots} 張", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.weight(1f))
        if (selecting) TextButton(onClick = onToggle) { Text(if (allSelected) "取消整組" else "選取整組") }
        TextButton(onClick = onCollapse) { Text("收合") }
    }
}

/** selState：0 未選、1 部分選（連拍組）、2 全選 */
@Composable
private fun Thumb(vm: PhotoViewModel, cell: Cell, selState: Int, selecting: Boolean) {
    val p = cell.cover
    val bmp by produceState<ImageBitmap?>(vm.cachedThumb(p.handle)?.asImageBitmap(), p.handle) {
        if (value == null) value = vm.thumb(p)?.asImageBitmap()
    }
    val isBurst = cell is BurstCell
    Box(
        Modifier.aspectRatio(1f).background(Color(0xFF26262B))
            .then(if (isBurst) Modifier.border(2.dp, Color(0x883DDC84)) else Modifier)
    ) {
        bmp?.let { Image(it, p.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (cell is BurstCell) {
            Row(
                Modifier.align(Alignment.TopStart).padding(4.dp)
                    .background(Color(0xAA000000), MaterialTheme.shapes.extraSmall)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.BurstMode, null, Modifier.size(14.dp), tint = Color.White)
                Text(" ${cell.shots}", color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        p.kind.label?.let { Badge(it, Modifier.align(Alignment.BottomStart).padding(4.dp)) }
        if (selecting) {
            if (selState == 2) Box(Modifier.fillMaxSize().background(Color(0x553DDC84)))
            Icon(
                when (selState) {
                    2 -> Icons.Default.CheckCircle
                    1 -> Icons.Default.RemoveCircle
                    else -> Icons.Default.RadioButtonUnchecked
                },
                null,
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(Color(0x66000000), CircleShape),
                tint = if (selState > 0) MaterialTheme.colorScheme.primary else Color.White
            )
        }
    }
}
