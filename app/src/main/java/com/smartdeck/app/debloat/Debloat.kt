package com.smartdeck.app.debloat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import com.smartdeck.app.App
import com.smartdeck.app.R
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Table

/**
 * Lo quitado con debloat/debloat.sh, y cualquier otro paquete de sistema que falte para el
 * usuario o este desactivado, con la forma de devolverlo. Nada se borra del sistema: "pm
 * uninstall --user 0" deja el APK en /system, asi que "install-existing" lo recupera tal cual.
 * Todo pasa por el puente (el shell): una app normal no puede instalar ni activar paquetes.
 */
object Debloat {
    /** La lista de debloat.sh, con su motivo. */
    val known: List<Pair<String, Int>> = listOf(
        "com.qti.qcc" to R.string.db_qcc,
        "com.google.mainline.telemetry" to R.string.db_mainline_telemetry,
        "com.google.mainline.adservices" to R.string.db_adservices,
        "com.google.android.ondevicepersonalization.services" to R.string.db_odp,
        "com.google.android.federatedcompute" to R.string.db_federated,
        "com.xiaomi.barrage" to R.string.db_barrage,
        "com.tencent.soter.soterserver" to R.string.db_soter,
        "org.ifaa.aidl.manager" to R.string.db_ifaa,
        "com.wdstechnology.android.kryten" to R.string.db_kryten,
        "com.xiaomi.entitlement.o2" to R.string.db_o2,
        "com.miui.vsimcore" to R.string.db_vsim,
        "com.android.providers.partnerbookmarks" to R.string.db_partnerbookmarks,
        "com.android.bookmarkprovider" to R.string.db_bookmarkprovider,
        "com.qti.ltebc" to R.string.db_ltebc,
        "com.microsoftsdk.crossdeviceservicebroker" to R.string.db_crossdevice,
    ) + phone()

    /**
     * Lo que trae de mas un movil de Xiaomi global (lista hecha con un Xiaomi 17 Ultra, HyperOS 4).
     * Solo aparece lo que este instalado, asi que en la tablet no estorba.
     */
    private fun phone(): List<Pair<String, Int>> {
        fun group(why: Int, vararg pkgs: String) = pkgs.map { it to why }
        return group(
            R.string.db_preload,
            "cn.wps.moffice_eng", "cn.wps.xiaomi.abroad.lite", "com.alibaba.aliexpresshd",
            "com.amazon.appmanager", "com.amazon.mShop.android.shopping", "com.amazon.mp3",
            "com.facebook.katana", "com.instagram.android", "com.king.candycrushsaga",
            "com.linkedin.android", "com.netflix.mediaclient", "com.opera.app.news",
            "com.spotify.music", "com.zhiliaoapp.musically", "com.booking",
        ) + group(R.string.db_facebook, "com.facebook.appmanager", "com.facebook.services", "com.facebook.system") +
            group(R.string.db_xiaomi_ads, "com.miui.msa.global", "com.miui.analytics", "com.miui.misightservice", "com.miui.bugreport") +
            group(
                R.string.db_xiaomi_app,
                "com.miui.android.fashiongallery", "com.mi.global.bbs", "com.mi.global.shop", "com.xiaomi.mipicks",
                "com.xiaomi.discover", "com.miui.yellowpage", "com.miui.miservice",
                "com.mi.globalbrowser", "com.miui.player", "com.miui.videoplayer", "com.miui.huanji",
                "com.miui.compass", "com.xiaomi.calendar", "com.xiaomi.smarthome",
            ) + group(
                R.string.db_google_extra,
                "com.google.android.apps.magazines", "com.google.android.videos",
                "com.google.android.apps.subscriptions.red", "com.google.android.apps.tachyon", "com.google.android.feedback",
            ) + group(R.string.db_microsoft, "com.microsoft.appmanager", "com.microsoft.deviceintegrationservice") +
            group(R.string.db_carrier, "com.miui.cotaservice", "com.orange.update")
    }

    /** SUSPENDED: congelada con "pm suspend" (no se abre ni avisa); es lo unico que HyperOS 4 deja hacer con las apps de sistema. */
    /** RESTRICTED: ni eso deja (MiSight, COTA...): se cierra y se le niega funcionar en segundo plano. */
    enum class State { ACTIVE, REMOVED, DISABLED, SUSPENDED, RESTRICTED }

    /** [disable]: como se quito (o se quitaria): desactivandolo en vez de desinstalarlo para el usuario. */
    data class Item(val pkg: String, val label: String?, @StringRes val why: Int?, val state: State, val disable: Boolean)

    /** Ajustes de telemetria que cambio debloat.sh: (tabla, clave, valor de fabrica, valor sin telemetria). */
    data class Setting(val table: Table, val key: String, val factory: String, val off: String, @StringRes val title: Int)

    val settings = listOf(
        Setting(Table.GLOBAL, "upload_apk_enable", "1", "0", R.string.tel_upload_apk),
        Setting(Table.GLOBAL, "personalized_ad_enabled", "1", "0", R.string.tel_ads),
        Setting(Table.SYSTEM, "MiuiMultiWindowRecommendSwitch", "1", "0", R.string.tel_multiwindow),
    )

    private val prefs get() = App.instance.getSharedPreferences("debloat", Context.MODE_PRIVATE)

    /**
     * Estado actual, o null sin puente. Ademas de la lista conocida, incluye los paquetes de
     * sistema que falten o esten desactivados, y los que se hayan visto asi alguna vez (para
     * que no desaparezcan de la lista al devolverlos). No llamar en el hilo principal.
     */
    fun scan(ctx: Context): List<Item>? {
        val installed = list("pm list packages") ?: return null
        val all = list("pm list packages -u") ?: return null
        val system = list("pm list packages -s -u") ?: emptySet()
        val disabled = list("pm list packages -d") ?: emptySet()
        val suspended = suspended()

        val seen = prefs.getStringSet("seen", emptySet())!!.toMutableSet()
        val disabledOrigin = prefs.getStringSet("disabledOrigin", emptySet())!!.toMutableSet()
        seen += system.filter { it !in installed }
        seen += disabled
        seen += suspended
        disabledOrigin += disabled
        prefs.edit().putStringSet("seen", seen).putStringSet("disabledOrigin", disabledOrigin).apply()

        val whys = known.toMap()
        val pkgs = (known.map { it.first } + seen).distinct().filter { it in all }
        // De lo que sigue puesto y sin congelar, cuales tienen negado el segundo plano.
        val candidates = pkgs.filter { it in installed && it !in disabled && it !in suspended && it in whys }
        val restricted = restricted(candidates)
        return pkgs.map { pkg ->
            val state = when {
                pkg !in installed -> State.REMOVED
                pkg in disabled -> State.DISABLED
                pkg in suspended -> State.SUSPENDED
                pkg in restricted -> State.RESTRICTED
                else -> State.ACTIVE
            }
            Item(pkg, label(ctx, pkg), whys[pkg], state, disable = pkg in disabledOrigin && pkg !in whys)
        }.sortedWith(compareBy({ it.state == State.ACTIVE }, { it.why == null }, { it.label ?: it.pkg }))
    }

    /** Devuelve un paquete (reinstalarlo para el usuario o reactivarlo). Devuelve la respuesta del sistema. */
    fun restore(item: Item): String? = when (item.state) {
        State.REMOVED -> Bridge.exec("cmd package install-existing --user 0 ${item.pkg}").also { hideFromHome(item.pkg, false) }
        State.DISABLED -> Bridge.exec("pm enable --user 0 ${item.pkg}")
        State.SUSPENDED -> Bridge.exec("pm unsuspend --user 0 ${item.pkg}; " + background(item.pkg, "default"))
            .also { hideFromHome(item.pkg, false) }
        State.RESTRICTED -> Bridge.exec(background(item.pkg, "default"))
        State.ACTIVE -> ""
    }

    /** Lo vuelve a quitar como se quito: desactivado o desinstalado para el usuario (sigue en /system). */
    fun remove(item: Item): String? {
        if (item.disable) return Bridge.exec("pm disable-user --user 0 ${item.pkg}")
        val r = Bridge.exec("pm uninstall --user 0 ${item.pkg}")
        // HyperOS 4 no deja quitar apps de sistema sin root ("only root can delete system app"):
        // se congela, que tambien la deja sin abrirse, sin avisos y sin icono util.
        // Congelar no para sus servicios: ademas se cierra y se le niega el segundo plano y el
        // mantener el movil despierto. Algunas (MiSight, COTA) ni se dejan congelar: les queda esto.
        if (r != null && r.contains("Failure")) {
            hideFromHome(item.pkg, true)
            return Bridge.exec("pm suspend --user 0 ${item.pkg}; am force-stop ${item.pkg}; " + background(item.pkg, "ignore"))
        }
        return r
    }

    private const val HIDDEN = "miui_home_hide_app_list"

    /**
     * Quita (o devuelve) los iconos de [pkg] de la pantalla de inicio de HyperOS: una app congelada
     * sigue saliendo en gris. El launcher guarda sus iconos ocultos en el ajuste seguro
     * miui_home_hide_app_list (una lista JSON de paquete y actividad) y solo lo lee al arrancar: el
     * cambio se ve tras reiniciar el launcher o el movil. Sin el launcher de HyperOS no hace nada.
     */
    fun hideFromHome(pkg: String, hide: Boolean) {
        val ctx = App.instance
        val pm = ctx.packageManager
        val home = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            ?.activityInfo?.packageName
        if (home != "com.miui.home") return
        val current = try {
            org.json.JSONArray(Sys.get(ctx, Table.SECURE, HIDDEN) ?: "[]")
        } catch (_: Exception) {
            return // formato desconocido: mejor no tocarlo
        }
        val out = org.json.JSONArray()
        for (i in 0 until current.length()) {
            val o = current.optJSONObject(i) ?: continue
            if (o.optString("packageName") != pkg) out.put(o)
        }
        if (hide) {
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            val comps = pm.queryIntentActivities(
                launch, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong()),
            ).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            if (comps.isEmpty()) return
            for (c in comps) {
                out.put(org.json.JSONObject().put("packageName", c.packageName).put("activityName", c.className).put("serialNumber", "0"))
            }
        } else if (out.length() == current.length()) {
            return
        }
        Sys.put(ctx, Table.SECURE, HIDDEN, out.toString())
    }

    /** Ordenes que dan ([mode] "default") o niegan ("ignore") a un paquete el segundo plano y los bloqueos de suspension. */
    private fun background(pkg: String, mode: String): String =
        listOf("RUN_ANY_IN_BACKGROUND", "RUN_IN_BACKGROUND", "WAKE_LOCK")
            .joinToString("; ") { "cmd appops set $pkg $it $mode" }

    /** De [pkgs], los que tienen negado el segundo plano. */
    private fun restricted(pkgs: List<String>): Set<String> {
        if (pkgs.isEmpty()) return emptySet()
        val out = Bridge.exec(
            pkgs.joinToString("; ") { "echo \"$it \$(cmd appops get $it RUN_ANY_IN_BACKGROUND)\"" },
            15_000,
        ) ?: return emptySet()
        return out.lineSequence().filter { it.contains("ignore") }.map { it.substringBefore(' ') }.toSet()
    }

    /** Paquetes congelados (suspendidos) para el usuario 0, leidos del volcado del gestor de paquetes. */
    private fun suspended(): Set<String> {
        val out = Bridge.exec("dumpsys package packages | grep -E '^  Package |User 0:.*suspended=true'", 20_000)
            ?: return emptySet()
        val set = mutableSetOf<String>()
        var cur: String? = null
        for (l in out.lineSequence()) {
            if (l.startsWith("  Package [")) cur = l.substringAfter('[').substringBefore(']')
            else if (l.contains("suspended=true")) cur?.let { set += it }
        }
        return set
    }

    private fun list(cmd: String): Set<String>? = Bridge.exec(cmd, 15_000)
        ?.lineSequence()
        ?.map { it.trim().removePrefix("package:") }
        ?.filter { it.isNotEmpty() && !it.contains(' ') }
        ?.toSet()

    /** Nombre visible si Android deja verlo (los quitados suelen no tenerlo a la vista). */
    private fun label(ctx: Context, pkg: String): String? = try {
        val pm = ctx.packageManager
        val info = pm.getApplicationInfo(
            pkg,
            PackageManager.ApplicationInfoFlags.of(
                (PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS).toLong(),
            ),
        )
        pm.getApplicationLabel(info).toString().takeIf { it != pkg }
    } catch (_: Exception) {
        null
    }

    fun settingOn(ctx: Context, s: Setting): Boolean = (Sys.get(ctx, s.table, s.key) ?: s.factory) != s.off

    fun setSetting(ctx: Context, s: Setting, on: Boolean): Boolean =
        Sys.put(ctx, s.table, s.key, if (on) s.factory else s.off)
}
