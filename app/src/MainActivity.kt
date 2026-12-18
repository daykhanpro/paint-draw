@file:OptIn(ExperimentalMaterial3Api::class)

package com.partsez.paint

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class Tool(val label: String, val shape: Boolean = false) {
    PEN("✏️ Galam"),
    MARKER("🖍 Marker"),
    ERASER("🧽 Öçürgiç"),
    BUCKET("🪣 Bedre"),
    PIPETTE("💧 Pipetka"),
    LINE("╱ Çyzyk", true),
    RECT("▭ Dörtburç", true),
    OVAL("◯ Tegelek", true),
    SPRAY("💨 Spreý"),
    STAR("⭐ Ýyldyz", true),
    ARROW("➜ Ok", true),
    HEART("❤ Ýürek", true),
    TEXT("🅰 Tekst")
}

val heartUnit: List<Offset> = run {
    val raw = (0 until 90).map { i ->
        val t = 2.0 * PI * i / 90
        Offset(
            (16.0 * sin(t).pow(3)).toFloat(),
            (13.0 * cos(t) - 5.0 * cos(2 * t) - 2.0 * cos(3 * t) - cos(4 * t)).toFloat()
        )
    }
    val minX = raw.minOf { it.x }; val maxX = raw.maxOf { it.x }
    val minY = raw.minOf { it.y }; val maxY = raw.maxOf { it.y }
    raw.map { Offset((it.x - minX) / (maxX - minX), (maxY - it.y) / (maxY - minY)) }
}

enum class Sym(val label: String) {
    NONE("Ýok"), MIRROR_X("↔ Aýna"), MIRROR_Y("↕ Aýna"), QUAD("✚ 4 tarap"),
    R6("✺ 6"), R8("✺ 8"), R12("✺ 12"), SNOW("❄ Gar 6")
}

private fun symCopies(s: Sym): List<Triple<Float, Float, Float>> = when (s) {
    Sym.NONE -> listOf(Triple(0f, 1f, 1f))
    Sym.MIRROR_X -> listOf(Triple(0f, 1f, 1f), Triple(0f, -1f, 1f))
    Sym.MIRROR_Y -> listOf(Triple(0f, 1f, 1f), Triple(0f, 1f, -1f))
    Sym.QUAD -> listOf(Triple(0f, 1f, 1f), Triple(0f, -1f, 1f), Triple(0f, 1f, -1f), Triple(0f, -1f, -1f))
    Sym.R6 -> (0 until 6).map { Triple(60f * it, 1f, 1f) }
    Sym.R8 -> (0 until 8).map { Triple(45f * it, 1f, 1f) }
    Sym.R12 -> (0 until 12).map { Triple(30f * it, 1f, 1f) }
    Sym.SNOW -> (0 until 6).flatMap { listOf(Triple(60f * it, 1f, 1f), Triple(60f * it, -1f, 1f)) }
}

val symTable: Map<Sym, List<Triple<Float, Float, Float>>> = Sym.values().associateWith { symCopies(it) }

enum class Pattern(val label: String) {
    NONE("Ýok"), LINES("Çyzykly"), GRID("Torly"), DOTS("Nokatly")
}

fun lerpArgb(a: Int, b: Int, t: Float): Int {
    fun m(sh: Int): Int {
        val x = (a shr sh) and 255
        val y = (b shr sh) and 255
        return (x + (y - x) * t).toInt().coerceIn(0, 255)
    }
    return (255 shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
}

class Loaded(val layers: List<Layer>, val bg: Color, val pattern: Pattern)

class Layer(val name: String) {
    var visible by mutableStateOf(true)
    val items = mutableStateListOf<Item>()
}

class Item(val tool: Tool, val color: Color, val width: Float, val fill: Boolean, val layer: Layer) {
    val pts = mutableStateListOf<Offset>()
    var bmp: ImageBitmap? = null
    var sym = Sym.NONE
    var text: String? = null
    val textPaint by lazy {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@Item.color.toArgb()
            this.textSize = this@Item.width
        }
    }
}

class PaintState {
    val layers = mutableStateListOf(Layer("Kat 1"))
    var active by mutableStateOf(layers[0])
    var layerCount = 1
    var sym by mutableStateOf(Sym.NONE)
    val history = mutableStateListOf<Item>()
    val redo = mutableStateListOf<Item>()
    var current by mutableStateOf<Item?>(null)
    var tool by mutableStateOf(Tool.PEN)
    var color by mutableStateOf(Color(0xFF111111))
    var size by mutableFloatStateOf(10f)
    var bg by mutableStateOf(Color.White)
    var fill by mutableStateOf(false)
    var pattern by mutableStateOf(Pattern.NONE)
    var gradient by mutableStateOf(false)
    var color2 by mutableStateOf(Color(0xFF1E88E5))
    var radial by mutableStateOf(false)
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    fun toCanvas(p: Offset): Offset = (p - offset) / scale

    fun transform(zoom: Float, pan: Offset, centroid: Offset) {
        val ns = (scale * zoom).coerceIn(0.5f, 12f)
        val z = ns / scale
        offset = centroid - (centroid - offset) * z + pan
        scale = ns
    }

    var lastTool = Tool.PEN

    fun selectTool(t: Tool) {
        if (t == Tool.PIPETTE && tool != Tool.PIPETTE) lastTool = tool
        tool = t
    }

    fun resetView() { scale = 1f; offset = Offset.Zero }
    fun cancel() { current = null }

    fun commit(item: Item) {
        item.layer.items.add(item)
        history.add(item)
        redo.clear()
    }

    fun begin(o: Offset) {
        if (tool == Tool.BUCKET || tool == Tool.PIPETTE || tool == Tool.TEXT) return
        active.visible = true
        val it = Item(tool, color, size, fill, active)
        it.sym = sym
        if (tool == Tool.SPRAY) {
            spray(it, o)
            sprayLast = o
        } else {
            it.pts.add(o)
            if (tool.shape) it.pts.add(o)
        }
        current = it
    }

    private var sprayLast = Offset.Zero

    private fun spray(item: Item, c: Offset) {
        val r = item.width * 1.2f
        repeat(10) {
            val a = Random.nextFloat() * 2f * PI.toFloat()
            val d = sqrt(Random.nextFloat()) * r
            item.pts.add(Offset(c.x + cos(a) * d, c.y + sin(a) * d))
        }
    }

    fun addText(t: String, pos: Offset) {
        active.visible = true
        val it = Item(Tool.TEXT, color, max(16f, size * 3f), false, active)
        it.text = t
        it.pts.add(pos)
        commit(it)
    }

    fun move(p: Offset) {
        val c = current ?: return
        if (c.tool == Tool.SPRAY) {
            val step = max(4f, c.width * 0.5f)
            val n = ((p - sprayLast).getDistance() / step).toInt()
            for (i in 1..n) spray(c, sprayLast + (p - sprayLast) * (i.toFloat() / n))
            sprayLast = p
        } else if (c.tool.shape) c.pts[1] = p else c.pts.add(p)
    }

    fun end() {
        val c = current ?: return
        if (!(c.tool.shape && c.pts[0] == c.pts[1])) commit(c)
        current = null
    }

    fun undo() {
        if (history.isEmpty()) return
        val it = history.removeAt(history.lastIndex)
        it.layer.items.remove(it)
        redo.add(it)
    }

    fun redoIt() {
        if (redo.isEmpty()) return
        val it = redo.removeAt(redo.lastIndex)
        it.layer.items.add(it)
        history.add(it)
    }

    fun clear() {
        layers.forEach { it.items.clear() }
        history.clear(); redo.clear(); current = null
    }

    fun applyLoaded(l: Loaded) {
        layers.clear()
        layers.addAll(l.layers)
        active = layers.last()
        history.clear()
        layers.forEach { history.addAll(it.items) }
        redo.clear()
        current = null
        bg = l.bg
        pattern = l.pattern
        layerCount = layers.size
        resetView()
    }

    fun addLayer() {
        if (layers.size >= 10) return
        layerCount++
        val l = Layer("Kat $layerCount")
        layers.add(l)
        active = l
    }

    private var imageCount = 0

    fun addImage(bmp: ImageBitmap) {
        imageCount++
        val l = Layer("Surat $imageCount")
        layers.add(0, l)
        val item = Item(Tool.BUCKET, Color.White, 0f, false, l)
        item.bmp = bmp
        commit(item)
    }

    fun deleteLayer(l: Layer) {
        if (layers.size <= 1) return
        val idx = layers.indexOf(l)
        history.removeAll { it.layer === l }
        redo.removeAll { it.layer === l }
        layers.remove(l)
        if (active === l) active = layers[min(idx, layers.size - 1)]
        current = null
    }

    fun moveLayer(l: Layer, d: Int) {
        val i = layers.indexOf(l)
        val j = i + d
        if (i < 0 || j !in layers.indices) return
        val t = layers[i]; layers[i] = layers[j]; layers[j] = t
    }
}

fun DrawScope.drawItem(item: Item, cx: Float, cy: Float) {
    if (item.bmp != null || item.sym == Sym.NONE) { drawBase(item); return }
    val pivot = Offset(cx, cy)
    for ((deg, sx, sy) in symTable.getValue(item.sym)) {
        withTransform({
            rotate(deg, pivot)
            scale(sx, sy, pivot)
        }) { drawBase(item) }
    }
}

fun DrawScope.drawSymGuides(sym: Sym, w: Float, h: Float) {
    val c = Offset(w / 2f, h / 2f)
    val gc = Color(0x88FF4081)
    val r = hypot(w, h)
    fun spokes(n: Int) {
        for (k in 0 until n) {
            val a = (2.0 * PI * k / n).toFloat()
            drawLine(gc, c, Offset(c.x + cos(a) * r, c.y + sin(a) * r), 1.5f)
        }
    }
    when (sym) {
        Sym.MIRROR_X -> drawLine(gc, Offset(c.x, 0f), Offset(c.x, h), 2f)
        Sym.MIRROR_Y -> drawLine(gc, Offset(0f, c.y), Offset(w, c.y), 2f)
        Sym.QUAD -> {
            drawLine(gc, Offset(c.x, 0f), Offset(c.x, h), 2f)
            drawLine(gc, Offset(0f, c.y), Offset(w, c.y), 2f)
        }
        Sym.R6, Sym.SNOW -> spokes(6)
        Sym.R8 -> spokes(8)
        Sym.R12 -> spokes(12)
        Sym.NONE -> {}
    }
}

fun DrawScope.drawBase(item: Item) {
    item.bmp?.let { b -> drawImage(b); return }
    val p = item.pts
    if (p.isEmpty()) return
    val erase = item.tool == Tool.ERASER
    val col = when {
        erase -> Color.Black
        item.tool == Tool.MARKER -> item.color.copy(alpha = 0.4f)
        item.tool == Tool.SPRAY -> item.color.copy(alpha = 0.8f)
        else -> item.color
    }
    val bm = if (erase) BlendMode.Clear else BlendMode.SrcOver
    when (item.tool) {
        Tool.PEN, Tool.MARKER, Tool.ERASER -> {
            if (p.size == 1) {
                drawCircle(color = col, radius = item.width / 2f, center = p[0], blendMode = bm)
            } else {
                val path = Path().apply {
                    moveTo(p[0].x, p[0].y)
                    for (i in 1 until p.size) {
                        val a = p[i - 1]; val b = p[i]
                        quadraticTo(a.x, a.y, (a.x + b.x) / 2f, (a.y + b.y) / 2f)
                    }
                    lineTo(p.last().x, p.last().y)
                }
                drawPath(
                    path = path, color = col, blendMode = bm,
                    style = Stroke(
                        item.width,
                        cap = if (item.tool == Tool.MARKER) StrokeCap.Square else StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }
        }
        Tool.SPRAY -> drawPoints(
            points = p, pointMode = PointMode.Points, color = col,
            strokeWidth = max(1.5f, item.width / 12f), cap = StrokeCap.Round
        )
        Tool.STAR, Tool.HEART -> {
            val tl = Offset(min(p[0].x, p[1].x), min(p[0].y, p[1].y))
            val sz = Size(abs(p[0].x - p[1].x), abs(p[0].y - p[1].y))
            val path = Path()
            if (item.tool == Tool.STAR) {
                val cx = tl.x + sz.width / 2f; val cy = tl.y + sz.height / 2f
                val rx = sz.width / 2f; val ry = sz.height / 2f
                for (k in 0 until 10) {
                    val a = Math.toRadians(-90.0 + 36.0 * k)
                    val r = if (k % 2 == 0) 1f else 0.42f
                    val x = cx + (cos(a) * r * rx).toFloat()
                    val y = cy + (sin(a) * r * ry).toFloat()
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
            } else {
                heartUnit.forEachIndexed { i, u ->
                    val x = tl.x + u.x * sz.width; val y = tl.y + u.y * sz.height
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
            }
            path.close()
            drawPath(
                path = path, color = col,
                style = if (item.fill) Fill else Stroke(item.width, join = StrokeJoin.Round)
            )
        }
        Tool.ARROW -> {
            val dx = p[1].x - p[0].x; val dy = p[1].y - p[0].y
            val len = hypot(dx, dy)
            drawLine(color = col, start = p[0], end = p[1], strokeWidth = item.width, cap = StrokeCap.Round)
            if (len > 8f) {
                val ang = atan2(dy, dx)
                val hl = min(max(item.width * 3.5f, 18f), len * 0.6f)
                for (sgn in listOf(-1f, 1f)) {
                    val a = ang + PI.toFloat() + sgn * 0.5f
                    drawLine(
                        color = col, start = p[1],
                        end = Offset(p[1].x + cos(a) * hl, p[1].y + sin(a) * hl),
                        strokeWidth = item.width, cap = StrokeCap.Round
                    )
                }
            }
        }
        Tool.TEXT -> {
            val t = item.text ?: return
            val paint = item.textPaint
            var y = p[0].y + item.width * 0.35f
            for (line in t.split("\n")) {
                drawContext.canvas.nativeCanvas.drawText(line, p[0].x, y, paint)
                y += item.width * 1.2f
            }
        }
        Tool.BUCKET, Tool.PIPETTE -> {}
        Tool.LINE -> drawLine(color = col, start = p[0], end = p[1], strokeWidth = item.width, cap = StrokeCap.Round)
        Tool.RECT, Tool.OVAL -> {
            val tl = Offset(min(p[0].x, p[1].x), min(p[0].y, p[1].y))
            val sz = Size(abs(p[0].x - p[1].x), abs(p[0].y - p[1].y))
            val st = if (item.fill) Fill else Stroke(item.width, join = StrokeJoin.Round)
            if (item.tool == Tool.RECT) drawRect(color = col, topLeft = tl, size = sz, style = st)
            else drawOval(color = col, topLeft = tl, size = sz, style = st)
        }
    }
}

fun DrawScope.drawLayers(st: PaintState, w: Float, h: Float) {
    drawRect(st.bg, size = Size(w, h))
    if (st.pattern != Pattern.NONE) {
        val pc = if (st.bg.luminance() > 0.5f) Color(0x33000000) else Color(0x33FFFFFF)
        val step = 40f
        if (st.pattern == Pattern.LINES || st.pattern == Pattern.GRID) {
            var y = step
            while (y < h) { drawLine(pc, Offset(0f, y), Offset(w, y), 1.5f); y += step }
        }
        if (st.pattern == Pattern.GRID) {
            var x = step
            while (x < w) { drawLine(pc, Offset(x, 0f), Offset(x, h), 1.5f); x += step }
        }
        if (st.pattern == Pattern.DOTS) {
            var y = step
            while (y < h) {
                var x = step
                while (x < w) { drawCircle(pc, 2.5f, Offset(x, y)); x += step }
                y += step
            }
        }
    }
    for (layer in st.layers) {
        if (!layer.visible) continue
        val canvas = drawContext.canvas
        canvas.saveLayer(Rect(0f, 0f, w, h), Paint())
        layer.items.forEach { drawItem(it, w / 2f, h / 2f) }
        st.current?.let { if (it.layer === layer) drawItem(it, w / 2f, h / 2f) }
        canvas.restore()
    }
}

fun renderBitmap(density: Density, st: PaintState, w: Int, h: Int): ImageBitmap {
    val bmp = ImageBitmap(w, h)
    val canvas = androidx.compose.ui.graphics.Canvas(bmp)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, Size(w.toFloat(), h.toFloat())) {
        drawLayers(st, w.toFloat(), h.toFloat())
    }
    return bmp
}

suspend fun doFill(ctx: Context, st: PaintState, o: Offset, w: Int, h: Int) {
    val x0 = o.x.toInt(); val y0 = o.y.toInt()
    if (w <= 0 || h <= 0 || x0 !in 0 until w || y0 !in 0 until h) return
    val layer = st.active
    val bmp = renderBitmap(Density(ctx), st, w, h)
    val fillColor = st.color.toArgb()
    val grad = st.gradient
    val c2 = st.color2.toArgb()
    val radial = st.radial
    val out = withContext(Dispatchers.Default) {
        val px = IntArray(w * h)
        bmp.readPixels(px, 0, 0, w, h, 0, w)
        val target = px[y0 * w + x0]
        if (!grad && target == fillColor) return@withContext null
        val tol = 60
        fun close(c: Int): Boolean =
            abs(((c shr 16) and 255) - ((target shr 16) and 255)) <= tol &&
            abs(((c shr 8) and 255) - ((target shr 8) and 255)) <= tol &&
            abs((c and 255) - (target and 255)) <= tol
        val mask = BooleanArray(w * h)
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        var stack = IntArray(4096)
        var sp = 0
        fun push(v: Int) {
            if (sp == stack.size) stack = stack.copyOf(sp * 2)
            stack[sp++] = v
        }
        push(y0 * w + x0)
        while (sp > 0) {
            val idx = stack[--sp]
            if (mask[idx]) continue
            val yy = idx / w
            val row = yy * w
            var xl = idx - row
            while (xl > 0 && !mask[row + xl - 1] && close(px[row + xl - 1])) xl--
            var x = xl
            var up = false
            var down = false
            while (x < w && !mask[row + x] && close(px[row + x])) {
                mask[row + x] = true
                if (yy > 0) {
                    val u = row - w + x
                    val ok = !mask[u] && close(px[u])
                    if (ok && !up) { push(u); up = true } else if (!ok) up = false
                }
                if (yy < h - 1) {
                    val d = row + w + x
                    val ok = !mask[d] && close(px[d])
                    if (ok && !down) { push(d); down = true } else if (!ok) down = false
                }
                x++
            }
            if (x > xl) {
                if (xl < minX) minX = xl
                if (x - 1 > maxX) maxX = x - 1
                if (yy < minY) minY = yy
                if (yy > maxY) maxY = yy
            }
        }
        val res = IntArray(w * h)
        if (!grad) {
            for (i in res.indices) if (mask[i]) res[i] = fillColor
        } else if (maxX >= 0) {
            val bw = kotlin.math.max(1, maxX - minX).toFloat()
            val bh = kotlin.math.max(1, maxY - minY).toFloat()
            val cx = x0.toFloat(); val cy = y0.toFloat()
            val rad = kotlin.math.max(
                kotlin.math.max(hypot(cx - minX, cy - minY), hypot(cx - maxX, cy - minY)),
                kotlin.math.max(hypot(cx - minX, cy - maxY), hypot(cx - maxX, cy - maxY))
            ).coerceAtLeast(1f)
            for (gy in minY..maxY) {
                val grow = gy * w
                for (gx in minX..maxX) {
                    if (!mask[grow + gx]) continue
                    val t = (if (radial) hypot(gx - cx, gy - cy) / rad
                             else ((gx - minX) / bw + (gy - minY) / bh) / 2f).coerceIn(0f, 1f)
                    res[grow + gx] = lerpArgb(fillColor, c2, t)
                }
            }
        }
        Bitmap.createBitmap(res, w, h, Bitmap.Config.ARGB_8888)
    } ?: return
    layer.visible = true
    val item = Item(Tool.BUCKET, st.color, 0f, false, layer)
    item.bmp = out.asImageBitmap()
    st.commit(item)
}

fun writeProject(out: OutputStream, st: PaintState, w: Int, h: Int) {
    val d = DataOutputStream(BufferedOutputStream(out))
    d.writeInt(0x50414E54)
    d.writeInt(2)
    d.writeInt(w); d.writeInt(h)
    d.writeInt(st.bg.toArgb())
    d.writeInt(st.pattern.ordinal)
    d.writeInt(st.layers.size)
    for (l in st.layers) {
        d.writeUTF(l.name)
        d.writeBoolean(l.visible)
        d.writeInt(l.items.size)
        for (it in l.items) {
            d.writeInt(it.tool.ordinal)
            d.writeInt(it.color.toArgb())
            d.writeFloat(it.width)
            d.writeBoolean(it.fill)
            d.writeInt(it.sym.ordinal)
            val tx = it.text
            d.writeBoolean(tx != null)
            if (tx != null) d.writeUTF(tx)
            val b = it.bmp
            d.writeBoolean(b != null)
            if (b != null) {
                val bos = ByteArrayOutputStream()
                b.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, bos)
                val arr = bos.toByteArray()
                d.writeInt(arr.size)
                d.write(arr)
            } else {
                d.writeInt(it.pts.size)
                for (pt in it.pts) { d.writeFloat(pt.x); d.writeFloat(pt.y) }
            }
        }
    }
    d.flush()
}

fun readProject(inp: InputStream, w: Int, h: Int): Loaded {
    val d = DataInputStream(BufferedInputStream(inp))
    require(d.readInt() == 0x50414E54)
    val ver = d.readInt()
    require(ver == 1 || ver == 2)
    val sw = d.readInt(); val sh = d.readInt()
    require(sw > 0 && sh > 0)
    val sx = w.toFloat() / sw; val sy = h.toFloat() / sh
    val bg = Color(d.readInt())
    val pattern = Pattern.values()[d.readInt()]
    val n = d.readInt()
    require(n in 1..50)
    val layers = ArrayList<Layer>()
    repeat(n) {
        val layer = Layer(d.readUTF())
        layer.visible = d.readBoolean()
        val cnt = d.readInt()
        repeat(cnt) {
            val tool = Tool.values()[d.readInt()]
            val color = Color(d.readInt())
            val width = d.readFloat()
            val fill = d.readBoolean()
            val sym = Sym.values()[d.readInt()]
            val item = Item(tool, color, width, fill, layer)
            item.sym = sym
            if (ver >= 2 && d.readBoolean()) item.text = d.readUTF()
            if (d.readBoolean()) {
                val len = d.readInt()
                require(len in 1..200_000_000)
                val arr = ByteArray(len)
                d.readFully(arr)
                var bm = BitmapFactory.decodeByteArray(arr, 0, len)!!
                if (bm.width != w || bm.height != h) bm = Bitmap.createScaledBitmap(bm, w, h, true)
                item.bmp = bm.asImageBitmap()
            } else {
                val pc = d.readInt()
                require(pc in 0..10_000_000)
                repeat(pc) {
                    val x = d.readFloat(); val y = d.readFloat()
                    item.pts.add(Offset(x * sx, y * sy))
                }
            }
            layer.items.add(item)
        }
        layers.add(layer)
    }
    return Loaded(layers, bg, pattern)
}

suspend fun pickColor(ctx: Context, st: PaintState, o: Offset, w: Int, h: Int) {
    val x = o.x.toInt(); val y = o.y.toInt()
    if (w <= 0 || h <= 0 || x !in 0 until w || y !in 0 until h) return
    val bmp = renderBitmap(Density(ctx), st, w, h)
    val px = IntArray(1)
    bmp.readPixels(px, x, y, 1, 1, 0, 1)
    st.color = Color(px[0] or 0xFF000000.toInt())
    st.tool = if (st.lastTool == Tool.PIPETTE) Tool.PEN else st.lastTool
}

suspend fun loadFit(ctx: Context, uri: android.net.Uri, pw: Int, ph: Int): ImageBitmap? =
    withContext(Dispatchers.IO) {
        try {
            val src = ImageDecoder.createSource(ctx.contentResolver, uri)
            val dec = ImageDecoder.decodeBitmap(src) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val sc = min(pw.toFloat() / info.size.width, ph.toFloat() / info.size.height)
                d.setTargetSize(
                    max(1, (info.size.width * sc).toInt()),
                    max(1, (info.size.height * sc).toInt())
                )
            }
            val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(out).drawBitmap(dec, (pw - dec.width) / 2f, (ph - dec.height) / 2f, null)
            out.asImageBitmap()
        } catch (e: Exception) {
            null
        }
    }

fun savePng(ctx: Context, st: PaintState, w: Int, h: Int): Boolean = try {
    val bmp = renderBitmap(Density(ctx), st, w, h)
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Paint_${System.currentTimeMillis()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Paint")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
    ctx.contentResolver.openOutputStream(uri)!!.use {
        bmp.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    true
} catch (e: Exception) {
    false
}

val palette = listOf(
    0xFF111111, 0xFFFFFFFF, 0xFF8E8E93, 0xFFE53935, 0xFFFF7043, 0xFFFFB300, 0xFFFFEE58,
    0xFF7CB342, 0xFF2E7D32, 0xFF26C6DA, 0xFF1E88E5, 0xFF3949AB, 0xFF8E24AA, 0xFFEC407A, 0xFF6D4C41
).map { Color(it) }

val bgColors = listOf(
    Color.White, Color(0xFFFFF8E1), Color(0xFFE3F2FD), Color(0xFFE8F5E9),
    Color(0xFFFCE4EC), Color(0xFF212121), Color.Black
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF9C7BFF),
                    surface = Color(0xFF17171C),
                    background = Color(0xFF101014),
                    surfaceVariant = Color(0xFF26262E)
                )
            ) { PaintApp() }
        }
    }
}

@Composable
fun PaintApp() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st = remember { PaintState() }
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    var dlgColor by remember { mutableStateOf(false) }
    var dlgBg by remember { mutableStateOf(false) }
    var dlgClear by remember { mutableStateOf(false) }
    var dlgLayers by remember { mutableStateOf(false) }
    var dlgSecond by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var textPos by remember { mutableStateOf<Offset?>(null) }
    val saveProject = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            val pg = pageSize
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        ctx.contentResolver.openOutputStream(uri)!!.use { writeProject(it, st, pg.width, pg.height) }
                        true
                    } catch (e: Exception) { false }
                }
                Toast.makeText(ctx, if (ok) "Proýekt saklandy" else "Saklap bolmady", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val openProject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && pageSize.width > 0) {
            val pg = pageSize
            scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    try {
                        ctx.contentResolver.openInputStream(uri)!!.use { readProject(it, pg.width, pg.height) }
                    } catch (e: Exception) { null }
                }
                if (loaded != null) {
                    st.applyLoaded(loaded)
                    Toast.makeText(ctx, "Proýekt açyldy", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, "Faýly açyp bolmady", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && pageSize.width > 0) {
            val pg = pageSize
            scope.launch {
                val bmp = loadFit(ctx, uri, pg.width, pg.height)
                if (bmp != null) st.addImage(bmp)
                else Toast.makeText(ctx, "Suraty açyp bolmady", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Paint", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                actions = {
                    IconButton(onClick = { st.undo() }, enabled = st.history.isNotEmpty()) { Text("↶", fontSize = 24.sp) }
                    IconButton(onClick = { st.redoIt() }, enabled = st.redo.isNotEmpty()) { Text("↷", fontSize = 24.sp) }
                    IconButton(onClick = { dlgBg = true }) { Text("🖼", fontSize = 20.sp) }
                    IconButton(onClick = {
                        val ok = pageSize.width > 0 && savePng(ctx, st, pageSize.width, pageSize.height)
                        Toast.makeText(ctx, if (ok) "Surat Pictures/Paint papkasyna ýazyldy" else "Ýazyp bolmady", Toast.LENGTH_SHORT).show()
                    }) { Text("💾", fontSize = 20.sp) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Text("⋮", fontSize = 22.sp) }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("📁 Proýekt sakla (.paint)") },
                                onClick = {
                                    menuOpen = false
                                    saveProject.launch("Paint_${System.currentTimeMillis()}.paint")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("📂 Proýekt aç") },
                                onClick = {
                                    menuOpen = false
                                    openProject.launch(arrayOf("*/*"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("🗑 Arassala") },
                                onClick = { menuOpen = false; dlgClear = true }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = { Controls(st) { second -> dlgSecond = second; dlgColor = true } }
    ) { pad ->
        Box(
            Modifier.padding(pad).fillMaxSize().padding(8.dp)
                .clip(RoundedCornerShape(16.dp)).onSizeChanged { pageSize = it }
        ) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val bucket = st.tool == Tool.BUCKET
                        val pipette = st.tool == Tool.PIPETTE
                        val text = st.tool == Tool.TEXT
                        val special = bucket || pipette || text
                        var multi = false
                        var moved = false
                        var last = down.position
                        if (!special) st.begin(st.toCanvas(down.position))
                        do {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                if (!multi) { multi = true; st.cancel() }
                                st.transform(ev.calculateZoom(), ev.calculatePan(), ev.calculateCentroid())
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (!multi && pressed.size == 1) {
                                val ch = pressed[0]
                                if ((ch.position - down.position).getDistance() > 24f) moved = true
                                last = ch.position
                                if (!special && ch.positionChanged()) {
                                    st.move(st.toCanvas(ch.position))
                                    ch.consume()
                                }
                            }
                        } while (ev.changes.any { it.pressed })
                        if (!multi) {
                            if (pipette) {
                                val pg = pageSize
                                val pt = st.toCanvas(last)
                                scope.launch { pickColor(ctx, st, pt, pg.width, pg.height) }
                            } else if (text) {
                                if (!moved) textPos = st.toCanvas(down.position)
                            } else if (bucket) {
                                if (!moved) {
                                    val pg = pageSize
                                    val pt = st.toCanvas(down.position)
                                    scope.launch { doFill(ctx, st, pt, pg.width, pg.height) }
                                }
                            } else {
                                st.end()
                            }
                        }
                    }
                }
            ) {
                drawRect(Color(0xFF2A2A33))
                val pw = pageSize.width.toFloat()
                val ph = pageSize.height.toFloat()
                withTransform({
                    translate(st.offset.x, st.offset.y)
                    scale(st.scale, st.scale, Offset.Zero)
                }) {
                    clipRect(0f, 0f, pw, ph) {
                        drawLayers(st, pw, ph)
                        if (st.sym != Sym.NONE) drawSymGuides(st.sym, pw, ph)
                    }
                }
            }
            Row(
                Modifier.align(Alignment.TopStart).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    onClick = { dlgLayers = true },
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xAA000000)
                ) {
                    Text(
                        "🗂 ${st.active.name} (${st.layers.size})",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        fontSize = 12.sp, color = Color.White
                    )
                }
                Surface(
                    onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xAA000000)
                ) {
                    Text(
                        "📷 Surat",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        fontSize = 12.sp, color = Color.White
                    )
                }
            }
            Surface(
                onClick = { st.resetView() },
                shape = RoundedCornerShape(12.dp),
                color = Color(0xAA000000),
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
            ) {
                Text(
                    "🔍 ${(st.scale * 100).toInt()}%  ⟲",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    fontSize = 12.sp, color = Color.White
                )
            }
        }
    }

    if (dlgLayers) LayersSheet(st) { dlgLayers = false }

    textPos?.let { pos ->
        var txt by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { textPos = null },
            title = { Text("Tekst ýaz") },
            text = {
                OutlinedTextField(value = txt, onValueChange = { txt = it }, placeholder = { Text("Tekst...") })
            },
            confirmButton = {
                TextButton(onClick = {
                    if (txt.isNotBlank()) st.addText(txt, pos)
                    textPos = null
                }) { Text("Goş") }
            },
            dismissButton = { TextButton(onClick = { textPos = null }) { Text("Ýap") } }
        )
    }

    if (dlgColor) ColorDialog(if (dlgSecond) st.color2 else st.color, { dlgColor = false }) {
        if (dlgSecond) st.color2 = it else st.color = it
        dlgColor = false
    }

    if (dlgBg) AlertDialog(
        onDismissRequest = { dlgBg = false },
        confirmButton = { TextButton(onClick = { dlgBg = false }) { Text("Ýap") } },
        title = { Text("Fon") },
        text = {
            Column {
                Text("Reňk", fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(bgColors) { c ->
                        Box(
                            Modifier.size(42.dp).clip(CircleShape).background(c)
                                .border(if (st.bg == c) 3.dp else 1.dp, if (st.bg == c) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                                .clickable { st.bg = c }
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text("Nusga", fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(Pattern.values().toList()) { pt ->
                        FilterChip(selected = st.pattern == pt, onClick = { st.pattern = pt }, label = { Text(pt.label) })
                    }
                }
            }
        }
    )

    if (dlgClear) AlertDialog(
        onDismissRequest = { dlgClear = false },
        title = { Text("Arassalamak?") },
        text = { Text("Ähli katlardaky çyzgylar pozular.") },
        confirmButton = { TextButton(onClick = { st.clear(); dlgClear = false }) { Text("Hawa") } },
        dismissButton = { TextButton(onClick = { dlgClear = false }) { Text("Ýok") } }
    )
}

@Composable
fun LayersSheet(st: PaintState, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text("Katlar", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            for (l in st.layers.reversed()) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (st.active === l) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent)
                        .clickable { st.active = l }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { l.visible = !l.visible }) { Text(if (l.visible) "👁" else "🚫", fontSize = 20.sp) }
                    Text(l.name, Modifier.weight(1f))
                    IconButton(onClick = { st.moveLayer(l, 1) }) { Text("▲") }
                    IconButton(onClick = { st.moveLayer(l, -1) }) { Text("▼") }
                    IconButton(onClick = { st.deleteLayer(l) }, enabled = st.layers.size > 1) { Text("🗑", fontSize = 18.sp) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { st.addLayer() }, enabled = st.layers.size < 10, modifier = Modifier.fillMaxWidth()) {
                Text("➕ Täze kat")
            }
        }
    }
}

@Composable
fun Controls(st: PaintState, onCustom: (Boolean) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp) {
        Column(Modifier.navigationBarsPadding().padding(vertical = 8.dp)) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(Tool.values().toList()) { t ->
                    FilterChip(selected = st.tool == t, onClick = { st.selectTool(t) }, label = { Text(t.label) })
                }
                item {
                    FilterChip(selected = st.fill, onClick = { st.fill = !st.fill }, label = { Text("Doldur") })
                }
                item {
                    FilterChip(selected = st.gradient, onClick = { st.gradient = !st.gradient }, label = { Text("🌈 Gradiýent") })
                }
                item {
                    FilterChip(
                        selected = st.sym != Sym.NONE,
                        onClick = { st.sym = Sym.values()[(st.sym.ordinal + 1) % Sym.values().size] },
                        label = { Text("🔮 " + if (st.sym == Sym.NONE) "Simmetriýa" else st.sym.label) }
                    )
                }
            }
            if (st.gradient) {
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item { Text("🪣 2-nji reňk:", fontSize = 12.sp) }
                    item { FilterChip(selected = !st.radial, onClick = { st.radial = false }, label = { Text("↘ Çyzykly") }) }
                    item { FilterChip(selected = st.radial, onClick = { st.radial = true }, label = { Text("◎ Tegelek") }) }
                    item {
                        Box(
                            Modifier.size(30.dp).clip(CircleShape)
                                .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                                .clickable { onCustom(true) },
                            contentAlignment = Alignment.Center
                        ) { Text("+", color = Color.White, fontSize = 18.sp) }
                    }
                    items(palette) { c ->
                        Box(
                            Modifier.size(30.dp).clip(CircleShape).background(c)
                                .border(if (st.color2 == c) 3.dp else 1.dp, if (st.color2 == c) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                                .clickable { st.color2 = c }
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape)
                            .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                            .clickable { onCustom(false) },
                        contentAlignment = Alignment.Center
                    ) { Text("+", color = Color.White, fontSize = 20.sp) }
                }
                items(palette) { c ->
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(c)
                            .border(if (st.color == c) 3.dp else 1.dp, if (st.color == c) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                            .clickable { st.color = c }
                    )
                }
            }
            Row(
                Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size((st.size.coerceIn(4f, 34f)).dp).clip(CircleShape).background(st.color).border(1.dp, Color.Gray, CircleShape))
                }
                Slider(
                    value = st.size, onValueChange = { st.size = it },
                    valueRange = 2f..80f, modifier = Modifier.weight(1f).padding(start = 8.dp)
                )
                Text("${st.size.toInt()}", modifier = Modifier.width(30.dp))
            }
        }
    }
}

@Composable
fun ColorDialog(initial: Color, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    var r by remember { mutableFloatStateOf(initial.red) }
    var g by remember { mutableFloatStateOf(initial.green) }
    var b by remember { mutableFloatStateOf(initial.blue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reňk saýla") },
        text = {
            Column {
                Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(Color(r, g, b)))
                Text("R"); Slider(r, { r = it })
                Text("G"); Slider(g, { g = it })
                Text("B"); Slider(b, { b = it })
            }
        },
        confirmButton = { TextButton(onClick = { onPick(Color(r, g, b)) }) { Text("Saýla") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Ýap") } }
    )
}
