package com.smartdeck.app.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartdeck.app.App
import com.smartdeck.app.R
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.debloat.Debloat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.extra.SuperSwitch

/**
 * Debloat: lo que se quito o se desactivo, con un interruptor para devolverlo (o volver a
 * quitarlo), y los ajustes de telemetria. Encendido = como venia de fabrica.
 */
@Composable
fun DebloatScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<Debloat.Item>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    val bridge = Bridge.connected

    LaunchedEffect(tick, bridge) {
        items = withContext(Dispatchers.IO) { Debloat.scan(context.applicationContext) }
        loaded = true
    }

    /** Ejecuta un cambio en segundo plano, avisa del resultado y vuelve a leer el estado. */
    fun act(key: String, block: () -> String?) {
        if (busy != null) return
        busy = key
        App.io.execute {
            val r = block()?.trim().orEmpty()
            App.instance.mainExecutor.execute {
                busy = null
                if (r.isNotEmpty()) Toast.makeText(context, r.lines().last(), Toast.LENGTH_SHORT).show()
                tick++
            }
        }
    }

    Page(stringResource(R.string.tab_debloat)) {
        item {
            Column(PageWidth) {
                Card(CardMargin.padding(top = 12.dp)) {
                    Paragraph(stringResource(R.string.debloat_intro))
                }
                SmallTitle(stringResource(R.string.st_debloat_apps))
            }
        }
        val list = items
        when {
            !bridge -> item { Column(PageWidth) { Card(CardMargin) { Paragraph(stringResource(R.string.debloat_needs_bridge)) } } }
            !loaded || list == null -> item { Column(PageWidth) { Card(CardMargin) { Paragraph(stringResource(R.string.debloat_loading)) } } }
            list.isEmpty() -> item { Column(PageWidth) { Card(CardMargin) { Paragraph(stringResource(R.string.debloat_empty)) } } }
            else -> {
                item {
                    Column(PageWidth) {
                        Card(CardMargin) {
                            // Lo de la lista que sigue puesto: se quita (o se congela) de una vez.
                            val left = list.filter { it.state == Debloat.State.ACTIVE && it.why != null }
                            NavItem(
                                R.drawable.ic_set_debloat, Tint.Red,
                                stringResource(R.string.debloat_apply_all),
                                stringResource(R.string.debloat_apply_all_sum, left.size),
                                enabled = busy == null && left.isNotEmpty(),
                            ) {
                                act("+") { left.joinToString("\n") { Debloat.remove(it).orEmpty() } }
                            }
                            val pending = list.filter { it.state != Debloat.State.ACTIVE }
                            NavItem(
                                R.drawable.ic_set_refresh, Tint.Green,
                                stringResource(R.string.debloat_restore_all),
                                stringResource(R.string.debloat_restore_all_sum, pending.size),
                                enabled = busy == null && pending.isNotEmpty(),
                            ) {
                                act("*") { pending.joinToString("\n") { Debloat.restore(it).orEmpty() } }
                            }
                        }
                    }
                }
                items(list.size) { i ->
                    val it = list[i]
                    Column(PageWidth) {
                        Card(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                            SuperSwitch(
                                checked = it.state == Debloat.State.ACTIVE,
                                enabled = busy == null,
                                // El nombre de la app si Android lo da (las congeladas lo conservan); el motivo, debajo.
                                title = it.label ?: it.why?.let { r -> stringResource(r) } ?: it.pkg,
                                summary = (if (it.label != null && it.why != null) stringResource(it.why) + "\n" else "") +
                                    stringResource(
                                    when {
                                        busy == it.pkg -> R.string.debloat_working
                                        it.state == Debloat.State.REMOVED -> R.string.debloat_state_removed
                                        it.state == Debloat.State.DISABLED -> R.string.debloat_state_disabled
                                        it.state == Debloat.State.SUSPENDED -> R.string.debloat_state_suspended
                                        it.state == Debloat.State.RESTRICTED -> R.string.debloat_state_restricted
                                        else -> R.string.debloat_state_active
                                    },
                                ) + " · " + it.pkg +
                                    // Los que no estan en la lista de debloat los quito o desactivo otro (o venian asi).
                                    (if (it.why == null) "\n" + stringResource(R.string.debloat_not_ours) else ""),
                                onCheckedChange = { on ->
                                    act(it.pkg) { if (on) Debloat.restore(it) else Debloat.remove(it) }
                                },
                            )
                        }
                    }
                }
            }
        }
        item {
            Column(PageWidth) {
                SmallTitle(stringResource(R.string.st_debloat_settings))
                Card(CardMargin) {
                    for (s in Debloat.settings) {
                        val on = remember(tick) { Debloat.settingOn(context, s) }
                        SuperSwitch(
                            checked = on,
                            title = stringResource(s.title),
                            summary = stringResource(R.string.tel_sum),
                            onCheckedChange = { v ->
                                if (!Debloat.setSetting(context, s, v)) {
                                    Toast.makeText(context, context.getString(R.string.saved_bridge_pending), Toast.LENGTH_SHORT).show()
                                }
                                tick++
                            },
                        )
                    }
                }
            }
        }
    }
}
