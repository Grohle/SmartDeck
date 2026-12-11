package com.smartdeck.app.dex

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartdeck.app.App
import com.smartdeck.app.bridge.Bridge
import kotlinx.coroutines.delay

private val Ink = Color(0xFFF2F2F7)
private val InkDim = Color(0x99EBEBF5)
private val Track = Color(0x33FFFFFF)

/** Una salida de sonido que el usuario puede elegir. */
class AudioOut(val type: Int, val address: String, val label: String) {
    val key: String get() = "$type|$address"
}

/**
 * Salida de sonido. Android decide solo por donde suena (y con un monitor enchufado suele
 * mandarlo al HDMI); aqui se puede fijar una salida concreta para la musica, los videos y los
 * juegos. Fijarla requiere el puente: es una orden reservada al sistema.
 */
object Audio {
    const val AUTO = "auto"

    /** Cambia con cada eleccion, para que la interfaz se redibuje. */
    val revision = mutableIntStateOf(0)

    var selected: String
        get() = App.prefs.getString("audioOut", AUTO) ?: AUTO
        private set(v) = App.prefs.edit().putString("audioOut", v).apply()

    private fun label(d: AudioDeviceInfo): String? {
        val name = d.productName?.toString()?.takeIf { it.isNotBlank() && it != android.os.Build.MODEL }
        return when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Altavoces de la tablet"
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC ->
                "Monitor (HDMI)" + (name?.let { " · $it" } ?: "")
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER ->
                "Bluetooth" + (name?.let { " · $it" } ?: "")
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Auriculares con cable"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
                "USB" + (name?.let { " · $it" } ?: "")
            AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_DOCK_ANALOG -> "Base" + (name?.let { " · $it" } ?: "")
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE -> "Salida de línea"
            else -> null
        }
    }

    /** Salidas disponibles ahora mismo. */
    fun outputs(ctx: Context): List<AudioOut> {
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .mapNotNull { d -> label(d)?.let { AudioOut(d.type, d.address ?: "", it) } }
            .distinctBy { it.key }
    }

    /** Fija la salida ([out] null = que decida Android). Devuelve null si fue bien, o el motivo. Bloquea. */
    fun route(out: AudioOut?): String? {
        val res = Bridge.wm(if (out == null) "audio auto" else "audio ${out.type} ${out.address}".trim())
            ?: return "Hace falta el puente para cambiar la salida de sonido"
        if (res != "ok") return res
        selected = out?.key ?: AUTO
        revision.intValue++
        return null
    }

    /** Vuelve a aplicar la eleccion guardada (tras reponerse el puente o conectar un monitor). Bloquea. */
    fun reapply(ctx: Context) {
        val key = selected
        if (key == AUTO) return
        outputs(ctx).firstOrNull { it.key == key }?.let { Bridge.wm("audio ${it.type} ${it.address}".trim()) }
    }

    fun volume(ctx: Context): Float {
        val am = ctx.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
    }

    fun setVolume(ctx: Context, fraction: Float) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, (fraction.coerceIn(0f, 1f) * max + 0.5f).toInt(), 0)
        } catch (_: SecurityException) {
        }
    }
}

/** Estado de la conexion Wi-Fi: encendida, conectada y nivel de senal (0..4). */
class WifiState(val enabled: Boolean, val connected: Boolean, val level: Int)

fun wifiState(ctx: Context): WifiState {
    val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    val connected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    val level = if (!connected) 0 else try {
        @Suppress("DEPRECATION")
        wm.calculateSignalLevel(wm.connectionInfo.rssi).coerceIn(0, 4)
    } catch (_: Exception) {
        4
    }
    return WifiState(wm.isWifiEnabled, connected, level)
}

class BatteryState(val percent: Int, val charging: Boolean)

fun batteryState(ctx: Context): BatteryState {
    val bm = ctx.getSystemService(BatteryManager::class.java)
    return BatteryState(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging)
}

// ---------------------------------------------------------------------- iconos

@Composable
fun WifiIcon(state: WifiState, modifier: Modifier = Modifier, tint: Color = Ink) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val center = Offset(w / 2f, h * 0.86f)
        val stroke = w * 0.11f
        for (i in 1..3) {
            val r = w * 0.17f * i + w * 0.04f
            val lit = state.connected && state.level >= i
            drawArc(
                color = if (lit) tint else tint.copy(alpha = if (state.enabled) 0.32f else 0.18f),
                startAngle = 225f, sweepAngle = 90f, useCenter = false,
                topLeft = Offset(center.x - r, center.y - r), size = Size(r * 2, r * 2),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        drawCircle(if (state.connected) tint else tint.copy(alpha = 0.32f), w * 0.07f, center)
        if (!state.enabled) drawLine(tint, Offset(w * 0.18f, h * 0.2f), Offset(w * 0.82f, h * 0.9f), stroke, StrokeCap.Round)
    }
}

@Composable
fun VolumeIcon(level: Float, modifier: Modifier = Modifier, tint: Color = Ink) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val body = Path().apply {
            moveTo(w * 0.10f, h * 0.38f)
            lineTo(w * 0.28f, h * 0.38f)
            lineTo(w * 0.50f, h * 0.18f)
            lineTo(w * 0.50f, h * 0.82f)
            lineTo(w * 0.28f, h * 0.62f)
            lineTo(w * 0.10f, h * 0.62f)
            close()
        }
        drawPath(body, tint)
        val stroke = w * 0.09f
        if (level <= 0.001f) {
            drawLine(tint, Offset(w * 0.64f, h * 0.38f), Offset(w * 0.90f, h * 0.62f), stroke, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.90f, h * 0.38f), Offset(w * 0.64f, h * 0.62f), stroke, StrokeCap.Round)
        } else {
            val c = Offset(w * 0.50f, h * 0.5f)
            val waves = if (level > 0.5f) 2 else 1
            for (i in 1..waves) {
                val r = w * 0.17f * i
                drawArc(tint, -45f, 90f, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
    }
}

@Composable
fun BatteryIcon(state: BatteryState, modifier: Modifier = Modifier, tint: Color = Ink) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val bodyW = w * 0.86f
        val top = h * 0.24f
        val bodyH = h * 0.52f
        val stroke = w * 0.07f
        drawRoundRect(tint.copy(alpha = 0.55f), Offset(0f, top), Size(bodyW, bodyH), CornerRadius(h * 0.12f), style = Stroke(stroke))
        drawRoundRect(tint.copy(alpha = 0.55f), Offset(bodyW + w * 0.03f, h * 0.40f), Size(w * 0.08f, h * 0.20f), CornerRadius(w * 0.03f))
        val pad = stroke * 1.4f
        val fill = (bodyW - pad * 2) * (state.percent.coerceIn(0, 100) / 100f)
        val color = when {
            state.charging -> Color(0xFF30D158)
            state.percent <= 15 -> Color(0xFFFF453A)
            else -> tint
        }
        drawRoundRect(color, Offset(pad, top + pad), Size(fill, bodyH - pad * 2), CornerRadius(h * 0.06f))
    }
}

// ---------------------------------------------------------------------- panel

/** Barra deslizante sencilla (0..1). */
@Composable
private fun Slider(value: Float, accent: Color, modifier: Modifier = Modifier, onChange: (Float) -> Unit) {
    Box(
        modifier.height(28.dp)
            .pointerInput(Unit) { detectTapGestures { onChange((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    onChange((change.position.x / size.width).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Track))
        Box(Modifier.fillMaxWidth(value.coerceIn(0.001f, 1f)).height(6.dp).clip(CircleShape).background(accent))
    }
}

@Composable
private fun Section(text: String) {
    BasicText(
        text, Modifier.padding(start = 10.dp, top = 12.dp, bottom = 4.dp),
        style = TextStyle(color = InkDim, fontSize = 11.sp, fontWeight = FontWeight.Medium),
    )
}

@Composable
private fun Choice(text: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0x1FFFFFFF) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (selected) accent else Track))
        Spacer(Modifier.width(10.dp))
        BasicText(text, style = TextStyle(color = Ink, fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Panel de la bandeja: volumen y salida de sonido, Wi-Fi y bateria.
 * [say] muestra un aviso breve; [openOnTablet] abre una pantalla de ajustes en la tablet.
 */
@Composable
fun TrayPanel(frame: Modifier, ctx: Context, accent: Color, say: (String) -> Unit) {
    val audioRevision = Audio.revision.intValue
    var volume by remember { mutableStateOf(Audio.volume(ctx)) }
    val outputs by produceState(Audio.outputs(ctx), audioRevision) {
        while (true) {
            value = Audio.outputs(ctx)
            volume = Audio.volume(ctx)
            delay(1500)
        }
    }
    val wifi by produceState(wifiState(ctx)) {
        while (true) {
            delay(2000)
            value = wifiState(ctx)
        }
    }
    val battery by produceState(batteryState(ctx)) {
        while (true) {
            delay(10_000)
            value = batteryState(ctx)
        }
    }
    val selected = remember(audioRevision) { Audio.selected }

    Column(frame.width(320.dp).padding(8.dp)) {
        Section("Sonido")
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            VolumeIcon(volume, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Slider(volume, accent, Modifier.weight(1f)) {
                volume = it
                Audio.setVolume(ctx, it)
            }
            Spacer(Modifier.width(10.dp))
            BasicText("${(volume * 100).toInt()} %", Modifier.width(40.dp), style = TextStyle(color = InkDim, fontSize = 12.sp))
        }
        Section("Salida de sonido")
        Choice("Automática (la que elija Android)", selected == Audio.AUTO, accent) {
            App.io.execute { Audio.route(null)?.let(say) }
        }
        for (out in outputs) {
            Choice(out.label, selected == out.key, accent) { App.io.execute { Audio.route(out)?.let(say) } }
        }

        Section("Wi‑Fi")
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WifiIcon(wifi, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            BasicText(
                when {
                    !wifi.enabled -> "Apagado"
                    wifi.connected -> "Conectado"
                    else -> "Sin conexión"
                },
                Modifier.weight(1f), style = TextStyle(color = Ink, fontSize = 13.sp),
            )
            Pill(if (wifi.enabled) "Apagar" else "Encender") {
                App.io.execute {
                    if (Bridge.exec("svc wifi ${if (wifi.enabled) "disable" else "enable"}") == null) say("Hace falta el puente para encender o apagar el Wi‑Fi")
                }
            }
            Spacer(Modifier.width(6.dp))
            Pill("Redes…") {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                }
            }
        }

        Section("Batería")
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BatteryIcon(battery, Modifier.size(width = 26.dp, height = 20.dp))
            Spacer(Modifier.width(10.dp))
            BasicText(
                "${battery.percent} %" + if (battery.charging) " · cargando" else "",
                style = TextStyle(color = Ink, fontSize = 13.sp),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun Pill(text: String, onClick: () -> Unit) {
    BasicText(
        text,
        Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0x24FFFFFF)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        style = TextStyle(color = Ink, fontSize = 12.sp),
    )
}
