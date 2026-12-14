package com.smartdeck.app.dex

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import com.smartdeck.app.AppEntry
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartdeck.app.App
import com.smartdeck.app.Apps
import java.io.File

/** Fondos del escritorio externo: degradados incluidos y una imagen propia. */
object Wallpapers {
    class Preset(val name: String, val colors: List<Color>)

    val presets = listOf(
        Preset("Aurora", listOf(Color(0xFF0F2027), Color(0xFF203A43), Color(0xFF2C5364))),
        Preset("Crepúsculo", listOf(Color(0xFF2B1B4A), Color(0xFF6B3F73), Color(0xFFD9886A))),
        Preset("Océano", listOf(Color(0xFF0B1F4B), Color(0xFF1A4D8F), Color(0xFF2CB5B2))),
        Preset("Grafito", listOf(Color(0xFF17181B), Color(0xFF2B2D31), Color(0xFF43464D))),
        Preset("Bosque", listOf(Color(0xFF0E2A2C), Color(0xFF1E5A55), Color(0xFF6FAE86))),
        Preset("Brasa", listOf(Color(0xFF2A0F1F), Color(0xFF8A2A3F), Color(0xFFE2743F))),
    )

    /** Valor de DexPrefs.wallpaper que indica "imagen propia". */
    const val CUSTOM = -1

    fun file(ctx: Context) = File(ctx.filesDir, "dex_wallpaper.jpg")

    /** Copia la imagen elegida a los archivos de la app y la deja como fondo. */
    fun import(ctx: Context, uri: Uri): Boolean = try {
        ctx.contentResolver.openInputStream(uri)!!.use { input ->
            file(ctx).outputStream().use { input.copyTo(it) }
        }
        DexPrefs.wallpaper = CUSTOM
        true
    } catch (_: Exception) {
        false
    }

    /** Carga la imagen propia reducida a un tamano razonable para un monitor. */
    fun load(ctx: Context): ImageBitmap? = try {
        val f = file(ctx)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 4200 || bounds.outHeight / sample > 2600) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

/**
 * Rejilla de iconos del escritorio: columnas desde la esquina superior izquierda, como en un PC.
 * Cada icono guarda su celda (DexPrefs.desktopCells); los que no la tienen ocupan la primera libre.
 */
object DesktopGrid {
    class Geo(val left: Float, val top: Float, val cellW: Float, val cellH: Float, val cols: Int, val rows: Int, val gap: Float) {
        fun cellAt(x: Float, y: Float): Pair<Int, Int> =
            ((x - left) / cellW).toInt().coerceIn(0, cols - 1) to ((y - top) / cellH).toInt().coerceIn(0, rows - 1)

        fun rect(c: Int, r: Int): android.graphics.RectF {
            val x = left + c * cellW
            val y = top + r * cellH
            return android.graphics.RectF(x, y, x + cellW - gap, y + cellH - gap)
        }

        fun valid(c: Pair<Int, Int>) = c.first in 0 until cols && c.second in 0 until rows
    }

    fun scale(): Float = when (DexPrefs.iconSize) {
        0 -> 0.8f
        2 -> 1.25f
        else -> 1f
    }

    /** Geometria para una pantalla de [width] x [height] px con esa densidad. */
    fun geo(width: Int, height: Int, density: Float): Geo {
        val s = scale()
        val barPad = (DexPrefs.barSize + 12) * density
        val margin = 16 * density
        val top = if (DexPrefs.barOnTop) barPad else margin
        val bottom = if (DexPrefs.barOnTop) margin else barPad
        val cellW = 98 * density * s
        val cellH = 104 * density * s
        val cols = ((width - 2 * margin) / cellW).toInt().coerceAtLeast(1)
        val rows = ((height - top - bottom) / cellH).toInt().coerceAtLeast(1)
        return Geo(margin, top, cellW, cellH, cols, rows, 6 * density)
    }

    /** Celda de cada icono: la guardada si cabe y esta libre; si no, la primera libre por columnas. */
    fun arrange(keys: List<String>, geo: Geo): Map<String, Pair<Int, Int>> {
        val stored = DexPrefs.desktopCells()
        val out = LinkedHashMap<String, Pair<Int, Int>>()
        val used = HashSet<Pair<Int, Int>>()
        for (k in keys) {
            val c = stored[k] ?: continue
            if (geo.valid(c) && used.add(c)) out[k] = c
        }
        for (k in keys) if (k !in out) {
            val c = firstFree(used, geo)
            used.add(c)
            out[k] = c
        }
        return out
    }

    private fun firstFree(used: Set<Pair<Int, Int>>, geo: Geo): Pair<Int, Int> {
        for (c in 0 until geo.cols) for (r in 0 until geo.rows) if ((c to r) !in used) return c to r
        // Escritorio lleno: se amontonan en la ultima celda.
        return (geo.cols - 1) to (geo.rows - 1)
    }

    /** La celda libre mas cercana a [want]. */
    fun nearestFree(want: Pair<Int, Int>, used: Set<Pair<Int, Int>>, geo: Geo): Pair<Int, Int> {
        if (geo.valid(want) && want !in used) return want
        var best: Pair<Int, Int>? = null
        var bestD = Int.MAX_VALUE
        for (c in 0 until geo.cols) for (r in 0 until geo.rows) {
            if ((c to r) in used) continue
            val d = (c - want.first) * (c - want.first) + (r - want.second) * (r - want.second)
            if (d < bestD) {
                bestD = d
                best = c to r
            }
        }
        return best ?: firstFree(used, geo)
    }

    /** Pone [keys] a partir de la celda [at] (en columna), sin pisar las ocupadas [taken]. */
    fun drop(keys: List<String>, at: Pair<Int, Int>, taken: Set<Pair<Int, Int>>, geo: Geo): Map<String, Pair<Int, Int>> {
        val used = HashSet(taken)
        val out = LinkedHashMap<String, Pair<Int, Int>>()
        var want = at
        for (k in keys) {
            val c = nearestFree(want, used, geo)
            used.add(c)
            out[k] = c
            want = c.first to c.second + 1
        }
        return out
    }

    /** Desplaza [keys] (dc, dr) celdas; si alguna cae en una ocupada, va a la libre mas cercana. */
    fun move(keys: Set<String>, dc: Int, dr: Int, cells: Map<String, Pair<Int, Int>>, geo: Geo): Map<String, Pair<Int, Int>> {
        val used = HashSet(cells.filterKeys { it !in keys }.values)
        val out = LinkedHashMap<String, Pair<Int, Int>>()
        for (k in keys) {
            val old = cells[k] ?: continue
            val want = (old.first + dc).coerceIn(0, geo.cols - 1) to (old.second + dr).coerceIn(0, geo.rows - 1)
            val c = nearestFree(want, used, geo)
            used.add(c)
            out[k] = c
        }
        return out
    }
}

/**
 * Fondo del escritorio de una pantalla externa: fondo de pantalla e iconos. Es una actividad a
 * pantalla completa que queda por debajo de las ventanas de las apps. Si el monitor se
 * desconecta, Android la traslada a la tablet: en ese caso se cierra sola.
 */
class DesktopActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (leaveIfOnTablet()) return
        // A pantalla completa de verdad: HyperOS no pinta entonces su tirador de tres puntos arriba.
        window.insetsController?.let {
            it.hide(android.view.WindowInsets.Type.systemBars())
            it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { DesktopContent() }
    }

    override fun onResume() {
        super.onResume()
        leaveIfOnTablet()
    }

    private fun leaveIfOnTablet(): Boolean {
        val id = display?.displayId ?: Display.DEFAULT_DISPLAY
        if (id == Display.DEFAULT_DISPLAY) {
            finish()
            overridePendingTransition(0, 0)
            return true
        }
        return false
    }

    @Composable
    private fun DesktopContent() {
        val prefs = DexPrefs.revision.intValue
        val apps = Apps.revision.intValue
        val wallpaper = remember(prefs) { DexPrefs.wallpaper }
        val image = remember(prefs) { if (wallpaper == Wallpapers.CUSTOM) Wallpapers.load(this) else null }
        val icons = remember(prefs, apps) { if (DexPrefs.desktopIcons) DexPrefs.desktop() else emptyList() }
        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val dens = LocalDensity.current.density

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val geo = remember(prefs, width, height, dens) { DesktopGrid.geo(width, height, dens) }
            val cells = remember(icons, geo, prefs) { DesktopGrid.arrange(icons.map { it.key }, geo) }
            var selected by remember { mutableStateOf(emptySet<String>()) }
            var band by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            var dragKeys by remember { mutableStateOf(emptySet<String>()) }
            var dragOffset by remember { mutableStateOf(Offset.Zero) }
            val currentIcons by rememberUpdatedState(icons)
            val currentCells by rememberUpdatedState(cells)
            val currentGeo by rememberUpdatedState(geo)
            // Lo que ya no esta en el escritorio deja de estar seleccionado.
            LaunchedEffect(icons) { selected = selected.filter { k -> icons.any { it.key == k } }.toSet() }

            if (image != null) {
                Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                val preset = Wallpapers.presets[wallpaper.coerceIn(0, Wallpapers.presets.size - 1)]
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(preset.colors, start = Offset.Zero, end = Offset(width.toFloat(), height.toFloat()))
                    )
                )
            }

            val accent = Color(DexPrefs.accent)
            val s = DesktopGrid.scale()
            for (e in icons) {
                val cell = cells[e.key] ?: continue
                val r = geo.rect(cell.first, cell.second)
                val moving = e.key in dragKeys
                val sel = e.key in selected
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier
                        .offset { IntOffset(r.left.toInt(), r.top.toInt()) }
                        .size(with(LocalDensity.current) { r.width().toDp() }, with(LocalDensity.current) { r.height().toDp() })
                        .clip(shape)
                        .background(if (sel) accent.copy(alpha = 0.30f) else Color.Transparent)
                        .border(1.dp, if (sel) accent.copy(alpha = 0.8f) else Color.Transparent, shape)
                        .alpha(if (moving) 0.35f else 1f)
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) { IconFace(e, s) }
            }
            // Iconos que se estan arrastrando, siguiendo al puntero.
            if (dragKeys.isNotEmpty()) {
                for (k in dragKeys) {
                    val e = icons.firstOrNull { it.key == k } ?: continue
                    val cell = cells[k] ?: continue
                    val r = geo.rect(cell.first, cell.second)
                    Column(
                        Modifier
                            .offset { IntOffset((r.left + dragOffset.x).toInt(), (r.top + dragOffset.y).toInt()) }
                            .size(with(LocalDensity.current) { r.width().toDp() }, with(LocalDensity.current) { r.height().toDp() })
                            .alpha(0.85f)
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) { IconFace(e, s) }
                }
            }
            // Recuadro de seleccion.
            band?.let { b ->
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(accent.copy(alpha = 0.18f), b.topLeft, b.size)
                    drawRect(accent.copy(alpha = 0.9f), b.topLeft, b.size, style = Stroke(1.dp.toPx()))
                }
            }

            fun iconAt(p: Offset): String? = currentIcons.firstOrNull { e ->
                val c = currentCells[e.key] ?: return@firstOrNull false
                currentGeo.rect(c.first, c.second).contains(p.x, p.y)
            }?.key

            fun inBand(b: androidx.compose.ui.geometry.Rect): Set<String> = currentIcons.filter { e ->
                val c = currentCells[e.key] ?: return@filter false
                val r = currentGeo.rect(c.first, c.second)
                r.left < b.right && r.right > b.left && r.top < b.bottom && r.bottom > b.top
            }.map { it.key }.toSet()

            fun open(key: String) {
                Apps.byKey(key)?.let { Dex.launch(this@DesktopActivity, it, displayId) }
            }

            fun menuFor(p: Offset, key: String?) {
                val bar = Dex.bar(displayId) ?: return
                val keys = selected
                if (key == null) {
                    bar.showMenu(p.x.toInt(), p.y.toInt(), bar.desktopMenu())
                } else if (keys.size > 1) {
                    val entries = keys.mapNotNull { Apps.byKey(it) }
                    bar.showMenu(
                        p.x.toInt(), p.y.toInt(),
                        listOf(
                            MenuEntry("Abrir ${entries.size} apps") { entries.forEach { Dex.launch(this@DesktopActivity, it, displayId) } },
                            MenuEntry("Anclar a la barra") { entries.forEach { if (!DexPrefs.isPinned(it)) DexPrefs.pinAt(it, Int.MAX_VALUE) } },
                            MenuEntry.SEPARATOR,
                            MenuEntry("Quitar del escritorio", danger = true) { DexPrefs.removeFromDesktop(keys) },
                        ),
                    )
                } else {
                    val e = Apps.byKey(key) ?: return
                    bar.showMenu(p.x.toInt(), p.y.toInt(), bar.appMenu(e, onDesktop = true))
                }
            }

            /** Suelta los iconos arrastrados: en la barra se anclan; en el escritorio cambian de celda. */
            fun drop(from: Offset, to: Offset, keys: Set<String>) {
                val barPx = DexPrefs.barSize * dens
                val onBar = if (DexPrefs.barOnTop) to.y < barPx else to.y > height - barPx
                if (onBar) {
                    val bar = Dex.bar(displayId)
                    var index = bar?.pinIndexAt(to.x) ?: Int.MAX_VALUE
                    for (k in keys) Apps.byKey(k)?.let { DexPrefs.pinAt(it, index); if (index != Int.MAX_VALUE) index++ }
                    return
                }
                val g = currentGeo
                val a = g.cellAt(from.x, from.y)
                val b = g.cellAt(to.x, to.y)
                val moved = DesktopGrid.move(keys, b.first - a.first, b.second - a.second, currentCells, g)
                DexPrefs.placeOnDesktop(moved)
            }

            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    var lastKey: String? = null
                    var lastTime = 0L
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val ev = currentEvent
                        val ctrl = ev.keyboardModifiers.isCtrlPressed || ev.keyboardModifiers.isShiftPressed
                        val hit = iconAt(down.position)
                        if (ev.buttons.isSecondaryPressed) {
                            down.consume()
                            if (hit == null) {
                                if (!ctrl) selected = emptySet()
                            } else if (hit !in selected) {
                                selected = setOf(hit)
                            }
                            menuFor(down.position, hit)
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }

                        suspend fun AwaitPointerEventScope.dragIcons(start: Offset, slopChange: PointerInputChange) {
                            dragKeys = selected.ifEmpty { setOfNotNull(hit) }
                            dragOffset = slopChange.position - start
                            var last = slopChange.position
                            val ended = drag(slopChange.id) { c ->
                                c.consume()
                                last = c.position
                                dragOffset = c.position - start
                            }
                            val keys = dragKeys
                            dragKeys = emptySet()
                            dragOffset = Offset.Zero
                            if (ended) drop(start, last, keys)
                        }

                        if (hit == null) {
                            // Fondo: pinchar y arrastrar dibuja el recuadro de seleccion.
                            val base = if (ctrl) selected else emptySet()
                            selected = base
                            if (down.type != PointerType.Mouse) {
                                // Con el dedo, mantener pulsado el fondo saca su menu (con el
                                // raton es el clic derecho); arrastrar sin esperar, el recuadro.
                                val long = awaitLongPressOrCancellation(down.id)
                                if (long != null) {
                                    menuFor(long.position, null)
                                    waitForUpOrCancellation()
                                    return@awaitEachGesture
                                }
                                if (currentEvent.changes.none { it.id == down.id && it.pressed }) return@awaitEachGesture
                            }
                            var moved = false
                            while (true) {
                                val e = awaitPointerEvent()
                                val c = e.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                if (!moved && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                                if (moved) {
                                    c.consume()
                                    val b = androidx.compose.ui.geometry.Rect(
                                        minOf(down.position.x, c.position.x), minOf(down.position.y, c.position.y),
                                        maxOf(down.position.x, c.position.x), maxOf(down.position.y, c.position.y),
                                    )
                                    band = b
                                    selected = base + inBand(b)
                                }
                            }
                            band = null
                            return@awaitEachGesture
                        }

                        if (down.type == PointerType.Mouse) {
                            // Raton: clic selecciona (Ctrl suma), doble clic abre, arrastrar mueve.
                            if (ctrl) selected = if (hit in selected) selected - hit else selected + hit
                            else if (hit !in selected) selected = setOf(hit)
                            val slop = awaitTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
                            if (slop == null) {
                                if (currentEvent.type == PointerEventType.Release) {
                                    val now = android.os.SystemClock.uptimeMillis()
                                    if (!ctrl && lastKey == hit && now - lastTime < 450) {
                                        lastKey = null
                                        open(hit)
                                    } else {
                                        if (!ctrl) selected = setOf(hit)
                                        lastKey = hit
                                        lastTime = now
                                    }
                                }
                                return@awaitEachGesture
                            }
                            dragIcons(down.position, slop)
                        } else {
                            // Dedo: toque abre; mantener saca el menu; mantener y arrastrar mueve.
                            val long = awaitLongPressOrCancellation(down.id)
                            if (long == null) {
                                if (currentEvent.type == PointerEventType.Release) open(hit)
                                return@awaitEachGesture
                            }
                            if (hit !in selected) selected = setOf(hit)
                            val slop = awaitTouchSlopOrCancellation(long.id) { c, _ -> c.consume() }
                            if (slop == null) {
                                if (currentEvent.type == PointerEventType.Release) menuFor(long.position, hit)
                                return@awaitEachGesture
                            }
                            dragIcons(down.position, slop)
                        }
                    }
                },
            )
        }
    }

    @Composable
    private fun IconFace(e: AppEntry, s: Float) {
        val bmp = remember(e.key) { Apps.icon(e) }
        if (bmp != null) Image(bmp, null, Modifier.size(50.dp * s)) else Box(Modifier.size(50.dp * s))
        Spacer(Modifier.height(5.dp * s))
        BasicText(
            e.label, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = Color.White, fontSize = 12.sp * s, textAlign = TextAlign.Center,
                shadow = Shadow(Color(0xCC000000), Offset(0f, 1f), 4f),
            ),
        )
    }

    companion object {
        /** Apps que se ponen en el escritorio la primera vez, para que no salga vacio. */
        fun seedIfEmpty() {
            if (App.prefs.contains("dexDesktop")) return
            val first = Apps.all.sortedByDescending { Apps.launches(it) }.take(5)
            App.prefs.edit().putString("dexDesktop", first.joinToString("\n") { it.key }).apply()
        }
    }
}
