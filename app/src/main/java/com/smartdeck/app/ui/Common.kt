package com.smartdeck.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * Pagina estandar: titulo grande que se pliega y lista con rebote, centrada en tablet. Con
 * [onBack] es una subpagina: lleva flecha de volver y el gesto de atras vuelve a la anterior.
 */
@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, content: LazyListScope.() -> Unit) {
    val scrollBehavior = MiuixScrollBehavior()
    if (onBack != null) BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                            Icon(
                                ImageVector.vectorResource(com.smartdeck.app.R.drawable.ic_set_back),
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.onBackground,
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

/** Limita el ancho del contenido para que las tarjetas no se estiren por toda la tablet. */
val PageWidth = Modifier.widthIn(max = 840.dp).fillMaxWidth()

val CardMargin = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)

@Composable
fun ValueRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2)
        Text(value, fontWeight = FontWeight.Medium, style = MiuixTheme.textStyles.body1)
    }
}

@Composable
fun Paragraph(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        style = MiuixTheme.textStyles.body2,
    )
}

@Composable
fun AppIcon(e: AppEntry?, sizeDp: Int) {
    val bmp = remember(e?.key) { e?.let { Apps.icon(it) } }
    if (bmp != null) Image(bmp, null, Modifier.size(sizeDp.dp)) else Column(Modifier.size(sizeDp.dp)) {}
}

fun mb(kb: Long): String = if (kb >= 1024 * 1024) String.format("%.1f GB", kb / 1048576.0) else "${kb / 1024} MB"

/** Colores de los mosaicos de icono, al estilo de los Ajustes de HyperOS. */
object Tint {
    val Blue = Color(0xFF3482FF)
    val Indigo = Color(0xFF5B6CFF)
    val Teal = Color(0xFF14B8A6)
    val Green = Color(0xFF2FC26B)
    val Orange = Color(0xFFFF8A1F)
    val Red = Color(0xFFFF5257)
    val Pink = Color(0xFFEC4899)
    val Purple = Color(0xFF8B5CF6)
    val Yellow = Color(0xFFF5B000)
    val Gray = Color(0xFF8E8E93)
}

/** Icono blanco sobre un cuadrado redondeado de color, delante del titulo de una entrada. */
@Composable
fun TileIcon(@DrawableRes icon: Int, color: Color) {
    Box(
        Modifier.padding(end = 14.dp).size(34.dp).clip(RoundedCornerShape(10.dp)).background(color),
        contentAlignment = Alignment.Center,
    ) {
        Icon(ImageVector.vectorResource(icon), contentDescription = null, modifier = Modifier.size(21.dp), tint = Color.White)
    }
}

/** Entrada que abre algo (una subpagina, un ajuste del sistema, una accion), con su icono. */
@Composable
fun NavItem(
    @DrawableRes icon: Int,
    color: Color,
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    SuperArrow(
        title = title,
        summary = summary,
        startAction = { TileIcon(icon, color) },
        enabled = enabled,
        onClick = onClick,
    )
}

/** Interruptor con su icono. */
@Composable
fun SwitchItem(
    @DrawableRes icon: Int,
    color: Color,
    title: String,
    summary: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SuperSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        title = title,
        summary = summary,
        startAction = { TileIcon(icon, color) },
        enabled = enabled,
    )
}
