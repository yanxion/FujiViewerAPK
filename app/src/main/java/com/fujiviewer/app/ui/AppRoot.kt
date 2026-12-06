package com.fujiviewer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fujiviewer.app.Conn
import com.fujiviewer.app.PhotoViewModel

@Composable
fun AppRoot(vm: PhotoViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }   // 正在全螢幕看的照片 handle
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(s.message) {
        s.message?.let { snackbar.showSnackbar(it); vm.consumeMessage() }
    }
    LaunchedEffect(s.conn) { if (s.conn !is Conn.Connected) viewing = null }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Box(Modifier.fillMaxSize()) {
            if (s.conn is Conn.Connected) {
                GridScreen(vm, s, pad, onOpen = { viewing = it })
                val start = viewing
                if (start != null && s.photos.isNotEmpty()) {
                    BackHandler { viewing = null }
                    ViewerScreen(vm, s.photos, start, onClose = { viewing = null })
                }
            } else {
                ConnectScreen(s.conn, Modifier.padding(pad), onConnect = vm::connect)
            }
        }
    }

    s.progress?.let { ProgressDialog(it) }
}

@Composable
private fun ConnectScreen(conn: Conn, modifier: Modifier, onConnect: () -> Unit) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.CameraAlt, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(20.dp))
        Text("富士快看", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        val status = when (conn) {
            Conn.NoDevice -> "尚未偵測到相機"
            Conn.WaitingPermission -> "請在彈出視窗中允許存取相機"
            Conn.Connecting -> "連線中…"
            is Conn.Failed -> conn.reason
            is Conn.Connected -> ""
        }
        Text(status, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        if (conn == Conn.Connecting) CircularProgressIndicator()
        else Button(onClick = onConnect) {
            Icon(Icons.Default.Usb, null); Spacer(Modifier.width(8.dp)); Text("連接相機")
        }
        Spacer(Modifier.height(36.dp))
        Text(
            "使用方式\n1. 相機選單：設定 ▸ 連接設定 ▸ 連接模式 ▸「USB讀卡器」\n" +
                "2. 用 Type-C 線連接手機與相機，開啟相機電源\n3. 出現詢問時選擇「富士快看」並允許",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProgressDialog(text: String) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(32.dp))
                Spacer(Modifier.width(20.dp))
                Text(text)
            }
        }
    }
}

@Composable
fun ConfirmDeleteDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("刪除 $count 個檔案？") },
        text = { Text("會直接從相機記憶卡刪除，無法復原。") },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) { Text("刪除", color = Color(0xFFFF6B6B)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 放在圖片角落的小標籤 */
@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.background(Color(0xAA000000), MaterialTheme.shapes.extraSmall).padding(horizontal = 4.dp, vertical = 1.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
    )
}
