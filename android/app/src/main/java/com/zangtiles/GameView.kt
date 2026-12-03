package com.zangtiles

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * Draws the game. Two looks:
 *  - Map mode: the dungeon as Crawl tiles around the player (pinch to zoom),
 *    the message line on top and a small status line.
 *  - Text mode: menus, inventory, character screens etc. as text, scaled
 *    to fit, where tapping a "a)" style line picks it.
 */
class GameView(context: Context) : View(context) {

    // ---- frame data from the game ----
    private val frame = ByteArray(Game.W * Game.H * 4)
    private val ctx = IntArray(Game.CTX_SIZE)
    private var version = -1

    private fun a(x: Int, y: Int) = frame[(y * Game.W + x) * 4].toInt() and 0xFF
    private fun c(x: Int, y: Int) = frame[(y * Game.W + x) * 4 + 1].toInt() and 0xFF
    private fun ta(x: Int, y: Int) = frame[(y * Game.W + x) * 4 + 2].toInt() and 0xFF
    private fun tc(x: Int, y: Int) = frame[(y * Game.W + x) * 4 + 3].toInt() and 0xFF
    private fun isTile(x: Int, y: Int) = (a(x, y) and 0x80) != 0 && (c(x, y) and 0x80) != 0

    private fun rowText(y: Int, x0: Int = 0, x1: Int = Game.W): String {
        val sb = StringBuilder()
        for (x in x0 until x1) sb.append(if (isTile(x, y)) ' ' else (c(x, y).toChar().takeIf { it >= ' ' } ?: ' '))
        return sb.toString()
    }

    /** What the bottom bar needs to know. */
    data class State(
        val mapMode: Boolean = false,
        val command: Boolean = false,
        val more: Boolean = false,
        val yesNo: Boolean = false,
        val direction: Boolean = false,
        val under: Int = 0,
        val objectHere: Boolean = false,
        val doors: Int = 0,
        val shop: Boolean = false,
        val prompt: Boolean = false,
    )

    var state = State()
        private set
    var onStateChanged: (() -> Unit)? = null
    var inventoryMode = false

    // ---- drawing resources ----
    private val tiles: Bitmap = context.assets.open("tiles.png").use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false })!!
    }
    private val tilePaint = Paint().apply { isFilterBitmap = false }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val boxPaint = Paint()
    private val src = Rect()
    private val dst = RectF()
    private val density = resources.displayMetrics.density

    // Angband's 16 text colours
    private val colors = intArrayOf(
        Color.rgb(0, 0, 0), Color.rgb(255, 255, 255), Color.rgb(128, 128, 128), Color.rgb(255, 128, 0),
        Color.rgb(200, 30, 30), Color.rgb(0, 160, 70), Color.rgb(60, 90, 255), Color.rgb(140, 80, 20),
        Color.rgb(90, 90, 90), Color.rgb(200, 200, 200), Color.rgb(230, 60, 230), Color.rgb(255, 255, 0),
        Color.rgb(255, 80, 80), Color.rgb(60, 255, 60), Color.rgb(60, 220, 255), Color.rgb(200, 150, 90),
    )

    // ---- map camera ----
    private var tileSize = 0f
    private var showSidebar = false

    // Layout of the last drawn frame, for turning taps into cells
    private var mapOriginX = 0f
    private var mapOriginY = 0f
    private var textCell = 0f
    private var textOriginX = 0f
    private var textOriginY = 0f
    private var textX0 = 0
    private var textY0 = 0
    private var textRowH = 0f
    private var topBarH = 0f
    private var statusRect = RectF()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /** Called from the game thread when a new frame is ready. */
    fun frameReady() {
        post {
            val v = Game.nativeFrame(frame, ctx)
            if (v != version) {
                version = v
                updateState()
                invalidate()
            }
        }
    }

    private fun mapRegionHasText(): Boolean {
        for (y in 1 until Game.H - 1) for (x in 13 until Game.W) {
            if (!isTile(x, y) && c(x, y) > ' '.code) return true
        }
        return false
    }

    private fun mapRegionHasTiles(): Boolean {
        for (y in 1 until Game.H - 1) for (x in 13 until Game.W) if (isTile(x, y)) return true
        return false
    }

    private fun updateState() {
        val top = rowText(0)
        val mapMode = ctx[Game.CTX_PX] >= 0 && mapRegionHasTiles() && !mapRegionHasText()
        if (mapMode) inventoryMode = false
        val s = State(
            mapMode = mapMode,
            command = ctx[Game.CTX_CMD] == 1,
            more = top.contains("-more-"),
            yesNo = top.contains("[y/n"), // also "Pick up X? [y/n/k]"
            direction = top.contains("Direction"),
            under = ctx[Game.CTX_UNDER],
            objectHere = ctx[Game.CTX_OBJECT] == 1,
            doors = ctx[Game.CTX_DOORS],
            shop = !mapMode && (0 until Game.H).any { rowText(it).contains("Gold Remaining") },
            prompt = top.isNotBlank(),
        )
        if (s != state) {
            state = s
            onStateChanged?.invoke()
        }
    }

    // ------------------------------------------------------------------
    // Drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (version < 0) {
            textPaint.color = Color.GRAY
            textPaint.textSize = 18 * density
            canvas.drawText("Starting…", 20 * density, 60 * density, textPaint)
            return
        }
        reflowLines = null
        if (state.mapMode) drawMap(canvas)
        else if (!drawReflow(canvas)) drawText(canvas)
    }

    private fun drawTile(canvas: Canvas, a: Int, c: Int, left: Float, top: Float, size: Float) {
        val col = c and 0x7F
        val row = a and 0x7F
        src.set(col * 32, row * 32, col * 32 + 32, row * 32 + 32)
        dst.set(left, top, left + size, top + size)
        canvas.drawBitmap(tiles, src, dst, tilePaint)
    }

    private fun drawMap(canvas: Canvas) {
        if (tileSize <= 0f) tileSize = width / 11f
        topBarH = 0f

        // Message line on top (wrapped)
        val msg = rowText(0).trimEnd()
        textPaint.textSize = 15 * density
        val lines = wrap(msg, (width / textPaint.measureText("M")).toInt().coerceAtLeast(10))
        val lineH = textPaint.textSize * 1.25f
        topBarH = max(lineH * lines.size, lineH) + 6 * density

        // Map, centred on the player
        val px = ctx[Game.CTX_PX]
        val py = ctx[Game.CTX_PY]
        val areaTop = topBarH
        val areaH = height - areaTop
        mapOriginX = width / 2f - (px + 0.5f) * tileSize
        mapOriginY = areaTop + areaH / 2f - (py + 0.5f) * tileSize

        canvas.save()
        canvas.clipRect(0f, areaTop, width.toFloat(), height.toFloat())
        for (y in 1 until Game.H - 1) {
            val top = mapOriginY + y * tileSize
            if (top > height || top + tileSize < areaTop) continue
            for (x in 13 until Game.W) {
                val left = mapOriginX + x * tileSize
                if (left > width || left + tileSize < 0) continue
                if (!isTile(x, y)) continue
                val ta = ta(x, y)
                val tc = tc(x, y)
                if ((ta and 0x80) != 0 && (tc and 0x80) != 0 && (ta != a(x, y) || tc != c(x, y))) {
                    drawTile(canvas, ta, tc, left, top, tileSize)
                }
                drawTile(canvas, a(x, y), c(x, y), left, top, tileSize)
            }
        }
        canvas.restore()

        // Top bar
        boxPaint.color = Color.argb(230, 10, 10, 14)
        canvas.drawRect(0f, 0f, width.toFloat(), topBarH, boxPaint)
        var ty = textPaint.textSize + 3 * density
        for (l in lines) {
            textPaint.color = if (l.contains("-more-")) Color.rgb(120, 220, 255) else Color.WHITE
            canvas.drawText(l, 6 * density, ty, textPaint)
            ty += lineH
        }

        drawStatus(canvas)
    }

    /** HP / depth line, tap it to show the full character sidebar. */
    private fun drawStatus(canvas: Canvas) {
        val hp = ctx[Game.CTX_HP]
        val mhp = ctx[Game.CTX_MHP]
        val depth = ctx[Game.CTX_DEPTH]
        val status = "HP $hp/$mhp   " + (if (depth > 0) "Depth ${depth * 50} ft (L$depth)" else "Surface") +
            "   " + rowText(Game.H - 1).trim().replace(Regex("\\s+"), " ")
        textPaint.textSize = 13 * density
        val y0 = topBarH
        val h = textPaint.textSize * 1.6f
        statusRect.set(0f, y0, width.toFloat(), y0 + h)
        boxPaint.color = Color.argb(170, 0, 0, 0)
        canvas.drawRect(statusRect, boxPaint)
        textPaint.color = when {
            mhp > 0 && hp * 4 < mhp -> Color.rgb(255, 80, 80)
            mhp > 0 && hp * 2 < mhp -> Color.rgb(255, 200, 60)
            else -> Color.rgb(120, 255, 120)
        }
        canvas.drawText(status, 6 * density, y0 + textPaint.textSize * 1.15f, textPaint)

        if (showSidebar) {
            textPaint.textSize = 13 * density
            val lh = textPaint.textSize * 1.2f
            val cw = textPaint.measureText("M")
            var y = y0 + h
            val rows = (1 until Game.H - 1).filter { rowText(it, 0, 13).isNotBlank() }
            boxPaint.color = Color.argb(200, 0, 0, 0)
            canvas.drawRect(0f, y, cw * 14, y + lh * rows.size + 4 * density, boxPaint)
            for (r in rows) {
                y += lh
                for (x in 0 until 13) {
                    val ch = c(x, r)
                    if (ch <= ' '.code || isTile(x, r)) continue
                    textPaint.color = colors[a(x, r) and 0x0F]
                    canvas.drawText(ch.toChar().toString(), 4 * density + x * cw, y, textPaint)
                }
            }
        }
    }

    private fun wrap(s: String, cols: Int): List<String> {
        if (s.isEmpty()) return listOf("")
        val out = mutableListOf<String>()
        var rest = s
        while (rest.length > cols) {
            var cut = rest.lastIndexOf(' ', cols)
            if (cut <= 0) cut = cols
            out += rest.substring(0, cut)
            rest = rest.substring(cut).trimStart()
        }
        out += rest
        return out
    }

    // ---- List reflow: single-column menus redrawn at a readable size ----

    private val prefs = context.getSharedPreferences("view", Context.MODE_PRIVATE)
    /** Character width for reflowed lists, in pixels. Pinch in a menu to change it. */
    private var reflowCw = prefs.getFloat("textCell", 9f) * density

    private class VLine(val top: Float, val bottom: Float, val row: Int)
    private var reflowLines: List<VLine>? = null

    private val labelAtStart = Regex("^\\s*([a-zA-Z0-9])\\) ")
    private val anyLabel = Regex("(?<=^|\\s)[a-zA-Z0-9]\\)(?=\\s)")

    /** One character with its colour. */
    private class Cell(val ch: Char, val color: Int)

    private fun rowCells(y: Int, from: Int): List<Cell> {
        val out = ArrayList<Cell>()
        for (x in from until Game.W) {
            val code = c(x, y)
            val ch = if (isTile(x, y) || code < ' '.code) ' ' else code.toChar()
            out += Cell(ch, colors[a(x, y) and 0x0F])
        }
        while (out.isNotEmpty() && out.last().ch == ' ') out.removeAt(out.size - 1)
        return out
    }

    /** Shortens every run of 2+ spaces inside [cells] by [by] (keeping at least 2). */
    private fun squeeze(cells: List<Cell>, by: Int): List<Cell> {
        if (by <= 0) return cells
        val out = ArrayList<Cell>()
        var i = 0
        while (i < cells.size) {
            if (cells[i].ch != ' ') { out += cells[i]; i++; continue }
            var j = i
            while (j < cells.size && cells[j].ch == ' ') j++
            val run = j - i
            val keep = if (run >= 2) max(2, run - by) else run
            repeat(keep) { out += cells[i] }
            i = j
        }
        return out
    }

    /** Index of the first run of 3+ spaces at or after [start], or -1. */
    private fun gapAt(cells: List<Cell>, start: Int): Int {
        var run = 0
        for (i in start until cells.size) {
            if (cells[i].ch == ' ') { run++; if (run >= 3) return i - 2 } else run = 0
        }
        return -1
    }

    /**
     * Redraws a one-column list (inventory, shop, spells...) with larger text:
     * the label and name on the left, numbers right-aligned, long names wrapped.
     * Returns false for other screens, which keep the 80-column layout.
     */
    private fun drawReflow(canvas: Canvas): Boolean {
        val sidebar = sidebarShowing()
        val lastRow = if (sidebar) Game.H - 2 else Game.H - 1

        // Where each row's text starts (skip the sidebar behind menus)
        fun startOf(y: Int): Int {
            if (!sidebar || y == 0) return 0
            val m = Regex("[a-zA-Z0-9]\\) ").find(rowText(y, 0, 16))
            return m?.range?.first ?: 13
        }

        // Shops: the "You may: ESC) ... p) Purchase" help is on the buttons already
        var endRow = lastRow
        for (y in 1..lastRow) if (rowText(y).trim().startsWith("You may")) { endRow = y - 1; break }

        // Only single-column lists: 3+ rows with one label each, all in one column
        var labelRows = 0
        var labelCol = -1
        for (y in 1..endRow) {
            val t = rowText(y, startOf(y))
            // Rows that start with "x) "; others ("(Page 1)") are plain text
            val m = labelAtStart.find(t) ?: continue
            if (anyLabel.findAll(t).count() > 1) return false   // multi-column menu
            val col = m.groups[1]!!.range.first + startOf(y)
            if (labelCol >= 0 && col != labelCol) return false
            labelCol = col
            labelRows++
        }
        if (labelRows < 3) return false

        // Not needed if the normal layout is already as large
        var maxLen = 0
        for (y in 0..endRow) maxLen = max(maxLen, rowCells(y, startOf(y)).size)
        if (width / (maxLen + 1f) >= reflowCw) return false

        val cw = min(reflowCw, width / 24f)
        val cols = (width / cw).toInt() - 1
        textPaint.textSize = 100f
        val ratio = textPaint.measureText("M") / 100f
        textPaint.textSize = cw / ratio
        val lh = cw * 2.1f

        // Number columns (weight, price...) keep their alignment if every gap
        // between them shrinks by the same amount: find the narrowest one
        var narrowest = Int.MAX_VALUE
        for (y in 0..endRow) {
            val cells = rowCells(y, startOf(y))
            val t = String(CharArray(cells.size) { cells[it].ch })
            val lab = labelAtStart.find(t)
            var i = if (lab != null) lab.range.last + 1 else 0
            while (i < t.length && t[i] == ' ') i++
            val g = gapAt(cells, i)
            if (g < 0) continue
            for (m in Regex("\\S( {2,})\\S").findAll(t, g - 1)) {
                val run = m.groups[1]!!.value.length
                if (m.range.first >= g - 1 && run < narrowest && m.range.first > g - 1) narrowest = run
            }
        }
        val squeezeBy = if (narrowest == Int.MAX_VALUE) 0 else max(0, narrowest - 2)

        // Build visual lines: list of (row, cells, x offset in columns)
        class Out(val row: Int, val cells: List<Cell>, val at: Int)
        val out = ArrayList<Out>()
        val rowFirst = ArrayList<Int>()      // index into out where each source row starts
        val rowOf = ArrayList<Int>()
        var blankPending = false
        for (y in 0..endRow) {
            val cells = rowCells(y, startOf(y))
            val i0 = cells.indexOfFirst { it.ch != ' ' }
            if (i0 < 0) { blankPending = out.isNotEmpty(); continue }
            if (blankPending) { out += Out(-1, emptyList(), 0); blankPending = false }

            // Head: label + name (label spacing squeezed to one space), up to the first wide gap
            val head = ArrayList<Cell>()
            var i = i0
            val lab = labelAtStart.find(String(CharArray(cells.size) { cells[it].ch }))
            if (lab != null) {
                val end = lab.range.last + 1
                for (k in i0 until end) head += cells[k]
                i = end
                while (i < cells.size && cells[i].ch == ' ') i++
            }
            val g = gapAt(cells, i)
            val headEnd = if (g < 0) cells.size else g
            for (k in i until headEnd) head += cells[k]
            var tailStart = headEnd
            while (tailStart < cells.size && cells[tailStart].ch == ' ') tailStart++
            val tail = squeeze(if (tailStart < cells.size) cells.subList(tailStart, cells.size) else emptyList(), squeezeBy)
            val indent = if (lab != null) (lab.range.last + 1 - i0) else 2

            // Word-wrap the head
            rowFirst += out.size; rowOf += y
            var line = ArrayList<Cell>()
            var pos = 0
            val words = ArrayList<List<Cell>>()
            run {
                var w = ArrayList<Cell>()
                for (cell in head) {
                    w += cell
                    if (cell.ch == ' ') { words += w; w = ArrayList() }
                }
                if (w.isNotEmpty()) words += w
            }
            var first = true
            for (w in words) {
                val lim = if (first) cols else cols - indent
                if (line.size + w.size > lim && line.isNotEmpty()) {
                    out += Out(y, line, if (first) 0 else indent); first = false; line = ArrayList()
                }
                line.addAll(w)
            }
            val lastLineAt = if (first) 0 else indent
            // Tail right-aligned: on the last head line if it fits, else its own line
            val trimmedLine = line.dropLastWhile { it.ch == ' ' }
            if (tail.isNotEmpty() && lastLineAt + trimmedLine.size + 2 + tail.size <= cols) {
                val joined = ArrayList<Cell>(trimmedLine)
                val pad = cols - lastLineAt - trimmedLine.size - tail.size
                repeat(pad) { joined += Cell(' ', 0) }
                joined.addAll(tail)
                out += Out(y, joined, lastLineAt)
            } else {
                out += Out(y, trimmedLine, lastLineAt)
                if (tail.isNotEmpty()) out += Out(y, tail, max(0, cols - tail.size))
            }
            pos++
        }

        // Spread rows out when there is room, so each is easy to tap
        val sourceRows = rowOf.size
        val baseH = out.size * lh
        val gap = if (sourceRows > 0) ((height - baseH) / sourceRows).coerceIn(0f, 20 * density) else 0f
        val lines = ArrayList<VLine>()
        var yPos = 0f
        var r = 0
        var rowTop = 0f
        for ((idx, o) in out.withIndex()) {
            if (r < rowFirst.size && rowFirst[r] == idx) {
                if (r > 0) lines += VLine(rowTop, yPos, rowOf[r - 1])
                yPos += gap / 2; rowTop = yPos - gap / 2; r++
            }
            val base = yPos + lh * 0.75f
            for ((k, cell) in o.cells.withIndex()) {
                if (cell.ch == ' ') continue
                textPaint.color = cell.color
                canvas.drawText(cell.ch.toString(), (o.at + k + 0.5f) * cw, base, textPaint)
            }
            yPos += lh
            if (o.row >= 0 && (idx + 1 == out.size || (r < rowFirst.size && rowFirst[r] == idx + 1))) yPos += gap / 2
        }
        if (r > 0) lines += VLine(rowTop, yPos, rowOf[r - 1])
        reflowLines = lines
        return true
    }

    /** True when the left sidebar (race, LEVEL, AU, stats...) is still showing behind a menu. */
    private fun sidebarShowing(): Boolean {
        var hits = 0
        for (y in 1 until Game.H - 1) {
            val t = rowText(y, 0, 12)
            if (t.startsWith("LEVEL") || t.startsWith("AU ") || t.startsWith("EXP") || t.startsWith("Cur HP")) hits++
        }
        return hits >= 2
    }

    /** Menus and screens: draw the used part of the 80x24 screen as text. */
    private fun drawText(canvas: Canvas) {
        // A menu over the map: leave out the sidebar and the bottom status line
        val sidebar = sidebarShowing()
        var minX = 0
        if (sidebar) {
            // Menus over the map start their "a)" labels a little inside the sidebar
            minX = 13
            val label = Regex("[a-zA-Z0-9]\\) ")
            for (y in 1 until Game.H - 1) {
                val m = label.find(rowText(y, 0, 16)) ?: continue
                minX = min(minX, m.range.first)
            }
        }
        val maxY = if (sidebar) Game.H - 2 else Game.H - 1
        var x0 = Game.W; var x1 = 0; var y1 = 0
        for (y in 0..maxY) for (x in minX until Game.W) {
            if (!isTile(x, y) && c(x, y) > ' '.code) {
                x0 = min(x0, x); x1 = max(x1, x); y1 = max(y1, y)
            }
        }
        if (x1 < x0) { x0 = minX; x1 = Game.W - 1; y1 = maxY }
        textX0 = x0
        textY0 = 0
        val rows = y1 + 1
        // Row 0 (messages and prompts) is drawn from its own first character
        val top = rowText(0)
        val topLen = if (top.isBlank()) 0 else top.trimEnd().length - top.indexOfFirst { it != ' ' }
        val cols = max(x1 - x0 + 2, topLen + 1)
        if (topLen > 0) x1 = max(x1, top.trimEnd().length - 1)

        // Cell width that fits; text cells are twice as tall as wide
        textPaint.textSize = 100f
        val ratio = textPaint.measureText("M") / 100f
        var cw = min(width / cols.toFloat(), 14 * density)
        if (rows * cw * 2f > height) cw = height / (rows * 2f)
        textCell = cw
        textPaint.textSize = cw / ratio
        // Spread short menus out so every line is a comfortable tap target
        val ch = max(cw * 2f, min(height / rows.toFloat(), 56 * density))
        textRowH = ch
        textOriginX = max(0f, (width - cols * cw) / 2f)
        textOriginY = 0f

        for (y in 0 until rows) {
            val base = textOriginY + y * ch + ch / 2f + cw * 0.6f
            val from = when {
                y == 0 -> rowText(0).indexOfFirst { it != ' ' }.coerceAtLeast(0)
                sidebar && y < Game.H - 1 -> {
                    val m = Regex("[a-zA-Z0-9]\\) ").find(rowText(y, 0, 16))
                    max(x0, m?.range?.first ?: 13)
                }
                else -> x0
            }
            for (x in from..x1) {
                if (isTile(x, y)) continue
                val code = c(x, y)
                if (code <= ' '.code) continue
                textPaint.color = colors[a(x, y) and 0x0F]
                canvas.drawText(code.toChar().toString(), textOriginX + (x - (if (y == 0) from else x0)) * cw, base, textPaint)
            }
        }
    }

    // ------------------------------------------------------------------
    // Touch

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (!state.mapMode) {
                reflowCw = (reflowCw * d.scaleFactor).coerceIn(6 * density, 16 * density)
                prefs.edit().putFloat("textCell", reflowCw / density).apply()
                invalidate()
                return true
            }
            tileSize = (tileSize * d.scaleFactor).coerceIn(14 * density, 96 * density)
            invalidate()
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { tap(e.x, e.y); return true }
        override fun onLongPress(e: MotionEvent) { longPress(e.x, e.y) }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        if (!scaler.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    /** A direction key toward an empty square next to the player, or null. */
    fun openNeighbour(): Char? = ctx[Game.CTX_FREEDIR].takeIf { it > 0 }?.toChar()

    companion object {
        fun opposite(c: Char): Char = ('0' + (10 - (c - '0')))
    }

    private fun mapCell(x: Float, y: Float): Pair<Int, Int> =
        Pair(((x - mapOriginX) / tileSize).toInt(), ((y - mapOriginY) / tileSize).toInt())

    private fun tap(x: Float, y: Float) {
        if (state.mapMode) {
            if (y < topBarH) {
                // Message bar: continue past -more-
                if (state.more) Game.keys(" ")
                return
            }
            if (statusRect.contains(x, y)) {
                showSidebar = !showSidebar
                invalidate()
                return
            }
            val (cx, cy) = mapCell(x, y)
            val px = ctx[Game.CTX_PX]
            val py = ctx[Game.CTX_PY]
            if (state.direction) {
                // Aim toward the tapped square
                val dx = (cx - px).sign
                val dy = (cy - py).sign
                if (dx != 0 || dy != 0) Game.nativeKey(dirKey(dx, dy).code)
                return
            }
            if (state.more) { Game.keys(" "); return }
            if (!state.command) return
            if (cx == px && cy == py) {
                (context as? MainActivity)?.showSelfMenu()
                return
            }
            Game.nativeTap(cx, cy)
            return
        }

        // Text mode: pick the "x)" entry on the tapped line
        val reflow = reflowLines
        val row: Int
        val col: Int
        if (reflow != null) {
            row = reflow.firstOrNull { y >= it.top && y < it.bottom }?.row ?: -1
            col = Game.W
        } else {
            row = (y / textRowH).toInt() + textY0
            col = ((x - textOriginX) / textCell).toInt() + textX0
        }
        if (row !in 0 until Game.H) {
            if (state.more || (0 until Game.H).any { rowText(it).contains("any key") }) Game.keys(" ")
            return
        }
        val line = rowText(row)
        // "a) " labels only: start of line or after a space, so "(2d5)" doesn't count
        val label = Regex("(?<=^|\\s)([a-zA-Z0-9])\\)(?=\\s)")
        val m = label.findAll(line).lastOrNull { it.range.first <= max(col, 0) + 1 }
            ?: label.find(line)
        if (m != null) {
            val letter = m.groupValues[1][0]
            if (state.shop && !state.prompt) {
                (context as? MainActivity)?.showShopItemMenu(letter, line.substring(m.range.first))
            } else if (inventoryMode && rowText(0).contains("Inventory", ignoreCase = true)) {
                (context as? MainActivity)?.showItemMenu(letter, line.substring(m.range.first))
            } else {
                Game.nativeKey(letter.code)
            }
        } else if (state.more || (0 until Game.H).any { rowText(it).contains("any key") }) {
            Game.keys(" ")
        }
    }

    private fun longPress(x: Float, y: Float) {
        if (!state.mapMode || y < topBarH) return
        val (cx, cy) = mapCell(x, y)
        Game.nativeLook(cx, cy)
    }

    private fun dirKey(dx: Int, dy: Int): Char =
        "789456123"[(dy + 1) * 3 + (dx + 1)]

    // ------------------------------------------------------------------
    // Keyboard (soft and hardware)

    fun showKeyboard() {
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                for (ch in text) Game.nativeKey(ch.code)
                return true
            }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                repeat(max(before, 1)) { Game.nativeKey(Game.BACKSPACE) }
                return true
            }
            override fun performEditorAction(actionCode: Int): Boolean {
                Game.nativeKey(Game.ENTER)
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val k = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Game.ENTER
            KeyEvent.KEYCODE_DEL -> Game.BACKSPACE
            KeyEvent.KEYCODE_ESCAPE -> Game.ESC
            KeyEvent.KEYCODE_DPAD_UP -> '8'.code
            KeyEvent.KEYCODE_DPAD_DOWN -> '2'.code
            KeyEvent.KEYCODE_DPAD_LEFT -> '4'.code
            KeyEvent.KEYCODE_DPAD_RIGHT -> '6'.code
            KeyEvent.KEYCODE_BACK -> Game.ESC
            else -> {
                val u = event.getUnicodeChar(event.metaState)
                if (u != 0) {
                    // Ctrl+letter -> control code
                    if (event.isCtrlPressed && u in 'a'.code..'z'.code) u - 'a'.code + 1 else u
                } else 0
            }
        }
        if (k != 0) { Game.nativeKey(k); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("unused")
    private fun near(a: Float, b: Float) = abs(a - b) < 1f
}
