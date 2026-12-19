package com.smartdeck.app.dex

import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.R
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.deck.Win
import com.smartdeck.app.deck.Windows
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Table
import kotlin.math.min
import kotlin.math.roundToInt

/** Preferencias del escritorio externo. Cada cambio sube [revision] para que la interfaz se redibuje. */
object DexPrefs {
    val revision = mutableIntStateOf(0)
    private val p get() = App.prefs

    private fun <T> change(block: () -> T): T = block().also { revision.intValue++ }

    /**
     * Tamano de la interfaz en el monitor respecto al recomendado para su tamano (ver
     * Dex.densityFor): 1 = el recomendado; mayor = todo mas grande.
     */
    var scale: Float
        get() = p.getFloat("dexScale", 1f)
        set(v) = change { p.edit().putFloat("dexScale", v).apply() }

    /** Fondo: indice de un degradado incluido, o -1 para la imagen elegida por el usuario. */
    var wallpaper: Int
        get() = p.getInt("dexWallpaper", 0)
        set(v) = change { p.edit().putInt("dexWallpaper", v).apply() }

    var barOnTop: Boolean
        get() = p.getBoolean("dexBarTop", false)
        set(v) = change { p.edit().putBoolean("dexBarTop", v).apply() }

    var barCentered: Boolean
        get() = p.getBoolean("dexBarCentered", false)
        set(v) = change { p.edit().putBoolean("dexBarCentered", v).apply() }

    /** Alto de la barra en dp del monitor. */
    var barSize: Int
        get() = p.getInt("dexBarSize", 52)
        set(v) = change { p.edit().putInt("dexBarSize", v).apply() }

    /** Color de acento (ARGB). */
    var accent: Int
        get() = p.getInt("dexAccent", 0xFF0A84FF.toInt())
        set(v) = change { p.edit().putInt("dexAccent", v).apply() }

    /** Barra de titulo (mover, minimizar, maximizar, cerrar) sobre cada ventana del monitor. */
    var windowButtons: Boolean
        get() = p.getBoolean("dexWindowButtons", true)
        set(v) = change { p.edit().putBoolean("dexWindowButtons", v).apply() }

    /** Ocultar la linea de gestos de HyperOS mientras haya monitor (se dibujaria sobre la barra de tareas). */
    var hideGestureLine: Boolean
        get() = p.getBoolean("dexHideGestureLine", true)
        set(v) = change { p.edit().putBoolean("dexHideGestureLine", v).apply() }

    var desktopIcons: Boolean
        get() = p.getBoolean("dexDesktopIcons", true)
        set(v) = change { p.edit().putBoolean("dexDesktopIcons", v).apply() }

    /** Pedir al monitor su resolucion mas alta en vez de la que elija el sistema. */
    var maxResolution: Boolean
        get() = p.getBoolean("dexMaxRes", false)
        set(v) = change { p.edit().putBoolean("dexMaxRes", v).apply() }

    private fun keys(name: String): List<String> =
        p.getString(name, null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()

    private fun toggle(name: String, key: String) = change {
        val list = keys(name).toMutableList()
        if (!list.remove(key)) list.add(key)
        p.edit().putString(name, list.joinToString("\n")).apply()
    }

    fun pinned(): List<AppEntry> {
        val k = keys("dexPinned")
        // Sin anclajes todavia: las apps que mas se abren.
        if (k.isEmpty()) return Apps.all.sortedByDescending { Apps.launches(it) }.take(6)
        return k.mapNotNull { Apps.byKey(it) }
    }

    fun isPinned(e: AppEntry) = e.key in keys("dexPinned")
    fun togglePin(e: AppEntry) = toggle("dexPinned", e.key)

    fun desktop(): List<AppEntry> = keys("dexDesktop").mapNotNull { Apps.byKey(it) }
    fun onDesktop(e: AppEntry) = e.key in keys("dexDesktop")
    fun toggleDesktop(e: AppEntry) = toggle("dexDesktop", e.key)

    /** Ancla [e] en la posicion [index] de la barra (o la mueve ahi si ya estaba anclada). */
    fun pinAt(e: AppEntry, index: Int) = change {
        // Sin anclajes guardados la barra muestra las mas usadas: se guardan tal cual antes de tocarlas.
        val list = pinned().map { it.key }.toMutableList()
        list.remove(e.key)
        list.add(index.coerceIn(0, list.size), e.key)
        p.edit().putString("dexPinned", list.joinToString("\n")).apply()
    }

    fun unpin(e: AppEntry) = change {
        val list = pinned().map { it.key }.toMutableList()
        list.remove(e.key)
        // Una lista vacia volveria a mostrar las mas usadas: se deja un hueco que no casa con ninguna app.
        p.edit().putString("dexPinned", list.joinToString("\n").ifEmpty { "-" }).apply()
    }

    /** Celda (columna, fila) de cada icono del escritorio que el usuario coloco a mano. */
    fun desktopCells(): Map<String, Pair<Int, Int>> = keys("dexDesktopPos").mapNotNull { line ->
        val k = line.substringBeforeLast('=', "")
        val v = line.substringAfterLast('=').split(',').mapNotNull { it.toIntOrNull() }
        if (k.isEmpty() || v.size != 2) null else k to (v[0] to v[1])
    }.toMap()

    private fun saveCells(cells: Map<String, Pair<Int, Int>>) =
        p.edit().putString("dexDesktopPos", cells.entries.joinToString("\n") { "${it.key}=${it.value.first},${it.value.second}" }).apply()

    /** Coloca iconos en celdas concretas; los demas se quedan donde estaban. */
    fun placeOnDesktop(cells: Map<String, Pair<Int, Int>>) = change {
        val list = keys("dexDesktop").toMutableList()
        for (k in cells.keys) if (k !in list) list.add(k)
        p.edit().putString("dexDesktop", list.joinToString("\n")).apply()
        saveCells(desktopCells() + cells)
    }

    fun removeFromDesktop(gone: Collection<String>) = change {
        val list = keys("dexDesktop").filter { it !in gone }
        p.edit().putString("dexDesktop", list.joinToString("\n")).apply()
        saveCells(desktopCells() - gone.toSet())
    }

    /** Recoloca los iconos en columnas desde la esquina; [byName] los ordena antes por nombre. */
    fun arrangeDesktop(byName: Boolean) = change {
        if (byName) {
            val sorted = desktop().sortedBy { it.norm }.map { it.key }
            val rest = keys("dexDesktop").filter { k -> sorted.none { it == k } }
            p.edit().putString("dexDesktop", (sorted + rest).joinToString("\n")).apply()
        }
        saveCells(emptyMap())
    }

    /** Tamano de los iconos del escritorio: 0 pequenos, 1 medianos, 2 grandes. */
    var iconSize: Int
        get() = p.getInt("dexIconSize", 1)
        set(v) = change { p.edit().putInt("dexIconSize", v).apply() }

    /**
     * Abrir todas las apps en ventana, tambien las que no se declaran redimensionables (ajuste de
     * desarrollador "forzar actividades redimensionables" mientras haya escritorio). Sin el, HyperOS
     * las pone en su ventana flotante reducida, que no casa con el marco de SmartDeck.
     */
    var allResizable: Boolean
        get() = p.getBoolean("dexAllResizable", true)
        set(v) = change { p.edit().putBoolean("dexAllResizable", v).apply() }
}

/**
 * Escritorio en pantalla externa, al estilo de un modo PC: cuando aparece una pantalla que no es
 * la de la tablet (HDMI/USB-C o inalambrica, da igual), se adapta a su resolucion, se le pone
 * fondo, iconos y barra de tareas, y las apps se abren alli en ventanas.
 *
 * Se apoya en piezas nativas de Android: el ajuste que da a las pantallas externas contenido
 * propio en vez de duplicar la tablet, el organizador de ventanas (via puente) y la asociacion
 * de dispositivos de entrada a pantallas, que dibuja el cursor real del sistema en el monitor.
 */
object Dex {
    private const val FORCE_DESKTOP = "force_desktop_mode_on_external_displays"
    private const val SIMULATED = "overlay_display_devices"
    private const val GESTURE_LINE = "hide_gesture_line"
    private const val FORCE_RESIZABLE = "force_resizable_activities"
    /** Ajuste seguro de Android 16+: 1 = los monitores duplican la pantalla y no admiten apps. */
    private const val MIRROR = "mirror_built_in_display"
    private const val PAD_NAME = "SmartDeck Touchpad"
    private const val LOG = "/data/local/tmp/smartdeck-display.log"
    private const val NOTIFY_CHANNEL = "pantallas"
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private val bars = HashMap<Int, Taskbar>()
    /** Monitores en modo duplicar con su escritorio en una pantalla virtual (ver MonitorHost), por id fisico. */
    private val hosts = HashMap<Int, MonitorHost>()
    private val notified = HashSet<Int>()
    private var tabletEdge: View? = null
    private var anchor: View? = null
    private var launches = 0
    private var lastRoute = 0L

    /**
     * Cola propia para lo que el usuario nota al momento (cerrar una ventana, llevar el raton de
     * una pantalla a otra): la general de la app (App.io) puede estar ocupada cargando iconos o
     * consultando ventanas, y eso se notaba como un retraso de segundos.
     */
    private val fast = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "smartdeck-rapido").apply { isDaemon = true }
    }

    fun quick(block: () -> Unit) = fast.execute(block)

    /** Pantallas externas que el usuario puso a duplicar la tablet. Observable desde Compose. */
    val mirrored = mutableStateListOf<Int>()

    /**
     * Boton "salir" de la barra de tareas. En el escritorio virtual, vuelve a la tablet normal.
     * En un monitor, lo pone a duplicar la tablet: raton y teclado vuelven a la tablet, sus
     * ventanas pasan a la tablet y se quita el escritorio de esa pantalla; una pantalla externa
     * sin contenido propio la rellena Android duplicando la tablet.
     */
    fun exitDesktop(displayId: Int) {
        pointerTo(false, force = true)
        if (displayId == virtualId) {
            DexHostActivity.exit()
            return
        }
        // Un monitor alojado: lo que se pasa a duplicar es el monitor fisico.
        val physical = hosts.entries.firstOrNull { it.value.virtualId == displayId }?.key
        quick {
            for (w in Windows.all().orEmpty().filter { it.display == displayId }) {
                if (w.isDesktop) Windows.close(w) else Windows.moveToDisplay(w, Display.DEFAULT_DISPLAY)
            }
            main.post {
                val id = physical ?: displayId
                if (id !in mirrored) mirrored.add(id)
                bars.remove(displayId)?.detach()
                sync()
            }
        }
    }

    /** Vuelve a poner el escritorio en los monitores que estaban duplicando la tablet. */
    fun resumeDesktops() = main.post {
        mirrored.clear()
        sync()
    }

    /** Ids de las pantallas externas con escritorio. Observable desde Compose. */
    val displays = mutableStateListOf<Int>()

    /** El raton fisico esta apuntando al monitor (true) o a la tablet (false). */
    var pointerOnExternal by mutableStateOf(false)
        private set

    var enabled: Boolean
        get() = App.prefs.getBoolean("dexEnabled", true)
        set(v) {
            App.prefs.edit().putBoolean("dexEnabled", v).apply()
            Sys.put(app, Table.GLOBAL, FORCE_DESKTOP, if (v) "1" else "0")
            extend(v)
            main.post { sync() }
        }

    /** Donde esta el monitor respecto a la tablet: por ese borde pasa el raton de una a otra. */
    enum class Side { RIGHT, LEFT, TOP, BOTTOM }

    var monitorSide: Side
        get() = App.prefs.getString("dexSide", null)?.let { runCatching { Side.valueOf(it) }.getOrNull() }
            // Versiones anteriores solo guardaban derecha/izquierda.
            ?: if (App.prefs.getBoolean("dexRight", true)) Side.RIGHT else Side.LEFT
        set(v) {
            App.prefs.edit().putString("dexSide", v.name).apply()
            main.post { removeTabletEdge(); sync(); bars.values.forEach { it.rebuildEdge() } }
        }

    /** Borde del monitor por el que se vuelve a la tablet: el opuesto. */
    internal val returnSide: Side
        get() = when (monitorSide) {
            Side.RIGHT -> Side.LEFT
            Side.LEFT -> Side.RIGHT
            Side.TOP -> Side.BOTTOM
            Side.BOTTOM -> Side.TOP
        }

    val simulated: Boolean get() = !Sys.get(app, Table.GLOBAL, SIMULATED).isNullOrBlank()

    /** Crea o quita una pantalla externa simulada (un recuadro flotante), para probar sin monitor. */
    fun setSimulated(on: Boolean) {
        Sys.put(app, Table.GLOBAL, SIMULATED, if (on) "1920x1080/160" else null)
    }

    /** Pantalla virtual del escritorio alojado en la propia tablet (ver DexHostActivity). -1 si no hay. */
    @Volatile
    var virtualId: Int = -1
        internal set

    /** Abre el escritorio virtual: una pantalla de escritorio completa dentro de la tablet. */
    fun openVirtualDesk(context: Context) {
        // Sin el escritorio externo no se monta la barra de tareas en ninguna pantalla.
        if (!enabled) enabled = true
        context.startActivity(
            Intent(context, DexHostActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
    }

    fun start(context: Context) {
        app = context.applicationContext
        if (enabled && Sys.canWriteSecure(app)) Sys.put(app, Table.GLOBAL, FORCE_DESKTOP, "1")
        extend(enabled)
        val dm = app.getSystemService(DisplayManager::class.java)
        dm.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                // HyperOS puede volver a poner el monitor a duplicar al enchufarlo.
                extend(enabled)
                sync()
            }
            override fun onDisplayRemoved(displayId: Int) = sync()
            override fun onDisplayChanged(displayId: Int) {
                bars[displayId]?.onDisplayChanged()
            }
        }, main)
        main.post { addAnchor(); sync() }
    }

    /** Vuelve a mirar permisos y pantallas (por ejemplo, al conectarse el puente). */
    fun refresh() {
        main.post {
            if (enabled && Sys.canWriteSecure(app)) Sys.put(app, Table.GLOBAL, FORCE_DESKTOP, "1")
            extend(enabled)
            addAnchor()
            sync()
            bars.values.forEach { it.adapt() }
        }
    }

    /**
     * Android 16+ (HyperOS 3/4 en el movil) trae los monitores en modo duplicar: la pantalla no
     * admite apps y el escritorio no puede abrirse en ella (la barra sale, los iconos y las apps
     * no). Con el escritorio activado se pasa a pantalla extendida; al desactivarlo se deja como
     * estaba. Basta el permiso WRITE_SECURE_SETTINGS de la app, sin el puente.
     */
    private fun extend(on: Boolean) {
        if (!Sys.canWriteSecure(app)) return
        val saved = App.prefs.getString("dexMirrorBefore", null)
        // Es un ajuste oculto: la app puede escribirlo pero no siempre leerlo (null).
        val before = Sys.get(app, Table.SECURE, MIRROR)
        try {
            if (on) {
                if (before == "0") return
                if (Settings.Secure.putString(app.contentResolver, MIRROR, "0")) {
                    if (saved == null) App.prefs.edit().putString("dexMirrorBefore", before ?: "1").apply()
                    Log.i("SmartDeck", "monitores: de duplicar (${before ?: "?"}) a extendido")
                }
            } else if (saved != null) {
                Settings.Secure.putString(app.contentResolver, MIRROR, saved)
                App.prefs.edit().remove("dexMirrorBefore").apply()
            }
        } catch (e: Exception) {
            Log.w("SmartDeck", "no se pudo cambiar $MIRROR", e)
        }
    }

    /** Reajusta el escritorio virtual (si esta abierto) a la escala elegida. */
    fun rescaleVirtual() {
        DexHostActivity.rescale()
        main.post { hosts.values.forEach { it.rescale() } }
    }

    /** Las preferencias de aspecto cambiaron: se rehacen las barras. */
    fun restyle() {
        main.post { bars.values.forEach { it.rebuild() } }
    }

    /**
     * Ventana invisible de 1 px. Android no entrega los avisos de "pantalla conectada" a los
     * procesos que tiene en cache; con una ventana propia la app cuenta como visible, se entera
     * al instante de que se enchufa un monitor y HyperOS no la cierra.
     */
    private fun addAnchor() {
        if (anchor != null || !Settings.canDrawOverlays(app)) return
        val lp = WindowManager.LayoutParams(
            1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "SmartDeck ancla"
        }
        val v = View(app)
        try {
            app.getSystemService(WindowManager::class.java).addView(v, lp)
            anchor = v
        } catch (_: Exception) {
        }
    }

    private fun isExternal(d: Display): Boolean =
        d.displayId != Display.DEFAULT_DISPLAY && d.flags and Display.FLAG_PRIVATE == 0 && d.isValid

    /** Iguala los escritorios a las pantallas externas que hay ahora mismo. Hilo principal. */
    fun sync() {
        val dm = app.getSystemService(DisplayManager::class.java)
        val canDraw = Settings.canDrawOverlays(app)
        val all = dm.displays
        // Las que el usuario paso a duplicar (ver exitDesktop) se quedan sin escritorio hasta que
        // se desconecten o se vuelva a pedir.
        mirrored.retainAll(all.map { it.displayId }.toSet())
        val external = if (enabled && canDraw) all.filter { isExternal(it) && it.displayId !in mirrored } else emptyList()
        // Los monitores que no admiten apps llevan el escritorio en una pantalla virtual propia.
        val (hosted, now) = external.partition { MonitorHost.needed(app, it) }
        for (gone in hosts.keys - hosted.map { it.displayId }.toSet()) hosts.remove(gone)?.detach()
        for (d in hosted) if (d.displayId !in hosts) {
            try {
                hosts[d.displayId] = MonitorHost(app, d).also { it.attach() }
                notifyExternal(d.displayId)
            } catch (e: Exception) {
                Log.w("SmartDeck", "No se pudo alojar el escritorio del monitor ${d.displayId}", e)
            }
        }
        val ids = now.map { it.displayId }.toSet()
        val seen = all.joinToString { d ->
            val size = android.graphics.Point().also { @Suppress("DEPRECATION") d.getRealSize(it) }
            "#${d.displayId} \"${d.name}\" ${size.x}x${size.y} flags=0x${Integer.toHexString(d.flags)} estado=${d.state}"
        }
        Log.i("SmartDeck", "pantallas: $seen | externas=$ids activado=$enabled superposicion=$canDraw")
        // Registro para diagnosticar monitores reales (se lee despues con adb).
        if (all.size > 1 || bars.isNotEmpty()) App.io.execute {
            Bridge.exec(
                "{ date; echo 'app: ${seen.replace("'", "")}'; dumpsys display | grep -E 'DisplayDeviceInfo.|mBaseDisplayInfo=|mIsEnabled|mHasContent|mLayerStack' | cut -c1-300; " +
                    "am stack list | grep 'RootTask id' | cut -c1-80; echo; } >> $LOG 2>&1"
            )
        }
        for (gone in bars.keys - ids) bars.remove(gone)?.detach()
        notified.retainAll(ids)
        for (d in now) if (d.displayId !in bars) {
            try {
                bars[d.displayId] = Taskbar(app, d).also { it.attach() }
                notifyExternal(d.displayId)
            } catch (e: Exception) {
                Log.w("SmartDeck", "No se pudo montar el escritorio en la pantalla ${d.displayId}", e)
            }
        }
        displays.clear()
        displays.addAll(ids.sorted())
        gestureLine(ids.isNotEmpty() || hosts.isNotEmpty())
        resizable(ids.isNotEmpty())
        if (ids.isEmpty() && hosts.isEmpty()) {
            // Sin monitor, ningun dispositivo de entrada debe quedar apuntando a una pantalla que ya no existe.
            removeTabletEdge()
            Touchpad.hide()
            if (pointerOnExternal || Bridge.isAlive) pointerTo(false, force = true)
        } else {
            addTabletEdge()
        }
    }

    /**
     * Aviso de pantalla externa nueva (una vez por conexion): al tocarlo se abre el panel que
     * convierte la tablet en raton y teclado de esa pantalla. La pantalla virtual del modo
     * escritorio no avisa: se abre a sabiendas.
     */
    private fun notifyExternal(displayId: Int) {
        if (displayId == virtualId || !notified.add(displayId)) return
        try {
            val nm = androidx.core.app.NotificationManagerCompat.from(app)
            if (!nm.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= 26) {
                app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                    NotificationChannel(NOTIFY_CHANNEL, "Pantallas externas", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val open = PendingIntent.getActivity(
                app, 7,
                Intent(app, TouchpadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            nm.notify(
                displayId,
                androidx.core.app.NotificationCompat.Builder(app, NOTIFY_CHANNEL)
                    .setSmallIcon(R.drawable.ic_tile_desktop)
                    .setContentTitle(app.getString(R.string.notif_external_title))
                    .setContentText(app.getString(R.string.notif_external_text))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        } catch (t: Throwable) {
            Log.w("SmartDeck", "no se pudo avisar de la pantalla $displayId", t)
        }
    }

    fun bar(displayId: Int): Taskbar? = bars[displayId]

    /**
     * Con monitor, oculta la linea de gestos de HyperOS (ajuste normal del sistema); al quitarlo,
     * la deja como la tenia el usuario. Sin esto la linea se pinta encima de la barra de tareas.
     */
    private fun gestureLine(monitor: Boolean) {
        val saved = App.prefs.getString("dexGestureLineBefore", null)
        if (monitor && DexPrefs.hideGestureLine) {
            if (saved == null) {
                val before = Sys.get(app, Table.GLOBAL, GESTURE_LINE) ?: "0"
                if (before != "1" && Sys.put(app, Table.GLOBAL, GESTURE_LINE, "1")) {
                    App.prefs.edit().putString("dexGestureLineBefore", before).apply()
                }
            }
        } else if (saved != null) {
            Sys.put(app, Table.GLOBAL, GESTURE_LINE, saved)
            App.prefs.edit().remove("dexGestureLineBefore").apply()
        }
    }

    /**
     * Con escritorio, todas las apps admiten ventana (ver DexPrefs.allResizable); al quitarlo se
     * deja el ajuste como estaba. Las apps ya abiertas lo notan al volver a abrirse.
     */
    fun resizable(monitor: Boolean) {
        val saved = App.prefs.getString("dexResizableBefore", null)
        if (monitor && DexPrefs.allResizable) {
            if (saved == null) {
                val before = Sys.get(app, Table.GLOBAL, FORCE_RESIZABLE) ?: "0"
                if (before != "1" && Sys.put(app, Table.GLOBAL, FORCE_RESIZABLE, "1")) {
                    App.prefs.edit().putString("dexResizableBefore", before).apply()
                }
            }
        } else if (saved != null) {
            Sys.put(app, Table.GLOBAL, FORCE_RESIZABLE, saved)
            App.prefs.edit().remove("dexResizableBefore").apply()
        }
    }

    /** Vuelve a aplicar el ajuste de "todas las apps en ventana" tras cambiarlo. */
    fun resizableChanged() = main.post { resizable(displays.isNotEmpty()) }

    // ------------------------------------------------------------------ acciones sobre apps

    /** Abre [e] en la tablet, fuera del escritorio. */
    fun openOnTablet(e: AppEntry) {
        Apps.bump(e)
        try {
            app.startActivity(Apps.launchIntent(e), ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
        } catch (t: Exception) {
            Log.w("SmartDeck", "no se pudo abrir ${e.key} en la tablet", t)
        }
    }

    /** Ficha de la app en Ajustes (permisos, almacenamiento...), como ventana en esa pantalla. */
    fun appInfo(pkg: String, displayId: Int) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", pkg, null))
        val target = Windows.cascade(app, displayId, launches++)
        App.io.execute {
            val res = Bridge.wm(
                "intent $displayId ${target.left} ${target.top} ${target.right} ${target.bottom} ${intent.toUri(Intent.URI_INTENT_SCHEME)}"
            )
            if (res == null || res.startsWith("ERR")) {
                try {
                    app.startActivity(
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
                    )
                } catch (_: Exception) {
                }
            }
        }
    }

    /** Dialogo normal de Android para desinstalar la app, en esa pantalla. */
    fun uninstall(pkg: String, displayId: Int) {
        try {
            @Suppress("DEPRECATION")
            app.startActivity(
                Intent(Intent.ACTION_UNINSTALL_PACKAGE, android.net.Uri.fromParts("package", pkg, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
            )
        } catch (t: Exception) {
            Log.w("SmartDeck", "no se pudo pedir desinstalar $pkg", t)
        }
    }

    /** Cierra la app del todo (como "Forzar detencion" en Ajustes). */
    fun forceStop(pkg: String) = quick { Bridge.exec("am force-stop $pkg") }

    /** Pone apps en el escritorio de [displayId], en la celda bajo el punto (px de esa pantalla). */
    fun addToDesktopAt(keys: List<String>, displayId: Int, x: Float, y: Float) {
        val d = app.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return
        val size = android.graphics.Point().also { @Suppress("DEPRECATION") d.getRealSize(it) }
        val density = app.createDisplayContext(d).resources.displayMetrics.density
        val geo = DesktopGrid.geo(size.x, size.y, density)
        val taken = DesktopGrid.arrange(DexPrefs.desktop().map { it.key }.filter { it !in keys }, geo)
        DexPrefs.placeOnDesktop(DesktopGrid.drop(keys, geo.cellAt(x, y), taken.values.toSet(), geo))
    }

    /** Pantalla externa principal (la primera), o null. */
    fun primary(): Taskbar? = bars.values.minByOrNull { it.display.displayId }

    // ------------------------------------------------------------------ adaptar al monitor

    /**
     * Densidad para que la interfaz tenga en el monitor un tamano de escritorio comodo, por la
     * escala elegida (1 = la recomendada).
     *
     * La recomendada parte de la resolucion (1080p = un PC al 100 %) y se corrige con el tamano
     * fisico que el monitor declara ([xdpi], de su EDID): un 24" a 1080p queda igual, uno
     * portatil de 15" sube y uno de 32" a 4K deja mas espacio, como haria Windows. Sin datos
     * fisicos creibles se queda en la de la resolucion.
     *
     * [hostDpi] es para el escritorio virtual dentro del propio aparato: se ve de cerca, asi que
     * nunca baja de tres cuartos de la densidad normal del aparato (en un movil, a la de
     * resolucion todo quedaba diminuto).
     */
    fun densityFor(width: Int, height: Int, xdpi: Float = 0f, hostDpi: Int = 0): Int =
        (recommendedDensity(width, height, xdpi, hostDpi) * DexPrefs.scale).roundToInt().coerceIn(110, 640)

    fun recommendedDensity(width: Int, height: Int, xdpi: Float = 0f, hostDpi: Int = 0): Float {
        val byRes = min(width, height) / 1080f * 160f
        if (hostDpi > 0) return maxOf(byRes, hostDpi * 0.75f)
        val inches = kotlin.math.hypot(width.toFloat(), height.toFloat()) / xdpi
        if (xdpi !in 50f..400f || inches !in 10f..100f) return byRes
        // 92 ppp fisicos = un 24" a 1080p, donde 1 dp = 1 px. Se mira desde mas lejos cuanto mas
        // grande es la pantalla, pero no en proporcion: de ahi la raiz.
        val physical = xdpi * 160f / 92f * kotlin.math.sqrt(inches / 24f)
        return physical.coerceIn(byRes * 0.85f, byRes * 1.5f)
    }

    /**
     * Ajusta resolucion y tamano de interfaz de un monitor. Bloquea: fuera del hilo principal.
     * Devuelve true si cambio algo (la barra debe rehacerse).
     */
    fun adapt(display: Display): Boolean {
        // La virtual la ajusta DexHostActivity al crearla. Los monitores reales tambien llevan
        // FLAG_PRESENTATION, asi que no vale para distinguirlos.
        if (display.displayId == virtualId || display.name.startsWith("SmartDesk")) return false
        if (display.displayId in hosts) return false
        if (!Bridge.isAlive) return false
        var changed = false
        val id = display.displayId
        if (DexPrefs.maxResolution) {
            val best = display.supportedModes.filter { it.refreshRate >= 49f }
                .maxWithOrNull(compareBy({ it.physicalWidth.toLong() * it.physicalHeight }, { it.refreshRate }))
            val cur = display.mode
            if (best != null && (best.physicalWidth != cur.physicalWidth || best.physicalHeight != cur.physicalHeight)) {
                Bridge.exec("cmd display set-user-preferred-display-mode ${best.physicalWidth} ${best.physicalHeight} ${best.refreshRate} $id")
                Thread.sleep(1500)
                changed = true
            }
        }
        val size = android.graphics.Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        val metrics = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") display.getRealMetrics(it) }
        val want = densityFor(size.x, size.y, metrics.xdpi)
        if (kotlin.math.abs(metrics.densityDpi - want) > 2) {
            Bridge.exec("wm density $want -d $id")
            Log.i("SmartDeck", "pantalla $id ${size.x}x${size.y}: densidad ${metrics.densityDpi} -> $want")
            changed = true
        }
        return changed
    }

    // ------------------------------------------------------------------ lanzar apps

    fun launch(context: Context, e: AppEntry, displayId: Int) {
        Apps.bump(e)
        // Ventana apaisada y amplia, en cascada. La abre el puente ya como ventana a tamano real:
        // asi no pasa por pantalla completa ni la reduce HyperOS con su escala de ventana flotante.
        val target = Windows.cascade(app, displayId, launches++)
        App.io.execute {
            val existing = Windows.all().orEmpty().firstOrNull { it.pkg == e.pkg }
            if (existing != null) {
                // Ya esta abierta: se trae (de la tablet si hace falta) en vez de abrir otra.
                if (existing.display != displayId) {
                    Windows.moveToDisplay(existing, displayId)
                    Thread.sleep(500)
                    Windows.all()?.firstOrNull { it.taskId == existing.taskId }?.let { Windows.place(it, target) }
                }
                Windows.all()?.firstOrNull { it.taskId == existing.taskId }?.let { Windows.activate(it) }
                return@execute
            }
            val res = Bridge.wm(
                "start ${e.key} $displayId ${target.left} ${target.top} ${target.right} ${target.bottom}"
            )
            if (res == null || res.startsWith("ERR")) {
                Log.w("SmartDeck", "No se pudo abrir ${e.key} como ventana: $res")
                // Sin puente (o si el sistema lo rechaza) se abre normal en esa pantalla.
                try {
                    context.startActivity(Apps.launchIntent(e), ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
                } catch (_: Exception) {
                }
            }
        }
    }

    /** Pone (o trae al fondo visible) el escritorio con fondo e iconos en una pantalla. */
    fun showDesktop(displayId: Int) {
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        opts.putInt("android.activity.windowingMode", Win.FULLSCREEN)
        try {
            app.startActivity(
                Intent(app, DesktopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                opts,
            )
        } catch (e: Exception) {
            Log.w("SmartDeck", "No se pudo abrir el escritorio en la pantalla $displayId", e)
        }
    }

    // ------------------------------------------------------------------ puntero

    private val infoRe = Regex("""DisplayInfo\{"[^"]*", displayId (\d+).*?uniqueId "([^"]+)"""")

    /** uniqueId de una pantalla (hace falta para asociarle dispositivos de entrada). Via puente. */
    fun uniqueId(displayId: Int): String? {
        val out = Bridge.exec("dumpsys display | grep mBaseDisplayInfo=") ?: return null
        return infoRe.findAll(out).firstOrNull { it.groupValues[1].toInt() == displayId }?.groupValues?.get(2)
    }

    /** Ratones y paneles tactiles fisicos (el del teclado-funda, uno USB o Bluetooth...). */
    private fun physicalPointers(): List<InputDevice> {
        val out = ArrayList<InputDevice>()
        for (id in InputDevice.getDeviceIds()) {
            val d: InputDevice = InputDevice.getDevice(id) ?: continue
            val name: String = d.getName() ?: ""
            if (d.isVirtual() || name == PAD_NAME || name.contains("Pen", ignoreCase = true)) continue
            if (d.supportsSource(InputDevice.SOURCE_MOUSE) || d.supportsSource(InputDevice.SOURCE_TOUCHPAD)) out.add(d)
        }
        return out
    }

    /** Teclados fisicos de verdad (el del teclado-funda, uno USB o Bluetooth; no los virtuales). */
    private fun physicalKeyboards(): List<InputDevice> {
        val out = ArrayList<InputDevice>()
        for (id in InputDevice.getDeviceIds()) {
            val d: InputDevice = InputDevice.getDevice(id) ?: continue
            // isFullKeyboard es API oculta: vale con teclado alfabetico que no sea virtual.
            if (d.isVirtual() || !d.supportsSource(InputDevice.SOURCE_KEYBOARD)) continue
            if (d.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) continue
            out.add(d)
        }
        return out
    }

    /**
     * Lleva el raton fisico al monitor o lo devuelve a la tablet; con el van el raton virtual del
     * panel tactil y los teclados fisicos: todos escriben donde este el puntero. Bloquea: fuera
     * del hilo principal. Devuelve un texto si no se pudo.
     */
    fun routePointer(toExternal: Boolean, force: Boolean = false, displayId: Int? = null): String? {
        if (!Bridge.isAlive) return "El puente no está en marcha"
        val target = if (toExternal) {
            // La pantalla pedida, o la del escritorio virtual si esta a la vista, o el primer monitor.
            val bar = displayId?.let { bars[it] } ?: bars[virtualId] ?: primary() ?: return "No hay pantalla externa"
            bar.uniqueId ?: uniqueId(bar.display.displayId)?.also { bar.uniqueId = it } ?: return "No se pudo identificar la pantalla"
        } else if (bars.isNotEmpty()) {
            // De vuelta a la tablet se ata a ella expresamente. Solo quitar la asociacion no basta:
            // Android deja entonces el raton en la pantalla que tenga el foco, que suele ser el
            // monitor, y no volvia hasta desconectarlo o apagar y encender la tablet.
            tabletUid ?: uniqueId(Display.DEFAULT_DISPLAY)?.also { tabletUid = it } ?: ""
        } else {
            ""
        }
        if (!force && toExternal == pointerOnExternal && target == routedTo) return null
        var error: String? = null
        for (d in physicalPointers()) {
            Bridge.associate(false, d.descriptor, target)?.let { error = it }
        }
        // El raton del panel tactil sigue al fisico: al volver a la tablet, vuelve el tambien.
        Bridge.associate(true, Bridge.PAD_PORT, target)?.let { error = it }
        // Y los teclados fisicos escriben donde este el puntero, no donde este el foco.
        for (d in physicalKeyboards()) {
            Bridge.associate(false, d.descriptor, target)?.let { error = it }
        }
        pointerOnExternal = toExternal && error == null
        routedTo = if (pointerOnExternal) target else ""
        Log.i("SmartDeck", "raton y teclado -> ${if (target.isEmpty()) "sin asociar" else target}${error?.let { " ($it)" } ?: ""}")
        return error
    }

    /** Pantalla a la que apuntan ahora raton y teclado (la tablet si no van a un monitor). */
    fun inputDisplay(): Int {
        if (!pointerOnExternal) return Display.DEFAULT_DISPLAY
        val to = routedTo
        return bars.values.firstOrNull { it.uniqueId == to }?.display?.displayId ?: Display.DEFAULT_DISPLAY
    }

    /** uniqueId de la pantalla de la tablet, para atarle raton y teclado al volver. */
    @Volatile
    private var tabletUid: String? = null

    /** uniqueId de la pantalla a la que apuntan ahora raton y teclado ("" = la tablet). */
    @Volatile
    private var routedTo = ""

    /** Lleva raton y teclado a la otra pantalla (o a [displayId]); por la cola rapida. */
    fun togglePointer(displayId: Int? = null) = quick { routePointer(!pointerOnExternal, displayId = displayId) }

    /** Raton y teclado a la tablet (o a la pantalla [displayId]); por la cola rapida. */
    fun pointerTo(toExternal: Boolean, displayId: Int? = null, force: Boolean = false) =
        quick { routePointer(toExternal, force, displayId) }

    /** El raton toco el borde: pasa a la otra pantalla. Con rebote para que no oscile. */
    internal fun edgeHit(event: MotionEvent, toExternal: Boolean) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) && !event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return
        if (event.device?.name == PAD_NAME) return
        val now = System.currentTimeMillis()
        if (now - lastRoute < 900) return
        lastRoute = now
        pointerTo(toExternal)
    }

    /**
     * Franja de 3 px en el borde de la tablet: cuando el raton llega a ella, salta al monitor.
     * Arriba y abajo la barra de estado y la de gestos quedan por encima de cualquier capa de una
     * app y se quedarian el raton; por eso ahi lo vigila ademas el puente (ver bridgeEdge).
     */
    private fun addTabletEdge() {
        bridgeEdge()
        if (tabletEdge != null) return
        val wm = app.getSystemService(WindowManager::class.java)
        val v = View(app)
        v.setOnHoverListener { _, e -> edgeHit(e, toExternal = true); false }
        try {
            wm.addView(v, edgeParams(monitorSide))
            tabletEdge = v
        } catch (_: Exception) {
        }
    }

    /**
     * El puente vigila tambien el puntero en la tablet (su monitor de gestos lo recibe por encima
     * de las barras del sistema y de cualquier capa) y avisa al llegar al borde del monitor.
     */
    internal fun bridgeEdge() {
        // Los cuatro lados: a los lados HyperOS tambien pone cosas suyas (el dock flotante) que
        // pueden quedarse el raton antes de que llegue a la franja.
        val side = when {
            tabletEdge == null && displays.isEmpty() -> "none"
            monitorSide == Side.TOP -> "top"
            monitorSide == Side.BOTTOM -> "bottom"
            monitorSide == Side.LEFT -> "left"
            else -> "right"
        }
        App.io.execute { Bridge.wm("edge $side") }
    }

    /** El puente vio el raton en el borde de la tablet que lleva al monitor. */
    internal fun bridgeEdgeHit() {
        if (pointerOnExternal || displays.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastRoute < 900) return
        lastRoute = now
        pointerTo(true)
    }

    private fun removeTabletEdge() {
        App.io.execute { Bridge.wm("edge none") }
        val v = tabletEdge ?: return
        tabletEdge = null
        try {
            app.getSystemService(WindowManager::class.java).removeViewImmediate(v)
        } catch (_: Exception) {
        }
    }

    /** Franja de 3 px pegada al borde [side]: vertical a los lados, horizontal arriba y abajo. */
    internal fun edgeParams(side: Side): WindowManager.LayoutParams {
        val vertical = side == Side.LEFT || side == Side.RIGHT
        return WindowManager.LayoutParams(
            if (vertical) 3 else WindowManager.LayoutParams.MATCH_PARENT,
            if (vertical) WindowManager.LayoutParams.MATCH_PARENT else 3,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = when (side) {
                Side.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
                Side.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                Side.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                Side.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            // Que no la aparten las barras del sistema: tiene que llegar al borde fisico.
            fitInsetsTypes = 0
            title = "SmartDeck borde"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }
}
