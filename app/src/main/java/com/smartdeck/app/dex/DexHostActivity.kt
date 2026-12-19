package com.smartdeck.app.dex

import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import com.smartdeck.app.App
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.deck.Windows

/**
 * Aloja el escritorio virtual: la pantalla que crea el puente (Daemon.displayCmd) se pinta en un
 * SurfaceView a pantalla completa de la tablet, y dentro va todo el escritorio (fondo, barra de
 * tareas, ventanas a tamano real) igual que en un monitor conectado. Dex se entera solo de que
 * hay una pantalla nueva y le monta su escritorio; aqui solo queda pasarle toques y teclas.
 *
 * Las coordenadas coinciden 1:1 porque la pantalla se crea con el tamano de este SurfaceView.
 * El teclado en pantalla sigue en la tablet (lo arregla el puente con la politica de IME), y el
 * raton y el teclado fisicos se asocian a la pantalla como a cualquier monitor (Dex.routePointer).
 *
 * La pantalla vive en el puente: si este cae, se cae con el. AutoBridge lo repone, y la primera
 * interaccion aqui (o al volver de segundo plano) la rehace sin que haya que tocar nada mas.
 */
class DexHostActivity : ComponentActivity(), SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var view: SurfaceView

    /** Id de la pantalla virtual, o -1 si aun no existe (o ya se cayo con el puente). */
    @Volatile
    private var displayId = -1
    private var width = 0
    private var height = 0
    @Volatile
    private var busy = false

    /** Densidad normal del aparato (no la de la pantalla virtual): de ella sale la recomendada. */
    private val hostDpi: Int
        get() = android.content.res.Resources.getSystem().displayMetrics.densityDpi

    /** Reintenta crear la pantalla mientras el puente termina de arrancar (AutoBridge tarda un poco). */
    private val retry = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (displayId < 0) {
                syncDisplay()
                if (displayId < 0) main.postDelayed(this, 1500)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        current = java.lang.ref.WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = SurfaceView(this).also {
            it.holder.addCallback(this)
            it.setOnTouchListener { _, ev -> forward(ev); true }
            it.setOnGenericMotionListener { _, ev -> forward(ev); true }
        }
        setContentView(view)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** Toque o gesto del dedo en la tablet: llega tal cual a la pantalla virtual. */
    private fun forward(ev: MotionEvent) {
        val id = displayId
        if (id >= 0) {
            Bridge.injectMotion(id, ev)
        } else if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // El puente vuelve de una caida: la primera interaccion rehace la pantalla.
            syncDisplay()
        }
    }

    override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
        when (ev.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER -> return super.dispatchKeyEvent(ev)
        }
        if (ev.keyCode == KeyEvent.KEYCODE_BACK) {
            // Con el escritorio limpio, Atras sale del modo. Si hay ventanas, es para la app activa.
            if (ev.action == KeyEvent.ACTION_DOWN) back()
            return true
        }
        val id = displayId
        if (id < 0) return super.dispatchKeyEvent(ev)
        Bridge.injectKey(id, ev)
        return true
    }

    private fun back() {
        val id = displayId
        if (id < 0) {
            finish()
            return
        }
        App.io.execute {
            val windows = Windows.all().orEmpty().filter { it.display == id && it.visible && !it.isDesktop }
            if (windows.isEmpty()) {
                main.post { if (displayId == id) finish() }
            } else {
                val t = SystemClock.uptimeMillis()
                Bridge.injectKey(id, KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
                Bridge.injectKey(id, KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
            }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.width = width
        this.height = height
        syncDisplay()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // La pantalla y sus apps siguen vivas: solo se suelta la salida de video.
        val id = displayId
        if (id >= 0 && Bridge.isAlive) App.io.execute { Bridge.displaySurface(id, null) }
    }

    /** Crea la pantalla virtual al tamano del SurfaceView, o la reajusta si ya existe. */
    private fun syncDisplay() {
        if (busy) return
        val surface = view.holder.surface
        if (!surface.isValid || width <= 0 || height <= 0) return
        val id = displayId
        if (id >= 0) {
            App.io.execute {
                Bridge.displayResize(id, width, height, Dex.densityFor(width, height, hostDpi = hostDpi))
                Bridge.displaySurface(id, surface)
            }
            return
        }
        if (!Bridge.isAlive) return
        busy = true
        val w = width
        val h = height
        android.util.Log.i("SmartDeck", "pantalla virtual: crear ${w}x$h (dpi ${Dex.densityFor(w, h, hostDpi = hostDpi)})")
        App.io.execute {
            val hz = display?.refreshRate ?: 90f
            val out = Bridge.displayCreate(surface, w, h, Dex.densityFor(w, h, hostDpi = hostDpi), hz)
            busy = false
            android.util.Log.i("SmartDeck", "pantalla virtual: resultado ${out ?: "sin puente"}")
            val newId = out?.takeIf { it.startsWith("ok") }?.substringAfter(' ')?.toIntOrNull()
            if (newId == null) {
                main.post { toast(out ?: "El puente no está en marcha; vuelve a intentarlo en un momento") }
                return@execute
            }
            displayId = newId
            Dex.virtualId = newId
            Dex.showDesktop(newId)
            // La barra de la pantalla nueva se monta al momento siguiente: se espera un poco
            // antes de llevarle el raton fisico, o no la encuentra y no lo mueve.
            Thread.sleep(600)
            if (visible) Dex.pointerTo(true, newId)
        }
    }

    override fun onResume() {
        super.onResume()
        val id = displayId
        if (id >= 0 && getSystemService(DisplayManager::class.java).getDisplay(id) == null) {
            // El puente cayo y la pantalla se fue con el (AutoBridge lo esta reponiendo).
            displayId = -1
            if (Dex.virtualId == id) Dex.virtualId = -1
        }
        main.removeCallbacks(retry)
        main.post(retry)
    }

    override fun onPause() {
        main.removeCallbacks(retry)
        super.onPause()
    }

    /** El escritorio virtual esta a la vista: raton y teclado son suyos. */
    @Volatile
    private var visible = false

    override fun onStart() {
        super.onStart()
        visible = true
        val id = displayId
        if (id >= 0) Dex.pointerTo(true, id)
    }

    /**
     * Al salir del escritorio virtual (a otra app, al inicio o apagando la pantalla) raton y
     * teclado vuelven a la tablet en el acto, sin esperar a que la pantalla virtual se suelte.
     */
    override fun onStop() {
        visible = false
        if (displayId >= 0) Dex.pointerTo(false, force = true)
        super.onStop()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        val id = displayId
        if (id >= 0) {
            if (Dex.virtualId == id) Dex.virtualId = -1
            // Lo primero, la entrada a la tablet; mover las apps y soltar la pantalla va despues.
            Dex.pointerTo(false, force = true)
            App.io.execute {
                // Las apps vuelven a la tablet en vez de morir con la pantalla.
                Windows.all().orEmpty().filter { it.display == id }.forEach { Windows.moveToDisplay(it, 0) }
                Thread.sleep(400)
                if (Bridge.isAlive) Bridge.displayRelease(id)
            }
        }
        super.onDestroy()
    }

    private fun toast(text: String) =
        Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()

    companion object {
        private var current: java.lang.ref.WeakReference<DexHostActivity>? = null

        /** Sale del escritorio virtual a la tablet normal (boton de la barra de tareas). */
        fun exit() {
            current?.get()?.let { a -> a.runOnUiThread { a.finish() } }
        }

        /** La escala del escritorio cambio: la pantalla virtual se reajusta a la nueva densidad. */
        fun rescale() {
            current?.get()?.let { a -> a.runOnUiThread { a.syncDisplay() } }
        }
    }
}
