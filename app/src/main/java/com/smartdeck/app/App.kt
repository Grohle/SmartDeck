package com.smartdeck.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Process
import androidx.compose.runtime.mutableIntStateOf
import com.smartdeck.app.bridge.AutoBridge
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.dex.Dex
import com.smartdeck.app.lupa.HomeSwipe
import com.smartdeck.app.svc.Actions
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AppEntry(val label: String, val pkg: String, val component: ComponentName) {
    val norm: String = fold(label)
    val key: String get() = component.flattenToShortString()
}

/** Minusculas sin acentos, para comparar texto escrito por el usuario. */
fun fold(s: String): String =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        io.execute { Apps.load(this) }
        Bridge.onHotkey = { name -> Actions.hotkey(this, name) }
        Bridge.onSwipe = { v -> HomeSwipe.onSwipe(this, v) }
        Bridge.onAttach = {
            io.execute {
                // HyperOS retira estos permisos al actualizar la app; con el puente se reponen solos.
                val p = packageName
                Bridge.exec(
                    "appops set $p SYSTEM_ALERT_WINDOW allow; appops set $p WRITE_SETTINGS allow; " +
                        "appops set $p 10008 allow; appops set $p 10020 allow; appops set $p 10021 allow; " +
                        "pm grant $p android.permission.WRITE_SECURE_SETTINGS"
                )
                Dex.refresh()
                // Ajustes de la Lupa que quedaran pendientes mientras no habia puente.
                com.smartdeck.app.sys.HomeGesture.apply(this)
                // El monitor de gestos del puente necesita saber sentidos y estado del launcher.
                HomeSwipe.sync(this)
                // El sistema olvida la salida de sonido elegida cuando cae el puente.
                com.smartdeck.app.dex.Audio.reapply(this)
                // Fuera el aviso fijo "SmartDeck se muestra sobre otras aplicaciones" (es del sistema).
                Bridge.wm("quiet-overlay $packageName")?.let { android.util.Log.i("SmartDeck", "aviso de capas: $it") }
            }
            AutoBridge.authorizeIfNeeded()
        }
        Dex.start(this)
        HomeSwipe.watchLauncher(this)
        AutoBridge.init(this)
    }

    companion object {
        lateinit var instance: App
            private set
        val io = Executors.newFixedThreadPool(2)
        val prefs get() = instance.getSharedPreferences("deck", Context.MODE_PRIVATE)
    }
}

/** Indice de apps lanzables, con iconos en cache. */
object Apps {
    @Volatile
    var all: List<AppEntry> = emptyList()
        private set
    /** Cambia cada vez que se recarga el indice, para que Compose se entere. */
    val revision = mutableIntStateOf(0)
    private val icons = ConcurrentHashMap<String, ImageBitmap>()
    private val drawables = ConcurrentHashMap<String, Drawable>()

    fun load(ctx: Context) {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val list = la.getActivityList(null, Process.myUserHandle())
        val out = ArrayList<AppEntry>(list.size)
        for (info in list) {
            // Las entradas propias (SmartDeck, Lupa) no se buscan a si mismas.
            if (info.componentName.className.endsWith("LupaActivity")) continue
            val e = AppEntry(info.label.toString(), info.componentName.packageName, info.componentName)
            out.add(e)
            drawables[e.key] = info.getIcon(0)
        }
        out.sortBy { it.norm }
        all = out
        revision.intValue++
    }

    fun icon(e: AppEntry): ImageBitmap? {
        icons[e.key]?.let { return it }
        val d = drawables[e.key] ?: return null
        return try {
            val bmp = d.toBitmap(144, 144, Bitmap.Config.ARGB_8888).asImageBitmap()
            icons[e.key] = bmp
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun byPackage(pkg: String): AppEntry? = all.firstOrNull { it.pkg == pkg }
    fun byKey(key: String): AppEntry? = all.firstOrNull { it.key == key }

    fun launchIntent(e: AppEntry): Intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(e.component)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /** Cuenta de lanzamientos desde Lupa, para ordenar sugerencias. */
    fun bump(e: AppEntry) {
        val p = App.instance.getSharedPreferences("launches", Context.MODE_PRIVATE)
        p.edit().putInt(e.key, p.getInt(e.key, 0) + 1).apply()
    }

    fun launches(e: AppEntry): Int =
        App.instance.getSharedPreferences("launches", Context.MODE_PRIVATE).getInt(e.key, 0)
}
