package com.fujiviewer.app

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface Conn {
    data object NoDevice : Conn
    data object WaitingPermission : Conn
    data object Connecting : Conn
    data class Connected(val name: String) : Conn
    data class Failed(val reason: String) : Conn
}

data class UiState(
    val conn: Conn = Conn.NoDevice,
    val photos: List<Photo> = emptyList(),
    val loading: Boolean = false,
    val columns: Int = 3,
    val selected: Set<Int> = emptySet(),
    val selectMode: Boolean = false,
    val burstMode: Boolean = true,     // 連拍堆疊
    val expanded: Set<Int> = emptySet(),  // 已展開的連拍組 id
    val progress: String? = null,      // 批次作業進度
    val message: String? = null,       // Snackbar 訊息
)

class PhotoViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.fujiviewer.app.USB_PERMISSION"
    }

    val repo = CameraRepository(app)
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        UiState(columns = prefs.getInt("columns", 3), burstMode = prefs.getBoolean("burst", true))
    )
    val state: StateFlow<UiState> = _state

    // ---------- 連線 ----------

    fun connect() {
        val s = _state.value.conn
        if (s is Conn.Connected || s is Conn.Connecting) return
        val d = repo.findCamera() ?: run { _state.update { it.copy(conn = Conn.NoDevice) }; return }
        if (repo.hasPermission(d)) open(d) else requestPermission(d)
    }

    private fun requestPermission(d: UsbDevice) {
        val ctx = getApplication<Application>()
        val pi = PendingIntent.getBroadcast(
            ctx, 0, Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        _state.update { it.copy(conn = Conn.WaitingPermission) }
        repo.usbManager().requestPermission(d, pi)
    }

    fun onPermissionResult(granted: Boolean) {
        val d = repo.findCamera()
        if (granted && d != null) open(d)
        else _state.update { it.copy(conn = Conn.Failed("未取得 USB 權限，請再按一次「連接相機」並允許")) }
    }

    private fun open(d: UsbDevice) {
        _state.update { it.copy(conn = Conn.Connecting) }
        viewModelScope.launch {
            if (repo.open(d)) {
                _state.update { it.copy(conn = Conn.Connected(repo.cameraName())) }
                refresh()
            } else {
                _state.update { it.copy(conn = Conn.Failed("無法開啟相機。請確認相機的連接模式是「USB讀卡器」，且沒有其他 App 正在使用它")) }
            }
        }
    }

    fun onDetached() {
        viewModelScope.launch { repo.close() }
        _state.update { UiState(columns = it.columns, burstMode = it.burstMode, conn = Conn.NoDevice) }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            runCatching { repo.listPhotos() }
                .onSuccess { list -> _state.update { it.copy(photos = list, loading = false, selected = emptySet(), selectMode = false) } }
                .onFailure { e -> _state.update { it.copy(loading = false, message = "讀取失敗：${e.message}") } }
        }
    }

    // ---------- 圖片 ----------

    fun cachedThumb(h: Int): Bitmap? = repo.cachedThumb(h)
    suspend fun thumb(p: Photo): Bitmap? = repo.thumbnail(p)
    fun cachedPreview(h: Int): Bitmap? = repo.cachedPreview(h)
    suspend fun preview(p: Photo): Bitmap? = repo.preview(p)

    // ---------- 版面 / 選取 ----------

    fun setColumns(n: Int) {
        prefs.edit().putInt("columns", n).apply()
        _state.update { it.copy(columns = n) }
    }

    fun enterSelectMode() = _state.update { it.copy(selectMode = true) }

    fun toggleSelect(h: Int) = _state.update {
        it.copy(selectMode = true, selected = if (h in it.selected) it.selected - h else it.selected + h)
    }

    fun selectAll() = _state.update {
        val all = it.photos.map(Photo::handle).toSet()
        it.copy(selected = if (it.selected.size == all.size) emptySet() else all)
    }

    fun toggleGroup(handles: List<Int>) = _state.update {
        val allIn = it.selected.containsAll(handles)
        it.copy(selectMode = true, selected = if (allIn) it.selected - handles.toSet() else it.selected + handles)
    }

    // ---------- 連拍堆疊 ----------

    fun setBurstMode(on: Boolean) {
        prefs.edit().putBoolean("burst", on).apply()
        _state.update { it.copy(burstMode = on, expanded = emptySet()) }
    }

    fun toggleExpanded(id: Int) = _state.update {
        it.copy(expanded = if (id in it.expanded) it.expanded - id else it.expanded + id)
    }

    // ---------- 拖曳連選 ----------
    // 長按的那格為起點；起點原本沒選 → 拖過的都「加選」，原本已選 → 拖過的都「取消」

    private var dragBase: Set<Int> = emptySet()
    private var dragAdd = true
    private var dragAnchor = -1

    fun dragStart(units: List<Cell>, i: Int) {
        val s = _state.value.selected
        dragBase = s
        dragAdd = !s.containsAll(units[i].photos.map(Photo::handle))
        dragAnchor = i
        dragTo(units, i)
    }

    fun dragTo(units: List<Cell>, i: Int) {
        if (dragAnchor !in units.indices || i !in units.indices) return
        val range = units.subList(minOf(dragAnchor, i), maxOf(dragAnchor, i) + 1)
            .flatMap { c -> c.photos.map(Photo::handle) }.toSet()
        val sel = if (dragAdd) dragBase + range else dragBase - range
        _state.update { it.copy(selectMode = true, selected = sel) }
    }

    /** 區間選取：把畫面上第一個與最後一個已選項目之間全部選起來 */
    fun fillRange(units: List<Cell>) = _state.update { s ->
        val idx = units.indices.filter { i -> units[i].photos.any { it.handle in s.selected } }
        if (idx.size < 2) return@update s
        val add = units.subList(idx.first(), idx.last() + 1).flatMap { c -> c.photos.map(Photo::handle) }
        s.copy(selected = s.selected + add)
    }

    fun clearSelection() = _state.update { it.copy(selected = emptySet(), selectMode = false) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    // ---------- 下載 / 刪除 ----------

    fun download(handles: Collection<Int>) {
        val targets = _state.value.photos.filter { it.handle in handles }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            var ok = 0
            val failed = ArrayList<String>()
            targets.forEachIndexed { i, p ->
                _state.update { it.copy(progress = "下載中 ${i + 1}/${targets.size}\n${p.name}") }
                runCatching { repo.download(p) }.onSuccess { ok++ }.onFailure { failed += p.name }
            }
            val msg = buildString {
                append("已下載 $ok 個檔案到 Pictures/${CameraRepository.ALBUM}")
                if (failed.isNotEmpty()) append("，${failed.size} 個失敗")
            }
            _state.update { it.copy(progress = null, selected = emptySet(), selectMode = false, message = msg) }
        }
    }

    fun delete(handles: Collection<Int>) {
        val targets = _state.value.photos.filter { it.handle in handles }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val deleted = HashSet<Int>()
            targets.forEachIndexed { i, p ->
                _state.update { it.copy(progress = "刪除中 ${i + 1}/${targets.size}\n${p.name}") }
                if (runCatching { repo.delete(p) }.getOrDefault(false)) deleted += p.handle
            }
            val fail = targets.size - deleted.size
            val msg = if (fail == 0) "已刪除 ${deleted.size} 個檔案"
            else "已刪除 ${deleted.size} 個，$fail 個失敗（可能是受保護的照片，或相機不允許刪除）"
            _state.update { s ->
                s.copy(
                    photos = s.photos.filterNot { it.handle in deleted },
                    selected = emptySet(), selectMode = false, progress = null, message = msg
                )
            }
        }
    }

    override fun onCleared() {
        // viewModelScope 此時已取消，改用獨立 scope 關閉連線
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { repo.close() }
    }
}
