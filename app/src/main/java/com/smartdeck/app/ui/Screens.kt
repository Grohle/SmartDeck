package com.smartdeck.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.bridge.AutoBridge
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.deck.Layout
import com.smartdeck.app.deck.Space
import com.smartdeck.app.deck.Spaces
import com.smartdeck.app.deck.Windows
import com.smartdeck.app.dex.Dex
import com.smartdeck.app.dex.DexPrefs
import com.smartdeck.app.dex.Wallpapers
import com.smartdeck.app.dex.Touchpad
import com.smartdeck.app.lupa.Engine
import com.smartdeck.app.lupa.LupaActivity
import com.smartdeck.app.lupa.Search
import com.smartdeck.app.ram.Proc
import com.smartdeck.app.ram.Ram
import com.smartdeck.app.sys.DesktopMode
import com.smartdeck.app.sys.HomeGesture
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperCheckbox
import top.yukonga.miuix.kmp.extra.SuperDropdown
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val NO_BRIDGE = "El puente no está en marcha: mira Estado › Puente"

// ---------------------------------------------------------------- Deck

@Composable
fun DeckScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Space?>(null) }
    var creating by remember { mutableStateOf(false) }

    if (creating || editing != null) {
        SpaceEditor(editing, onDone = { creating = false; editing = null; tick++ })
        return
    }

    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun tile(layout: Layout?) = App.io.execute {
        val r = Windows.autoTile(context.applicationContext, layout)
        App.instance.mainExecutor.execute { say(r) }
    }

    Page("SmartDeck") {
        item {
            Column(PageWidth) {
                SmallTitle("Escritorio")
                Card(CardMargin) {
                    val on = remember(tick) { DesktopMode.isOn(context) }
                    SuperSwitch(
                        checked = on,
                        onCheckedChange = {
                            if (!DesktopMode.set(context, it)) say("Guardado. HyperOS lo aplicará en cuanto arranque el puente (SmartDeck lo está intentando)")
                            tick++
                        },
                        title = "Modo escritorio",
                        summary = "Todas las apps en ventanas, con dock. Hasta 4 ventanas a la vez",
                    )
                }

                SmallTitle("Pantalla externa")
                Card(CardMargin) {
                    val dexOn = remember(tick) { Dex.enabled }
                    SuperSwitch(
                        checked = dexOn,
                        onCheckedChange = { Dex.enabled = it; tick++ },
                        title = "Escritorio en pantallas externas",
                        summary = "Al conectar un monitor (cable o inalámbrico) le pone barra de tareas y abre las apps allí en ventanas, en vez de duplicar la tablet",
                    )
                    ValueRow("Pantallas conectadas", if (Dex.displays.isEmpty()) "Ninguna" else Dex.displays.size.toString())
                    SuperArrow(
                        title = "Escritorio virtual en la tablet",
                        summary = "Crea una pantalla de escritorio completa dentro de la tablet: barra de tareas, ventanas a tamaño real y apps allí, sin depender del modo ventanas de HyperOS",
                        onClick = { Dex.openVirtualDesk(context) },
                    )
                    SuperArrow(
                        title = "Conectar pantalla inalámbrica",
                        summary = "Abre la emisión de pantalla del sistema (Miracast)",
                        onClick = {
                            try {
                                context.startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
                            } catch (_: Exception) {
                                say("Este sistema no expone los ajustes de emisión")
                            }
                        },
                    )
                    SuperArrow(
                        title = "Panel táctil",
                        summary = "Usa la tablet como ratón del monitor",
                        onClick = { Touchpad.toggle(context) },
                    )
                    SuperArrow(
                        title = if (Dex.pointerOnExternal) "Ratón físico: en el monitor" else "Ratón físico: en la tablet",
                        summary = "Toca para cambiarlo. También pasa solo al llevar el cursor al borde",
                        onClick = { Dex.togglePointer() },
                    )
                    val sides = listOf("El monitor está a la derecha", "El monitor está a la izquierda")
                    val right = remember(tick) { Dex.monitorOnRight }
                    SuperDropdown(
                        items = sides,
                        selectedIndex = if (right) 0 else 1,
                        title = "Colocación",
                        summary = "Borde por el que el ratón cruza de una pantalla a otra",
                        onSelectedIndexChange = { Dex.monitorOnRight = it == 0; tick++ },
                    )
                    val sim = remember(tick) { Dex.simulated }
                    SuperSwitch(
                        checked = sim,
                        onCheckedChange = { Dex.setSimulated(it); tick++ },
                        title = "Pantalla externa simulada",
                        summary = "Muestra un monitor de prueba en un recuadro, para probar sin cable",
                    )
                    if (!Bridge.connected) Paragraph("El cursor en el monitor y el panel táctil necesitan el puente. $NO_BRIDGE")
                }

                SmallTitle("Aspecto del escritorio externo")
                Card(CardMargin) {
                    val dp = DexPrefs.revision.intValue
                    val scales = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.75f)
                    val scale = remember(dp) { DexPrefs.scale }
                    SuperDropdown(
                        items = scales.map { "${(it * 100).toInt()} %" },
                        selectedIndex = scales.indexOfFirst { kotlin.math.abs(it - scale) < 0.01f }.coerceAtLeast(0),
                        title = "Tamaño de la interfaz",
                        summary = "Se calcula según la resolución de cada monitor; 100 % equivale a un PC a 1080p",
                        onSelectedIndexChange = { DexPrefs.scale = scales[it]; Dex.refresh() },
                    )
                    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                        if (uri != null && !Wallpapers.import(context, uri)) say("No se pudo leer esa imagen")
                    }
                    val names = Wallpapers.presets.map { it.name } + "Imagen propia…"
                    val wall = remember(dp) { DexPrefs.wallpaper }
                    SuperDropdown(
                        items = names,
                        selectedIndex = if (wall == Wallpapers.CUSTOM) names.size - 1 else wall.coerceIn(0, names.size - 2),
                        title = "Fondo de pantalla",
                        onSelectedIndexChange = {
                            if (it == names.size - 1) {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            } else {
                                DexPrefs.wallpaper = it
                            }
                        },
                    )
                    val accents = listOf(
                        "Azul" to 0xFF0A84FF.toInt(), "Verde" to 0xFF30D158.toInt(), "Naranja" to 0xFFFF9F0A.toInt(),
                        "Rosa" to 0xFFFF375F.toInt(), "Violeta" to 0xFFBF5AF2.toInt(), "Gris" to 0xFF8E8E93.toInt(),
                    )
                    val accent = remember(dp) { DexPrefs.accent }
                    SuperDropdown(
                        items = accents.map { it.first },
                        selectedIndex = accents.indexOfFirst { it.second == accent }.coerceAtLeast(0),
                        title = "Color de acento",
                        onSelectedIndexChange = { DexPrefs.accent = accents[it].second },
                    )
                    val top = remember(dp) { DexPrefs.barOnTop }
                    SuperDropdown(
                        items = listOf("Abajo", "Arriba"),
                        selectedIndex = if (top) 1 else 0,
                        title = "Posición de la barra de tareas",
                        onSelectedIndexChange = { DexPrefs.barOnTop = it == 1; Dex.restyle() },
                    )
                    val centered = remember(dp) { DexPrefs.barCentered }
                    SuperDropdown(
                        items = listOf("A la izquierda", "Centrados"),
                        selectedIndex = if (centered) 1 else 0,
                        title = "Iconos de la barra",
                        onSelectedIndexChange = { DexPrefs.barCentered = it == 1 },
                    )
                    val sizes = listOf(44, 52, 62)
                    val size = remember(dp) { DexPrefs.barSize }
                    SuperDropdown(
                        items = listOf("Compacta", "Normal", "Grande"),
                        selectedIndex = sizes.indexOf(size).coerceAtLeast(0).let { if (size !in sizes) 1 else it },
                        title = "Tamaño de la barra",
                        onSelectedIndexChange = { DexPrefs.barSize = sizes[it]; Dex.restyle() },
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.windowButtons },
                        onCheckedChange = { DexPrefs.windowButtons = it },
                        title = "Barra de título en las ventanas",
                        summary = "Para moverlas arrastrando, y minimizar, maximizar y cerrar. Arrastra a un borde para ajustarla a media pantalla",
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.hideGestureLine },
                        onCheckedChange = { DexPrefs.hideGestureLine = it; Dex.refresh() },
                        title = "Ocultar la línea de gestos con monitor",
                        summary = "La línea inferior de HyperOS se pintaría sobre la barra de tareas. Al desconectar el monitor vuelve a como la tenías",
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.desktopIcons },
                        onCheckedChange = { DexPrefs.desktopIcons = it },
                        title = "Iconos en el escritorio",
                        summary = "Se añaden desde el menú de inicio del monitor; pulsación larga para quitarlos",
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.maxResolution },
                        onCheckedChange = { DexPrefs.maxResolution = it; Dex.refresh() },
                        title = "Forzar la resolución más alta",
                        summary = "Por defecto se usa la que negocia el monitor. Actívalo si sale a menos resolución de la que admite",
                    )
                }

                SmallTitle("Mosaico de las ventanas abiertas")
                Card(CardMargin) {
                    SuperArrow(title = "Automático", summary = "Reparte según cuántas ventanas haya", onClick = { tile(null) })
                    for (l in listOf(Layout.COLS3, Layout.MAIN_STACK, Layout.CENTER_WIDE, Layout.COLS2, Layout.GRID4)) {
                        SuperArrow(title = l.label, onClick = { tile(l) })
                    }
                    if (!Bridge.connected) Paragraph(NO_BRIDGE)
                }

                SmallTitle("Espacios")
                Card(CardMargin) {
                    val spaces = remember(tick) { Spaces.all() }
                    if (spaces.isEmpty()) {
                        Paragraph("Un espacio guarda varias apps y su mosaico para abrirlas juntas con un toque: tres tareas en paralelo.")
                    }
                    for (s in spaces) {
                        SuperArrow(
                            title = s.name,
                            summary = s.layout.label + " · " + s.apps.mapNotNull { Apps.byKey(it)?.label }.joinToString(", "),
                            onClick = { App.io.execute { Spaces.launch(context.applicationContext, s) } },
                            endActions = {
                                TextButton("Editar", onClick = { editing = s })
                            },
                        )
                    }
                    SuperArrow(title = "Nuevo espacio", summary = "Elige hasta 4 apps y un mosaico", onClick = { creating = true })
                }

                SmallTitle("Ajuste")
                Card(CardMargin) {
                    val values = listOf(0, 120, 200, 260)
                    val labels = listOf("Sin reserva (ventanas hasta abajo)", "Pequeña", "Normal", "Grande")
                    val current = remember(tick) { Windows.dockReserve }
                    SuperDropdown(
                        items = labels,
                        selectedIndex = values.indexOf(current).coerceAtLeast(0).let { if (current !in values) 2 else it },
                        title = "Espacio para el dock",
                        summary = "Margen inferior que respeta el mosaico",
                        onSelectedIndexChange = { Windows.dockReserve = values[it]; tick++ },
                    )
                    val clean = remember(tick) { App.prefs.getBoolean("cleanBeforeSpace", false) }
                    SuperSwitch(
                        checked = clean,
                        onCheckedChange = { App.prefs.edit().putBoolean("cleanBeforeSpace", it).apply(); tick++ },
                        title = "Liberar RAM al abrir un espacio",
                        summary = "Cierra procesos en caché antes de lanzar las apps",
                    )
                }

                SmallTitle("Actualización")
                Card(CardMargin) {
                    ValueRow("Versión instalada", remember { Updater.current(context) })
                    SuperArrow(
                        title = "Buscar e instalar la última",
                        summary = "Descarga la APK publicada en github.com/Grohle/SmartDeck y la instala encima, sin perder datos",
                        onClick = { Updater.update(context) },
                    )
                }

                SmallTitle("Atajos de teclado")
                Card(CardMargin) {
                    ValueRow("Lupa", "Alt + Espacio")
                    ValueRow("Mosaico automático", "Ctrl + Alt + T")
                    ValueRow("Cuadrícula 2×2", "Ctrl + Alt + G")
                    ValueRow("Ventana a media pantalla", "Ctrl + Alt + ← / →")
                    ValueRow("Ventana a una columna", "Ctrl + Alt + 1 / 2 / 3")
                    ValueRow("Maximizar ventana", "Ctrl + Alt + ↑")
                    ValueRow("Ratón al monitor / a la tablet", "Ctrl + Alt + M")
                    ValueRow("Panel táctil", "Ctrl + Alt + P")
                    ValueRow("Mostrar el escritorio del monitor", "Ctrl + Alt + D")
                    ValueRow("Minimizar ventana", "Ctrl + Alt + ↓")
                    ValueRow("Cerrar ventana", "Ctrl + Alt + W")
                }
            }
        }
    }
}

@Composable
private fun SpaceEditor(original: Space?, onDone: () -> Unit) {
    val context = LocalContext.current
    var layout by remember { mutableStateOf(original?.layout ?: Layout.COLS3) }
    var picked by remember { mutableStateOf(original?.apps ?: emptyList()) }
    val revision = Apps.revision.intValue
    val apps = remember(revision) { Apps.all }
    val layouts = listOf(Layout.COLS3, Layout.MAIN_STACK, Layout.CENTER_WIDE, Layout.COLS2, Layout.GRID4)

    Page(if (original == null) "Nuevo espacio" else "Editar espacio") {
        item {
            Column(PageWidth) {
                Card(CardMargin) {
                    SuperDropdown(
                        items = layouts.map { it.label },
                        selectedIndex = layouts.indexOf(layout).coerceAtLeast(0),
                        title = "Mosaico",
                        onSelectedIndexChange = { layout = layouts[it] },
                    )
                    ValueRow("Apps elegidas", "${picked.size} de ${layout.slots.size}")
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.End) {
                        if (original != null) {
                            TextButton("Eliminar", onClick = { Spaces.delete(original.id); onDone() })
                            Spacer(Modifier.width(8.dp))
                            TextButton("Acceso directo", onClick = {
                                if (!Spaces.pinShortcut(context, original)) {
                                    Toast.makeText(context, "El launcher no admite accesos directos", Toast.LENGTH_SHORT).show()
                                }
                            })
                            Spacer(Modifier.width(8.dp))
                        }
                        TextButton("Cancelar", onClick = onDone)
                        Spacer(Modifier.width(8.dp))
                        TextButton("Guardar", enabled = picked.size >= 2, onClick = {
                            val names = picked.mapNotNull { Apps.byKey(it)?.label }
                            Spaces.save(
                                Space(
                                    original?.id ?: System.currentTimeMillis().toString(36),
                                    names.joinToString(" + "), layout, picked.take(layout.slots.size),
                                )
                            )
                            onDone()
                        })
                    }
                }
                SmallTitle("Apps (en el orden en que las marques)")
            }
        }
        items(apps.size) { i ->
            val e = apps[i]
            Column(PageWidth) {
                Card(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                    val index = picked.indexOf(e.key)
                    SuperCheckbox(
                        title = e.label,
                        summary = if (index >= 0) "Hueco ${index + 1}" else null,
                        checked = index >= 0,
                        onCheckedChange = { on ->
                            picked = if (on) {
                                if (picked.size < layout.slots.size) picked + e.key else picked
                            } else {
                                picked - e.key
                            }
                        },
                        endActions = { AppIcon(e, 36) },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Lupa

@Composable
fun LupaScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    Page("Lupa") {
        item {
            Column(PageWidth) {
                SmallTitle("Gestos en la pantalla de inicio")
                Card(CardMargin) {
                    val down = remember(tick) { HomeGesture.lupaDown(context) }
                    val up = remember(tick) { HomeGesture.lupaUp(context) }
                    val google = remember(tick) { HomeGesture.googleUp(context) }
                    fun apply(d: Boolean, u: Boolean, g: Boolean) {
                        if (!HomeGesture.set(context, d, u, g)) {
                            Toast.makeText(context, "Guardado. HyperOS lo aplicará en cuanto arranque el puente (SmartDeck lo está intentando)", Toast.LENGTH_SHORT).show()
                        }
                        tick++
                    }
                    SuperSwitch(
                        checked = down,
                        onCheckedChange = { apply(it, up, google) },
                        title = "Lupa al deslizar hacia abajo",
                        summary = "Como en un iPad. Los avisos siguen saliendo desde la barra de estado",
                    )
                    SuperSwitch(
                        checked = up,
                        onCheckedChange = { apply(down, it, if (it) false else google) },
                        title = "Lupa al deslizar hacia arriba",
                        summary = "Sustituye a la búsqueda de Google en ese gesto",
                    )
                    SuperSwitch(
                        checked = google,
                        onCheckedChange = { apply(down, if (it) false else up, it) },
                        title = "Búsqueda de Google al deslizar hacia arriba",
                        summary = if (google) "Activada (comportamiento de fábrica)" else "Desactivada",
                    )
                    if (!Bridge.connected) Paragraph("Los gestos de la Lupa los detecta el puente. $NO_BRIDGE")
                }

                SmallTitle("Buscador")
                Card(CardMargin) {
                    val engines = Engine.entries
                    val engine = remember(tick) { Search.engine }
                    SuperDropdown(
                        items = engines.map { it.label },
                        selectedIndex = engines.indexOf(engine),
                        title = "Buscar en la web con",
                        summary = "Lupa no se conecta a Internet: abre la búsqueda en tu navegador",
                        onSelectedIndexChange = { Search.engine = engines[it]; tick++ },
                    )
                    ValueRow("Buscar archivos", if (Bridge.connected) "Activo" else "Necesita el puente")
                    SuperArrow(
                        title = "Abrir Lupa",
                        summary = "También con Alt + Espacio o desde su icono",
                        onClick = { context.startActivity(Intent(context, LupaActivity::class.java)) },
                    )
                }

                SmallTitle("Qué busca")
                Card(CardMargin) {
                    Paragraph(
                        "Apps, ajustes del sistema, archivos por nombre, cuentas (12,5*4+3), acciones de SmartDeck " +
                            "(mosaico, liberar RAM, modo escritorio) y búsqueda web. Con el campo vacío sugiere tus apps recientes. " +
                            "Flechas y Enter funcionan con teclado físico."
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- RAM

@Composable
fun RamScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var mem by remember { mutableStateOf(Ram.mem()) }
    var procs by remember { mutableStateOf<List<Proc>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var protectedApps by remember { mutableStateOf(Ram.protectedApps) }
    val bridge = Bridge.connected

    LaunchedEffect(tick, bridge) {
        procs = withContext(Dispatchers.IO) { Ram.top(context) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            mem = Ram.mem()
            delay(2000)
        }
    }

    fun act(block: () -> String) {
        if (busy) return
        busy = true
        App.io.execute {
            val r = block()
            App.instance.mainExecutor.execute { message = r; busy = false; tick++ }
        }
    }

    Page("RAM") {
        item {
            Column(PageWidth) {
                SmallTitle("Memoria")
                Card(CardMargin) {
                    ValueRow("En uso", "${mb(mem.usedKb)} de ${mb(mem.totalKb)}")
                    LinearProgressIndicator(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        progress = if (mem.totalKb > 0) mem.usedKb.toFloat() / mem.totalKb else 0f,
                    )
                    ValueRow("Disponible", mb(mem.availKb))
                    if (mem.swapTotalKb > 0) {
                        ValueRow("Comprimida (zram)", "${mb(mem.swapUsedKb)} de ${mb(mem.swapTotalKb)}")
                    }
                }

                SmallTitle("Liberar")
                Card(CardMargin) {
                    SuperArrow(
                        title = "Limpieza suave",
                        summary = "Cierra solo procesos en caché. No interrumpe nada",
                        enabled = !busy,
                        onClick = {
                            act {
                                val r = Ram.clean(context.applicationContext, deep = false)
                                if (r.freedKb > 1024) "Liberados ${mb(r.freedKb)}" else "No había nada que liberar"
                            }
                        },
                    )
                    SuperArrow(
                        title = "Limpieza profunda",
                        summary = "Detiene las apps en segundo plano que no estén protegidas. Respeta música, VPN y lo visible",
                        enabled = !busy && bridge,
                        onClick = {
                            act {
                                val r = Ram.clean(context.applicationContext, deep = true)
                                "${r.closed} apps detenidas · ${if (r.freedKb > 0) mb(r.freedKb) + " liberados" else "sin cambio apreciable"}"
                            }
                        },
                    )
                    SuperArrow(
                        title = "Comprimir en lugar de cerrar",
                        summary = "Mueve a zram la memoria de las apps en reposo. Siguen abiertas",
                        enabled = !busy && bridge,
                        onClick = {
                            act {
                                val freed = Ram.compact()
                                when {
                                    freed == null -> NO_BRIDGE
                                    freed > 1024 -> "Compactado: ${mb(freed)} más disponibles"
                                    else -> "Compactado"
                                }
                            }
                        },
                    )
                    message?.let { Paragraph(it) }
                    if (!bridge) Paragraph("Sin puente solo está la limpieza suave. $NO_BRIDGE")
                }

                SmallTitle("Apps en memoria")
            }
        }
        val list = procs
        if (list == null) {
            item { Column(PageWidth) { Card(CardMargin) { Paragraph("Android solo deja ver la memoria de otras apps con el puente activo.") } } }
        } else {
            val shown = list.filter { it.rssKb > 40 * 1024 }.take(40)
            items(shown.size) { i ->
                val p = shown[i]
                Column(PageWidth) {
                    Card(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                        val isProtected = p.pkg in protectedApps
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppIcon(Apps.byPackage(p.pkg), 36)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.label, fontWeight = FontWeight.Medium, style = MiuixTheme.textStyles.body1)
                                Text(
                                    mb(p.rssKb) + " · " + stateOf(p) + if (isProtected) " · protegida" else "",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.body2,
                                )
                            }
                            if (p.user) {
                                TextButton(if (isProtected) "Desproteger" else "Proteger", onClick = {
                                    Ram.protect(context.applicationContext, p.pkg, !isProtected)
                                    protectedApps = Ram.protectedApps
                                })
                                Spacer(Modifier.width(6.dp))
                                TextButton("Cerrar", enabled = !busy && !isProtected && p.pkg != context.packageName, onClick = {
                                    act {
                                        Bridge.exec("am force-stop ${p.pkg}")
                                        Thread.sleep(500)
                                        "${p.label} cerrada"
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(PageWidth) {
                Paragraph(
                    "Proteger una app: SmartDeck no la cierra, queda bloqueada frente al limpiador de HyperOS " +
                        "(tras reiniciar) y exenta de la optimización de batería."
                )
            }
        }
    }
}

private fun stateOf(p: Proc): String = when {
    p.adj <= 0 -> "en primer plano"
    p.adj <= 250 -> "activa (visible o con servicio)"
    p.adj < 700 -> "servicio en segundo plano"
    p.adj < 900 -> "en segundo plano"
    else -> "en caché"
}

// ---------------------------------------------------------------- Estado

@Composable
fun StatusScreen() {
    val context = LocalContext.current
    Page("Estado") {
        item {
            Column(PageWidth) {
                SmallTitle("Permisos")
                Card(CardMargin) {
                    ValueRow("Cambiar ajustes del sistema", if (Sys.canWriteSecure(context)) "Concedido" else "Falta")
                    ValueRow("Buscar archivos", if (Bridge.connected) "Activo (vía puente)" else "Necesita el puente")
                    ValueRow("Atajos de teclado", if (Bridge.connected) "Activos (vía puente)" else "Necesitan el puente")
                }
                SmallTitle("Puente")
                Card(CardMargin) {
                    ValueRow("Estado", if (Bridge.connected) "Conectado" else "Inactivo")
                    if (AutoBridge.status.isNotBlank() && !Bridge.connected) Paragraph(AutoBridge.status)
                    var auto by remember { mutableStateOf(AutoBridge.enabled) }
                    SuperSwitch(
                        checked = auto,
                        onCheckedChange = { auto = it; AutoBridge.enabled = it },
                        title = "Arrancarlo y reponerlo sola",
                        summary = "La app se conecta al servicio de depuración de la propia tablet, sin PC. Usa la «Depuración inalámbrica» de Android, que enciende ella misma cuando hay Wi‑Fi",
                    )
                    if (!Bridge.connected) {
                        SuperArrow(
                            title = "Arrancar el puente ahora",
                            onClick = { AutoBridge.ensure("a mano", userAction = true) },
                        )
                    }
                    Paragraph(
                        "El puente es un pequeño proceso con permisos de adb que recoloca ventanas, lleva el ratón al monitor, elige la salida de sonido, " +
                            "lee la memoria de las apps, busca archivos y escucha los atajos de teclado. Android lo cierra cada vez que reinicia su servicio de depuración " +
                            "(al reiniciar la tablet o al cambiar lo que hay en el USB‑C); SmartDeck lo vuelve a arrancar. " +
                            "La primera vez Android pregunta si permite la depuración para SmartDeck: hay que marcar «Permitir siempre»."
                    )
                }
            }
        }
    }
}
