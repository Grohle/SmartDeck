package com.smartdeck.app.sys

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.smartdeck.app.bridge.Bridge

enum class Table { SYSTEM, SECURE, GLOBAL }

/** Acceso a los ajustes del sistema. Escribe la app (permiso WRITE_SECURE_SETTINGS, concedido por adb) o, si no puede, el puente. */
object Sys {
    fun canWriteSecure(ctx: Context): Boolean =
        ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    fun get(ctx: Context, table: Table, key: String): String? = try {
        val cr = ctx.contentResolver
        when (table) {
            Table.SYSTEM -> Settings.System.getString(cr, key)
            Table.SECURE -> Settings.Secure.getString(cr, key)
            Table.GLOBAL -> Settings.Global.getString(cr, key)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Deja un ajuste con el valor dado (null = sin valor). Devuelve true si quedo asi.
     *
     * Primero lo intenta la propia app. Android no le deja escribir todos (los privados del
     * launcher de HyperOS, por ejemplo, o borrar uno): en ese caso lo escribe el puente, que
     * tiene los privilegios de adb. Asi los ajustes de SmartDeck se aplican siempre que haya
     * una de las dos vias.
     */
    fun put(ctx: Context, table: Table, key: String, value: String?): Boolean {
        if (get(ctx, table, key) == value) return true
        val direct = try {
            val cr = ctx.contentResolver
            when (table) {
                Table.SYSTEM -> Settings.System.putString(cr, key, value)
                Table.SECURE -> Settings.Secure.putString(cr, key, value)
                Table.GLOBAL -> Settings.Global.putString(cr, key, value)
            }
        } catch (_: Exception) {
            false
        }
        if (direct && get(ctx, table, key) == value) return true
        val name = table.name.lowercase()
        Bridge.wm(if (value == null) "setting $name $key" else "setting $name $key $value")
        return get(ctx, table, key) == value
    }
}

/**
 * Gestos de busqueda en la pantalla de inicio.
 *
 * La Lupa no usa el gesto del launcher: la abre el puente al detectar el deslizamiento (ver
 * HomeSwipe), hacia abajo, hacia arriba o ambos. Lo unico que se le toca al launcher es que no
 * reaccione el mismo al gesto: su busqueda al deslizar arriba (que en esta ROM abre Google) y
 * el desplegar los avisos al deslizar abajo.
 */
object HomeGesture {
    private const val ENTRANCE = "QSB_SCROLL_ENTRANCE_STATUS" // 1 = gesto de busqueda del launcher activo
    private const val BOTTOM = "QSB_SCROLL_OPTION_STATUS"     // 1 = al deslizar arriba, 0 = al deslizar abajo
    private const val TARGET = "search_global_search_activity"
    private const val PULLDOWN = "com.miui.home.preferences.launcher_pulldown_gesture"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("deck", Context.MODE_PRIVATE)

    /**
     * Que hace el deslizamiento hacia abajo en el inicio: la Lupa, la busqueda de HyperOS (lo de
     * fabrica en los moviles) o desplegar los avisos (lo de fabrica en las tablets).
     */
    enum class Down(val launcher: String) {
        LUPA("no_action"), SEARCH("pull_down_global_search"), NOTIFICATIONS("notification_bar"),
    }

    fun down(ctx: Context): Down {
        val p = prefs(ctx)
        p.getString("downAction", null)?.let { v -> Down.entries.firstOrNull { it.name == v }?.let { return it } }
        // Sin eleccion guardada manda lo que tenga el launcher (un movil recien estrenado trae la
        // busqueda de HyperOS). "Sin accion" es como lo dejaban las versiones con solo un interruptor.
        return when (Sys.get(ctx, Table.SYSTEM, PULLDOWN)) {
            Down.SEARCH.launcher -> Down.SEARCH
            Down.NOTIFICATIONS.launcher -> Down.NOTIFICATIONS
            else -> if (p.getBoolean("lupaDown", true)) Down.LUPA else Down.NOTIFICATIONS
        }
    }

    fun lupaDown(ctx: Context): Boolean = down(ctx) == Down.LUPA

    /**
     * Por defecto la Lupa responde tambien al deslizar hacia arriba. Las versiones anteriores
     * dejaban guardado "no" sin que nadie lo eligiera; se corrige una vez.
     */
    fun lupaUp(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean("lupaUpDefaultOn", false)) {
            p.edit().putBoolean("lupaUpDefaultOn", true).putBoolean("lupaUp", true).apply()
        }
        return p.getBoolean("lupaUp", true)
    }

    /** Busqueda de Google del launcher al deslizar hacia arriba (comportamiento de fabrica). */
    fun googleUp(ctx: Context): Boolean =
        Sys.get(ctx, Table.SYSTEM, ENTRANCE) != "0" && Sys.get(ctx, Table.SYSTEM, BOTTOM) != "0"

    /** Guarda la eleccion y deja el launcher coherente con ella. Devuelve false si falta el permiso. */
    fun set(ctx: Context, down: Down, lupaUp: Boolean, googleUp: Boolean): Boolean {
        val lupaDown = down == Down.LUPA
        // Arriba solo puede haber un buscador.
        val google = googleUp && !lupaUp
        prefs(ctx).edit().putString("downAction", down.name).putBoolean("lupaDown", lupaDown).putBoolean("lupaUp", lupaUp).apply()
        var ok = true
        // Sin valor, la busqueda global vuelve a ser la de fabrica (la app de Google).
        ok = Sys.put(ctx, Table.SECURE, TARGET, null) && ok
        ok = Sys.put(ctx, Table.SYSTEM, BOTTOM, "1") && ok
        ok = Sys.put(ctx, Table.SYSTEM, ENTRANCE, if (google) "1" else "0") && ok
        // Si la Lupa va hacia abajo, el launcher no debe desplegar los avisos con ese mismo gesto
        // (siguen saliendo al deslizar desde la barra de estado).
        ok = Sys.put(ctx, Table.SYSTEM, PULLDOWN, down.launcher) && ok
        // El monitor de gestos del puente tiene que saber que sentidos estan activos.
        com.smartdeck.app.App.io.execute { com.smartdeck.app.lupa.HomeSwipe.sync(ctx) }
        return ok
    }

    /** Reaplica al launcher la eleccion guardada (por si se cambio desde sus ajustes). */
    fun apply(ctx: Context): Boolean = set(ctx, down(ctx), lupaUp(ctx), googleUp(ctx))
}

/** Modo escritorio (estacion de trabajo) nativo de HyperOS: todas las apps en ventanas. */
object DesktopMode {
    private const val KEY = "miui_dkt_mode"
    fun isOn(ctx: Context): Boolean = (Sys.get(ctx, Table.SYSTEM, KEY) ?: "0") != "0"
    fun set(ctx: Context, on: Boolean): Boolean = Sys.put(ctx, Table.SYSTEM, KEY, if (on) "1" else "0")
}

/** Tipo de aparato: en un movil se ocultan las opciones que solo tienen sentido en una tablet. */
object Device {
    /** Telefono: el lado corto de la pantalla mide menos de 600 dp (el corte de Android para tablets). */
    val isPhone: Boolean
        get() = com.smartdeck.app.App.instance.resources.configuration.smallestScreenWidthDp < 600
}
