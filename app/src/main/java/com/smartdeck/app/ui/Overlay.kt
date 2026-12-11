package com.smartdeck.app.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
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
 * nunca. Android oculta todas las capas flotantes de las apps mientras otra lo pide (Ajustes >
 * Sobre la tablet, el instalador, los permisos, un dialogo de huella...), pero solo las de tipo
 * "alerta del sistema". Con el puente en marcha, estas se dan de alta como ventana de dialogo del
 * sistema: la llamada de alta la hace el puente con su identidad (ver Daemon.sessionAdd) y todo
 * lo demas sigue siendo una ventana normal de la app. Sin puente, son capas normales, y pasan a
 * fijas solas en cuanto llega.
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

    /** La ventana actual es fija (de dialogo del sistema, dada de alta por el puente). */
    private var fixed = false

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
        if (!(persistent && fixedEnabled && attachFixed())) attachLocal()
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
        fixed = false
    }

    /** Las mismas medidas, como ventana de dialogo del sistema (la que no se oculta). */
    private fun fixedParams(p: WindowManager.LayoutParams) = WindowManager.LayoutParams().apply {
        copyFrom(p)
        type = WindowManager.LayoutParams.TYPE_SYSTEM_DIALOG
    }

    /** Da de alta la ventana como fija a traves del puente. Devuelve false si no se pudo. */
    private fun attachFixed(): Boolean {
        val p = params ?: return false
        val display = context.display ?: return false
        val codes = sessionCodes() ?: return false
        // Un contexto de ventana solo admite su propio tipo de ventana: el alta va por uno de pantalla.
        val manager = context.applicationContext.createDisplayContext(display).getSystemService(WindowManager::class.java)
        val frame = buildFrame()
        return try {
            withForwardedSession(codes) { manager.addView(frame, fixedParams(p)) }
            root = frame
            wm = manager
            fixed = true
            true
        } catch (t: Throwable) {
            Log.w("SmartDeck", "capa ${p.title}: no se pudo poner fija (${t.message}); va como capa normal")
            false
        }
    }

    fun update(params: WindowManager.LayoutParams) {
        this.params = params
        val v = root ?: return
        try {
            wm?.updateViewLayout(v, if (fixed) fixedParams(params) else params)
        } catch (_: Exception) {
        }
    }

    fun detach() {
        live.remove(this)
        val v = root ?: return
        root = null
        registry.currentState = Lifecycle.State.DESTROYED
        removeWindow(v, wm)
        wm = null
        viewModelStore.clear()
    }

    private fun removeWindow(v: View, manager: WindowManager?) {
        try {
            manager?.removeViewImmediate(v)
        } catch (_: Exception) {
        }
    }

    /**
     * Vuelve a poner la capa en el modo que toca ahora (fija si hay puente y el ajuste esta
     * activo). La nueva se pone antes de quitar la vieja, para que no haya ni un fotograma sin ella.
     */
    private fun rehost() {
        val old = root ?: return
        val oldWm = wm
        val want = fixedEnabled && Bridge.isAlive
        if (want == fixed) return
        if (want) {
            if (!attachFixed()) return
        } else {
            attachLocal()
        }
        removeWindow(old, oldWm)
    }

    companion object {
        /**
         * Ajuste "Barra y marcos siempre visibles" (por defecto, si): las capas persistentes son
         * fijas. Apagado, todas son capas normales, como antes.
         */
        var fixedEnabled: Boolean
            get() = com.smartdeck.app.App.prefs.getBoolean("hostedOverlays", true)
            set(v) {
                com.smartdeck.app.App.prefs.edit().putBoolean("hostedOverlays", v).apply()
                main.post { live.toList().forEach { it.rehost() } }
            }

        private val live = LinkedHashSet<ComposeOverlay>()
        private val main = Handler(Looper.getMainLooper())

        /** Codigos de alta de IWindowSession, preguntados al puente una vez por conexion. */
        private var codes: IntArray? = null

        private fun sessionCodes(): IntArray? {
            if (!Bridge.isAlive) return null
            codes?.let { return it }
            return Bridge.sessionCodes().also { codes = it }
        }

        /**
         * Ejecuta [block] (que da de alta una ventana) con la sesion de ventanas de la app
         * cambiada por una que manda las llamadas de alta al puente y todas las demas a la
         * sesion real. La ventana creada se queda con esa sesion: el resto de llamadas que haga
         * a lo largo de su vida van directas, como en cualquier ventana.
         */
        private fun withForwardedSession(codes: IntArray, block: () -> Unit) {
            val global = Class.forName("android.view.WindowManagerGlobal")
            val real = global.getMethod("getWindowSession").invoke(null) as android.os.IInterface
            val realBinder = real.asBinder()
            val forwarder = object : android.os.Binder() {
                override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                    if (code in codes && Bridge.sessionAdd(realBinder, code, data, reply)) return true
                    return realBinder.transact(code, data, reply, flags)
                }
            }
            val session = Class.forName("android.view.IWindowSession\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, forwarder)
            val field = global.getDeclaredField("sWindowSession").apply { isAccessible = true }
            synchronized(global) {
                field.set(null, session)
                try {
                    block()
                } finally {
                    field.set(null, real)
                }
            }
        }

        init {
            val all: () -> Unit = { main.postDelayed({ live.toList().forEach { it.rehost() } }, 300) }
            Bridge.attachListeners.add {
                codes = null
                all()
            }
        }
    }
}
