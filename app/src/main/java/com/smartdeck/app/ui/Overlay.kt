package com.smartdeck.app.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.smartdeck.app.bridge.Bridge

/**
 * Ventana flotante del sistema con contenido Compose. Compose necesita un ciclo de vida y un
 * registro de estado que normalmente da la Activity; aqui se aportan a mano.
 * Usar siempre desde el hilo principal.
 *
 * Las capas [persistent] (barra de tareas, barras de titulo, tirador) no deben desaparecer
 * nunca. Android oculta todas las capas flotantes de las apps mientras otra app lo pide
 * (Ajustes, el instalador de apps, los permisos, un dialogo de huella...), asi que esas las pone
 * el puente: una ventana suya, que Android no oculta porque el shell tiene INTERNAL_SYSTEM_WINDOW,
 * con el dibujo de la app incrustado (SurfaceControlViewHost). Toques y raton siguen llegando a
 * la app. Sin puente, son capas normales, y cambian de un modo a otro solas cuando el puente se
 * va o vuelve.
 */
class ComposeOverlay(private val context: Context) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    var root: View? = null
        private set
    private var wm: WindowManager? = null

    private var params: WindowManager.LayoutParams? = null
    private var onKey: (KeyEvent) -> Boolean = { false }
    private var onFocus: (Boolean) -> Unit = {}
    private var content: (@Composable () -> Unit)? = null
    private var persistent = false

    /** Modo alojado: la superficie que dibuja la app y la clave de su ventana en el puente. */
    private var host: SurfaceControlViewHost? = null
    private val key = nextKey++
    private var hostedSize = 0 to 0

    /**
     * [context] debe ser el de la pantalla donde se quiere la ventana.
     * [onKey] recibe las teclas antes que el contenido; [onFocus] avisa de cambios de foco de la ventana.
     * [persistent]: que no la oculte Android nunca (ver la clase).
     */
    fun attach(
        params: WindowManager.LayoutParams,
        onKey: (KeyEvent) -> Boolean = { false },
        onFocus: (Boolean) -> Unit = {},
        persistent: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        this.params = params
        this.onKey = onKey
        this.onFocus = onFocus
        this.content = content
        this.persistent = persistent
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        if (!(persistent && hostedEnabled && attachHosted())) attachLocal()
        registry.currentState = Lifecycle.State.RESUMED
        if (persistent) live.add(this)
    }

    private fun buildFrame(): FrameLayout {
        val frame = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = onKey(event) || super.dispatchKeyEvent(event)
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                onFocus(hasWindowFocus)
            }
        }
        frame.setViewTreeLifecycleOwner(this)
        frame.setViewTreeSavedStateRegistryOwner(this)
        frame.setViewTreeViewModelStoreOwner(this)
        val c = content
        frame.addView(ComposeView(context).apply { if (c != null) setContent(c) })
        return frame
    }

    private fun attachLocal() {
        val p = params ?: return
        val frame = buildFrame()
        val manager = context.getSystemService(WindowManager::class.java)
        manager.addView(frame, p)
        root = frame
        wm = manager
    }

    /** Pone la capa a traves del puente. Devuelve false si no se pudo (se usa entonces una normal). */
    private fun attachHosted(): Boolean {
        val p = params ?: return false
        if (!Bridge.isAlive) return false
        val display = context.display ?: return false
        var h: SurfaceControlViewHost? = null
        return try {
            @Suppress("DEPRECATION")
            h = SurfaceControlViewHost(context, display, null as android.os.IBinder?)
            val frame = buildFrame()
            val size = sizeOf(p)
            h.setView(frame, size.first, size.second)
            val pkg = h.surfacePackage ?: error("sin superficie")
            val r = Bridge.overlayAdd(key, display.displayId, p, pkg)
            if (r != "ok") error(r ?: "sin puente")
            host = h
            hostedSize = size
            root = frame
            true
        } catch (t: Throwable) {
            Log.w("SmartDeck", "capa ${p.title}: el puente no la pudo alojar (${t.message}); va como capa normal")
            h?.release()
            false
        }
    }

    /** Tamano real en pixeles: la superficie incrustada no entiende MATCH_PARENT. */
    private fun sizeOf(p: WindowManager.LayoutParams): Pair<Int, Int> {
        val real = android.graphics.Point()
        @Suppress("DEPRECATION") context.display?.getRealSize(real)
        val w = if (p.width < 0) real.x else p.width
        val h = if (p.height < 0) real.y else p.height
        return w.coerceAtLeast(1) to h.coerceAtLeast(1)
    }

    fun update(params: WindowManager.LayoutParams) {
        this.params = params
        val v = root ?: return
        val h = host
        if (h != null) {
            val size = sizeOf(params)
            if (size != hostedSize) {
                hostedSize = size
                h.relayout(size.first, size.second)
            }
            Bridge.overlayUpdate(key, params)
            return
        }
        try {
            wm?.updateViewLayout(v, params)
        } catch (_: Exception) {
        }
    }

    fun detach() {
        live.remove(this)
        val v = root ?: return
        root = null
        registry.currentState = Lifecycle.State.DESTROYED
        removeWindow(v)
        viewModelStore.clear()
    }

    private fun removeWindow(v: View) {
        val h = host
        if (h != null) {
            host = null
            Bridge.overlayRemove(key)
            h.release()
            return
        }
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Exception) {
        }
        wm = null
    }

    /** Vuelve a poner la capa en el modo que toca ahora (con puente, alojada; sin el, normal). */
    private fun rehost() {
        val v = root ?: return
        val wantHosted = Bridge.isAlive && hostedEnabled
        if (wantHosted == (host != null)) return
        if (host != null) {
            // El puente se fue y su ventana con el: lo incrustado ya no se ve. Se suelta sin avisarle.
            host?.release()
            host = null
        } else {
            removeWindow(v)
        }
        root = null
        if (!(wantHosted && attachHosted())) attachLocal()
    }

    companion object {
        /**
         * Ajuste "Barra y marcos siempre visibles" (por defecto, si): las capas persistentes las
         * pone el puente. Apagado, todas son capas normales, como antes.
         */
        var hostedEnabled: Boolean
            get() = com.smartdeck.app.App.prefs.getBoolean("hostedOverlays", true)
            set(v) {
                com.smartdeck.app.App.prefs.edit().putBoolean("hostedOverlays", v).apply()
                main.post { live.toList().forEach { it.rehost() } }
            }

        private var nextKey = 1
        private val live = LinkedHashSet<ComposeOverlay>()
        private val main = Handler(Looper.getMainLooper())

        init {
            val all: () -> Unit = { main.postDelayed({ live.toList().forEach { it.rehost() } }, 300) }
            Bridge.attachListeners.add(all)
            Bridge.deathListeners.add(all)
        }
    }
}
