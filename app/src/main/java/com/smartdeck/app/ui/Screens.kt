package com.smartdeck.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.R
import com.smartdeck.app.bridge.AutoBridge
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.bridge.Root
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
import com.smartdeck.app.sys.Device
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

/** Nombre traducido de un mosaico (los enum llevan su etiqueta en espanol). */
@Composable
private fun layoutName(l: Layout): String = stringResource(
    when (l) {
        Layout.FULL -> R.string.layout_full
        Layout.COLS2 -> R.string.layout_cols2
        Layout.COLS3 -> R.string.layout_cols3
        Layout.MAIN_STACK -> R.string.layout_main_stack
        Layout.CENTER_WIDE -> R.string.layout_center_wide
        Layout.GRID4 -> R.string.layout_grid4
    }
)

// ---------------------------------------------------------------- Deck

/** Subpaginas del Deck. */
private enum class DeckPage { EXTERNAL, LOOK, TILING, SPACES, TUNING, RAM }

/**
 * Deck: todo lo del modo escritorio. La portada es un menu con iconos; cada apartado abre su
 * subpagina (el gesto de atras vuelve a la portada).
 */
@Composable
fun DeckScreen(onOpenSettings: () -> Unit = {}) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf<DeckPage?>(null) }
    var editing by remember { mutableStateOf<Space?>(null) }
    var creating by remember { mutableStateOf(false) }

    if (creating || editing != null) {
        BackHandler { creating = false; editing = null }
        SpaceEditor(editing, onDone = { creating = false; editing = null; tick++ })
        return
    }

    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun tile(layout: Layout?) = App.io.execute {
        val r = Windows.autoTile(context.applicationContext, layout)
        App.instance.mainExecutor.execute { say(r) }
    }
    val back = { page = null }

    when (page) {
        DeckPage.RAM -> return RamScreen(onBack = back)
        DeckPage.EXTERNAL -> return Page(stringResource(R.string.nav_external_opts), onBack = back) {
            item {
                Column(PageWidth) {
                Card(CardMargin) {
                    val sides = listOf(Dex.Side.RIGHT, Dex.Side.LEFT, Dex.Side.TOP, Dex.Side.BOTTOM)
                    val names = listOf(
                        stringResource(R.string.side_right), stringResource(R.string.side_left),
                        stringResource(R.string.side_top), stringResource(R.string.side_bottom),
                    )
                    val side = remember(tick) { Dex.monitorSide }
                    SuperDropdown(
                        items = names,
                        selectedIndex = sides.indexOf(side).coerceAtLeast(0),
                        title = stringResource(R.string.placement),
                        summary = stringResource(R.string.placement_sum),
                        onSelectedIndexChange = { Dex.monitorSide = sides[it]; tick++ },
                    )
                    SuperSwitch(
                        checked = remember(tick) { com.smartdeck.app.ui.ComposeOverlay.fixedEnabled },
                        onCheckedChange = { com.smartdeck.app.ui.ComposeOverlay.fixedEnabled = it; tick++ },
                        title = stringResource(R.string.hosted_overlays),
                        summary = stringResource(R.string.hosted_overlays_sum),
                    )
                    SuperSwitch(
                        checked = remember(tick) { com.smartdeck.app.dex.DexPrefs.allResizable },
                        onCheckedChange = { com.smartdeck.app.dex.DexPrefs.allResizable = it; Dex.resizableChanged(); tick++ },
                        title = stringResource(R.string.all_resizable),
                        summary = stringResource(R.string.all_resizable_sum),
                    )
                    val sim = remember(tick) { Dex.simulated }
                    SuperSwitch(
                        checked = sim,
                        onCheckedChange = { Dex.setSimulated(it); tick++ },
                        title = stringResource(R.string.simulated_display),
                        summary = stringResource(R.string.simulated_display_sum),
                    )
                    if (!Bridge.connected) Paragraph(stringResource(R.string.external_needs_bridge))
                }
                }
            }
        }
        DeckPage.LOOK -> return Page(stringResource(R.string.st_external_look), onBack = back) {
            item {
                Column(PageWidth) {
                Card(CardMargin) {
                    val dp = DexPrefs.revision.intValue
                    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                        if (uri != null && !Wallpapers.import(context, uri)) say(context.getString(R.string.wallpaper_read_fail))
                    }
                    val names = Wallpapers.presets.map { it.name } + stringResource(R.string.wallpaper_custom)
                    val wall = remember(dp) { DexPrefs.wallpaper }
                    SuperDropdown(
                        items = names,
                        selectedIndex = if (wall == Wallpapers.CUSTOM) names.size - 1 else wall.coerceIn(0, names.size - 2),
                        title = stringResource(R.string.wallpaper),
                        onSelectedIndexChange = {
                            if (it == names.size - 1) {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            } else {
                                DexPrefs.wallpaper = it
                            }
                        },
                    )
                    val accents = listOf(
                        stringResource(R.string.accent_blue) to 0xFF0A84FF.toInt(),
                        stringResource(R.string.accent_green) to 0xFF30D158.toInt(),
                        stringResource(R.string.accent_orange) to 0xFFFF9F0A.toInt(),
                        stringResource(R.string.accent_pink) to 0xFFFF375F.toInt(),
                        stringResource(R.string.accent_violet) to 0xFFBF5AF2.toInt(),
                        stringResource(R.string.accent_gray) to 0xFF8E8E93.toInt(),
                    )
                    val accent = remember(dp) { DexPrefs.accent }
                    SuperDropdown(
                        items = accents.map { it.first },
                        selectedIndex = accents.indexOfFirst { it.second == accent }.coerceAtLeast(0),
                        title = stringResource(R.string.accent),
                        onSelectedIndexChange = { DexPrefs.accent = accents[it].second },
                    )
                    val top = remember(dp) { DexPrefs.barOnTop }
                    SuperDropdown(
                        items = listOf(stringResource(R.string.bar_bottom), stringResource(R.string.bar_top)),
                        selectedIndex = if (top) 1 else 0,
                        title = stringResource(R.string.bar_position),
                        onSelectedIndexChange = { DexPrefs.barOnTop = it == 1; Dex.restyle() },
                    )
                    val centered = remember(dp) { DexPrefs.barCentered }
                    SuperDropdown(
                        items = listOf(stringResource(R.string.bar_left), stringResource(R.string.bar_centered)),
                        selectedIndex = if (centered) 1 else 0,
                        title = stringResource(R.string.bar_icons),
                        onSelectedIndexChange = { DexPrefs.barCentered = it == 1 },
                    )
                    val sizes = listOf(44, 52, 62)
                    val size = remember(dp) { DexPrefs.barSize }
                    SuperDropdown(
                        items = listOf(stringResource(R.string.bar_compact), stringResource(R.string.bar_normal), stringResource(R.string.bar_large)),
                        selectedIndex = sizes.indexOf(size).coerceAtLeast(0).let { if (size !in sizes) 1 else it },
                        title = stringResource(R.string.bar_size),
                        onSelectedIndexChange = { DexPrefs.barSize = sizes[it]; Dex.restyle() },
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.windowButtons },
                        onCheckedChange = { DexPrefs.windowButtons = it },
                        title = stringResource(R.string.window_buttons),
                        summary = stringResource(R.string.window_buttons_sum),
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.hideGestureLine },
                        onCheckedChange = { DexPrefs.hideGestureLine = it; Dex.refresh() },
                        title = stringResource(R.string.hide_gesture_line),
                        summary = stringResource(R.string.hide_gesture_line_sum),
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.desktopIcons },
                        onCheckedChange = { DexPrefs.desktopIcons = it },
                        title = stringResource(R.string.desktop_icons),
                        summary = stringResource(R.string.desktop_icons_sum),
                    )
                    SuperSwitch(
                        checked = remember(dp) { DexPrefs.maxResolution },
                        onCheckedChange = { DexPrefs.maxResolution = it; Dex.refresh() },
                        title = stringResource(R.string.max_resolution),
                        summary = stringResource(R.string.max_resolution_sum),
                    )
                }

                }
            }
        }
        DeckPage.TILING -> return Page(stringResource(R.string.nav_tiling), onBack = back) {
            item {
                Column(PageWidth) {
                Card(CardMargin) {
                    SuperArrow(
                        title = stringResource(R.string.tile_auto),
                        summary = stringResource(R.string.tile_auto_sum),
                        onClick = { tile(null) },
                    )
                    for (l in listOf(Layout.COLS3, Layout.MAIN_STACK, Layout.CENTER_WIDE, Layout.COLS2, Layout.GRID4)) {
                        SuperArrow(title = layoutName(l), onClick = { tile(l) })
                    }
                    if (!Bridge.connected) Paragraph(stringResource(R.string.no_bridge))
                }

                }
            }
        }
        DeckPage.SPACES -> return Page(stringResource(R.string.st_spaces), onBack = back) {
            item {
                Column(PageWidth) {
                Card(CardMargin) {
                    val spaces = remember(tick) { Spaces.all() }
                    if (spaces.isEmpty()) {
                        Paragraph(stringResource(R.string.spaces_intro))
                    }
                    for (s in spaces) {
                        SuperArrow(
                            title = s.name,
                            summary = layoutName(s.layout) + " · " +
                                s.apps.mapNotNull { Apps.byKey(it)?.label }.joinToString(", "),
                            onClick = { App.io.execute { Spaces.launch(context.applicationContext, s) } },
                            endActions = {
                                TextButton(stringResource(R.string.edit), onClick = { editing = s })
                            },
                        )
                    }
                    SuperArrow(
                        title = stringResource(R.string.space_new),
                        summary = stringResource(R.string.space_new_sum),
                        onClick = { creating = true },
                    )
                }

                }
            }
        }
        DeckPage.TUNING -> return Page(stringResource(R.string.nav_tuning), onBack = back) {
            item {
                Column(PageWidth) {
                Card(CardMargin) {
                    val values = listOf(0, 120, 200, 260)
                    val labels = listOf(
                        stringResource(R.string.dock_none),
                        stringResource(R.string.dock_small),
                        stringResource(R.string.dock_normal),
                        stringResource(R.string.dock_large),
                    )
                    val current = remember(tick) { Windows.dockReserve }
                    SuperDropdown(
                        items = labels,
                        selectedIndex = values.indexOf(current).coerceAtLeast(0).let { if (current !in values) 2 else it },
                        title = stringResource(R.string.dock_reserve),
                        summary = stringResource(R.string.dock_reserve_sum),
                        onSelectedIndexChange = { Windows.dockReserve = values[it]; tick++ },
                    )
                    val clean = remember(tick) { App.prefs.getBoolean("cleanBeforeSpace", false) }
                    SuperSwitch(
                        checked = clean,
                        onCheckedChange = { App.prefs.edit().putBoolean("cleanBeforeSpace", it).apply(); tick++ },
                        title = stringResource(R.string.clean_before_space),
                        summary = stringResource(R.string.clean_before_space_sum),
                    )
                }

                }
            }
        }
        null -> {}
    }

    Page(stringResource(R.string.tab_deck)) {
        item {
            Column(PageWidth) {
                UpdateBanner(onOpenSettings)

                // El modo escritorio, el mosaico y los espacios son de tablet; en el movil queda el monitor.
                if (!Device.isPhone) {
                SmallTitle(stringResource(R.string.st_desktop))
                Card(CardMargin) {
                    val on = remember(tick) { DesktopMode.isOn(context) }
                    SwitchItem(
                        R.drawable.ic_set_desktop, Tint.Blue,
                        title = stringResource(R.string.desktop_mode),
                        summary = stringResource(R.string.desktop_mode_sum),
                        checked = on,
                        onCheckedChange = {
                            if (!DesktopMode.set(context, it)) say(context.getString(R.string.saved_bridge_pending))
                            tick++
                        },
                    )
                    NavItem(R.drawable.ic_set_mosaic, Tint.Orange, stringResource(R.string.nav_tiling), stringResource(R.string.nav_tiling_sum)) {
                        page = DeckPage.TILING
                    }
                    NavItem(R.drawable.ic_set_spaces, Tint.Purple, stringResource(R.string.st_spaces), stringResource(R.string.nav_spaces_sum)) {
                        page = DeckPage.SPACES
                    }
                    NavItem(R.drawable.ic_set_tune, Tint.Gray, stringResource(R.string.nav_tuning), stringResource(R.string.nav_tuning_sum)) {
                        page = DeckPage.TUNING
                    }
                }
                }

                SmallTitle(stringResource(R.string.st_external))
                Card(CardMargin) {
                    val dexOn = remember(tick) { Dex.enabled }
                    SwitchItem(
                        R.drawable.ic_set_monitor, Tint.Indigo,
                        title = stringResource(R.string.external_desktop),
                        summary = stringResource(R.string.external_desktop_sum),
                        checked = dexOn,
                        onCheckedChange = { Dex.enabled = it; tick++ },
                    )
                    ValueRow(
                        stringResource(R.string.displays_connected),
                        if (Dex.displays.isEmpty()) stringResource(R.string.displays_none)
                        else Dex.displays.size.toString(),
                    )
                    // Tamano de la interfaz a mano de todos: 100 % es el recomendado para cada pantalla.
                    val scales = listOf(0.7f, 0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.75f)
                    val scale = remember(DexPrefs.revision.intValue) { DexPrefs.scale }
                    val recommended = stringResource(R.string.ui_size_recommended)
                    SuperDropdown(
                        items = scales.map { if (it == 1f) recommended else "${(it * 100).toInt()} %" },
                        selectedIndex = scales.indexOfFirst { kotlin.math.abs(it - scale) < 0.01f }.let { if (it < 0) 2 else it },
                        title = stringResource(R.string.ui_size),
                        summary = stringResource(R.string.ui_size_sum),
                        onSelectedIndexChange = { DexPrefs.scale = scales[it]; Dex.refresh(); Dex.rescaleVirtual() },
                    )
                    if (Dex.mirrored.isNotEmpty()) {
                        // Monitores que se pusieron a duplicar desde su barra de tareas.
                        NavItem(R.drawable.ic_set_monitor, Tint.Green, stringResource(R.string.resume_desktop), stringResource(R.string.resume_desktop_sum)) {
                            Dex.resumeDesktops()
                        }
                    }
                    NavItem(R.drawable.ic_set_cast, Tint.Teal, stringResource(R.string.cast_connect), stringResource(R.string.cast_connect_sum)) {
                        try {
                            context.startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
                        } catch (_: Exception) {
                            say(context.getString(R.string.cast_missing))
                        }
                    }
                    NavItem(R.drawable.ic_set_virtual, Tint.Blue, stringResource(R.string.vdesk), stringResource(R.string.vdesk_sum)) {
                        Dex.openVirtualDesk(context)
                    }
                    NavItem(R.drawable.ic_set_palette, Tint.Pink, stringResource(R.string.st_external_look), stringResource(R.string.nav_look_sum)) {
                        page = DeckPage.LOOK
                    }
                    NavItem(R.drawable.ic_set_settings, Tint.Gray, stringResource(R.string.nav_external_opts), stringResource(R.string.nav_external_opts_sum)) {
                        page = DeckPage.EXTERNAL
                    }
                    if (!Bridge.connected) Paragraph(stringResource(R.string.external_needs_bridge))
                }

                SmallTitle(stringResource(R.string.st_pad_pointer))
                Card(CardMargin) {
                    NavItem(R.drawable.ic_set_touchpad, Tint.Green, stringResource(R.string.touch_panel), stringResource(R.string.touch_panel_sum)) {
                        Touchpad.toggle(context)
                    }
                    NavItem(
                        R.drawable.ic_set_pointer, Tint.Orange,
                        stringResource(if (Dex.pointerOnExternal) R.string.pointer_monitor else R.string.pointer_tablet),
                        stringResource(R.string.pointer_toggle_sum),
                    ) { Dex.togglePointer() }
                }

                SmallTitle(stringResource(R.string.st_system))
                Card(CardMargin) {
                    var mem by remember { mutableStateOf(Ram.mem()) }
                    LaunchedEffect(Unit) {
                        while (true) {
                            mem = Ram.mem()
                            delay(3000)
                        }
                    }
                    NavItem(
                        R.drawable.ic_set_ram, Tint.Red,
                        stringResource(R.string.nav_ram),
                        stringResource(R.string.nav_ram_sum, mb(mem.usedKb), mb(mem.totalKb)),
                    ) { page = DeckPage.RAM }
                }
            }
        }
    }
}

/** Aviso de version nueva en la portada; lleva a Ajustes, donde esta el apartado completo. */
@Composable
private fun UpdateBanner(onOpenSettings: () -> Unit) {
    val s = Updater.state
    val version = when (s) {
        is Updater.State.Available -> s.version
        is Updater.State.Ready -> s.version
        is Updater.State.NeedsPermission -> s.version
        else -> return
    }
    Spacer(Modifier.height(12.dp))
    Card(CardMargin) {
        NavItem(
            R.drawable.ic_set_update, Tint.Green,
            stringResource(R.string.upd_banner, version),
            stringResource(R.string.upd_banner_sum),
            onClick = onOpenSettings,
        )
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

    Page(stringResource(if (original == null) R.string.space_new else R.string.space_edit)) {
        item {
            Column(PageWidth) {
                Card(CardMargin) {
                    SuperDropdown(
                        items = layouts.map { layoutName(it) },
                        selectedIndex = layouts.indexOf(layout).coerceAtLeast(0),
                        title = stringResource(R.string.space_layout),
                        onSelectedIndexChange = { layout = layouts[it] },
                    )
                    ValueRow(
                        stringResource(R.string.space_picked),
                        stringResource(R.string.space_picked_value, picked.size, layout.slots.size),
                    )
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.End) {
                        if (original != null) {
                            TextButton(stringResource(R.string.delete), onClick = { Spaces.delete(original.id); onDone() })
                            Spacer(Modifier.width(8.dp))
                            TextButton(stringResource(R.string.shortcut), onClick = {
                                if (!Spaces.pinShortcut(context, original)) {
                                    Toast.makeText(context, context.getString(R.string.shortcut_fail), Toast.LENGTH_SHORT).show()
                                }
                            })
                            Spacer(Modifier.width(8.dp))
                        }
                        TextButton(stringResource(R.string.cancel), onClick = onDone)
                        Spacer(Modifier.width(8.dp))
                        TextButton(stringResource(R.string.save), enabled = picked.size >= 2, onClick = {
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
                SmallTitle(stringResource(R.string.space_apps_order))
            }
        }
        items(apps.size) { i ->
            val e = apps[i]
            Column(PageWidth) {
                Card(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                    val index = picked.indexOf(e.key)
                    SuperCheckbox(
                        title = e.label,
                        summary = if (index >= 0) stringResource(R.string.space_slot, index + 1) else null,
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
    Page(stringResource(R.string.app_lupa)) {
        item {
            Column(PageWidth) {
                SmallTitle(stringResource(R.string.st_home_gestures))
                Card(CardMargin) {
                    val down = remember(tick) { HomeGesture.down(context) }
                    val up = remember(tick) { HomeGesture.lupaUp(context) }
                    val google = remember(tick) { HomeGesture.googleUp(context) }
                    fun apply(d: HomeGesture.Down, u: Boolean, g: Boolean) {
                        if (!HomeGesture.set(context, d, u, g)) {
                            Toast.makeText(context, context.getString(R.string.saved_bridge_pending), Toast.LENGTH_SHORT).show()
                        }
                        tick++
                    }
                    val downs = HomeGesture.Down.entries
                    SuperDropdown(
                        items = listOf(
                            stringResource(R.string.down_lupa),
                            stringResource(R.string.down_search),
                            stringResource(R.string.down_notifications),
                        ),
                        selectedIndex = downs.indexOf(down),
                        startAction = { TileIcon(R.drawable.ic_set_swipe_down, Tint.Blue) },
                        title = stringResource(R.string.down_action),
                        summary = stringResource(R.string.down_action_sum),
                        onSelectedIndexChange = { apply(downs[it], up, google) },
                    )
                    SwitchItem(
                        R.drawable.ic_set_swipe_up, Tint.Indigo,
                        checked = up,
                        onCheckedChange = { apply(down, it, if (it) false else google) },
                        title = stringResource(R.string.lupa_on_up),
                        summary = stringResource(R.string.lupa_on_up_sum),
                    )
                    SwitchItem(
                        R.drawable.ic_set_globe, Tint.Gray,
                        checked = google,
                        onCheckedChange = { apply(down, if (it) false else up, it) },
                        title = stringResource(R.string.google_on_up),
                        summary = stringResource(
                            if (google) R.string.google_on_up_active else R.string.google_on_up_inactive,
                        ),
                    )
                    if (!Bridge.connected) Paragraph(stringResource(R.string.lupa_needs_bridge))
                }

                SmallTitle(stringResource(R.string.st_search))
                Card(CardMargin) {
                    val engines = Engine.entries
                    val engine = remember(tick) { Search.engine }
                    SuperDropdown(
                        items = engines.map { it.label },
                        selectedIndex = engines.indexOf(engine),
                        startAction = { TileIcon(R.drawable.ic_set_globe, Tint.Teal) },
                        title = stringResource(R.string.search_engine),
                        summary = stringResource(R.string.search_engine_sum),
                        onSelectedIndexChange = { Search.engine = engines[it]; tick++ },
                    )
                    ValueRow(
                        stringResource(R.string.search_files),
                        if (Bridge.connected) stringResource(R.string.state_active) else stringResource(R.string.needs_bridge),
                    )
                    NavItem(R.drawable.ic_set_search, Tint.Orange, stringResource(R.string.open_lupa), stringResource(R.string.open_lupa_sum)) {
                        context.startActivity(Intent(context, LupaActivity::class.java))
                    }
                }

                SmallTitle(stringResource(R.string.st_search_scope))
                Card(CardMargin) {
                    Paragraph(stringResource(R.string.search_scope))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- RAM

@Composable
fun RamScreen(onBack: (() -> Unit)? = null) {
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

    Page(stringResource(R.string.nav_ram), onBack = onBack) {
        item {
            Column(PageWidth) {
                SmallTitle(stringResource(R.string.st_memory))
                Card(CardMargin) {
                    ValueRow(stringResource(R.string.mem_used), stringResource(R.string.mem_used_value, mb(mem.usedKb), mb(mem.totalKb)))
                    LinearProgressIndicator(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        progress = if (mem.totalKb > 0) mem.usedKb.toFloat() / mem.totalKb else 0f,
                    )
                    ValueRow(stringResource(R.string.mem_avail), mb(mem.availKb))
                    if (mem.swapTotalKb > 0) {
                        ValueRow(
                            stringResource(R.string.mem_zram),
                            stringResource(R.string.mem_used_value, mb(mem.swapUsedKb), mb(mem.swapTotalKb)),
                        )
                    }
                }

                SmallTitle(stringResource(R.string.st_free))
                Card(CardMargin) {
                    SuperArrow(
                        title = stringResource(R.string.clean_soft),
                        summary = stringResource(R.string.clean_soft_sum),
                        enabled = !busy,
                        onClick = {
                            act {
                                val r = Ram.clean(context.applicationContext, deep = false)
                                if (r.freedKb > 1024) context.getString(R.string.ram_freed, mb(r.freedKb))
                                else context.getString(R.string.ram_nothing)
                            }
                        },
                    )
                    SuperArrow(
                        title = stringResource(R.string.clean_deep),
                        summary = stringResource(R.string.clean_deep_sum),
                        enabled = !busy && bridge,
                        onClick = {
                            act {
                                val r = Ram.clean(context.applicationContext, deep = true)
                                context.getString(R.string.ram_deep_done, r.closed) +
                                    " · " +
                                    (if (r.freedKb > 0) context.getString(R.string.ram_freed, mb(r.freedKb)) else context.getString(R.string.ram_no_change))
                            }
                        },
                    )
                    SuperArrow(
                        title = stringResource(R.string.clean_compact),
                        summary = stringResource(R.string.clean_compact_sum),
                        enabled = !busy && bridge,
                        onClick = {
                            act {
                                val freed = Ram.compact()
                                when {
                                    freed == null -> context.getString(R.string.no_bridge)
                                    freed > 1024 -> context.getString(R.string.ram_compacted_more, mb(freed))
                                    else -> context.getString(R.string.ram_compacted)
                                }
                            }
                        },
                    )
                    message?.let { Paragraph(it) }
                    if (!bridge) Paragraph(stringResource(R.string.ram_bridge_only))
                }

                SmallTitle(stringResource(R.string.st_in_memory))
            }
        }
        val list = procs
        if (list == null) {
            item { Column(PageWidth) { Card(CardMargin) { Paragraph(stringResource(R.string.ram_needs_bridge)) } } }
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
                                    mb(p.rssKb) + " · " + stringResource(stateOf(p)) +
                                        if (isProtected) " · " + stringResource(R.string.ram_protected) else "",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.body2,
                                )
                            }
                            if (p.user) {
                                TextButton(
                                    stringResource(if (isProtected) R.string.ram_unprotect else R.string.ram_protect),
                                    onClick = {
                                        Ram.protect(context.applicationContext, p.pkg, !isProtected)
                                        protectedApps = Ram.protectedApps
                                    },
                                )
                                Spacer(Modifier.width(6.dp))
                                TextButton(
                                    stringResource(R.string.close),
                                    enabled = !busy && !isProtected && p.pkg != context.packageName,
                                    onClick = {
                                        act {
                                            Bridge.exec("am force-stop ${p.pkg}")
                                            Thread.sleep(500)
                                            context.getString(R.string.ram_app_closed, p.label)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(PageWidth) {
                Paragraph(stringResource(R.string.ram_protect_info))
            }
        }
    }
}

private fun stateOf(p: Proc): Int = when {
    p.adj <= 0 -> R.string.state_foreground
    p.adj <= 250 -> R.string.state_visible
    p.adj < 700 -> R.string.state_service
    p.adj < 900 -> R.string.state_background
    else -> R.string.state_cached
}

// ---------------------------------------------------------------- Ajustes

/** Ajustes: estado y permisos, actualizacion, puente (y root) y atajos de teclado. */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    var showLog by rememberSaveable { mutableStateOf(false) }
    if (showLog) return BridgeLogPage(onBack = { showLog = false })
    Page(stringResource(R.string.tab_settings)) {
        item {
            Column(PageWidth) {
                SmallTitle(stringResource(R.string.st_state))
                Card(CardMargin) {
                    ValueRow(
                        stringResource(R.string.perm_settings),
                        if (Sys.canWriteSecure(context)) stringResource(R.string.granted) else stringResource(R.string.missing),
                    )
                    ValueRow(
                        stringResource(R.string.search_files),
                        if (Bridge.connected) stringResource(R.string.active_bridge) else stringResource(R.string.needs_bridge),
                    )
                    ValueRow(
                        stringResource(R.string.hotkeys),
                        if (Bridge.connected) stringResource(R.string.active_bridge_pl) else stringResource(R.string.needs_bridge_pl),
                    )
                }

                SmallTitle(stringResource(R.string.st_update))
                UpdateCard()

                SmallTitle(stringResource(R.string.st_bridge))
                BridgeCard()
                Card(CardMargin) {
                    NavItem(R.drawable.ic_set_bridge, Tint.Gray, stringResource(R.string.bridge_log), stringResource(R.string.bridge_log_sum)) {
                        showLog = true
                    }
                }

                SmallTitle(stringResource(R.string.st_hotkeys))
                Card(CardMargin) {
                    ValueRow(stringResource(R.string.hk_lupa), "Alt + Space")
                    ValueRow(stringResource(R.string.hk_tile), "Ctrl + Alt + T")
                    ValueRow(stringResource(R.string.hk_grid), "Ctrl + Alt + G")
                    ValueRow(stringResource(R.string.hk_half), "Ctrl + Alt + ← / →")
                    ValueRow(stringResource(R.string.hk_column), "Ctrl + Alt + 1 / 2 / 3")
                    ValueRow(stringResource(R.string.hk_max), "Ctrl + Alt + ↑")
                    ValueRow(stringResource(R.string.hk_pointer), "Alt + º  ·  Ctrl + Alt + M")
                    ValueRow(stringResource(R.string.hk_panel), "Ctrl + Alt + P")
                    ValueRow(stringResource(R.string.hk_desktop), "Ctrl + Alt + D")
                    ValueRow(stringResource(R.string.hk_minimize), "Ctrl + Alt + ↓")
                    ValueRow(stringResource(R.string.hk_close), "Ctrl + Alt + W")
                }
            }
        }
    }
}

/** Apartado de actualizacion: version, estado, progreso de la descarga, permiso y botones. */
@Composable
private fun UpdateCard() {
    val context = LocalContext.current
    val s = Updater.state
    // El permiso se cambia fuera de la app: se vuelve a mirar al volver a ella.
    var canInstall by remember { mutableStateOf(Updater.canInstall(context)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) canInstall = Updater.canInstall(context)
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    Card(CardMargin) {
        ValueRow(stringResource(R.string.version_installed), remember { Updater.current(context) })
        Updater.latestVersion?.let { ValueRow(stringResource(R.string.upd_latest), it) }
        ValueRow(
            stringResource(R.string.state),
            when (s) {
                Updater.State.Idle -> stringResource(R.string.upd_state_idle)
                Updater.State.Checking -> stringResource(R.string.upd_state_checking)
                is Updater.State.UpToDate -> stringResource(R.string.upd_state_uptodate)
                is Updater.State.Available -> stringResource(R.string.upd_state_available, s.version)
                is Updater.State.Downloading -> s.progress?.let {
                    stringResource(R.string.upd_state_downloading, s.version, (it * 100).toInt())
                } ?: stringResource(R.string.upd_state_downloading_nosize, s.version)
                is Updater.State.NeedsPermission -> stringResource(R.string.upd_state_permission)
                is Updater.State.Ready -> stringResource(R.string.upd_state_ready, s.version)
                is Updater.State.Installing -> stringResource(R.string.upd_state_installing, s.version)
                is Updater.State.Failed -> s.message
            },
        )
        if (s is Updater.State.Downloading) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                progress = s.progress,
            )
        }
        when (s) {
            is Updater.State.Available, is Updater.State.NeedsPermission ->
                NavItem(
                    R.drawable.ic_set_update, Tint.Green,
                    stringResource(R.string.upd_do, (s as? Updater.State.Available)?.version ?: (s as Updater.State.NeedsPermission).version),
                    stringResource(R.string.upd_do_sum),
                ) { Updater.update(context) }
            is Updater.State.Ready ->
                NavItem(R.drawable.ic_set_update, Tint.Green, stringResource(R.string.upd_install, s.version), stringResource(R.string.upd_install_sum)) {
                    Updater.update(context)
                }
            is Updater.State.Failed -> if (s.retry != null) {
                NavItem(R.drawable.ic_set_update, Tint.Green, stringResource(R.string.retry)) { Updater.update(context) }
            }
            else -> {}
        }
        val checking = s is Updater.State.Checking || s is Updater.State.Downloading || s is Updater.State.Installing
        NavItem(
            R.drawable.ic_set_refresh, Tint.Blue,
            stringResource(R.string.upd_check), stringResource(R.string.upd_check_sum),
            enabled = !checking,
        ) { Updater.check(context) }
        NavItem(
            R.drawable.ic_set_shield, if (canInstall) Tint.Green else Tint.Yellow,
            stringResource(R.string.upd_perm),
            stringResource(if (canInstall) R.string.upd_perm_ok else R.string.upd_perm_missing),
        ) { Updater.openInstallPermission(context) }
    }
}

/** Apartado del puente: estado, arranque automatico o manual y modo root. */
@Composable
private fun BridgeCard() {
    val context = LocalContext.current
    Card(CardMargin) {
        ValueRow(
            stringResource(R.string.state),
            if (Bridge.connected) stringResource(R.string.connected) else stringResource(R.string.inactive),
        )
        if (AutoBridge.status.isNotBlank() && !Bridge.connected) Paragraph(AutoBridge.status)
        var auto by remember { mutableStateOf(AutoBridge.enabled) }
        SwitchItem(
            R.drawable.ic_set_bridge, Tint.Teal,
            title = stringResource(R.string.bridge_auto),
            summary = stringResource(R.string.bridge_auto_sum),
            checked = auto,
            onCheckedChange = { auto = it; AutoBridge.enabled = it },
        )
        val hasRoot = remember { Root.available }
        var root by remember { mutableStateOf(Root.enabled(context)) }
        var asking by remember { mutableStateOf(false) }
        SwitchItem(
            R.drawable.ic_set_root, Tint.Red,
            title = stringResource(R.string.root_mode),
            summary = stringResource(
                when {
                    asking -> R.string.root_checking
                    hasRoot || root -> R.string.root_mode_sum
                    else -> R.string.root_missing
                },
            ),
            checked = root,
            enabled = (hasRoot || root) && !asking,
            onCheckedChange = { on ->
                if (!on) {
                    root = false
                    Root.setEnabled(context, false)
                } else {
                    asking = true
                    App.io.execute {
                        val ok = Root.granted()
                        App.instance.mainExecutor.execute {
                            asking = false
                            root = ok
                            Root.setEnabled(context, ok)
                            if (ok) {
                                // El puente se rehace por la via root, ya sin depender de adb.
                                AutoBridge.ensure(context.getString(R.string.root_mode), userAction = true, force = true)
                            } else {
                                Toast.makeText(context, context.getString(R.string.root_denied), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            },
        )
        if (!Bridge.connected) {
            NavItem(R.drawable.ic_set_refresh, Tint.Blue, stringResource(R.string.bridge_start_now)) {
                AutoBridge.ensure(context.getString(R.string.bridge_manual), userAction = true)
            }
        }
        Paragraph(stringResource(R.string.bridge_info))
    }
}

/**
 * Ultimas lineas del registro del puente, para diagnosticar sin PC: basta una captura. Ahi
 * quedan, por ejemplo, el monitor de gestos y cada app que intenta arrancar durante el gesto
 * de la Lupa.
 */
@Composable
private fun BridgeLogPage(onBack: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick, Bridge.connected) {
        text = withContext(Dispatchers.IO) {
            Bridge.exec("tail -n 120 /data/local/tmp/smartdeck-bridge.log", 5000)
        }
    }
    Page(stringResource(R.string.bridge_log), onBack = onBack) {
        item {
            Column(PageWidth) {
                Card(CardMargin.padding(top = 12.dp)) {
                    NavItem(R.drawable.ic_set_refresh, Tint.Blue, stringResource(R.string.bridge_log_refresh)) { tick++ }
                }
                Card(CardMargin) {
                    Text(
                        text?.takeIf { it.isNotBlank() } ?: stringResource(
                            if (Bridge.connected) R.string.debloat_loading else R.string.needs_bridge,
                        ),
                        modifier = Modifier.padding(14.dp),
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp),
                        lineHeight = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp),
                    )
                }
            }
        }
    }
}
