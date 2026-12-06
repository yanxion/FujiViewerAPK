package com.fujiviewer.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

enum class Kind(val label: String?) { JPEG(null), HEIF("HEIF"), RAW("RAW"), VIDEO("影片") }

data class Photo(
    val handle: Int,
    val name: String,
    val date: Long,      // epoch millis
    val size: Long,      // bytes
    val kind: Kind,
)

/**
 * 透過 Android 內建的 MTP/PTP API 跟相機溝通。
 * MtpDevice 不是 thread-safe，所以所有 USB 操作都排在同一條執行緒上。
 */
class CameraRepository(private val context: Context) {

    companion object {
        const val FUJI_VENDOR_ID = 0x04CB
        const val ALBUM = "FujiViewer"
        private const val EXIF_PROBE = 70_000L
    }

    private val usb = context.getSystemService(UsbManager::class.java)
    private val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var mtp: MtpDevice? = null
    var connectedDevice: UsbDevice? = null
        private set

    private val thumbCache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val previewCache = LruCache<Int, Bitmap>(4)
    private val rotationCache = ConcurrentHashMap<Int, Int>()
    private val rafJpegCache = ConcurrentHashMap<Int, Pair<Long, Long>>()

    // ---------- 連線 ----------

    fun findCamera(): UsbDevice? {
        val all = usb.deviceList.values
        return all.firstOrNull { it.vendorId == FUJI_VENDOR_ID }
            ?: all.firstOrNull { d ->
                (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
            }
    }

    fun hasPermission(d: UsbDevice) = usb.hasPermission(d)
    fun usbManager(): UsbManager = usb

    suspend fun open(d: UsbDevice): Boolean = withContext(io) {
        closeInternal()
        val conn = usb.openDevice(d) ?: return@withContext false
        val dev = MtpDevice(d)
        if (!dev.open(conn)) {
            conn.close(); return@withContext false
        }
        mtp = dev
        connectedDevice = d
        true
    }

    fun cameraName(): String =
        mtp?.deviceInfo?.let { "${it.manufacturer} ${it.model}".trim() } ?: "相機"

    suspend fun close() = withContext(io) { closeInternal() }

    private fun closeInternal() {
        runCatching { mtp?.close() }
        mtp = null
        connectedDevice = null
        thumbCache.evictAll(); previewCache.evictAll()
        rotationCache.clear(); rafJpegCache.clear()
    }

    private fun dev(): MtpDevice = mtp ?: throw IllegalStateException("相機未連線")

    // ---------- 列出照片 ----------

    suspend fun listPhotos(): List<Photo> = withContext(io) {
        val d = dev()
        val out = ArrayList<Photo>()
        for (sid in d.storageIds ?: IntArray(0)) {
            // 0 = 全部物件；有些機型不支援，就改用遞迴走資料夾
            var handles = d.getObjectHandles(sid, 0, 0)
            if (handles == null || handles.isEmpty()) handles = walk(d, sid, -1).toIntArray()
            for (h in handles) {
                val info = d.getObjectInfo(h) ?: continue
                if (info.format == MtpConstants.FORMAT_ASSOCIATION) continue
                val kind = kindOf(info.name) ?: continue
                val date = info.dateModified.takeIf { it > 0 } ?: info.dateCreated
                out += Photo(h, info.name, date, info.compressedSize.toLong() and 0xFFFFFFFFL, kind)
            }
        }
        out.sortedWith(compareByDescending<Photo> { it.date }.thenByDescending { it.name })
    }

    private fun walk(d: MtpDevice, sid: Int, parent: Int): List<Int> {
        val res = ArrayList<Int>()
        for (h in d.getObjectHandles(sid, 0, parent) ?: IntArray(0)) {
            val info = d.getObjectInfo(h) ?: continue
            if (info.format == MtpConstants.FORMAT_ASSOCIATION) res += walk(d, sid, h) else res += h
        }
        return res
    }

    private fun kindOf(name: String): Kind? = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> Kind.JPEG
        "hif", "heif", "heic" -> Kind.HEIF
        "raf" -> Kind.RAW
        "mov", "mp4" -> Kind.VIDEO
        else -> null
    }

    // ---------- 縮圖 ----------

    fun cachedThumb(h: Int): Bitmap? = thumbCache.get(h)

    suspend fun thumbnail(p: Photo): Bitmap? {
        thumbCache.get(p.handle)?.let { return it }
        return withContext(io) {
            ensureActive()
            val d = mtp ?: return@withContext null
            val bytes = d.getThumbnail(p.handle) ?: return@withContext null
            var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
            val rot = rotationOf(d, p)
            if (rot != 0) bmp = rotate(bmp, rot)
            thumbCache.put(p.handle, bmp)
            bmp
        }
    }

    /** 縮圖本身不帶方向資訊，所以讀原檔開頭的 EXIF 取得旋轉角度 */
    private fun rotationOf(d: MtpDevice, p: Photo): Int = rotationCache.getOrPut(p.handle) {
        runCatching {
            when (p.kind) {
                Kind.JPEG -> partial(d, p.handle, 0, minOf(EXIF_PROBE, p.size))?.let(Exif::rotationDegrees) ?: 0
                Kind.RAW -> rafJpeg(d, p)?.let { (off, len) ->
                    partial(d, p.handle, off, minOf(EXIF_PROBE, len))?.let(Exif::rotationDegrees)
                } ?: 0
                else -> 0
            }
        }.getOrDefault(0)
    }

    private fun partial(d: MtpDevice, h: Int, offset: Long, size: Long): ByteArray? {
        if (size <= 0) return null
        val buf = ByteArray(size.toInt())
        val n = d.getPartialObject(h, offset, size, buf)
        return if (n <= 0) null else if (n < size) buf.copyOf(n.toInt()) else buf
    }

    /** RAF 檔頭第 84、88 bytes 記錄內嵌全尺寸 JPEG 的位置與長度（big-endian） */
    private fun rafJpeg(d: MtpDevice, p: Photo): Pair<Long, Long>? {
        rafJpegCache[p.handle]?.let { return it }
        val head = partial(d, p.handle, 0, 100) ?: return null
        if (String(head, 0, 8, Charsets.US_ASCII) != "FUJIFILM") return null
        fun be32(i: Int) = ((head[i].toLong() and 0xFF) shl 24) or ((head[i + 1].toLong() and 0xFF) shl 16) or
            ((head[i + 2].toLong() and 0xFF) shl 8) or (head[i + 3].toLong() and 0xFF)
        val r = be32(84) to be32(88)
        if (r.second <= 0) return null
        rafJpegCache[p.handle] = r
        return r
    }

    // ---------- 大圖預覽 ----------

    fun cachedPreview(h: Int): Bitmap? = previewCache.get(h)

    suspend fun preview(p: Photo, maxDim: Int = 2560): Bitmap? {
        previewCache.get(p.handle)?.let { return it }
        return withContext(io) {
            ensureActive()
            val d = mtp ?: return@withContext null
            val bmp = runCatching {
                when (p.kind) {
                    Kind.JPEG -> d.getObject(p.handle, p.size.toInt())?.let { decode(it, maxDim) }
                    Kind.RAW -> {
                        val loc = rafJpeg(d, p)
                        val jpg = loc?.let { (off, len) -> partial(d, p.handle, off, len) }
                        jpg?.let { decode(it, maxDim) }
                    }
                    Kind.HEIF -> {
                        val f = File(context.cacheDir, "preview.hif")
                        if (d.importFile(p.handle, f.path)) decode(f.readBytes(), maxDim).also { f.delete() } else null
                    }
                    Kind.VIDEO -> null
                }
            }.getOrNull()
            bmp?.also { previewCache.put(p.handle, it) }
        }
    }

    /** ImageDecoder 會自動套用 EXIF 方向，並依最大邊長縮小 */
    private fun decode(bytes: ByteArray, maxDim: Int): Bitmap {
        val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            var sample = 1
            while (longest / (sample * 2) >= maxDim) sample *= 2
            decoder.setTargetSampleSize(sample)
        }
    }

    private fun rotate(b: Bitmap, deg: Int): Bitmap =
        Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)

    // ---------- 下載 / 刪除 ----------

    /** 存到手機：照片 → Pictures/FujiViewer，影片 → Movies/FujiViewer */
    suspend fun download(p: Photo): Uri = withContext(io) {
        val d = dev()
        val ext = p.name.substringAfterLast('.').lowercase()
        val (collection, dir, mime) = when (p.kind) {
            Kind.JPEG -> Triple(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "image/jpeg")
            Kind.HEIF -> Triple(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "image/heif")
            Kind.RAW -> Triple(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "image/x-fuji-raf")
            Kind.VIDEO -> Triple(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies",
                if (ext == "mp4") "video/mp4" else "video/quicktime"
            )
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, p.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$ALBUM")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (p.date > 0) put(MediaStore.MediaColumns.DATE_TAKEN, p.date)
        }
        val uri = resolver.insert(collection, values) ?: throw IllegalStateException("無法建立檔案")
        val ok = runCatching {
            resolver.openFileDescriptor(uri, "w")!!.use { pfd -> d.importFile(p.handle, pfd) }
        }.getOrDefault(false)
        if (!ok) {
            resolver.delete(uri, null, null)
            throw IllegalStateException("傳輸失敗：${p.name}")
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        uri
    }

    suspend fun delete(p: Photo): Boolean = withContext(io) {
        val ok = dev().deleteObject(p.handle)
        if (ok) {
            thumbCache.remove(p.handle); previewCache.remove(p.handle)
        }
        ok
    }
}

/** 極簡 EXIF 解析：只抓 Orientation (0x0112) */
object Exif {
    fun rotationDegrees(b: ByteArray): Int {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return 0
        var p = 2
        while (p + 4 <= b.size) {
            if (b[p] != 0xFF.toByte()) return 0
            val marker = b[p + 1].toInt() and 0xFF
            val len = ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
            if (marker == 0xDA || marker == 0xD9) return 0
            if (marker == 0xE1 && p + 10 <= b.size &&
                String(b, p + 4, 4, Charsets.US_ASCII) == "Exif"
            ) return tiff(b, p + 10, minOf(b.size, p + 2 + len))
            p += 2 + len
        }
        return 0
    }

    private fun tiff(b: ByteArray, t: Int, end: Int): Int {
        if (t + 8 > end) return 0
        val le = b[t] == 'I'.code.toByte()
        fun u16(i: Int) = if (le) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        else ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        fun u32(i: Int) = if (le) u16(i) or (u16(i + 2) shl 16) else (u16(i) shl 16) or u16(i + 2)
        val ifd = t + u32(t + 4)
        if (ifd < t || ifd + 2 > end) return 0
        val count = u16(ifd)
        for (i in 0 until count) {
            val e = ifd + 2 + i * 12
            if (e + 12 > end) return 0
            if (u16(e) == 0x0112) return when (u16(e + 8)) { 3 -> 180; 6 -> 90; 8 -> 270; else -> 0 }
        }
        return 0
    }
}
