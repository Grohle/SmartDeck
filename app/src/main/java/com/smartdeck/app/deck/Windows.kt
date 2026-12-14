package com.smartdeck.app.deck

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import com.smartdeck.app.App
import com.smartdeck.app.bridge.Bridge
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tarea de una app tal como la ve el gestor de ventanas. Hay dos clases de ventana:
 *  - "libre" de HyperOS (modo 5), la de la tablet: HyperOS la dibuja reducida por [scale] desde
 *    su esquina superior izquierda, asi que lo que se ve es bounds * scale ([visual]);
 *  - multiventana de Android (modo 6), la del monitor: a tamano real y sin que HyperOS la
 *    recoloque por su cuenta. La barra de titulo la pone SmartDeck.
 */
class Win(
    val taskId: Int,
    val component: String,
    val bounds: Rect,
    val scale: Float,
    val display: Int,
    val visible: Boolean = true,
    val focused: Boolean = false,
    val mode: Int = FREEFORM,
) {
    val pkg: String get() = component.substringBefore('/')

    /** Es el fondo de escritorio de SmartDeck, no una app. */
    val isDesktop: Boolean get() = component.endsWith(".dex.DesktopActivity")
    val freeform: Boolean get() = mode == FREEFORM

    /** Es una ventana (de cualquiera de las dos clases) y no una app a pantalla completa. */
    val windowed: Boolean get() = mode == FREEFORM || mode == WINDOW
    val visual: Rect
        get() = if (!freeform) Rect(bounds) else Rect(
            bounds.left,
            bounds.top,
            bounds.left + (bounds.width() * scale).roundToInt(),
            bounds.top + (bounds.height() * scale).roundToInt(),
        )

    companion object {
        const val FULLSCREEN = 1
        const val FREEFORM = 5
        const val WINDOW = 6
    }
}

/** Un hueco de un mosaico, en fracciones (0..1) del area de trabajo. */
class Slot(val l: Float, val t: Float, val r: Float, val b: Float)

enum class Layout(val label: String, val slots: List<Slot>) {
    FULL("Maximizar", listOf(Slot(0f, 0f, 1f, 1f))),
    COLS2("2 mitades", listOf(Slot(0f, 0f, .5f, 1f), Slot(.5f, 0f, 1f, 1f))),
    COLS3("3 columnas", listOf(Slot(0f, 0f, 1 / 3f, 1f), Slot(1 / 3f, 0f, 2 / 3f, 1f), Slot(2 / 3f, 0f, 1f, 1f))),
    MAIN_STACK("1 grande + 2 apiladas", listOf(Slot(0f, 0f, .56f, 1f), Slot(.56f, 0f, 1f, .5f), Slot(.56f, .5f, 1f, 1f))),
    CENTER_WIDE("Centro ancho + 2 laterales", listOf(Slot(0f, 0f, .25f, 1f), Slot(.25f, 0f, .75f, 1f), Slot(.75f, 0f, 1f, 1f))),
    GRID4("Cuadrícula 2×2", listOf(Slot(0f, 0f, .5f, .5f), Slot(.5f, 0f, 1f, .5f), Slot(0f, .5f, .5f, 1f), Slot(.5f, .5f, 1f, 1f)));

    companion object {
        /** Mosaico por defecto segun cuantas ventanas haya. */
        fun forCount(n: Int): Layout = when {
            n <= 1 -> FULL
            n == 2 -> COLS2
            n == 3 -> COLS3
            else -> GRID4
        }
    }
}

/**
 * Gestion de ventanas a traves del puente, que usa el organizador de ventanas del sistema
 * (ver Daemon.wm). Todas las funciones bloquean un instante: llamarlas fuera del hilo principal.
 */
object Windows {
    private const val GAP = 10

    /** Separacion entre ventanas en el monitor: casi pegadas, como al ajustar ventanas en un PC. */
    private const val GAP_EXTERNAL = 2

    /** Espacio que se deja abajo en la tablet para el dock del modo escritorio, en px. */
    var dockReserve: Int
        get() = App.prefs.getInt("dockReserve", 200)
        set(v) = App.prefs.edit().putInt("dockReserve", v).apply()

    /** Alto de la barra de tareas de SmartDeck en una pantalla externa, en px de esa pantalla. Lo fija la barra. */
    @Volatile
    var taskbarPx: Int = 0

    /** La barra de tareas del monitor esta arriba en vez de abajo. */
    @Volatile
    var taskbarOnTop: Boolean = false

    /** Alto de la barra de titulo que SmartDeck dibuja sobre cada ventana del monitor, en px. Lo fija la barra. */
    @Volatile
    var captionPx: Int = 0

    /** Posicion visible que tenia cada ventana antes de maximizarla, para poder restaurarla. */
    private val beforeMaximize = HashMap<Int, Rect>()

    private fun external(display: Int) = display != Display.DEFAULT_DISPLAY

    /**
     * Area util de una pantalla en px. En la tablet, bajo la barra de estado y sobre el dock.
     * En el monitor, todo menos la barra de tareas; ahi cada hueco incluye la barra de titulo
     * de la ventana (ver [inner]).
     */
    fun workArea(ctx: Context, display: Int = Display.DEFAULT_DISPLAY): Rect {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(display) ?: dm.getDisplay(Display.DEFAULT_DISPLAY)
        val size = android.graphics.Point().also { @Suppress("DEPRECATION") d.getRealSize(it) }
        if (external(display)) {
            return if (taskbarOnTop) Rect(0, taskbarPx, size.x, size.y) else Rect(0, 0, size.x, size.y - taskbarPx)
        }
        val res = ctx.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        val status = if (id != 0) res.getDimensionPixelSize(id) else 90
        return Rect(GAP, status + GAP / 2, size.x - GAP, size.y - dockReserve)
    }

    /** Todas las tareas de apps (visibles o minimizadas) de todas las pantallas. Null si no hay puente. */
    private class Order(val active: Long, val z: Int)

    fun all(): List<Win>? {
        val out = Bridge.wm("list") ?: return null
        if (out.startsWith("ERR")) return emptyList()
        val list = ArrayList<Pair<Win, Order>>()
        for (line in out.lineSequence()) {
            val f = line.split(';')
            if (f.size < 8) continue
            val b = f[5].split(',').mapNotNull { it.toIntOrNull() }
            if (b.size != 4) continue
            list.add(
                Win(
                    taskId = f[0].toIntOrNull() ?: continue,
                    component = f[7],
                    bounds = Rect(b[0], b[1], b[2], b[3]),
                    scale = f[6].toFloatOrNull()?.takeIf { it > 0.05f } ?: 1f,
                    display = f[1].toIntOrNull() ?: 0,
                    visible = f[2] == "1",
                    focused = f[3] == "1",
                    mode = f[4].toIntOrNull() ?: Win.FREEFORM,
                ) to Order(f.getOrNull(8)?.toLongOrNull() ?: 0L, f.getOrNull(9)?.toIntOrNull() ?: -1)
            )
        }
        // De delante a atras. La lista de tareas del sistema no va en el orden de la pantalla
        // (HyperOS agrupa las ventanas del escritorio aparte) y una ventana de delante perdia su
        // barra de titulo "tapada" por la de detras. El puente da la posicion de su ventana en la
        // pila que se compone (exacta); si no la sabe (minimizada, puente antiguo), cuenta la
        // ultima vez que se activo.
        return list.sortedWith(
            compareBy<Pair<Win, Order>>({ if (it.second.z < 0) Int.MAX_VALUE else it.second.z }, { -it.second.active })
        ).map { it.first }
    }

    /** Ventanas visibles, de izquierda a derecha y de arriba abajo. Null si no hay puente. */
    fun list(): List<Win>? =
        all()?.filter { it.visible && it.windowed }
            ?.sortedWith(compareBy({ it.visual.centerX() / 200 }, { it.visual.centerY() }))

    /** Del hueco completo (marco) al rectangulo de la app: en el monitor se descuenta la barra de titulo. */
    fun inner(display: Int, frame: Rect): Rect =
        if (external(display)) Rect(frame.left, frame.top + captionPx, frame.right, frame.bottom) else frame

    /** Del rectangulo de la app al marco completo, con su barra de titulo. */
    fun outer(display: Int, window: Rect): Rect =
        if (external(display)) Rect(window.left, window.top - captionPx, window.right, window.bottom) else window

    /** Id de la tarea con el foco, o null. */
    fun focusedTask(): Int? = all()?.firstOrNull { it.focused }?.taskId

    /** Rectangulo de la app para un hueco de mosaico de esa pantalla. */
    fun slotRect(display: Int, area: Rect, s: Slot): Rect {
        val gap = if (external(display)) GAP_EXTERNAL else GAP
        val l = area.left + (area.width() * s.l).roundToInt()
        val t = area.top + (area.height() * s.t).roundToInt()
        val r = area.left + (area.width() * s.r).roundToInt()
        val b = area.top + (area.height() * s.b).roundToInt()
        // Media separacion por lado, para que entre ventanas quede la separacion completa.
        val hl = if (s.l > 0f) gap / 2 else 0
        val ht = if (s.t > 0f) gap / 2 else 0
        val hr = if (s.r < 1f) gap / 2 else 0
        val hb = if (s.b < 1f) gap / 2 else 0
        return inner(display, Rect(l + hl, t + ht, r - hr, b - hb))
    }

    /** Coloca una ventana para que ocupe en pantalla exactamente [target]. */
    fun place(w: Win, target: Rect) {
        if (external(w.display)) {
            // Monitor: ventana multiventana a tamano real. "win" la convierte si aun no lo es.
            Bridge.wm("win ${w.taskId} ${target.left} ${target.top} ${target.right} ${target.bottom}")
            return
        }
        if (!w.freeform) Bridge.wm("mode ${w.taskId} ${Win.FREEFORM}")
        val right = target.left + (target.width() / w.scale).roundToInt()
        val bottom = target.top + (target.height() / w.scale).roundToInt()
        Bridge.wm("bounds ${w.taskId} ${target.left} ${target.top} $right $bottom")
    }

    /** Rectangulo para una ventana nueva en esa pantalla: amplio y apaisado, en cascada. */
    fun cascade(ctx: Context, display: Int, index: Int): Rect {
        val area = workArea(ctx, display)
        val w = (area.width() * 0.62f).toInt()
        val h = (area.height() * 0.78f).toInt()
        val step = (index % 5) * (captionPx + 10)
        val left = area.left + (area.width() - w) / 2 - 2 * (captionPx + 10) + step
        val top = area.top + (area.height() - h) / 2 - (captionPx + 10) + step
        return inner(display, Rect(left, top, left + w, top + h))
    }

    /**
     * Coloca [wins] (todas de la misma pantalla) en los huecos de [layout], en orden. Tras
     * mover, relee la escala por si HyperOS la cambio y corrige una vez.
     */
    fun apply(ctx: Context, layout: Layout, wins: List<Win>): Int {
        val n = minOf(layout.slots.size, wins.size)
        if (n == 0) return 0
        val area = workArea(ctx, wins[0].display)
        val targets = (0 until n).associate { wins[it].taskId to slotRect(wins[0].display, area, layout.slots[it]) }
        for (i in 0 until n) place(wins[i], targets.getValue(wins[i].taskId))
        Thread.sleep(300)
        val after = list() ?: return n
        for (w in after) {
            val t = targets[w.taskId] ?: continue
            val v = w.visual
            if (abs(v.right - t.right) > 6 || abs(v.bottom - t.bottom) > 6) place(w, t)
        }
        return n
    }

    /** Pantalla sobre la que actuar: la de la ventana con foco, o la que mas ventanas tenga. */
    private fun activeDisplay(wins: List<Win>): Int {
        wins.firstOrNull { it.focused }?.let { return it.display }
        return wins.groupBy { it.display }.maxByOrNull { it.value.size }?.key ?: Display.DEFAULT_DISPLAY
    }

    /** Mosaico automatico de las ventanas visibles de una pantalla. Devuelve un texto para mostrar. */
    fun autoTile(ctx: Context, layout: Layout? = null, display: Int? = null): String {
        val all = list() ?: return "El puente no está en marcha; SmartDeck está intentando arrancarlo"
        if (all.isEmpty()) return "No hay ventanas libres abiertas"
        val target = display ?: activeDisplay(all)
        val wins = all.filter { it.display == target }
        if (wins.isEmpty()) return "No hay ventanas en esa pantalla"
        val use = layout ?: Layout.forCount(wins.size)
        val n = apply(ctx, use, wins)
        return "${use.label}: $n ventana${if (n == 1) "" else "s"}"
    }

    /** Lleva una ventana a un hueco concreto de un mosaico. */
    fun snap(ctx: Context, w: Win, layout: Layout, slot: Int): Rect {
        beforeMaximize.remove(w.taskId)
        val target = slotRect(w.display, workArea(ctx, w.display), layout.slots[slot])
        place(w, target)
        return target
    }

    /** Lleva la ventana con el foco a un hueco concreto de un mosaico. */
    fun snapFocused(ctx: Context, layout: Layout, slot: Int): String {
        val wins = list() ?: return "El puente no está en marcha"
        val w = wins.firstOrNull { it.focused } ?: return "La ventana activa no es una ventana"
        if (layout == Layout.FULL) toggleMaximize(ctx, w) else snap(ctx, w, layout, slot)
        return layout.label
    }

    /**
     * Maximiza (ocupando el area util, sin tapar la barra) o devuelve la ventana a como estaba.
     * Devuelve el rectangulo en el que queda.
     */
    fun toggleMaximize(ctx: Context, w: Win): Rect {
        val area = maxRect(ctx, w.display)
        val v = w.visual
        return if (isMaximized(ctx, w)) {
            val back = beforeMaximize.remove(w.taskId)
                ?: Rect(area.left + area.width() / 6, area.top + area.height() / 8, area.right - area.width() / 6, area.bottom - area.height() / 8)
            place(w, back)
            back
        } else {
            beforeMaximize[w.taskId] = v
            place(w, area)
            area
        }
    }

    /** Lo que se recuerda para "restaurar tamano" al arrastrar una ventana maximizada. */
    fun forgetMaximized(w: Win) {
        beforeMaximize.remove(w.taskId)
    }

    /**
     * Mueve o cambia el tamano de una ventana del monitor al momento, sin comprobar despues: es
     * lo que se manda en cada fotograma mientras se arrastra.
     */
    fun moveNow(taskId: Int, r: Rect) {
        val res = Bridge.wm("move $taskId ${r.left} ${r.top} ${r.right} ${r.bottom}")
        if (res == null || res.startsWith("ERR")) Bridge.wm("bounds $taskId ${r.left} ${r.top} ${r.right} ${r.bottom}")
    }

    /** Rectangulo de una ventana maximizada: toda el area util, sin tapar la barra de tareas. */
    fun maxRect(ctx: Context, display: Int): Rect = slotRect(display, workArea(ctx, display), Layout.FULL.slots[0])

    fun isMaximized(ctx: Context, w: Win): Boolean {
        val area = maxRect(ctx, w.display)
        val v = w.visual
        return abs(v.left - area.left) < 12 && abs(v.top - area.top) < 12 &&
            abs(v.right - area.right) < 12 && abs(v.bottom - area.bottom) < 12
    }

    fun minimize(w: Win) {
        Bridge.wm("hide ${w.taskId}")
    }

    /** Restaura si estaba minimizada y la trae al frente. */
    fun activate(w: Win) {
        Bridge.wm(if (w.visible) "front ${w.taskId}" else "show ${w.taskId}")
    }

    fun close(w: Win) {
        beforeMaximize.remove(w.taskId)
        Bridge.wm("close ${w.taskId}")
    }

    fun moveToDisplay(w: Win, display: Int) {
        beforeMaximize.remove(w.taskId)
        Bridge.wm("display ${w.taskId} $display")
    }

    /** Minimiza todo lo visible de una pantalla; si ya no habia nada visible, lo restaura. */
    fun showDesktop(display: Int) {
        // El fondo del escritorio es una tarea de la propia app: no cuenta como ventana.
        val wins = all()?.filter { it.display == display && !it.isDesktop } ?: return
        val visible = wins.filter { it.visible }
        if (visible.isNotEmpty()) visible.forEach { minimize(it) } else wins.forEach { activate(it) }
    }
}
