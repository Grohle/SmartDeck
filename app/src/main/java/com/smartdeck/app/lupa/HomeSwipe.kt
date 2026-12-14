package com.smartdeck.app.lupa

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import com.smartdeck.app.App
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.deck.Win
import com.smartdeck.app.deck.Windows
import com.smartdeck.app.sys.HomeGesture
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Table
import kotlin.math.abs

/**
 * Abre la Lupa al deslizar en la pantalla de inicio. El puente lee los toques de la pantalla y
 * de los paneles tactiles y avisa de cada deslizamiento rapido (un dedo en pantalla, dos en un
 * panel tactil; ver Daemon.touches); aqui se decide si fue un gesto vertical hecho sobre el Home.
 *
 * En la pantalla el aviso llega en marcha, con el dedo todavia abajo: asi la Lupa esta encima
 * antes de que el launcher pueda tratar el gesto como clic de un icono (y si aun lo hace, la app
 * que arranca pasa por debajo y se recoge).
 *
 * Se hace asi, y no con el gesto de busqueda del launcher, porque el launcher mete su propia
 * animacion (una pantalla gris) y se recarga al volver; de este modo el Home ni se entera y la
 * Lupa aparece encima sin parpadeos.
 */
object HomeSwipe {
    private val main = Handler(Looper.getMainLooper())

    /**
     * [v] = x0, y0, x1, y1 en diezmilesimas del panel (orientacion natural, vertical), la
     * duracion en ms, el numero de dedos y la clase de dispositivo (0 pantalla, 1 panel tactil).
     * Lo llama el puente desde un hilo de binder.
     */
    fun onSwipe(context: Context, v: IntArray) {
        if (v.size < 5) return
        val down = HomeGesture.lupaDown(context)
        val up = HomeGesture.lupaUp(context)
        if (!down && !up) return
        val app = context.applicationContext
        // Aviso del monitor de gestos del puente (v[7]): el ya comprobo el gesto y quien tenia el toque.
        if (v.size >= 8 && v[7] > 0) {
            fromMonitor(app, v[7])
            return
        }
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val size = android.graphics.Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        val duration = v[4]
        val pad = v.size >= 7 && v[6] == 1
        if (pad) {
            // Panel tactil (el del teclado): dos dedos, en vertical. Vale en los dos sentidos,
            // porque segun el ajuste de "desplazamiento natural" arriba y abajo se intercambian.
            // Umbrales generosos: las fundas son pequenas y sus gestos duran mas que en pantalla.
            val dx = (v[2] - v[0]) / 10000f
            val dy = (v[3] - v[1]) / 10000f
            Log.d("SmartDeck", "panel tactil dx=${"%.2f".format(dx)} dy=${"%.2f".format(dy)} dedos=${v[5]} ms=$duration")
            if (duration !in 30..900) return
            if (abs(dy) < 0.10f || abs(dy) < abs(dx) * 1.2f) return
        } else {
            // Del panel (vertical) a la pantalla tal como esta girada ahora.
            fun map(px: Float, py: Float): Pair<Float, Float> = when (display.rotation) {
                Surface.ROTATION_90 -> py to 1f - px
                Surface.ROTATION_180 -> 1f - px to 1f - py
                Surface.ROTATION_270 -> 1f - py to px
                else -> px to py
            }
            val (sx0, sy0) = map(v[0] / 10000f, v[1] / 10000f)
            val (sx1, sy1) = map(v[2] / 10000f, v[3] / 10000f)
            val dx = (sx1 - sx0) * size.x
            val dy = (sy1 - sy0) * size.y
            Log.d("SmartDeck", "deslizamiento dx=${dx.toInt()} dy=${dy.toInt()} inicio=${"%.2f".format(sy0)} ms=$duration abajo=$down arriba=$up")
            // Gesto decidido y vertical; no los que nacen en la barra de estado o en la de navegacion.
            if (duration !in 30..480) return
            if (abs(dy) < size.y * 0.13f || abs(dy) < abs(dx) * 2.2f) return
            if (sy0 < 0.07f || sy0 > 0.90f) return
            if (dy > 0 && !down) return
            if (dy < 0 && !up) return
        }
        if (LupaOverlay.isShowing) return
        // launcher_state lo publica el launcher de HyperOS: 1 = pantalla de inicio, 2 = recientes.
        if (Sys.get(app, Table.SYSTEM, "launcher_state") != "1") return
        App.io.execute {
            // Con el panel de avisos o el centro de control desplegados, Home sigue debajo pero el
            // gesto es para cerrarlos: la ventana con el foco ya no es la del launcher.
            if (!homeFocused(app)) return@execute
            // Un icono del Home puede quedarse con el gesto y arrancar su app al soltar (el
            // launcher cuenta el deslizamiento como clic). El gesto manda: se cierra lo colado
            // y la lupa sale igual, con una segunda pasada para las apps tardias en crearse.
            closeStray()
            main.post { LupaOverlay.show(app, Display.DEFAULT_DISPLAY) }
            // Con el aviso en marcha, la Lupa esta encima antes de que el launcher trate el
            // gesto como clic de icono; si aun asi arranca su app, pasa debajo y se recoge en
            // cuanto aparece, con dos pasadas para las apps tardias.
            Thread.sleep(500)
            closeStray()
            Thread.sleep(500)
            closeStray()
        }
    }

    /**
     * 1: el puente le quito el toque al launcher, que recibe una cancelacion y no abre nada: la
     * Lupa sale sin mas, como un gesto del sistema. 2: era el launcher, pero el dedo se levanto
     * antes de poder quitarselo; puede colarse la app del icono y se recoge. 3: no se supo a
     * tiempo quien tenia el toque; se mira el foco como antes de existir el monitor.
     */
    private fun fromMonitor(app: Context, kind: Int) {
        if (LupaOverlay.isShowing) return
        if (kind == 1) {
            main.post { LupaOverlay.show(app, Display.DEFAULT_DISPLAY) }
            return
        }
        App.io.execute {
            if (kind == 3 && !homeFocused(app)) return@execute
            closeStray()
            main.post { LupaOverlay.show(app, Display.DEFAULT_DISPLAY) }
            Thread.sleep(500)
            closeStray()
            Thread.sleep(500)
            closeStray()
        }
    }

    private fun homeFocused(app: Context): Boolean {
        val home = homePackage(app) ?: return false
        val focus = Bridge.exec("dumpsys window | grep -m1 -E 'mCurrentFocusedWindow|mCurrentFocus='", 1500) ?: return false
        return focus.contains(home)
    }

    private fun homePackage(app: Context): String? = app.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0,
    )?.activityInfo?.packageName

    /**
     * Cuenta al puente lo que necesita su monitor de gestos: sentidos activos, si el launcher esta
     * en su pantalla de inicio y su paquete. Se llama al conectar el puente, al cambiar los
     * ajustes y cada vez que el launcher cambia de estado. No llamar en el hilo principal.
     */
    fun sync(context: Context) {
        val app = context.applicationContext
        if (!Bridge.isAlive) return
        val down = if (HomeGesture.lupaDown(app)) 1 else 0
        val up = if (HomeGesture.lupaUp(app)) 1 else 0
        val home = if (Sys.get(app, Table.SYSTEM, "launcher_state") == "1") 1 else 0
        val pkg = homePackage(app) ?: "-"
        val lupa = if (LupaOverlay.isShowing) 1 else 0
        val r = Bridge.wm("gesture $down $up $home $pkg $lupa")
        Log.d("SmartDeck", "monitor de gestos: $r")
    }

    private var observer: android.database.ContentObserver? = null

    /** Sigue el estado del launcher (inicio, recientes, app encima) para el monitor de gestos. */
    fun watchLauncher(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        val o = object : android.database.ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                App.io.execute { sync(app) }
            }
        }
        observer = o
        try {
            app.contentResolver.registerContentObserver(
                android.provider.Settings.System.getUriFor("launcher_state"), false, o,
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Cierra las apps a pantalla completa que hayan quedado sobre el Home al hacer el gesto (el
     * clic de un icono que se colo). Solo las de pantalla completa: las ventanas que el usuario
     * tenga abiertas en el modo escritorio se respetan.
     */
    private fun closeStray() {
        val wins = Windows.all() ?: return
        for (w in wins) {
            if (w.display == Display.DEFAULT_DISPLAY && w.visible && w.mode == Win.FULLSCREEN) {
                Bridge.wm("close ${w.taskId}")
            }
        }
    }
}
