package com.smartdeck.app.dex

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Popup
import com.smartdeck.app.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.deck.Layout
import com.smartdeck.app.deck.Win
import com.smartdeck.app.deck.Windows
import com.smartdeck.app.fold
import com.smartdeck.app.svc.Actions
import com.smartdeck.app.ui.ComposeOverlay
import com.smartdeck.app.ui.MainActivity
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Timer
import kotlin.concurrent.timer

private val BarColor = Color(0xE616161A)
private val PanelColor = Color(0xF7202024)
private val Line = Color(0x26FFFFFF)
private val TextMain = Color(0xFFF2F2F7)
private val TextDim = Color(0x99EBEBF5)

/** Clic secundario del raton (o del panel tactil) sobre un elemento. */
private fun Modifier.onSecondaryClick(action: () -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) action()
        }
    }
}

/**
 * Escritorio de una pantalla externa: barra de tareas con inicio, apps ancladas y abiertas y
 * bandeja; menus flotantes; botones de ventana; y el fondo con iconos (DesktopActivity).
 */
class Taskbar(private val app: Context, val display: Display) {
    private val main = Handler(Looper.getMainLooper())

    /** Contexto atado a esa pantalla: las ventanas que se creen con el salen en ella. */
    private val ctx: Context = app.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private var bar: ComposeOverlay? = null
    private var panel: ComposeOverlay? = null
    private val captions = HashMap<Int, Caption>()
    private var grip: ComposeOverlay? = null
    private var gripParams: WindowManager.LayoutParams? = null
    private var gripWin: Win? = null
    private var ghost: ComposeOverlay? = null
    private val ghostRect = mutableStateOf(Rect())
    private var dragging = false
    private var deskReady = -1
    private val converted = HashSet<Int>()

    /** Orden en que se abrieron las apps: los iconos de la barra no deben bailar al cambiar de ventana. */
    private val opened = LinkedHashMap<String, Long>()
    private var openedCount = 0L
    private var cascade = 0
    private var edge: View? = null
    private var poller: Timer? = null
    private var lastDesktop = 0L
    private var lastDensity = 0

    private enum class Panel { NONE, START, QUICK, CONTEXT, TRAY }

    private val open = mutableStateOf(Panel.NONE)
    private val windows = mutableStateOf(emptyList<Win>())
    private var contextApp: AppEntry? = null

    @Volatile
    var uniqueId: String? = null

    private val density: Float get() = ctx.resources.displayMetrics.density
    private val barPx: Int get() = (DexPrefs.barSize * density).toInt()
    private val capPx: Int get() = if (DexPrefs.windowButtons) (32 * density).toInt() else 0
    private val accent: Color get() = Color(DexPrefs.accent)

    // ------------------------------------------------------------------ ciclo de vida

    fun attach() {
        // Primero se adapta el monitor (resolucion y tamano de interfaz) y despues se dibuja.
        App.io.execute {
            uniqueId = Dex.uniqueId(display.displayId)
            Dex.adapt(display)
            // Que el teclado de la tablet escriba en esta pantalla: con la politica de "fallback",
            // Gboard se muestra en la tablet aunque el campo de texto este en el monitor.
            Bridge.displayIme(display.displayId, 1)
            Thread.sleep(400)
            if (!display.isValid) return@execute
            if (Apps.all.isEmpty()) Apps.load(app)
            DesktopActivity.seedIfEmpty()
            main.post {
                // La pantalla pudo desaparecer mientras se preparaba (el puente la creo y murio):
                // montar la barra entonces revienta con "display can not be found".
                if (!display.isValid) return@post
                build()
                Dex.showDesktop(display.displayId)
            }
        }
    }

    /** Reaplica la adaptacion (por ejemplo, tras cambiar la escala en ajustes). */
    fun adapt() {
        App.io.execute {
            if (Dex.adapt(display)) {
                Thread.sleep(500)
                main.post { rebuild() }
            }
        }
    }

    fun onDisplayChanged() {
        val now = ctx.resources.displayMetrics.densityDpi
        if (bar != null && now != lastDensity) rebuild()
    }

    fun rebuild() {
        teardown()
        build()
    }

    private fun build() {
        if (bar != null) return
        lastDensity = ctx.resources.displayMetrics.densityDpi
        Windows.taskbarPx = barPx
        Windows.taskbarOnTop = DexPrefs.barOnTop
        Windows.captionPx = capPx
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, barPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (DexPrefs.barOnTop) Gravity.TOP else Gravity.BOTTOM
            title = "SmartDeck barra"
            // Sin esto Android la sube para dejar hueco a la zona de gestos y queda una franja debajo.
            fitInsetsTypes = 0
        }
        val overlay = try {
            ComposeOverlay(ctx).also { it.attach(lp) { BarContent() } }
        } catch (t: Throwable) {
            Log.w("SmartDeck", "barra en pantalla ${display.displayId}: no se pudo montar (${t.message})")
            return
        }
        bar = overlay
        rebuildEdge()
        poller = timer("smartdeck-barra", daemon = true, initialDelay = 300, period = 300) { poll() }
    }

    private fun teardown() {
        poller?.cancel()
        poller = null
        closePanel()
        removeCaptions()
        removeEdge()
        bar?.detach()
        bar = null
    }

    fun detach() = teardown()

    /**
     * Estado de las ventanas de esta pantalla (de delante a atras). Mantiene el fondo de
     * escritorio, convierte en ventana lo que se abra a pantalla completa y coloca las barras de
     * titulo. Corre en un hilo aparte.
     */
    private fun poll() {
        val all = Windows.all() ?: return
        val here = all.filter { it.display == display.displayId }
        val mine = here.firstOrNull { it.isDesktop }
        val apps = here.filter { !it.isDesktop }
        val now = System.currentTimeMillis()
        Windows.captionPx = capPx
        if (mine == null) {
            if (now - lastDesktop > 3500) {
                lastDesktop = now
                deskReady = -1
                main.post { Dex.showDesktop(display.displayId) }
            }
        } else {
            val covered = apps.any { it.visible && !it.windowed }
            if (deskReady != mine.taskId || (!mine.visible && !covered && now - lastDesktop > 3500)) {
                // Fondo no enfocable (tocarlo no lo trae delante de las ventanas), inicio de HyperOS
                // oculto en esta pantalla y las apps por encima.
                lastDesktop = now
                if (Bridge.wm("deskinit ${mine.taskId}") == "ok") deskReady = mine.taskId
            }
        }
        // Lo que se abra por otra via (un enlace, una notificacion) llega a pantalla completa:
        // se convierte en ventana una vez; si luego el usuario la quiere a pantalla completa, se respeta.
        for (w in apps) {
            if (w.visible && w.mode == Win.FULLSCREEN && converted.add(w.taskId)) {
                Windows.place(w, Windows.cascade(app, display.displayId, cascade++))
            }
        }
        // En una pantalla externa (o la virtual) no hay escala de HyperOS: cualquier ventana,
        // libre o multiventana, tiene barras de titulo.
        val shown = if (capPx > 0) apps.filter { it.visible && it.windowed } else emptyList()
        main.post {
            opened.keys.retainAll(apps.map { it.pkg }.toSet())
            for (w in apps.asReversed()) if (w.pkg !in opened) opened[w.pkg] = openedCount++
            windows.value = apps
            syncCaptions(shown)
        }
    }

    // ------------------------------------------------------------------ borde de retorno del raton

    /** Franja en el borde del monitor por la que el raton vuelve a la tablet. */
    fun rebuildEdge() {
        removeEdge()
        val v = View(ctx)
        v.setOnHoverListener { _, e -> Dex.edgeHit(e, toExternal = false); false }
        try {
            // Lado contrario al de la tablet: si el monitor esta a la derecha, se vuelve por su borde
            // izquierdo; si esta arriba, por su borde de abajo. Se monta despues de la barra de
            // tareas, asi que queda encima de ella cuando comparten borde.
            ctx.getSystemService(WindowManager::class.java)
                .addView(v, Dex.edgeParams(Dex.returnSide))
            edge = v
        } catch (_: Exception) {
        }
    }

    private fun removeEdge() {
        val v = edge ?: return
        edge = null
        try {
            ctx.getSystemService(WindowManager::class.java).removeViewImmediate(v)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ barras de titulo

    /**
     * Barra de titulo de una ventana del monitor. Android no deja dibujar dentro de las ventanas
     * de otras apps, asi que es una capa propia pegada justo encima de la ventana: icono y nombre,
     * arrastre para moverla, y minimizar, maximizar y cerrar.
     */
    private inner class Caption(first: Win) {
        val win = mutableStateOf(first)
        val active = mutableStateOf(false)
        val lp = overlayParams(first.bounds.left, first.bounds.top - capPx, first.bounds.width(), capPx, "SmartDeck título")
        val overlay = ComposeOverlay(ctx).also { it.attach(lp) { CaptionContent(this) } }

        fun move(w: Win, isActive: Boolean) {
            win.value = w
            active.value = isActive
            val b = w.bounds
            if (lp.x != b.left || lp.y != b.top - capPx || lp.width != b.width() || lp.height != capPx) {
                lp.x = b.left
                lp.y = b.top - capPx
                lp.width = b.width()
                lp.height = capPx
                overlay.update(lp)
            }
        }
    }

    private fun overlayParams(x: Int, y: Int, w: Int, h: Int, name: String, touchable: Boolean = true) =
        WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            title = name
            fitInsetsTypes = 0
        }

    /**
     * Iguala las barras de titulo a las ventanas visibles ([shown], de delante a atras). Una
     * ventana cuyo titulo quedaria tapado por otra que esta delante no lo muestra: la capa se
     * pintaria por encima de esa otra ventana.
     */
    private fun syncCaptions(shown: List<Win>) {
        if (dragging || bar == null) return
        val keep = HashSet<Int>()
        val above = ArrayList<Rect>()
        for ((index, w) in shown.withIndex()) {
            val b = w.bounds
            val cap = Rect(b.left, b.top - capPx, b.right, b.top)
            if (above.none { Rect.intersects(it, cap) }) {
                keep.add(w.taskId)
                val c = captions[w.taskId]
                if (c == null) {
                    try {
                        captions[w.taskId] = Caption(w).also { it.active.value = index == 0 }
                    } catch (t: Throwable) {
                        Log.w("SmartDeck", "titulo de ${w.component}: ${t.message}")
                    }
                } else c.move(w, index == 0)
            }
            above.add(Rect(b.left, b.top - capPx, b.right, b.bottom))
        }
        val gone = captions.keys - keep
        for (id in gone) captions.remove(id)?.overlay?.detach()
        val top = shown.firstOrNull()
        placeGrip(if (top != null && top.taskId in keep && !Windows.isMaximized(app, top)) top else null)
    }

    /**
     * Cierra una ventana sin esperas: su barra de titulo y el tirador se quitan en el acto, y la
     * orden va por la cola rapida de Dex, no detras de lo que este haciendo la app.
     */
    private fun closeWindow(w: Win) {
        captions.remove(w.taskId)?.overlay?.detach()
        placeGrip(null)
        Dex.quick { Windows.close(w) }
    }

    private fun removeCaptions() {
        captions.values.forEach { it.overlay.detach() }
        captions.clear()
        placeGrip(null)
        hideGhost()
        dragging = false
    }

    /** Tirador en la esquina inferior derecha de la ventana de delante, para cambiarle el tamano. */
    private fun placeGrip(w: Win?) {
        gripWin = w
        if (w == null) {
            grip?.detach()
            grip = null
            gripParams = null
            return
        }
        val side = (18 * density).toInt()
        val inset = (5 * density).toInt()
        val x = w.bounds.right - inset
        val y = w.bounds.bottom - inset
        val lp = gripParams
        if (lp != null && grip != null) {
            if (lp.x != x || lp.y != y) {
                lp.x = x
                lp.y = y
                grip?.update(lp)
            }
            return
        }
        val fresh = overlayParams(x, y, side, side, "SmartDeck tamaño")
        gripParams = fresh
        grip = ComposeOverlay(ctx).also { it.attach(fresh) { GripContent() } }
    }

    private fun showGhost(r: Rect) {
        ghostRect.value = Rect(r)
        if (ghost != null) return
        val lp = overlayParams(
            0, 0, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            "SmartDeck contorno", touchable = false,
        )
        ghost = ComposeOverlay(ctx).also {
            it.attach(lp) {
                val r0 = ghostRect.value
                val tint = accent
                Canvas(Modifier.fillMaxSize()) {
                    val origin = Offset(r0.left.toFloat(), r0.top.toFloat())
                    val size = Size(r0.width().toFloat(), r0.height().toFloat())
                    val radius = CornerRadius(8.dp.toPx())
                    drawRoundRect(tint.copy(alpha = 0.16f), origin, size, radius)
                    drawRoundRect(tint.copy(alpha = 0.9f), origin, size, radius, style = Stroke(2.dp.toPx()))
                }
            }
        }
    }

    private fun hideGhost() {
        ghost?.detach()
        ghost = null
    }

    /** Termina un arrastre: aplica [target] (rectangulo de la app) a la ventana y suelta el bloqueo. */
    private fun finishDrag(w: Win, target: Rect?) {
        hideGhost()
        if (target == null) {
            dragging = false
            return
        }
        // La barra de titulo salta ya a su sitio; la ventana la sigue en cuanto responde el sistema.
        captions[w.taskId]?.let { c ->
            c.lp.x = target.left
            c.lp.y = target.top - capPx
            c.lp.width = target.width()
            c.overlay.update(c.lp)
        }
        io {
            Windows.place(w, target)
            Thread.sleep(120)
            main.post { dragging = false }
        }
    }

    /** Si el puntero ([x], [y] en px de pantalla) esta en un borde, el rectangulo al que se ajustaria la ventana. */
    private fun snapTarget(x: Float, y: Float): Rect? {
        val area = Windows.workArea(app, display.displayId)
        val edge = 10 * density
        return when {
            y <= area.top + edge / 2 -> Windows.maxRect(app, display.displayId)
            x <= area.left + edge -> Windows.slotRect(display.displayId, area, Layout.COLS2.slots[0])
            x >= area.right - edge -> Windows.slotRect(display.displayId, area, Layout.COLS2.slots[1])
            else -> null
        }
    }

    @Composable
    private fun CaptionContent(c: Caption) {
        val w = c.win.value
        val active = c.active.value
        val entry = remember(w.pkg) { Apps.byPackage(w.pkg) }
        val shape = RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp)
        Row(
            Modifier.fillMaxSize().clip(shape).background(if (active) Color(0xFF26262B) else Color(0xF21B1B1F))
                .border(1.dp, Line, shape)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { val cur = c.win.value; io { Windows.toggleMaximize(app, cur) } },
                        onTap = { val cur = c.win.value; io { Windows.activate(cur) } },
                    )
                }
                .pointerInput(Unit) {
                    var base = Rect()
                    var moved = Offset.Zero
                    var pointer = Offset.Zero
                    var target: Rect? = null
                    detectDragGestures(
                        onDragStart = { at ->
                            val cur = c.win.value
                            dragging = true
                            moved = Offset.Zero
                            pointer = Offset(c.lp.x + at.x, c.lp.y + at.y)
                            base = Rect(cur.bounds)
                            if (Windows.isMaximized(app, cur)) {
                                // Al arrastrar una ventana maximizada vuelve a un tamano normal bajo el puntero.
                                val normal = Windows.cascade(app, display.displayId, 0)
                                val left = (pointer.x - normal.width() / 2f).toInt()
                                base = Rect(left, cur.bounds.top, left + normal.width(), cur.bounds.top + normal.height())
                            }
                            target = null
                            io { Windows.activate(cur) }
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            moved += amount
                            val px = pointer.x + moved.x
                            val py = pointer.y + moved.y
                            val area = Windows.workArea(app, display.displayId)
                            val free = Rect(base)
                            free.offset(moved.x.toInt(), moved.y.toInt())
                            // La barra de titulo no puede salirse por arriba ni perderse bajo la barra de tareas.
                            val minTop = area.top + capPx
                            val maxTop = area.bottom - capPx
                            if (free.top < minTop) free.offset(0, minTop - free.top)
                            if (free.top > maxTop) free.offset(0, maxTop - free.top)
                            target = snapTarget(px, py) ?: free
                            target?.let { showGhost(it) }
                        },
                        onDragEnd = { finishDrag(c.win.value, target) },
                        onDragCancel = { finishDrag(c.win.value, null) },
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(10.dp))
            val bmp = remember(w.pkg) { entry?.let { Apps.icon(it) } }
            if (bmp != null) Image(bmp, null, Modifier.size(18.dp)) else Box(Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            BasicText(
                entry?.label ?: w.pkg,
                Modifier.weight(1f),
                style = TextStyle(color = if (active) TextMain else TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            CaptionButton("–") { val cur = c.win.value; io { Windows.minimize(cur) } }
            CaptionButton("▢") { val cur = c.win.value; io { Windows.toggleMaximize(app, cur) } }
            CaptionButton("✕", danger = true) { closeWindow(c.win.value) }
            Spacer(Modifier.width(4.dp))
        }
    }

    @Composable
    private fun CaptionButton(glyph: String, danger: Boolean = false, onClick: () -> Unit) {
        var hover by remember { mutableStateOf(false) }
        Box(
            Modifier.size(width = 38.dp, height = 26.dp).clip(RoundedCornerShape(7.dp))
                .background(if (!hover) Color.Transparent else if (danger) Color(0xFFE5484D) else Color(0x29FFFFFF))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Enter) hover = true
                            if (event.type == PointerEventType.Exit) hover = false
                        }
                    }
                }
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(glyph, style = TextStyle(color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold))
        }
    }

    @Composable
    private fun GripContent() {
        val tint = TextDim
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                var base = Rect()
                var moved = Offset.Zero
                var target: Rect? = null
                var who: Win? = null
                detectDragGestures(
                    onDragStart = {
                        who = gripWin
                        dragging = true
                        moved = Offset.Zero
                        base = Rect(who?.bounds ?: Rect())
                        target = null
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        moved += amount
                        val area = Windows.workArea(app, display.displayId)
                        val minW = (360 * density).toInt()
                        val minH = (240 * density).toInt()
                        val r = Rect(base)
                        r.right = (base.right + moved.x.toInt()).coerceIn(base.left + minW, maxOf(base.left + minW, area.right))
                        r.bottom = (base.bottom + moved.y.toInt()).coerceIn(base.top + minH, maxOf(base.top + minH, area.bottom))
                        target = r
                        showGhost(r)
                    },
                    onDragEnd = { who?.let { finishDrag(it, target) } ?: finishDrag(Win(-1, "", Rect(), 1f, 0), null) },
                    onDragCancel = { hideGhost(); dragging = false },
                )
            }
        ) {
            // Tres rayitas en diagonal, como el tirador de una ventana de escritorio.
            val s = size.minDimension
            for (i in 1..3) {
                val d = s * i / 4f
                drawLine(tint, Offset(s - d, s - 2f), Offset(s - 2f, s - d), strokeWidth = 2f)
            }
        }
    }

    private fun io(block: () -> Unit) = App.io.execute(block)

    // ------------------------------------------------------------------ acciones

    private fun launch(e: AppEntry) {
        closePanel()
        Dex.launch(ctx, e, display.displayId)
    }

    /** Clic en un icono de la barra: abrir, traer al frente, o minimizar si ya era la ventana activa. */
    private fun activate(e: AppEntry) {
        val w = windows.value.firstOrNull { it.pkg == e.pkg }
        if (w == null) {
            launch(e)
            return
        }
        io { if (w.visible && w.focused) Windows.minimize(w) else Windows.activate(w) }
    }

    private fun openPanel(kind: Panel) {
        closePanel()
        if (kind == Panel.START) App.io.execute { Apps.load(app) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "SmartDeck menú"
            fitInsetsTypes = 0
        }
        val d = ComposeOverlay(ctx)
        d.attach(
            lp,
            onKey = { e ->
                if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (e.action == KeyEvent.ACTION_UP) closePanel()
                    true
                } else {
                    false
                }
            },
        ) { PanelHost(kind) }
        panel = d
        open.value = kind
    }

    private fun closePanel() {
        panel?.detach()
        panel = null
        open.value = Panel.NONE
    }

    private fun toggle(kind: Panel) {
        if (open.value == kind) closePanel() else openPanel(kind)
    }

    // ------------------------------------------------------------------ barra

    @Composable
    private fun BarContent() {
        val revision = Apps.revision.intValue
        val prefs = DexPrefs.revision.intValue
        val pinned = remember(revision, prefs) { DexPrefs.pinned() }
        val wins by windows
        val clock by produceState("" to "") {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault())
            val date = SimpleDateFormat("EEE d MMM", Locale.getDefault())
            while (true) {
                val now = Date()
                value = time.format(now) to date.format(now)
                delay(10_000)
            }
        }
        val battery by produceState(batteryState(app)) {
            while (true) {
                delay(30_000)
                value = batteryState(app)
            }
        }
        val wifi by produceState(wifiState(app)) {
            while (true) {
                delay(5_000)
                value = wifiState(app)
            }
        }
        val volume by produceState(Audio.volume(app)) {
            while (true) {
                delay(2_000)
                value = Audio.volume(app)
            }
        }
        val extra = wins.filter { w -> pinned.none { it.pkg == w.pkg } }.distinctBy { it.pkg }
            .sortedBy { opened[it.pkg] ?: Long.MAX_VALUE }.mapNotNull { Apps.byPackage(it.pkg) }
        Box(Modifier.fillMaxSize().background(BarColor).border(1.dp, Line).padding(horizontal = 10.dp)) {
            Row(
                Modifier.align(if (DexPrefs.barCentered) Alignment.Center else Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Boton de aplicaciones: rejilla de puntos.
                BarButton(active = open.value == Panel.START, onClick = { toggle(Panel.START) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(3) {
                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                repeat(3) { Box(Modifier.size(4.dp).clip(CircleShape).background(TextMain)) }
                            }
                        }
                    }
                }
                Separator()
                for (e in pinned) BarApp(e, wins.firstOrNull { it.pkg == e.pkg })
                if (extra.isNotEmpty() && pinned.isNotEmpty()) Separator()
                for (e in extra) BarApp(e, wins.firstOrNull { it.pkg == e.pkg })
            }
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                // Raton y teclado a la tablet, a un clic (y Alt + º desde el teclado).
                BarIconButton(R.drawable.ic_dex_tablet, "Ratón y teclado a la tablet") { Dex.pointerTo(false, force = true) }
                // Salir: del escritorio virtual a la tablet; un monitor pasa a duplicar la tablet.
                val virtual = display.displayId == Dex.virtualId
                BarIconButton(
                    if (virtual) R.drawable.ic_dex_exit else R.drawable.ic_dex_mirror,
                    if (virtual) "Salir del escritorio" else "Duplicar la tablet en este monitor",
                ) { Dex.exitDesktop(display.displayId) }
                Separator()
                // Bandeja: Wi-Fi, sonido y bateria. Un clic abre su panel.
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(if (open.value == Panel.TRAY) Color(0x33FFFFFF) else Color.Transparent)
                        .clickable { toggle(Panel.TRAY) }.padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WifiIcon(wifi, Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    VolumeIcon(volume, Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    BatteryIcon(battery, Modifier.size(width = 24.dp, height = 18.dp))
                    Spacer(Modifier.width(5.dp))
                    BasicText("${battery.percent} %", style = TextStyle(color = TextDim, fontSize = 12.sp))
                }
                Spacer(Modifier.width(4.dp))
                BarButton(active = open.value == Panel.QUICK, onClick = { toggle(Panel.QUICK) }) {
                    Image(
                        rememberVectorPainter(Icons.Filled.Menu), null, Modifier.size(20.dp),
                        colorFilter = ColorFilter.tint(TextMain),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable { io { Windows.showDesktop(display.displayId) } }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    BasicText(clock.first, style = TextStyle(color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.Medium))
                    BasicText(clock.second, style = TextStyle(color = TextDim, fontSize = 11.sp))
                }
            }
        }
    }

    @Composable
    private fun Separator() {
        Spacer(Modifier.width(6.dp))
        Box(Modifier.width(1.dp).height(24.dp).background(Line))
        Spacer(Modifier.width(6.dp))
    }

    /**
     * Boton de icono de la barra, con su nombre en un globo al pasar el raton por encima (y al
     * mantenerlo pulsado con el dedo).
     */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun BarIconButton(icon: Int, label: String, onClick: () -> Unit) {
        var hover by remember { mutableStateOf(false) }
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (hover) Color(0x24FFFFFF) else Color.Transparent)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                when (e.type) {
                                    androidx.compose.ui.input.pointer.PointerEventType.Enter -> hover = true
                                    androidx.compose.ui.input.pointer.PointerEventType.Exit -> hover = false
                                }
                            }
                        }
                    }
                    .combinedClickable(onClick = { hover = false; onClick() }, onLongClick = { hover = true }),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    androidx.compose.ui.res.painterResource(icon), label, Modifier.size(20.dp),
                    colorFilter = ColorFilter.tint(TextMain),
                )
            }
            if (hover) {
                // El globo va hacia dentro de la pantalla: encima si la barra esta abajo, debajo si esta arriba.
                Popup(
                    alignment = if (DexPrefs.barOnTop) Alignment.BottomCenter else Alignment.TopCenter,
                    offset = androidx.compose.ui.unit.IntOffset(0, if (DexPrefs.barOnTop) 56 else -56),
                ) {
                    BasicText(
                        label,
                        Modifier.clip(RoundedCornerShape(8.dp)).background(PanelColor).border(1.dp, Line, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        style = TextStyle(color = TextMain, fontSize = 12.sp),
                    )
                }
            }
        }
    }

    @Composable
    private fun BarButton(active: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) Color(0x33FFFFFF) else Color.Transparent)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { content() }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun BarApp(e: AppEntry, w: Win?) {
        val menu = {
            contextApp = e
            openPanel(Panel.CONTEXT)
        }
        val active = w != null && w.visible && w.focused
        Column(
            Modifier.padding(horizontal = 3.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) Color(0x24FFFFFF) else Color.Transparent)
                .onSecondaryClick(menu)
                .combinedClickable(onClick = { activate(e) }, onLongClick = menu)
                .padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val bmp = remember(e.key) { Apps.icon(e) }
            val side = (DexPrefs.barSize - 18).coerceIn(24, 48).dp
            if (bmp != null) Image(bmp, e.label, Modifier.size(side)) else Box(Modifier.size(side))
            Spacer(Modifier.height(2.dp))
            // Raya bajo el icono: ancha si la ventana esta a la vista, corta si esta minimizada.
            Box(
                Modifier.size(width = if (w?.visible == true) 16.dp else 6.dp, height = 3.dp).clip(CircleShape)
                    .background(if (w != null) accent else Color.Transparent)
            )
        }
    }

    // ------------------------------------------------------------------ menus

    @Composable
    private fun PanelHost(kind: Panel) {
        val edgePad = (DexPrefs.barSize + 10).dp
        val top = DexPrefs.barOnTop
        val alignment = when (kind) {
            Panel.QUICK, Panel.TRAY -> if (top) Alignment.TopEnd else Alignment.BottomEnd
            else -> if (top) Alignment.TopStart else Alignment.BottomStart
        }
        Box(
            Modifier.fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, indication = null) { closePanel() }
                .padding(PaddingValues(start = 10.dp, end = 10.dp, top = if (top) edgePad else 10.dp, bottom = if (top) 10.dp else edgePad)),
            contentAlignment = alignment,
        ) {
            val shape = RoundedCornerShape(20.dp)
            val frame = Modifier.clip(shape).background(PanelColor).border(1.dp, Line, shape)
                .clickable(remember { MutableInteractionSource() }, indication = null) {}
            when (kind) {
                Panel.START -> StartMenu(frame)
                Panel.QUICK -> QuickPanel(frame)
                Panel.TRAY -> TrayPanel(frame, app, accent) { text ->
                    main.post { android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_LONG).show() }
                }
                Panel.CONTEXT -> ContextMenu(frame)
                Panel.NONE -> {}
            }
        }
    }

    @Composable
    private fun StartMenu(frame: Modifier) {
        var query by remember { mutableStateOf("") }
        val revision = Apps.revision.intValue
        val prefs = DexPrefs.revision.intValue
        val all = remember(revision) { Apps.all }
        val shown = remember(query, all) {
            val q = fold(query.trim())
            if (q.isEmpty()) all else all.filter { it.norm.contains(q) || it.pkg.contains(q) }
        }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(80)
            try {
                focus.requestFocus()
            } catch (_: Exception) {
            }
        }
        Column(frame.width(640.dp).fillMaxHeight(0.74f).padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0x14FFFFFF))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    rememberVectorPainter(Icons.Filled.Search), null, Modifier.size(20.dp),
                    colorFilter = ColorFilter.tint(TextDim),
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) BasicText("Buscar apps", style = TextStyle(color = TextDim, fontSize = 16.sp))
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = TextMain, fontSize = 16.sp),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(shown.size) { i ->
                    val e = shown[i]
                    val pinned = prefs.let { DexPrefs.isPinned(e) }
                    val onDesk = prefs.let { DexPrefs.onDesktop(e) }
                    Column(
                        Modifier.clip(RoundedCornerShape(14.dp)).clickable { launch(e) }.padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val bmp = remember(e.key) { Apps.icon(e) }
                        if (bmp != null) Image(bmp, null, Modifier.size(46.dp)) else Box(Modifier.size(46.dp))
                        Spacer(Modifier.height(5.dp))
                        BasicText(
                            e.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(color = TextMain, fontSize = 12.sp, textAlign = TextAlign.Center),
                        )
                        Row {
                            Tiny(if (pinned) "En barra ✓" else "Barra", pinned) { DexPrefs.togglePin(e) }
                            Tiny(if (onDesk) "Escritorio ✓" else "Escritorio", onDesk) { DexPrefs.toggleDesktop(e) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Tiny(text: String, on: Boolean, onClick: () -> Unit) {
        BasicText(
            text,
            Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 2.dp),
            style = TextStyle(color = if (on) accent else TextDim, fontSize = 10.sp),
        )
    }

    @Composable
    private fun MenuItem(text: String, danger: Boolean = false, onClick: () -> Unit) {
        BasicText(
            text,
            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).clickable {
                closePanel()
                onClick()
            }.padding(horizontal = 12.dp, vertical = 9.dp),
            style = TextStyle(color = if (danger) Color(0xFFFF6B60) else TextMain, fontSize = 14.sp),
        )
    }

    @Composable
    private fun MenuTitle(text: String) {
        BasicText(
            text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = TextStyle(color = TextDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
        )
    }

    /** Menu del icono de una app en la barra (clic derecho o pulsacion larga). */
    @Composable
    private fun ContextMenu(frame: Modifier) {
        val e = contextApp ?: return
        val w = windows.value.firstOrNull { it.pkg == e.pkg }
        Column(frame.width(260.dp).padding(8.dp)) {
            MenuTitle(e.label)
            if (w == null) {
                MenuItem("Abrir") { launch(e) }
            } else {
                if (w.visible) MenuItem("Minimizar") { io { Windows.minimize(w) } }
                else MenuItem("Restaurar") { io { Windows.activate(w) } }
                MenuItem("Maximizar / restaurar tamaño") { io { Windows.activate(w); Windows.toggleMaximize(app, w) } }
                MenuItem("Ajustar a la izquierda") { io { Windows.activate(w); Windows.snap(app, w, Layout.COLS2, 0) } }
                MenuItem("Ajustar a la derecha") { io { Windows.activate(w); Windows.snap(app, w, Layout.COLS2, 1) } }
                MenuItem("Enviar a la tablet") { io { Windows.moveToDisplay(w, Display.DEFAULT_DISPLAY) } }
            }
            MenuItem(if (DexPrefs.isPinned(e)) "Desanclar de la barra" else "Anclar a la barra") { DexPrefs.togglePin(e) }
            if (w != null) MenuItem("Cerrar", danger = true) { closeWindow(w) }
        }
    }

    /** Panel rapido: mosaicos, escritorio, raton, panel tactil y ajustes. */
    @Composable
    private fun QuickPanel(frame: Modifier) {
        val id = display.displayId
        Column(frame.width(300.dp).padding(8.dp)) {
            MenuTitle("Ventanas")
            MenuItem("Mosaico automático") { Actions.tile(app, null, id) }
            MenuItem("2 mitades") { Actions.tile(app, Layout.COLS2, id) }
            MenuItem("3 columnas") { Actions.tile(app, Layout.COLS3, id) }
            MenuItem("1 grande + 2 apiladas") { Actions.tile(app, Layout.MAIN_STACK, id) }
            MenuItem("Cuadrícula 2×2") { Actions.tile(app, Layout.GRID4, id) }
            MenuItem("Mostrar el escritorio") { io { Windows.showDesktop(id) } }
            MenuTitle("Entrada")
            MenuItem(if (Dex.pointerOnExternal) "Ratón y teclado a la tablet  (Alt + º)" else "Ratón y teclado a esta pantalla  (Alt + º)") {
                Dex.togglePointer(id)
            }
            MenuItem("Panel táctil en la tablet") { Touchpad.toggle(app) }
            MenuTitle("Escritorio")
            MenuItem("Cambiar de fondo") { DexPrefs.wallpaper = (DexPrefs.wallpaper + 1) % Wallpapers.presets.size }
            MenuItem("Ajustes de SmartDeck (en la tablet)") {
                app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            MenuItem(if (id == Dex.virtualId) "Salir del escritorio" else "Duplicar la tablet en este monitor", danger = true) {
                Dex.exitDesktop(id)
            }
        }
    }

    /** Abre el menu rapido desde fuera (por ejemplo, clic derecho en el escritorio). */
    fun showQuickPanel() = main.post { openPanel(Panel.QUICK) }
}
