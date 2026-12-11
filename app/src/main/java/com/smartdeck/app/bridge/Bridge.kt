package com.smartdeck.app.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Cliente del puente con privilegios de shell (ver Daemon.java). El puente lo arranca la propia
 * app (ver AutoBridge) o un PC por adb, y el sistema lo cierra cada vez que reinicia su servicio
 * de depuracion; mientras no este, las funciones que lo necesitan avisan en vez de fallar en silencio.
 */
object Bridge {
    private const val TX_EXEC = 1
    private const val TX_HOTKEY = 10
    private const val TX_SWIPE = 11
    private const val TX_ASSOC = 20
    private const val TX_PAD_START = 30
    private const val TX_PAD_EVENTS = 31
    private const val TX_PAD_STOP = 32
    private const val TX_WM = 40
    private const val TX_DISPLAY = 50
    private const val TX_INPUT = 51
    private const val TX_OVERLAY = 60
    const val PAD_PORT = "smartdeck/touchpad"

    @Volatile
    private var binder: IBinder? = null

    /** Token que el puente vigila para saber si la app sigue viva. */
    val appToken: Binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == TX_SWIPE) {
                val uid = getCallingUid()
                if (uid == 2000 || uid == 0) data.createIntArray()?.let { onSwipe?.invoke(it) }
                return true
            }
            if (code == TX_HOTKEY) {
                val uid = getCallingUid()
                if (uid == 2000 || uid == 0) data.readString()?.let { onHotkey?.invoke(it) }
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    /** Lo llama el puente cuando se pulsa un atajo de teclado global. */
    @Volatile
    var onHotkey: ((String) -> Unit)? = null

    /** Lo llama el puente con cada deslizamiento rapido de un dedo sobre la pantalla. */
    @Volatile
    var onSwipe: ((IntArray) -> Unit)? = null

    /** Estado observable desde Compose. */
    var connected by mutableStateOf(false)
        private set

    val isAlive: Boolean get() = binder?.isBinderAlive == true

    /** Se llama cuando algo necesita el puente y no esta, para que se intente arrancar. */
    @Volatile
    var onMissing: (() -> Unit)? = null
    private var lastMissing = 0L

    private fun missing() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastMissing < 8000) return
        lastMissing = now
        onMissing?.invoke()
    }

    /** Se llama (en un hilo de binder) cuando el puente deja de existir. */
    @Volatile
    var onDeath: (() -> Unit)? = null

    /** Se llama (en un hilo de binder) cada vez que el puente se conecta. */
    @Volatile
    var onAttach: (() -> Unit)? = null

    /** Mas interesados en que el puente llegue o se vaya (ademas de onAttach/onDeath). */
    val attachListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    val deathListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun attach(b: IBinder) {
        binder = b
        connected = true
        onAttach?.invoke()
        attachListeners.forEach { it() }
        try {
            b.linkToDeath({
                if (binder === b) {
                    binder = null
                    connected = false
                    onDeath?.invoke()
                    deathListeners.forEach { it() }
                }
            }, 0)
        } catch (_: Exception) {
            binder = null
            connected = false
        }
    }

    private fun call(code: Int, oneway: Boolean = false, write: (Parcel) -> Unit): String? {
        val b = binder ?: run {
            missing()
            return "El puente no está en marcha; SmartDeck está intentando arrancarlo"
        }
        val data = Parcel.obtain()
        val reply = if (oneway) null else Parcel.obtain()
        return try {
            write(data)
            b.transact(code, data, reply, if (oneway) IBinder.FLAG_ONEWAY else 0)
            reply?.readString()
        } catch (e: Exception) {
            e.toString()
        } finally {
            data.recycle()
            reply?.recycle()
        }
    }

    /**
     * Lleva el puntero de un dispositivo de entrada a una pantalla (por su uniqueId), o lo
     * devuelve a la tablet con [displayUniqueId] vacio. Devuelve null si fue bien.
     */
    fun associate(byPort: Boolean, device: String, displayUniqueId: String): String? = call(TX_ASSOC) {
        it.writeInt(if (byPort) 1 else 0)
        it.writeString(device)
        it.writeString(displayUniqueId)
    }

    /**
     * Gestion nativa de ventanas (ver Daemon.wm): "list", "hide ID", "show ID", "front ID",
     * "bounds ID L T R B", "mode ID N", "close ID", "display ID N". Devuelve la respuesta del
     * puente, o null si no esta.
     */
    fun wm(command: String): String? {
        if (binder == null) {
            missing()
            return null
        }
        return call(TX_WM) { it.writeString(command) }
    }

    /**
     * Crea la pantalla virtual del escritorio (ver Daemon.displayCmd): el puente pinta en
     * [surface] un escritorio completo. Devuelve "ok ID" o "ERR motivo".
     */
    fun displayCreate(surface: Surface, w: Int, h: Int, dpi: Int, hz: Float): String? =
        call(TX_DISPLAY) { it.writeString("create $w $h $dpi $hz"); it.writeParcelable(surface, 0) }

    /** Cambia el tamano de la pantalla virtual ID (rotacion, cambio de insets). */
    fun displayResize(id: Int, w: Int, h: Int, dpi: Int): String? =
        call(TX_DISPLAY) { it.writeString("resize $id $w $h $dpi") }

    /** Pone (o quita, con null) la salida de la pantalla virtual ID; su contenido sigue vivo. */
    fun displaySurface(id: Int, surface: Surface?): String? =
        call(TX_DISPLAY) { it.writeString("surface $id"); it.writeParcelable(surface, 0) }

    /** Suelta la pantalla virtual ID; las apps que haya en ella se llevan a la tablet antes. */
    fun displayRelease(id: Int): String? = call(TX_DISPLAY) { it.writeString("release $id") }

    /**
     * Politica de IME de una pantalla (0 teclado en ella, 1 en la tablet, 2 oculto): con 1, el
     * teclado de la tablet (Gboard) escribe en esa pantalla aunque el foco este alli.
     */
    fun displayIme(id: Int, policy: Int): String? =
        call(TX_DISPLAY) { it.writeString("ime $id $policy") }

    /** Lleva un toque o gesto del dedo a la pantalla virtual ID. No bloquea. */
    fun injectMotion(id: Int, ev: MotionEvent) {
        call(TX_INPUT, oneway = true) { it.writeInt(id); it.writeParcelable(ev, 0) }
    }

    /** Lleva una tecla a la pantalla virtual ID. No bloquea. */
    fun injectKey(id: Int, ev: KeyEvent) {
        call(TX_INPUT, oneway = true) { it.writeInt(id); it.writeParcelable(ev, 0) }
    }

    /**
     * Capa alojada por el puente (ver Daemon.overlayCmd): el puente pone en la pantalla
     * [displayId] una ventana suya con [params] y le incrusta [surface], que dibuja la app. Las
     * ventanas del puente no las oculta Android cuando una app (Ajustes, el instalador, un
     * dialogo de huella...) pide esconder las capas de las apps. Devuelve "ok" si quedo puesta.
     */
    fun overlayAdd(key: Int, displayId: Int, params: android.view.WindowManager.LayoutParams,
                   surface: android.view.SurfaceControlViewHost.SurfacePackage): String? =
        call(TX_OVERLAY) {
            it.writeString("add $key $displayId")
            it.writeParcelable(params, 0)
            it.writeParcelable(surface, 0)
        }

    /** Mueve o cambia de tamano la capa [key]. No bloquea. */
    fun overlayUpdate(key: Int, params: android.view.WindowManager.LayoutParams) {
        call(TX_OVERLAY, oneway = true) { it.writeString("update $key"); it.writeParcelable(params, 0) }
    }

    /** Quita la capa [key]. No bloquea. */
    fun overlayRemove(key: Int) {
        call(TX_OVERLAY, oneway = true) { it.writeString("remove $key") }
    }

    /** Crea el raton virtual del panel tactil. Devuelve null si fue bien. */
    fun padStart(): String? = call(TX_PAD_START) {}

    /** Envia eventos de raton en ternas (tipo, codigo, valor) de Linux. No bloquea. */
    fun padEvents(events: IntArray) {
        call(TX_PAD_EVENTS, oneway = true) { it.writeIntArray(events) }
    }

    fun padStop() {
        call(TX_PAD_STOP, oneway = true) {}
    }

    /** Ejecuta un comando de shell. Devuelve la salida, o null si el puente no esta. No llamar en el hilo principal. */
    fun exec(cmd: String, timeoutMs: Int = 10_000): String? {
        val b = binder ?: run {
            missing()
            return null
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeString(cmd)
            data.writeInt(timeoutMs)
            if (!b.transact(TX_EXEC, data, reply, 0)) return null
            reply.readInt()
            reply.readString()
        } catch (_: Exception) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

class BridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        // Solo el shell de adb (2000) o root pueden entregar el puente.
        val uid = Binder.getCallingUid()
        if (uid != 2000 && uid != 0) return null
        if (method != "bridge") return null
        val b = extras?.getBinder("b") ?: return null
        Bridge.attach(b)
        return Bundle().apply { putBinder("app", Bridge.appToken) }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}
