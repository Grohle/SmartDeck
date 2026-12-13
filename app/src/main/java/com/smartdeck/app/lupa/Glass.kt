package com.smartdeck.app.lupa

import android.graphics.RuntimeShader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cristal liquido al estilo de iOS. El fondo ya llega desenfocado por la ventana (desenfoque de
 * fondo del sistema); encima se pinta un tinte translucido y, en el borde, la luz que recoge el
 * canto curvo del cristal: un reflejo fino y brillante que se enciende en las esquinas que miran
 * a la luz (y, mas suave, en la opuesta, como el reflejo interno), y un labio claro que se
 * desvanece hacia dentro. La luz se mueve con la inclinacion de la tablet.
 */
private const val RIM_SKSL = """
uniform float2 size;
uniform float radius;
uniform float bevel;
uniform float2 light;
uniform float strength;

float sdf(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 xy) {
    float2 h = size * 0.5;
    float2 p = xy - h;
    float inside = -sdf(p, h, radius);
    if (inside <= -0.5) return half4(0.0);
    float2 g = float2(
        sdf(p + float2(1.0, 0.0), h, radius) - sdf(p - float2(1.0, 0.0), h, radius),
        sdf(p + float2(0.0, 1.0), h, radius) - sdf(p - float2(0.0, 1.0), h, radius));
    float gl = length(g);
    float2 n = gl > 0.0001 ? g / gl : float2(0.0, -1.0);
    float ins = max(inside, 0.0);
    float t = clamp(ins / bevel, 0.0, 1.0);
    float lip = pow(1.0 - t, 3.0);
    float facing = dot(n, light);
    float lobe = pow(abs(facing), 3.0);
    float key = (facing > 0.0 ? 1.0 : 0.55) * lobe;
    float fres = lip * (0.10 + 0.60 * key);
    float edge = exp(-ins) * (0.22 + 0.78 * key);
    float sheen = pow(clamp(1.0 - xy.y / (size.y * 0.6), 0.0, 1.0), 2.0) * 0.05;
    float a = clamp((fres + edge + sheen) * strength, 0.0, 1.0) * clamp(inside + 0.5, 0.0, 1.0);
    return half4(half3(a), half(a));
}
"""

/** Sombra suave del cristal, solo por fuera: por dentro no oscurece lo que se ve a traves. */
private const val SHADOW_SKSL = """
uniform float2 size;
uniform float radius;
uniform float margin;
uniform float spread;
uniform float drop;
uniform float alpha;

float sdf(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 xy) {
    float2 h = size * 0.5;
    float2 c = xy - margin - h;
    float d = sdf(c - float2(0.0, drop), h, radius);
    float outside = clamp(sdf(c, h, radius) + 0.5, 0.0, 1.0);
    float a = alpha * exp(-max(d, 0.0) / spread) * outside;
    return half4(0.0, 0.0, 0.0, half(a));
}
"""

/** Luz por defecto: arriba a la izquierda, como en iOS. */
private val BASE_LIGHT = Offset(-0.45f, -0.89f)

private fun Offset.unit(): Offset {
    val l = sqrt(x * x + y * y)
    return if (l < 1e-4f) BASE_LIGHT else Offset(x / l, y / l)
}

/** Gira la luz [angle] radianes (para el destello al aparecer). */
internal fun Offset.rotated(angle: Float): Offset {
    val c = cos(angle)
    val s = sin(angle)
    return Offset(x * c - y * s, x * s + y * c)
}

/**
 * Direccion de la luz segun la inclinacion de la tablet respecto a como estaba al abrir: al
 * abrir siempre es la de reposo y luego el reflejo se desliza por el borde al inclinarla.
 */
@Composable
internal fun rememberTiltLight(): State<Offset> {
    val context = LocalContext.current
    val view = LocalView.current
    val state = remember { mutableStateOf(BASE_LIGHT.unit()) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        var refX = Float.NaN
        var refY = 0f
        var fx = 0f
        var fy = 0f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val x = e.values[0]
                val y = e.values[1]
                // Ejes del sensor (los del aparato) a ejes de la pantalla segun la rotacion.
                val (sx, sy) = when (view.display?.rotation ?: Surface.ROTATION_0) {
                    Surface.ROTATION_90 -> -y to x
                    Surface.ROTATION_180 -> -x to -y
                    Surface.ROTATION_270 -> y to -x
                    else -> x to y
                }
                if (refX.isNaN()) {
                    refX = sx
                    refY = sy
                }
                fx += ((sx - refX) / SensorManager.GRAVITY_EARTH - fx) * 0.2f
                fy += ((sy - refY) / SensorManager.GRAVITY_EARTH - fy) * 0.2f
                val next = Offset(BASE_LIGHT.x - fx * 1.8f, BASE_LIGHT.y + fy * 1.8f).unit()
                val now = state.value
                // Sin redibujar por el temblor del sensor.
                if (abs(next.x - now.x) + abs(next.y - now.y) > 0.004f) state.value = next
            }

            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sm?.unregisterListener(listener) }
    }
    return state
}

/**
 * Pinta el cuerpo de cristal: [tint] detras del contenido y el canto iluminado encima. Va despues
 * del recorte con la misma forma. [light] se lee al dibujar, asi que moverla solo repinta el borde.
 */
internal fun Modifier.liquidGlass(
    radius: Dp,
    tint: Color,
    light: () -> Offset,
    bevel: Dp,
    strength: Float = 1f,
): Modifier = drawWithCache {
    val shader = RuntimeShader(RIM_SKSL)
    val brush = ShaderBrush(shader)
    val r = radius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
    shader.setFloatUniform("size", size.width, size.height)
    shader.setFloatUniform("radius", r)
    shader.setFloatUniform("bevel", bevel.toPx())
    shader.setFloatUniform("strength", strength)
    onDrawWithContent {
        drawRoundRect(tint, cornerRadius = CornerRadius(r))
        drawContent()
        val l = light()
        shader.setFloatUniform("light", l.x, l.y)
        drawRect(brush)
    }
}

/** Sombra exterior del cristal. Debe ir antes de cualquier recorte para poder salirse del borde. */
internal fun Modifier.glassShadow(radius: Dp, spread: Dp, drop: Dp, alpha: Float): Modifier = drawWithCache {
    val shader = RuntimeShader(SHADOW_SKSL)
    val brush = ShaderBrush(shader)
    val margin = spread.toPx() * 4f + drop.toPx()
    shader.setFloatUniform("size", size.width, size.height)
    shader.setFloatUniform("radius", radius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f))
    shader.setFloatUniform("margin", margin)
    shader.setFloatUniform("spread", spread.toPx())
    shader.setFloatUniform("drop", drop.toPx())
    shader.setFloatUniform("alpha", alpha)
    onDrawBehind {
        translate(-margin, -margin) {
            drawRect(brush, size = Size(size.width + 2 * margin, size.height + 2 * margin))
        }
    }
}
