package com.smartdeck.app.debloat

import android.content.Context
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
    )

    enum class State { ACTIVE, REMOVED, DISABLED }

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

        val seen = prefs.getStringSet("seen", emptySet())!!.toMutableSet()
        val disabledOrigin = prefs.getStringSet("disabledOrigin", emptySet())!!.toMutableSet()
        seen += system.filter { it !in installed }
        seen += disabled
        disabledOrigin += disabled
        prefs.edit().putStringSet("seen", seen).putStringSet("disabledOrigin", disabledOrigin).apply()

        val whys = known.toMap()
        val pkgs = (known.map { it.first } + seen).distinct().filter { it in all }
        return pkgs.map { pkg ->
            val state = when {
                pkg !in installed -> State.REMOVED
                pkg in disabled -> State.DISABLED
                else -> State.ACTIVE
            }
            Item(pkg, label(ctx, pkg), whys[pkg], state, disable = pkg in disabledOrigin && pkg !in whys)
        }.sortedWith(compareBy({ it.state == State.ACTIVE }, { it.why == null }, { it.label ?: it.pkg }))
    }

    /** Devuelve un paquete (reinstalarlo para el usuario o reactivarlo). Devuelve la respuesta del sistema. */
    fun restore(item: Item): String? = when (item.state) {
        State.REMOVED -> Bridge.exec("cmd package install-existing --user 0 ${item.pkg}")
        State.DISABLED -> Bridge.exec("pm enable --user 0 ${item.pkg}")
        State.ACTIVE -> ""
    }

    /** Lo vuelve a quitar como se quito: desactivado o desinstalado para el usuario (sigue en /system). */
    fun remove(item: Item): String? =
        if (item.disable) Bridge.exec("pm disable-user --user 0 ${item.pkg}")
        else Bridge.exec("pm uninstall --user 0 ${item.pkg}")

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
