package com.smartdeck.app.dex

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import com.smartdeck.app.App
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Table

/**
 * Escritorio en un monitor que Android no deja usar como escritorio.
 *
 * En Android 16+ los moviles (el Xiaomi 17 Ultra, por ejemplo) ponen los monitores a duplicar
 * la pantalla y el sistema vuelve a ponerlos asi si se cambia el ajuste ("Force enable
 * mirroring"): en esa pantalla no se puede abrir ninguna actividad, ni el escritorio ni las
 * apps. Lo que si admite son capas flotantes. Asi que aqui se tapa el monitor con una capa a
 * pantalla completa y dentro se pinta una pantalla virtual del puente, como la del escritorio
 * virtual (DexHostActivity). Dex ve esa pantalla virtual como un monitor mas y le monta fondo,
 * iconos y barra de tareas, y las apps se abren en ella. Raton y teclado fisicos se asocian a
 * la pantalla virtual igual que a un monitor.
 */
internal class MonitorHost(app: Context, val physical: Display) : SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())
    private val ctx: Context = app.createDisplayContext(physical)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var view: SurfaceView? = null
    private var width = 0
    private var height = 0
    @Volatile
    private var busy = false
    @Volatile
    private var detached = false

    /** Id de la pantalla virtual que se ve en el monitor, o -1 si aun no existe. */
    @Volatile
    var virtualId = -1
        private set

    /** Reintenta mientras el puente arranca. */
    private val retry = object : Runnable {
        override fun run() {
            if (detached || virtualId >= 0) return
            sync()
            if (virtualId < 0) main.postDelayed(this, 2000)
        }
    }

    fun attach() {
        val v = SurfaceView(ctx)
        v.holder.addCallback(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE,
        ).apply {
            title = "SmartDeck monitor"
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        wm.addView(v, lp)
        view = v
        Log.i("SmartDeck", "monitor ${physical.displayId} en modo duplicar: escritorio alojado en una pantalla virtual")
    }

    fun detach() {
        detached = true
        main.removeCallbacks(retry)
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
        val id = virtualId
        virtualId = -1
        if (id >= 0) App.io.execute { if (Bridge.isAlive) Bridge.displayRelease(id) }
    }

    /** La escala elegida cambio: la pantalla virtual se reajusta. */
    fun rescale() = main.post { sync() }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.width = width
        this.height = height
        sync()
        main.removeCallbacks(retry)
        main.postDelayed(retry, 2000)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val id = virtualId
        if (id >= 0 && Bridge.isAlive) App.io.execute { Bridge.displaySurface(id, null) }
    }

    private fun density(w: Int, h: Int): Int {
        val m = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") physical.getRealMetrics(it) }
        return Dex.densityFor(w, h, m.xdpi)
    }

    /** Crea la pantalla virtual al tamano del monitor, o la reajusta (y le devuelve la imagen). */
    private fun sync() {
        if (busy || detached) return
        val surface = view?.holder?.surface ?: return
        if (!surface.isValid || width <= 0 || height <= 0) return
        val w = width
        val h = height
        val id = virtualId
        if (id >= 0) {
            App.io.execute {
                Bridge.displayResize(id, w, h, density(w, h))
                Bridge.displaySurface(id, surface)
            }
            return
        }
        if (!Bridge.isAlive) return
        busy = true
        App.io.execute {
            val out = Bridge.displayCreate(surface, w, h, density(w, h), physical.refreshRate)
            busy = false
            Log.i("SmartDeck", "monitor ${physical.displayId}: pantalla virtual ${w}x$h -> ${out ?: "sin puente"}")
            val newId = out?.takeIf { it.startsWith("ok") }?.substringAfter(' ')?.toIntOrNull() ?: return@execute
            if (detached) {
                Bridge.displayRelease(newId)
                return@execute
            }
            virtualId = newId
            Dex.showDesktop(newId)
            Thread.sleep(600)
            Dex.pointerTo(true, newId)
        }
    }

    companion object {
        private const val MIRROR = "mirror_built_in_display"

        /**
         * El monitor no admite apps (Android lo tiene duplicando la pantalla y no deja cambiarlo).
         * Display.canHostTasks es de Android 16+ y oculto; sin el, se mira el ajuste de duplicar.
         */
        fun needed(app: Context, d: Display): Boolean {
            if (d.flags and Display.FLAG_PRESENTATION == 0) return false
            if (d.name.startsWith("SmartDesk")) return false
            val canHost = runCatching { d.javaClass.getMethod("canHostTasks").invoke(d) as Boolean }.getOrNull()
            if (canHost != null) return !canHost
            return Sys.get(app, Table.SECURE, MIRROR) == "1"
        }
    }
}
