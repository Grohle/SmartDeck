package com.smartdeck.app.lupa

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Ventana de la Lupa. Es un dialogo de tipo "capa flotante": se dibuja encima de lo que hubiera
 * en pantalla sin cambiar de actividad, asi que lo de detras (Home incluido) queda intacto.
 *
 * Se usa un dialogo y no una vista suelta porque solo una ventana completa ofrece
 * setBackgroundBlurRadius: ese desenfoque viaja con cada fotograma que pinta la propia ventana.
 * El otro (FLAG_BLUR_BEHIND) lo aplica el gestor de ventanas por su cuenta y, al cambiarle el
 * radio en cada paso de la animacion, durante un par de fotogramas desenfocaba solo una franja
 * de la pantalla: eso era el parpadeo al abrir.
 */
private class LupaDialog(
    context: Context,
    private val onBack: () -> Unit,
    private val onFocusLost: () -> Unit,
) : ComponentDialog(context, R.style.Theme_Lupa_Overlay) {
    private var focusedAt = 0L

    init {
        window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        setCanceledOnTouchOutside(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = window ?: return
        w.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        w.setDecorFitsSystemWindows(false)
        w.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        w.attributes = w.attributes.apply {
            title = "Lupa"
            windowAnimations = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            // Pide la tasa de refresco mas alta del panel para que la animacion vaya fina.
            val display = context.display
            preferredRefreshRate = display?.supportedModes?.maxOfOrNull { it.refreshRate }?.coerceAtMost(120f) ?: 0f
        }
        // Atras (tecla o gesto) cierra con la animacion de salida en vez de quitar la ventana de golpe.
        onBackPressedDispatcher.addCallback(this) { onBack() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) onBack()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Si otra ventana le quita el foco (se abrio una app, el panel de avisos...), se retira.
        // Un foco que se pierde nada mas llegar no cuenta: pasa al abrirla mientras el foco del
        // sistema esta en otra pantalla, y cerrarla ahi seria abrir y cerrar de golpe.
        val now = android.os.SystemClock.uptimeMillis()
        if (hasFocus) {
            if (focusedAt == 0L) focusedAt = now
        } else if (focusedAt != 0L) {
            if (now - focusedAt > 700) onFocusLost() else focusedAt = 0L
        }
    }
}

/** Lupa como capa flotante del sistema. Usar desde el hilo principal. */
object LupaOverlay {
    private const val BLUR_PX = 90
    private var host: LupaDialog? = null
    private var receiver: BroadcastReceiver? = null
    private var appContext: Context? = null
    private var blur = -1
    private val session = mutableIntStateOf(0)
    private val closing = mutableStateOf(false)

    val isShowing: Boolean get() = host != null

    /** Pantalla en la que esta abierta (o se abrio por ultima vez) la Lupa. */
    @Volatile
    var displayId: Int = Display.DEFAULT_DISPLAY
        private set

    /**
     * Muestra la Lupa en [display]: por defecto, la pantalla a la que apuntan raton y teclado (la
     * tablet o el monitor del escritorio). Devuelve false si falta el permiso de superposicion.
     * Hilo principal.
     */
    fun show(context: Context, display: Int = com.smartdeck.app.dex.Dex.inputDisplay()): Boolean {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        val dm = app.getSystemService(DisplayManager::class.java)
        val target = dm.getDisplay(display)?.takeIf { it.isValid } ?: dm.getDisplay(Display.DEFAULT_DISPLAY)
        // Abierta en otra pantalla: se cierra alli y se abre en la que toca.
        if (host != null && displayId != target.displayId) remove()
        if (host != null) {
            closing.value = false
            session.intValue++
            return true
        }
        App.io.execute { Apps.load(app) }
        closing.value = false
        session.intValue++
        blur = -1
        displayId = target.displayId
        // Contexto propio de esa pantalla: tamano de letra y de interfaz los suyos, no los de la
        // ultima pantalla en la que estuvo la app (Android cambia los de la app al ir de una a otra).
        val windowContext = app.createDisplayContext(target)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        val dialog = LupaDialog(windowContext, onBack = { hide() }, onFocusLost = { hide() })
        dialog.setContentView(
            ComposeView(dialog.context).apply {
                setContent {
                    LupaScreen(
                        session = session.intValue,
                        closing = closing.value,
                        onClose = { hide() },
                        onClosed = { remove() },
                        onProgress = { p -> setBlur(p) },
                    )
                }
            }
        )
        try {
            dialog.show()
        } catch (e: Exception) {
            android.util.Log.w("SmartDeck", "No se pudo mostrar la Lupa como capa flotante", e)
            return false
        }
        host = dialog
        appContext = app
        // El monitor de gestos del puente no debe quitarle toques a la Lupa mientras esta abierta.
        App.io.execute { HomeSwipe.sync(app) }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = hide()
        }.also {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS) }
            app.registerReceiver(it, filter, Context.RECEIVER_EXPORTED)
        }
        return true
    }

    /** Desenfoque del fondo segun el avance (0..1) de la animacion. Nunca baja de 1 px mientras esta abierta. */
    private fun setBlur(progress: Float) {
        val px = (BLUR_PX * progress.coerceIn(0f, 1f)).toInt().coerceAtLeast(1)
        if (px == blur) return
        blur = px
        host?.window?.setBackgroundBlurRadius(px)
    }

    /** Cierra con animacion. */
    fun hide() {
        if (host != null) closing.value = true
    }

    private fun remove() {
        val dialog = host ?: return
        host = null
        receiver?.let {
            try {
                appContext?.unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        receiver = null
        val app = appContext
        appContext = null
        try {
            dialog.dismiss()
        } catch (_: Exception) {
        }
        app?.let { App.io.execute { HomeSwipe.sync(it) } }
    }
}

/**
 * Entrada por icono. No llega a mostrar nada propio: dispara la capa flotante y termina, de modo
 * que Home no ve abrirse ninguna pantalla encima y se queda quieto. Si falta el permiso de
 * superposicion, abre la Lupa alojada en una pantalla translucida.
 */
class LupaActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!LupaOverlay.show(this)) {
            startActivity(Intent(this, LupaHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}

/** Lupa como pantalla translucida, solo para cuando no se puede dibujar encima de otras apps. */
class LupaHostActivity : ComponentActivity() {
    private var session by mutableIntStateOf(0)
    private var closing by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        App.io.execute { Apps.load(applicationContext) }
        setContent {
            LupaScreen(
                session = session,
                closing = closing,
                onClose = { closing = true },
                onClosed = { finish(); overridePendingTransition(0, 0) },
                onProgress = { p -> window.setBackgroundBlurRadius((90 * p.coerceIn(0f, 1f)).toInt().coerceAtLeast(1)) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        closing = false
        session++
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isFinishing) finish()
    }
}

private class Palette(dark: Boolean) {
    // Cristal: tinte translucido sobre el fondo ya desenfocado.
    val panel = if (dark) Color(0x6B1C1C1E) else Color(0x80F7F7FA)
    val field = if (dark) Color(0x1FFFFFFF) else Color(0x66FFFFFF)
    val line = if (dark) Color(0x1FFFFFFF) else Color(0x17000000)
    val scrim = if (dark) Color(0x4D000000) else Color(0x14000000)
    val shadow = if (dark) 0.30f else 0.14f
    val text = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    val dim = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val select = if (dark) Color(0x24FFFFFF) else Color(0x73FFFFFF)
    val accent = Color(0xFF0A84FF)
}

private sealed class Line {
    class Header(val text: String) : Line()
    class Item(val hit: Hit, val index: Int) : Line()
}

/** Agrupa por tipo, con el mejor resultado arriba, y numera los elementos seleccionables. */
private fun arrange(hits: List<Hit>, files: List<Hit>): List<Line> {
    val all = hits + files
    if (all.isEmpty()) return emptyList()
    val lines = ArrayList<Line>()
    var n = 0
    val best = all.filter { it.kind != Kind.WEB && it.kind != Kind.FILE }.maxByOrNull { it.score }?.takeIf { it.score >= 55 }
    if (best != null) {
        lines.add(Line.Header("Mejor resultado"))
        lines.add(Line.Item(best, n++))
    }
    val limits = mapOf(Kind.CALC to 1, Kind.APP to 7, Kind.ACTION to 3, Kind.SETTING to 4, Kind.FILE to 6, Kind.WEB to 3)
    for (kind in Kind.entries) {
        val group = all.filter { it.kind == kind && it !== best }.sortedByDescending { it.score }.take(limits.getValue(kind))
        if (group.isEmpty()) continue
        lines.add(Line.Header(kind.header))
        for (h in group) lines.add(Line.Item(h, n++))
    }
    return lines
}

/**
 * Contenido de la Lupa. [closing] dispara la animacion de salida y [onClosed] avisa al acabar;
 * [onProgress] da el avance (0..1) para que el anfitrion acompase el desenfoque del fondo.
 */
@Composable
internal fun LupaScreen(
    session: Int,
    closing: Boolean,
    onClose: () -> Unit,
    onClosed: () -> Unit,
    onProgress: (Float) -> Unit,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val pal = remember(dark) { Palette(dark) }
    var field by remember(session) { mutableStateOf(TextFieldValue("")) }
    var selected by remember(session) { mutableIntStateOf(0) }
    var fileHits by remember(session) { mutableStateOf(emptyList<Hit>()) }
    val query = field.text
    val revision = Apps.revision.intValue

    val hits = remember(query, revision) { Search.query(context, query) }
    LaunchedEffect(query) {
        fileHits = emptyList()
        if (query.trim().length >= 2) {
            delay(220)
            fileHits = withContext(Dispatchers.IO) { Search.files(context, query) }
        }
    }
    val lines = remember(hits, fileHits) { arrange(hits, fileHits) }
    val items = remember(lines) { lines.filterIsInstance<Line.Item>() }
    // En un movil caben 4 iconos por fila: dos filas de sugerencias en vez de las dos de 6 de la tablet.
    val narrow = LocalConfiguration.current.screenWidthDp < 500
    val suggestions = remember(revision, session, narrow) { Search.suggestions(context, if (narrow) 8 else 12) }

    // Recien abierta no acepta toques: el dedo del gesto puede seguir en pantalla.
    var armed by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session) {
        delay(380)
        armed = true
    }

    fun run(hit: Hit) {
        if (!armed) return
        hit.run(context)
        if (hit.kind != Kind.CALC) onClose()
    }

    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(session) {
        delay(40)
        try {
            focus.requestFocus()
            keyboard?.show()
        } catch (_: Exception) {
        }
    }

    // Entrada con muelle (asienta sin rebote brusco) y salida corta.
    val appearAnim = remember { Animatable(0f) }
    LaunchedEffect(closing, session) {
        if (closing) {
            appearAnim.animateTo(0f, tween(150, easing = FastOutLinearInEasing))
            onClosed()
        } else {
            appearAnim.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 320f))
        }
    }
    LaunchedEffect(Unit) { snapshotFlow { appearAnim.value }.collect { onProgress(it) } }
    val appear = appearAnim.value
    // Luz del cristal: sigue la inclinacion y, al aparecer, barre el borde como un destello.
    val tilt = rememberTiltLight()
    val light = { tilt.value.rotated(0.9f * (1f - appearAnim.value.coerceIn(0f, 1f))) }

    val listState = rememberLazyListState()
    LaunchedEffect(selected, lines) {
        val row = lines.indexOfFirst { it is Line.Item && it.index == selected }
        if (row >= 0) listState.animateScrollToItem(maxOf(0, row - 2))
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(pal.scrim.copy(alpha = pal.scrim.alpha * appear.coerceIn(0f, 1f)))
            .clickable(remember { MutableInteractionSource() }, indication = null) { if (armed) onClose() }
            .systemBarsPadding()
            .imePadding(),
    ) {
        val fullHeight = maxHeight
        val top = fullHeight * (if (narrow) 0.05f else 0.09f)
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = top, start = 16.dp, end = 16.dp)
                .widthIn(max = 700.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = appear.coerceIn(0f, 1f)
                    scaleX = 0.93f + 0.07f * appear
                    scaleY = 0.93f + 0.07f * appear
                    translationY = -28f * density * (1f - appear)
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    // Sin capa intermedia: dejaria la sombra recortada mientras se funde.
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .glassShadow(26.dp, spread = 18.dp, drop = 8.dp, alpha = pal.shadow)
                .animateContentSize(spring(dampingRatio = 0.95f, stiffness = 500f))
                .clip(RoundedCornerShape(26.dp))
                .liquidGlass(26.dp, pal.panel, light, bevel = 14.dp)
                // Los toques dentro del panel no cierran la Lupa.
                .clickable(remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(Icons.Filled.Search, pal.dim, 26)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        BasicText("Buscar", style = TextStyle(color = pal.dim, fontSize = 22.sp))
                    }
                    BasicTextField(
                        value = field,
                        onValueChange = {
                            if (it.text != field.text) selected = 0
                            field = it
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = pal.text, fontSize = 22.sp),
                        cursorBrush = SolidColor(pal.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { items.getOrNull(selected)?.let { run(it.hit) } }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focus)
                            .onPreviewKeyEvent { e ->
                                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (e.key) {
                                    Key.DirectionDown -> { if (selected < items.size - 1) selected++; true }
                                    Key.DirectionUp -> { if (selected > 0) selected--; true }
                                    Key.Enter, Key.NumPadEnter -> { items.getOrNull(selected)?.let { run(it.hit) }; true }
                                    Key.Escape -> { onClose(); true }
                                    else -> false
                                }
                            },
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(26.dp).clip(CircleShape).liquidGlass(13.dp, pal.field, light, bevel = 6.dp, strength = 0.8f)
                            .clickable { field = TextFieldValue("", TextRange(0)) },
                        contentAlignment = Alignment.Center,
                    ) { Glyph(Icons.Filled.Close, pal.dim, 16) }
                }
            }

            val bodyMax = (fullHeight - top - 76.dp).coerceAtLeast(120.dp)
            if (query.isBlank()) {
                if (suggestions.isNotEmpty()) {
                    Divider(pal)
                    Suggestions(suggestions, pal) { e ->
                        if (armed) {
                            Search.launch(context, e)
                            onClose()
                        }
                    }
                }
            } else {
                Divider(pal)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = bodyMax), state = listState) {
                    items(lines.size) { i ->
                        when (val line = lines[i]) {
                            is Line.Header -> BasicText(
                                line.text,
                                Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
                                style = TextStyle(color = pal.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                            )
                            is Line.Item -> HitRow(line.hit, line.index == selected, pal, light) { run(line.hit) }
                        }
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Divider(pal: Palette) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
}

@Composable
private fun Glyph(vector: ImageVector, tint: Color, sizeDp: Int) {
    Image(
        rememberVectorPainter(vector), null,
        Modifier.size(sizeDp.dp), colorFilter = ColorFilter.tint(tint),
    )
}

@Composable
private fun AppIcon(e: AppEntry, sizeDp: Int) {
    val bmp = remember(e.key) { Apps.icon(e) }
    if (bmp != null) {
        Image(bmp, null, Modifier.size(sizeDp.dp))
    } else {
        Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x33888888)))
    }
}

@Composable
private fun HitRow(hit: Hit, selected: Boolean, pal: Palette, light: () -> Offset, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(14.dp))
            // La fila elegida es una pastilla de cristal dentro del cristal.
            .then(if (selected) Modifier.liquidGlass(14.dp, pal.select, light, bevel = 8.dp, strength = 0.7f) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hit.app != null) {
            AppIcon(hit.app, 40)
        } else {
            val (tile, vector) = when (hit.kind) {
                Kind.SETTING -> Color(0xFF8E8E93) to Icons.Filled.Settings
                Kind.ACTION -> Color(0xFF30B0C7) to Icons.Filled.PlayArrow
                Kind.FILE -> Color(0xFF5E5CE6) to Icons.Filled.List
                Kind.CALC -> Color(0xFFFF9F0A) to null
                else -> pal.accent to Icons.Filled.Search
            }
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(tile),
                contentAlignment = Alignment.Center,
            ) {
                if (vector != null) {
                    Glyph(vector, Color.White, 22)
                } else {
                    BasicText("=", style = TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold))
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                hit.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = pal.text, fontSize = if (hit.kind == Kind.CALC) 24.sp else 17.sp),
            )
            if (hit.subtitle != null) {
                BasicText(
                    hit.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = pal.dim, fontSize = 13.sp),
                )
            }
        }
        if (hit.kind == Kind.APP) {
            BasicText("Aplicación", style = TextStyle(color = pal.dim, fontSize = 13.sp))
        }
    }
}

@Composable
private fun Suggestions(apps: List<AppEntry>, pal: Palette, onPick: (AppEntry) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        BasicText(
            "Sugerencias",
            Modifier.padding(start = 6.dp, bottom = 8.dp),
            style = TextStyle(color = pal.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
        )
        val cols = if (LocalConfiguration.current.screenWidthDp < 500) 4 else 6
        for (row in apps.chunked(cols)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                for (e in row) {
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onPick(e) }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppIcon(e, 54)
                        Spacer(Modifier.height(6.dp))
                        BasicText(
                            e.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(color = pal.text, fontSize = 12.sp, textAlign = TextAlign.Center),
                        )
                    }
                }
                // Rellena la ultima fila para que los iconos no se estiren.
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
