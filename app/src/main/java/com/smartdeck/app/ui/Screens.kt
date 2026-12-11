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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.R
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

    Page(stringResource(R.string.app_deck)) {
        item {
            Column(PageWidth) {
                SmallTitle(stringResource(R.string.st_desktop))
                Card(CardMargin) {
                    val on = remember(tick) { DesktopMode.isOn(context) }
                    SuperSwitch(
                        checked = on,
                        onCheckedChange = {
                            if (!DesktopMode.set(context, it)) say(context.getString(R.string.saved_bridge_pending))
                            tick++
                        },
                        title = stringResource(R.string.desktop_mode),
                        summary = stringResource(R.string.desktop_mode_sum),
                    )
                }

                SmallTitle(stringResource(R.string.st_external))
                Card(CardMargin) {
                    val dexOn = remember(tick) { Dex.enabled }
                    SuperSwitch(
                        checked = dexOn,
                        onCheckedChange = { Dex.enabled = it; tick++ },
                        title = stringResource(R.string.external_desktop),
                        summary = stringResource(R.string.external_desktop_sum),
                    )
                    ValueRow(
                        stringResource(R.string.displays_connected),
                        if (Dex.displays.isEmpty()) stringResource(R.string.displays_none)
                        else Dex.displays.size.toString(),
                    )
                    SuperArrow(
                        title = stringResource(R.string.cast_connect),
                        summary = stringResource(R.string.cast_connect_sum),
                        onClick = {
                            try {
                                context.startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
                            } catch (_: Exception) {
                                say(context.getString(R.string.cast_missing))
                            }
                        },
                    )
                    SuperArrow(
                        title = stringResource(R.string.touch_panel),
                        summary = stringResource(R.string.touch_panel_sum),
                        onClick = { Touchpad.toggle(context) },
                    )
                    SuperArrow(
                        title = stringResource(if (Dex.pointerOnExternal) R.string.pointer_monitor else R.string.pointer_tablet),
                        summary = stringResource(R.string.pointer_toggle_sum),
                        onClick = { Dex.togglePointer() },
                    )
                    val sides = listOf(stringResource(R.string.side_right), stringResource(R.string.side_left))
                    val right = remember(tick) { Dex.monitorOnRight }
                    SuperDropdown(
                        items = sides,
                        selectedIndex = if (right) 0 else 1,
                        title = stringResource(R.string.placement),
                        summary = stringResource(R.string.placement_sum),
                        onSelectedIndexChange = { Dex.monitorOnRight = it == 0; tick++ },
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

                SmallTitle(stringResource(R.string.st_external_look))
                Card(CardMargin) {
                    val dp = DexPrefs.revision.intValue
                    val scales = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.75f)
                    val scale = remember(dp) { DexPrefs.scale }
                    SuperDropdown(
                        items = scales.map { "${(it * 100).toInt()} %" },
                        selectedIndex = scales.indexOfFirst { kotlin.math.abs(it - scale) < 0.01f }.coerceAtLeast(0),
                        title = stringResource(R.string.ui_size),
                        summary = stringResource(R.string.ui_size_sum),
                        onSelectedIndexChange = { DexPrefs.scale = scales[it]; Dex.refresh() },
                    )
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

                SmallTitle(stringResource(R.string.st_tiling))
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

                SmallTitle(stringResource(R.string.st_spaces))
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

                SmallTitle(stringResource(R.string.st_tuning))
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

                SmallTitle(stringResource(R.string.st_update))
                Card(CardMargin) {
                    ValueRow(stringResource(R.string.version_installed), remember { Updater.current(context) })
                    SuperArrow(
                        title = stringResource(R.string.update_now),
                        summary = stringResource(R.string.update_now_sum),
                        onClick = { Updater.update(context) },
                    )
                }

                SmallTitle(stringResource(R.string.st_hotkeys))
                Card(CardMargin) {
                    ValueRow(stringResource(R.string.hk_lupa), "Alt + Space")
                    ValueRow(stringResource(R.string.hk_tile), "Ctrl + Alt + T")
                    ValueRow(stringResource(R.string.hk_grid), "Ctrl + Alt + G")
                    ValueRow(stringResource(R.string.hk_half), "Ctrl + Alt + ← / →")
                    ValueRow(stringResource(R.string.hk_column), "Ctrl + Alt + 1 / 2 / 3")
                    ValueRow(stringResource(R.string.hk_max), "Ctrl + Alt + ↑")
                    ValueRow(stringResource(R.string.hk_pointer), "Ctrl + Alt + M")
                    ValueRow(stringResource(R.string.hk_panel), "Ctrl + Alt + P")
                    ValueRow(stringResource(R.string.hk_desktop), "Ctrl + Alt + D")
                    ValueRow(stringResource(R.string.hk_minimize), "Ctrl + Alt + ↓")
                    ValueRow(stringResource(R.string.hk_close), "Ctrl + Alt + W")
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
                    val down = remember(tick) { HomeGesture.lupaDown(context) }
                    val up = remember(tick) { HomeGesture.lupaUp(context) }
                    val google = remember(tick) { HomeGesture.googleUp(context) }
                    fun apply(d: Boolean, u: Boolean, g: Boolean) {
                        if (!HomeGesture.set(context, d, u, g)) {
                            Toast.makeText(context, context.getString(R.string.saved_bridge_pending), Toast.LENGTH_SHORT).show()
                        }
                        tick++
                    }
                    SuperSwitch(
                        checked = down,
                        onCheckedChange = { apply(it, up, google) },
                        title = stringResource(R.string.lupa_on_down),
                        summary = stringResource(R.string.lupa_on_down_sum),
                    )
                    SuperSwitch(
                        checked = up,
                        onCheckedChange = { apply(down, it, if (it) false else google) },
                        title = stringResource(R.string.lupa_on_up),
                        summary = stringResource(R.string.lupa_on_up_sum),
                    )
                    SuperSwitch(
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
                        title = stringResource(R.string.search_engine),
                        summary = stringResource(R.string.search_engine_sum),
                        onSelectedIndexChange = { Search.engine = engines[it]; tick++ },
                    )
                    ValueRow(
                        stringResource(R.string.search_files),
                        if (Bridge.connected) stringResource(R.string.state_active) else stringResource(R.string.needs_bridge),
                    )
                    SuperArrow(
                        title = stringResource(R.string.open_lupa),
                        summary = stringResource(R.string.open_lupa_sum),
                        onClick = { context.startActivity(Intent(context, LupaActivity::class.java)) },
                    )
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

// ---------------------------------------------------------------- Estado

@Composable
fun StatusScreen() {
    val context = LocalContext.current
    Page(stringResource(R.string.app_status)) {
        item {
            Column(PageWidth) {
                SmallTitle(stringResource(R.string.st_permissions))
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
                SmallTitle(stringResource(R.string.st_bridge))
                Card(CardMargin) {
                    ValueRow(
                        stringResource(R.string.state),
                        if (Bridge.connected) stringResource(R.string.connected) else stringResource(R.string.inactive),
                    )
                    if (AutoBridge.status.isNotBlank() && !Bridge.connected) Paragraph(AutoBridge.status)
                    var auto by remember { mutableStateOf(AutoBridge.enabled) }
                    SuperSwitch(
                        checked = auto,
                        onCheckedChange = { auto = it; AutoBridge.enabled = it },
                        title = stringResource(R.string.bridge_auto),
                        summary = stringResource(R.string.bridge_auto_sum),
                    )
                    if (!Bridge.connected) {
                        SuperArrow(
                            title = stringResource(R.string.bridge_start_now),
                            onClick = { AutoBridge.ensure(context.getString(R.string.bridge_manual), userAction = true) },
                        )
                    }
                    Paragraph(stringResource(R.string.bridge_info))
                }
            }
        }
    }
}
