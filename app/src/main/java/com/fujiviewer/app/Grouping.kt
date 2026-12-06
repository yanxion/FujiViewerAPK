package com.fujiviewer.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** 網格中的一個「選取單位」：單張照片，或一整組連拍 */
sealed interface Cell {
    val key: String
    val photos: List<Photo>
    val cover: Photo get() = photos.first()
}

data class SingleCell(val photo: Photo) : Cell {
    override val key get() = "p${photo.handle}"
    override val photos get() = listOf(photo)
}

data class BurstCell(override val photos: List<Photo>) : Cell {
    val id: Int get() = photos.first().handle
    override val key get() = "b$id"
    /** 張數（RAW+JPEG 算同一張） */
    val shots: Int get() = photos.map { baseName(it.name) }.distinct().size
}

private fun baseName(n: String) = n.substringBeforeLast('.').uppercase()

/**
 * 連拍偵測：依時間排序後，相鄰照片間隔 ≤ maxGapMs 的連成一串，
 * 一串中至少 minShots 張不同的照片才摺疊成一組（避免把 RAW+JPEG 配對或兩張快拍當成連拍）。
 */
fun detectBursts(photos: List<Photo>, enabled: Boolean, maxGapMs: Long = 1500, minShots: Int = 3): List<Cell> {
    if (!enabled) return photos.map(::SingleCell)
    val out = ArrayList<Cell>(photos.size)
    var run = ArrayList<Photo>()
    fun flush() {
        if (run.isEmpty()) return
        if (run.map { baseName(it.name) }.distinct().size >= minShots) out += BurstCell(run)
        else run.forEach { out += SingleCell(it) }
        run = ArrayList()
    }
    for (p in photos) {
        if (p.kind == Kind.VIDEO) { flush(); out += SingleCell(p); continue }
        val prev = run.lastOrNull()
        if (prev != null && abs(prev.date - p.date) > maxGapMs) flush()
        run += p
    }
    flush()
    return out
}

// ---------- 網格排版 ----------

sealed interface Entry { val key: String }
data class HeaderEntry(val day: String, val photos: List<Photo>) : Entry { override val key get() = "h_$day" }
data class BurstHeaderEntry(val burst: BurstCell) : Entry { override val key get() = "bh_${burst.id}" }
data class BurstEndEntry(val id: Int) : Entry { override val key get() = "be_$id" }
data class CellEntry(val cell: Cell, val unit: Int) : Entry { override val key get() = cell.key }

class GridModel(
    val entries: List<Entry>,
    /** 依畫面順序排列的選取單位，用於拖曳連選與區間選取 */
    val units: List<Cell>,
    val unitOfKey: Map<String, Int>,
)

fun buildGrid(cells: List<Cell>, expanded: Set<Int>): GridModel {
    val fmt = SimpleDateFormat("yyyy/MM/dd (E)", Locale.TAIWAN)
    val entries = ArrayList<Entry>()
    val units = ArrayList<Cell>()
    val keyMap = HashMap<String, Int>()
    fun addCell(c: Cell) {
        keyMap[c.key] = units.size
        entries += CellEntry(c, units.size)
        units += c
    }
    for ((day, dayCells) in cells.groupBy { fmt.format(Date(it.cover.date)) }) {
        entries += HeaderEntry(day, dayCells.flatMap { it.photos })
        for (c in dayCells) {
            if (c is BurstCell && c.id in expanded) {
                entries += BurstHeaderEntry(c)
                c.photos.forEach { addCell(SingleCell(it)) }
                entries += BurstEndEntry(c.id)
            } else addCell(c)
        }
    }
    return GridModel(entries, units, keyMap)
}
