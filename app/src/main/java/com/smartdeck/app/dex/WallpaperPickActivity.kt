package com.smartdeck.app.dex

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Elegir una imagen propia como fondo del escritorio, desde el propio monitor: abre el selector
 * de fotos de Android en esa pantalla y, al elegir, la guarda como fondo. No muestra nada propio.
 */
class WallpaperPickActivity : ComponentActivity() {
    private val pick = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !Wallpapers.import(this, uri)) {
            Toast.makeText(this, "No se pudo leer la imagen", Toast.LENGTH_LONG).show()
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }

    companion object {
        fun open(ctx: Context, displayId: Int) {
            try {
                ctx.startActivity(
                    Intent(ctx, WallpaperPickActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
                )
            } catch (_: Exception) {
            }
        }
    }
}
