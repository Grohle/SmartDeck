package com.smartdeck.app.deck

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.smartdeck.app.App
import com.smartdeck.app.Apps
import com.smartdeck.app.R
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.ram.Ram
import com.smartdeck.app.svc.Actions
import com.smartdeck.app.sys.DesktopMode
import org.json.JSONArray
import org.json.JSONObject

/** Un espacio de trabajo: varias apps (normalmente tres) y el mosaico en que se colocan. */
class Space(val id: String, val name: String, val layout: Layout, val apps: List<String>) {
    fun json(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("layout", layout.name).put("apps", JSONArray(apps))

    companion object {
        fun from(o: JSONObject): Space? = try {
            val a = o.getJSONArray("apps")
            Space(
                o.getString("id"), o.getString("name"), Layout.valueOf(o.getString("layout")),
                (0 until a.length()).map { a.getString(it) },
            )
        } catch (_: Exception) {
            null
        }
    }
}

object Spaces {
    fun all(): List<Space> {
        val raw = App.prefs.getString("spaces", null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { Space.from(a.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun store(list: List<Space>) {
        App.prefs.edit().putString("spaces", JSONArray(list.map { it.json() }).toString()).apply()
    }

    fun save(s: Space) = store(all().filter { it.id != s.id } + s)
    fun delete(id: String) = store(all().filter { it.id != id })
    fun byId(id: String): Space? = all().firstOrNull { it.id == id }

    private fun toast(ctx: Context, text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx.applicationContext, text, Toast.LENGTH_SHORT).show() }
    }

    /**
     * Abre las apps del espacio en ventanas y las coloca en mosaico. Bloquea unos segundos:
     * llamar fuera del hilo principal.
     */
    fun launch(ctx: Context, space: Space) {
        val entries = space.apps.mapNotNull { Apps.byKey(it) }
        if (entries.isEmpty()) {
            toast(ctx, "Las apps de «${space.name}» ya no están instaladas")
            return
        }
        if (App.prefs.getBoolean("cleanBeforeSpace", false)) Ram.clean(ctx, deep = false, keep = entries.map { it.pkg }.toSet())
        if (!DesktopMode.isOn(ctx)) {
            if (!DesktopMode.set(ctx, true)) {
                toast(ctx, "No se pudo activar el modo escritorio (falta el permiso de ajustes)")
                return
            }
            Thread.sleep(1500)
        }
        if (!Bridge.isAlive) {
            // Sin puente no se pueden recolocar ventanas: al menos se abren las apps en ventana.
            for (e in entries) {
                try {
                    val opts = ActivityOptions.makeBasic().toBundle()
                    opts.putInt("android.activity.windowingMode", 5)
                    ctx.startActivity(Apps.launchIntent(e), opts)
                } catch (_: Exception) {
                }
                Thread.sleep(700)
            }
            toast(ctx, "Apps abiertas. Para el mosaico exacto hace falta el puente (iniciar_puente)")
            return
        }
        for (e in entries) {
            // Entre comillas simples: los nombres de clase pueden llevar '$'.
            Bridge.exec("am start --windowingMode 5 -n '${e.component.flattenToShortString()}'")
            Thread.sleep(650)
        }
        // Espera a que todas tengan ventana libre y las ordena como en el espacio.
        var wins: List<Win> = emptyList()
        for (attempt in 0 until 12) {
            val list = Windows.list() ?: break
            wins = entries.mapNotNull { e -> list.firstOrNull { it.pkg == e.pkg } }
            if (wins.size == entries.size) break
            Thread.sleep(350)
        }
        if (wins.isEmpty()) {
            toast(ctx, "HyperOS no abrió las apps en ventana")
            return
        }
        Windows.apply(ctx, space.layout, wins)
        Thread.sleep(500)
        // Segunda pasada: algunas apps recolocan su ventana al terminar de arrancar.
        Windows.list()?.let { list ->
            val again = entries.mapNotNull { e -> list.firstOrNull { it.pkg == e.pkg } }
            if (again.isNotEmpty()) Windows.apply(ctx, space.layout, again)
        }
        if (wins.size < entries.size) toast(ctx, "${wins.size} de ${entries.size} apps admiten ventana")
    }

    fun pinShortcut(ctx: Context, space: Space): Boolean {
        val sm = ctx.getSystemService(ShortcutManager::class.java)
        if (!sm.isRequestPinShortcutSupported) return false
        val intent = Intent(ctx, SpaceLaunchActivity::class.java)
            .setAction(Intent.ACTION_VIEW).putExtra("space", space.id)
        val info = ShortcutInfo.Builder(ctx, "space-${space.id}")
            .setShortLabel(space.name)
            .setIcon(Icon.createWithResource(ctx, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        return sm.requestPinShortcut(info, null)
    }
}

/** Actividad sin interfaz: lanza el espacio indicado y termina. */
class SpaceLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val space = intent.getStringExtra("space")?.let { Spaces.byId(it) }
        val app = applicationContext
        // Acciones sueltas, para automatizar desde accesos directos u otras apps:
        //   am start -n com.smartdeck.app/.deck.SpaceLaunchActivity --es do cols3
        val action = intent.getStringExtra("do")
        if (action != null) {
            when (action) {
                "tile" -> Actions.tile(app)
                "cols2" -> Actions.tile(app, Layout.COLS2)
                "cols3" -> Actions.tile(app, Layout.COLS3)
                "stack" -> Actions.tile(app, Layout.MAIN_STACK)
                "center" -> Actions.tile(app, Layout.CENTER_WIDE)
                "grid" -> Actions.tile(app, Layout.GRID4)
                "clean" -> Actions.clean(app, deep = false)
                "lupa" -> Actions.lupa(app)
            }
        } else if (space == null) {
            Toast.makeText(app, "Ese espacio ya no existe", Toast.LENGTH_SHORT).show()
        } else {
            App.io.execute { Spaces.launch(app, space) }
        }
        finish()
    }
}
