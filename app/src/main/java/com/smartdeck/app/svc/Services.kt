package com.smartdeck.app.svc

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.smartdeck.app.App
import com.smartdeck.app.deck.Layout
import com.smartdeck.app.deck.Windows
import com.smartdeck.app.dex.Dex
import com.smartdeck.app.dex.Touchpad
import com.smartdeck.app.lupa.LupaActivity
import com.smartdeck.app.lupa.LupaOverlay
import com.smartdeck.app.ram.Ram
import com.smartdeck.app.sys.DesktopMode

private val main = Handler(Looper.getMainLooper())

internal fun toast(ctx: Context, text: String) {
    main.post { Toast.makeText(ctx.applicationContext, text, Toast.LENGTH_SHORT).show() }
}

internal fun mb(kb: Long): String = "${kb / 1024} MB"

/** Acciones compartidas por atajos de teclado, mosaicos de ajustes rapidos, barra de tareas y Lupa. */
object Actions {
    fun tile(ctx: Context, layout: Layout? = null, display: Int? = null) =
        App.io.execute { toast(ctx, Windows.autoTile(ctx, layout, display)) }

    fun snap(ctx: Context, layout: Layout, slot: Int) = App.io.execute {
        val r = Windows.snapFocused(ctx, layout, slot)
        if (r.startsWith("Puente") || r.startsWith("La ventana")) toast(ctx, r)
    }

    fun clean(ctx: Context, deep: Boolean) = App.io.execute {
        val r = Ram.clean(ctx, deep)
        toast(ctx, if (r.freedKb > 1024) "Liberados ${mb(r.freedKb)}" else "La memoria ya estaba optimizada")
    }

    fun lupa(ctx: Context) {
        if (LupaOverlay.show(ctx)) return
        try {
            ctx.startActivity(Intent(ctx, LupaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    /**
     * Atajos de teclado globales. Los detecta el puente (ver Daemon.hotkeys) y aqui solo llega
     * el nombre de la accion:
     *
     *   Alt+Espacio           Lupa
     *   Ctrl+Alt+T            mosaico automatico
     *   Ctrl+Alt+G            cuadricula 2x2
     *   Ctrl+Alt+Izq / Der    ventana activa a la mitad izquierda / derecha
     *   Ctrl+Alt+1 / 2 / 3    ventana activa a la columna 1 / 2 / 3
     *   Ctrl+Alt+Arriba       maximizar ventana activa
     *   Ctrl+Alt+M            raton fisico al monitor / a la tablet
     *   Ctrl+Alt+D            mostrar el escritorio del monitor
     *   Ctrl+Alt+Abajo        minimizar la ventana activa
     *   Ctrl+Alt+W            cerrar la ventana activa
     *   Ctrl+Alt+P            panel tactil
     */
    fun hotkey(ctx: Context, name: String) {
        when (name) {
            "lupa" -> main.post { lupa(ctx) }
            "tile" -> tile(ctx)
            "grid" -> tile(ctx, Layout.GRID4)
            "left" -> snap(ctx, Layout.COLS2, 0)
            "right" -> snap(ctx, Layout.COLS2, 1)
            "max" -> snap(ctx, Layout.FULL, 0)
            "col1" -> snap(ctx, Layout.COLS3, 0)
            "col2" -> snap(ctx, Layout.COLS3, 1)
            "col3" -> snap(ctx, Layout.COLS3, 2)
            "pointer" -> Dex.togglePointer()
            "desktop" -> App.io.execute { Dex.primary()?.let { Windows.showDesktop(it.display.displayId) } }
            "minimize" -> App.io.execute { Windows.all()?.firstOrNull { it.focused && it.windowed }?.let { Windows.minimize(it) } }
            "close" -> App.io.execute { Windows.all()?.firstOrNull { it.focused && it.windowed }?.let { Windows.close(it) } }
            "touchpad" -> Touchpad.toggle(ctx)
            // No es un atajo: el puente vio el raton en el borde de la tablet que lleva al monitor.
            "edge" -> Dex.bridgeEdgeHit()
        }
    }
}

class MosaicTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        Actions.tile(this)
    }
}

class RamTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        Actions.clean(this, deep = false)
    }
}

class DesktopTile : TileService() {
    override fun onStartListening() = refresh()

    private fun refresh() {
        qsTile?.apply {
            state = if (DesktopMode.isOn(this@DesktopTile)) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        if (!DesktopMode.set(this, !DesktopMode.isOn(this))) toast(this, "Falta el permiso de ajustes")
        refresh()
    }
}

/**
 * Raton y teclado al monitor (o de vuelta a la tablet) desde el centro de control: la forma de
 * llegar al monitor con el dedo cuando el puntero esta en la tablet.
 */
class PointerTile : TileService() {
    override fun onStartListening() = refresh()

    private fun refresh() {
        qsTile?.apply {
            state = when {
                com.smartdeck.app.dex.Dex.displays.isEmpty() -> Tile.STATE_UNAVAILABLE
                com.smartdeck.app.dex.Dex.pointerOnExternal -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            updateTile()
        }
    }

    override fun onClick() {
        com.smartdeck.app.dex.Dex.togglePointer()
        android.os.Handler(mainLooper).postDelayed({ refresh() }, 600)
    }
}
