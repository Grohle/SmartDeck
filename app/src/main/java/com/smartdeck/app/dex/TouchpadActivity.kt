package com.smartdeck.app.dex

import android.app.Activity
import android.os.Bundle

/**
 * Entrada sin interfaz al panel tactil: la abre el aviso de "pantalla externa conectada", un
 * atajo o cualquier lanzador externo. No pinta nada, solo dispara la capa flotante (Touchpad.show),
 * igual que la Lupa hace con la suya.
 */
class TouchpadActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Touchpad.show(this)
        finish()
    }
}
