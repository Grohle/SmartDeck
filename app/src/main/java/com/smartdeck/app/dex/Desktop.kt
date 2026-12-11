package com.smartdeck.app.dex

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartdeck.app.App
import com.smartdeck.app.Apps
import java.io.File

/** Fondos del escritorio externo: degradados incluidos y una imagen propia. */
object Wallpapers {
    class Preset(val name: String, val colors: List<Color>)

    val presets = listOf(
        Preset("Aurora", listOf(Color(0xFF0F2027), Color(0xFF203A43), Color(0xFF2C5364))),
        Preset("Crepúsculo", listOf(Color(0xFF2B1B4A), Color(0xFF6B3F73), Color(0xFFD9886A))),
        Preset("Océano", listOf(Color(0xFF0B1F4B), Color(0xFF1A4D8F), Color(0xFF2CB5B2))),
        Preset("Grafito", listOf(Color(0xFF17181B), Color(0xFF2B2D31), Color(0xFF43464D))),
        Preset("Bosque", listOf(Color(0xFF0E2A2C), Color(0xFF1E5A55), Color(0xFF6FAE86))),
        Preset("Brasa", listOf(Color(0xFF2A0F1F), Color(0xFF8A2A3F), Color(0xFFE2743F))),
    )

    /** Valor de DexPrefs.wallpaper que indica "imagen propia". */
    const val CUSTOM = -1

    fun file(ctx: Context) = File(ctx.filesDir, "dex_wallpaper.jpg")

    /** Copia la imagen elegida a los archivos de la app y la deja como fondo. */
    fun import(ctx: Context, uri: Uri): Boolean = try {
        ctx.contentResolver.openInputStream(uri)!!.use { input ->
            file(ctx).outputStream().use { input.copyTo(it) }
        }
        DexPrefs.wallpaper = CUSTOM
        true
    } catch (_: Exception) {
        false
    }

    /** Carga la imagen propia reducida a un tamano razonable para un monitor. */
    fun load(ctx: Context): ImageBitmap? = try {
        val f = file(ctx)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 4200 || bounds.outHeight / sample > 2600) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

/**
 * Fondo del escritorio de una pantalla externa: fondo de pantalla e iconos. Es una actividad a
 * pantalla completa que queda por debajo de las ventanas de las apps. Si el monitor se
 * desconecta, Android la traslada a la tablet: en ese caso se cierra sola.
 */
class DesktopActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (leaveIfOnTablet()) return
        // A pantalla completa de verdad: HyperOS no pinta entonces su tirador de tres puntos arriba.
        window.insetsController?.let {
            it.hide(android.view.WindowInsets.Type.systemBars())
            it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { DesktopContent() }
    }

    override fun onResume() {
        super.onResume()
        leaveIfOnTablet()
    }

    private fun leaveIfOnTablet(): Boolean {
        val id = display?.displayId ?: Display.DEFAULT_DISPLAY
        if (id == Display.DEFAULT_DISPLAY) {
            finish()
            overridePendingTransition(0, 0)
            return true
        }
        return false
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun DesktopContent() {
        val prefs = DexPrefs.revision.intValue
        val apps = Apps.revision.intValue
        val wallpaper = remember(prefs) { DexPrefs.wallpaper }
        val image = remember(prefs) { if (wallpaper == Wallpapers.CUSTOM) Wallpapers.load(this) else null }
        val icons = remember(prefs, apps) { if (DexPrefs.desktopIcons) DexPrefs.desktop() else emptyList() }
        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val openMenu = { Dex.bar(displayId)?.showQuickPanel() }
        val barPad = (DexPrefs.barSize + 12).dp

        BoxWithConstraints(
            Modifier.fillMaxSize()
                // Clic derecho en el escritorio: menu rapido.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) openMenu()
                        }
                    }
                },
        ) {
            if (image != null) {
                Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                val preset = Wallpapers.presets[wallpaper.coerceIn(0, Wallpapers.presets.size - 1)]
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(preset.colors, start = Offset.Zero, end = Offset(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()))
                    )
                )
            }
            // Iconos en columnas desde la esquina superior izquierda, como en un escritorio de PC.
            val rows = ((maxHeight - barPad - 24.dp) / 104.dp).toInt().coerceAtLeast(1)
            Row(
                Modifier.padding(
                    start = 16.dp, end = 16.dp,
                    top = if (DexPrefs.barOnTop) barPad else 16.dp,
                    bottom = if (DexPrefs.barOnTop) 16.dp else barPad,
                ),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (column in icons.chunked(rows)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (e in column) {
                            Column(
                                Modifier.width(92.dp).height(98.dp).clip(RoundedCornerShape(12.dp))
                                    .combinedClickable(
                                        onClick = { Dex.launch(this@DesktopActivity, e, displayId) },
                                        onLongClick = { DexPrefs.toggleDesktop(e) },
                                    )
                                    .padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                val bmp = remember(e.key) { Apps.icon(e) }
                                if (bmp != null) Image(bmp, null, Modifier.size(50.dp)) else Box(Modifier.size(50.dp))
                                Spacer(Modifier.height(5.dp))
                                BasicText(
                                    e.label, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        color = Color.White, fontSize = 12.sp, textAlign = TextAlign.Center,
                                        shadow = Shadow(Color(0xCC000000), Offset(0f, 1f), 4f),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Apps que se ponen en el escritorio la primera vez, para que no salga vacio. */
        fun seedIfEmpty() {
            if (App.prefs.contains("dexDesktop")) return
            val first = Apps.all.sortedByDescending { Apps.launches(it) }.take(5)
            App.prefs.edit().putString("dexDesktop", first.joinToString("\n") { it.key }).apply()
        }
    }
}
