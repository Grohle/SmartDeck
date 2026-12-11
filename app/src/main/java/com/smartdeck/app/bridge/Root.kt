package com.smartdeck.app.bridge

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Modo root. Con su (Magisk, KernelSU, APatch) el puente arranca sin el servicio de depuracion:
 * no hace falta la depuracion USB ni la inalambrica, ni Wi-Fi, ni PC, ni aceptar el aviso
 * "¿Permitir depuracion?". Y como no cuelga de ese servicio, no se cae cuando Android lo reinicia
 * (al cambiar lo que hay enchufado al USB-C, por ejemplo).
 *
 * El puente sigue existiendo: es el proceso privilegiado que hace el trabajo (ventanas, teclas,
 * gestos, memoria). Lo que cambia es quien lo arranca y que ya no depende de adb.
 */
object Root {
    private val SU_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su",
        "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "/system_ext/bin/su", "/vendor/bin/su",
    )

    /** Hay un binario su a la vista (no garantiza que conceda permiso a SmartDeck). */
    val available: Boolean
        get() = SU_PATHS.any { File(it).exists() } ||
            (System.getenv("PATH") ?: "").split(':').any { it.isNotEmpty() && File(it, "su").exists() }

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("deck", Context.MODE_PRIVATE).getBoolean("rootMode", false)

    fun setEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences("deck", Context.MODE_PRIVATE).edit().putBoolean("rootMode", on).apply()

    /**
     * Pide root (el gestor de root muestra su aviso la primera vez) y comprueba que es uid 0.
     * Bloquea hasta [timeoutMs]: no llamar en el hilo principal.
     */
    fun granted(timeoutMs: Long = 20_000): Boolean = run("id -u", timeoutMs)?.trim() == "0"

    /** Ejecuta [command] como root. Devuelve la salida, o null si no hubo root o no termino a tiempo. */
    fun run(command: String, timeoutMs: Long = 25_000): String? {
        if (!available) return null
        return try {
            val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { out.appendLine(it) }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly()
                return null
            }
            reader.join(500)
            if (p.exitValue() != 0 && out.isEmpty()) null else out.toString()
        } catch (_: Exception) {
            null
        }
    }
}
