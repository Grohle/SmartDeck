package com.smartdeck.app.dex

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartdeck.app.App
import com.smartdeck.app.R
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.ui.ComposeOverlay
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Panel tactil, al estilo del de Samsung DeX: convierte la pantalla de la tablet en el raton de
 * la pantalla externa, y deja sitio para que el teclado de la tablet (Gboard) escriba alli: la
 * politica de IME de esa pantalla (ver Taskbar.attach) hace que el teclado en pantalla se muestre
 * en la tablet aunque el foco este en la externa.
 *
 * Los gestos se traducen a un raton virtual nativo (ver Daemon.padStart), asociado a la pantalla
 * externa. Es una capa que NO toma el foco: asi tocarla no le quita el teclado a la app de la
 * pantalla externa.
 *
 *   un dedo            mover el cursor
 *   toque              clic
 *   toque y arrastre   arrastrar (doble toque manteniendo el segundo)
 *   dos dedos          desplazar
 *   toque de dos dedos clic derecho
 */
object Touchpad {
    private const val EV_SYN = 0
    private const val EV_KEY = 1
    private const val EV_REL = 2
    private const val BTN_LEFT = 272
    private const val BTN_RIGHT = 273
    private const val REL_X = 0
    private const val REL_Y = 1
    private const val REL_HWHEEL = 6
    private const val REL_WHEEL = 8

    private val main = Handler(Looper.getMainLooper())
    private var host: ComposeOverlay? = null
    private var params: WindowManager.LayoutParams? = null
    private val half = mutableStateOf(false)

    val showing: Boolean get() = host != null

    var speed: Float
        get() = App.prefs.getFloat("padSpeed", 1.4f)
        set(v) = App.prefs.edit().putFloat("padSpeed", v).apply()

    fun toggle(context: Context) = main.post { if (showing) hide() else show(context) }

    private fun say(context: Context, text: String) {
        main.post { Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show() }
    }

    fun show(context: Context) {
        val app = context.applicationContext
        if (showing) return
        if (!Settings.canDrawOverlays(app)) return say(app, app.getString(R.string.pad_no_overlay))
        App.io.execute {
            val bar = Dex.primary() ?: return@execute say(app, app.getString(R.string.pad_need_display))
            if (!Bridge.isAlive) return@execute say(app, app.getString(R.string.pad_need_bridge))
            val unique = bar.uniqueId ?: Dex.uniqueId(bar.display.displayId)?.also { bar.uniqueId = it }
                ?: return@execute say(app, app.getString(R.string.pad_unidentified))
            // Primero la asociacion y luego el dispositivo: asi nace ya apuntando al monitor.
            Bridge.associate(true, Bridge.PAD_PORT, unique)?.let { return@execute say(app, app.getString(R.string.pad_assoc_fail, it)) }
            Bridge.padStart()?.let { return@execute say(app, app.getString(R.string.pad_create_fail, it)) }
            main.post { attach(app) }
        }
    }

    private fun layout(app: Context): WindowManager.LayoutParams {
        val h = app.resources.displayMetrics.heightPixels
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            if (half.value) (h * 0.46f).toInt() else WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Sin foco: tocar el panel no le quita el teclado a la app del monitor.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP
            title = "SmartDeck panel táctil"
        }
    }

    private fun attach(app: Context) {
        if (host != null) return
        val lp = layout(app)
        val overlay = ComposeOverlay(app)
        overlay.attach(lp) { PadContent(app) }
        host = overlay
        params = lp
    }

    fun hide() {
        val overlay = host ?: return
        host = null
        params = null
        overlay.detach()
        App.io.execute { Bridge.padStop() }
    }

    private fun send(vararg events: Int) = Bridge.padEvents(events)

    private fun click(button: Int) {
        send(EV_KEY, button, 1, EV_SYN, 0, 0)
        main.postDelayed({ send(EV_KEY, button, 0, EV_SYN, 0, 0) }, 35)
    }

    private fun setHalf(app: Context, value: Boolean) {
        half.value = value
        val lp = layout(app)
        params = lp
        host?.update(lp)
    }

    /** Traduce los toques de la superficie a movimiento, clics y rueda. */
    private class Gestures(val density: Float) {
        var lastX = 0f
        var lastY = 0f
        var fracX = 0f
        var fracY = 0f
        var wheel = 0f
        var hwheel = 0f
        var travelled = 0f
        var downAt = 0L
        var lastTapAt = 0L
        var fingers = 0
        var dragging = false

        fun onTouch(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.x; lastY = e.y
                    travelled = 0f; fingers = 1; downAt = e.eventTime
                    wheel = 0f; hwheel = 0f
                    // Segundo toque inmediato: mantiene pulsado para arrastrar.
                    if (e.eventTime - lastTapAt < 260) {
                        dragging = true
                        send(EV_KEY, BTN_LEFT, 1, EV_SYN, 0, 0)
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    fingers = maxOf(fingers, e.pointerCount)
                    lastX = centerX(e); lastY = centerY(e)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // Al levantar un dedo, el centro salta: se recoloca la referencia.
                    val skip = e.actionIndex
                    var sx = 0f; var sy = 0f; var n = 0
                    for (i in 0 until e.pointerCount) if (i != skip) { sx += e.getX(i); sy += e.getY(i); n++ }
                    if (n > 0) { lastX = sx / n; lastY = sy / n }
                }
                MotionEvent.ACTION_MOVE -> {
                    val x = centerX(e)
                    val y = centerY(e)
                    val dx = x - lastX
                    val dy = y - lastY
                    lastX = x; lastY = y
                    travelled += abs(dx) + abs(dy)
                    if (e.pointerCount >= 2) {
                        // Desplazamiento natural: el contenido sigue a los dedos.
                        wheel += dy / (26f * density)
                        hwheel -= dx / (26f * density)
                        val v = wheel.toInt()
                        val h = hwheel.toInt()
                        if (v != 0 || h != 0) {
                            wheel -= v; hwheel -= h
                            if (v != 0 && h != 0) send(EV_REL, REL_WHEEL, v, EV_REL, REL_HWHEEL, h, EV_SYN, 0, 0)
                            else if (v != 0) send(EV_REL, REL_WHEEL, v, EV_SYN, 0, 0)
                            else send(EV_REL, REL_HWHEEL, h, EV_SYN, 0, 0)
                        }
                    } else {
                        // Aceleracion suave: movimientos lentos son precisos, los rapidos cruzan la pantalla.
                        val dist = hypot(dx, dy) / density
                        val gain = speed * (1f + min(dist / 9f, 2.4f))
                        fracX += dx / density * gain
                        fracY += dy / density * gain
                        val ix = fracX.toInt()
                        val iy = fracY.toInt()
                        if (ix != 0 || iy != 0) {
                            fracX -= ix; fracY -= iy
                            send(EV_REL, REL_X, ix, EV_REL, REL_Y, iy, EV_SYN, 0, 0)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val quick = e.eventTime - downAt < 230 && travelled < 14f * density
                    if (dragging) {
                        dragging = false
                        send(EV_KEY, BTN_LEFT, 0, EV_SYN, 0, 0)
                    } else if (quick && e.actionMasked == MotionEvent.ACTION_UP) {
                        if (fingers >= 2) {
                            click(BTN_RIGHT)
                        } else {
                            click(BTN_LEFT)
                            lastTapAt = e.eventTime
                        }
                    }
                }
            }
            return true
        }

        private fun centerX(e: MotionEvent): Float {
            var s = 0f
            for (i in 0 until e.pointerCount) s += e.getX(i)
            return s / e.pointerCount
        }

        private fun centerY(e: MotionEvent): Float {
            var s = 0f
            for (i in 0 until e.pointerCount) s += e.getY(i)
            return s / e.pointerCount
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun PadContent(app: Context) {
        val density = app.resources.displayMetrics.density
        val gestures = remember { Gestures(density) }
        val isHalf by half
        val text = Color(0xFFF2F2F7)
        val dim = Color(0x99EBEBF5)
        Column(Modifier.fillMaxSize().background(Color(0xF2101012)).statusBarsPadding().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText(stringResource(R.string.pad_title), style = TextStyle(color = text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
                Spacer(Modifier.width(12.dp))
                BasicText(
                    stringResource(R.string.pad_hint),
                    Modifier.weight(1f), style = TextStyle(color = dim, fontSize = 13.sp), maxLines = 1,
                )
                PadChip(if (isHalf) stringResource(R.string.pad_full) else stringResource(R.string.pad_half)) { setHalf(app, !isHalf) }
                Spacer(Modifier.width(8.dp))
                PadChip(stringResource(R.string.close)) { hide() }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(22.dp)).background(Color(0xFF1C1C1F))
                    .border(1.dp, Color(0x26FFFFFF), RoundedCornerShape(22.dp))
                    .pointerInteropFilter { gestures.onTouch(it) },
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().height(if (isHalf) 54.dp else 76.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HoldButton(stringResource(R.string.pad_left_click), BTN_LEFT, Modifier.weight(1f))
                HoldButton(stringResource(R.string.pad_right_click), BTN_RIGHT, Modifier.weight(1f))
            }
        }
    }

    @Composable
    private fun PadChip(label: String, onClick: () -> Unit) {
        BasicText(
            label,
            Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x1FFFFFFF)).clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            style = TextStyle(color = Color(0xFFF2F2F7), fontSize = 14.sp),
        )
    }

    /** Boton que mantiene pulsado el boton del raton mientras se le toca (para arrastrar con la otra mano). */
    @Composable
    private fun HoldButton(label: String, button: Int, modifier: Modifier) {
        var pressed by remember { mutableStateOf(false) }
        Box(
            modifier.fillMaxSize().clip(RoundedCornerShape(18.dp))
                .background(if (pressed) Color(0xFF0A84FF) else Color(0xFF2A2A2E))
                .pointerInput(button) {
                    detectTapGestures(onPress = {
                        pressed = true
                        send(EV_KEY, button, 1, EV_SYN, 0, 0)
                        tryAwaitRelease()
                        send(EV_KEY, button, 0, EV_SYN, 0, 0)
                        pressed = false
                    })
                },
            contentAlignment = Alignment.Center,
        ) {
            BasicText(label, style = TextStyle(color = Color(0xFFF2F2F7), fontSize = 16.sp, textAlign = TextAlign.Center))
        }
    }
}
