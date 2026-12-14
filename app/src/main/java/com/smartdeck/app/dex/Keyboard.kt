package com.smartdeck.app.dex

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import com.smartdeck.app.App
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Table

/**
 * Teclado en pantalla con el teclado fisico puesto (boton de la barra de tareas). Android lo
 * esconde mientras hay un teclado fisico; con el ajuste "mostrar teclado virtual" sale igual en
 * cuanto se pulsa un campo de texto. En un monitor sale en la tablet, que es la que es tactil.
 */
object Keyboard {
    private const val KEY = "show_ime_with_hard_keyboard"
    private val main = Handler(Looper.getMainLooper())

    /** Activado ahora mismo. Observable desde Compose. */
    val on = mutableStateOf(false)

    fun refresh(ctx: Context) {
        App.io.execute {
            val v = Sys.get(ctx, Table.SECURE, KEY) == "1"
            main.post { on.value = v }
        }
    }

    /** Lo activa o desactiva; [here] es el contexto de la pantalla donde se pulso, para el aviso. */
    fun toggle(app: Context, here: Context) {
        val next = !on.value
        App.io.execute {
            val ok = Sys.put(app, Table.SECURE, KEY, if (next) "1" else "0")
            main.post {
                if (ok) on.value = next
                val text = when {
                    !ok -> "No se pudo cambiar el teclado en pantalla (¿está el puente en marcha?)"
                    next -> "Teclado en pantalla activado: sale en la tablet al pulsar un campo de texto"
                    else -> "Teclado en pantalla desactivado"
                }
                try {
                    Toast.makeText(here, text, Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                }
            }
        }
    }
}
