package com.smartdeck.app.sys

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.IntentCompat
import com.smartdeck.app.App
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Actualizacion desde GitHub: consulta la ultima version publicada en github.com/Grohle/SmartDeck
 * (releases), descarga la APK y la entrega al instalador del sistema, que pide la confirmacion en
 * pantalla. Como se firma siempre con la misma clave, Android la aplica encima sin perder datos, y
 * el puente (que corre sobre una copia del APK instalado) queda tambien actualizado al reponerse.
 */
object Updater {
    private const val REPO = "Grohle/SmartDeck"
    private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val STATUS = "com.smartdeck.app.UPDATE_STATUS"

    /** Version instalada ahora mismo, p.ej. "0.1.0". */
    fun current(ctx: Context): String =
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }

    /** Busca, descarga e instala la ultima version publicada. El avance va en toasts. */
    fun update(ctx: Context) = App.io.execute {
        val app = ctx.applicationContext
        say(app, "Buscando actualizaciones…")
        val latest = latest() ?: return@execute say(app, "No se pudo consultar GitHub (¿sin conexión?)")
        val installed = current(app)
        if (compare(installed, latest.first) >= 0) return@execute say(app, "Ya tienes la última: $installed")
        say(app, "Descargando ${latest.first}…")
        val file = download(latest.second, File(app.cacheDir, "smartdeck-${latest.first}.apk"))
            ?: return@execute say(app, "No se pudo descargar la APK")
        if (!app.packageManager.canRequestPackageInstalls()) {
            // Una sola vez: permitir que SmartDeck instale APKs (fuentes desconocidas).
            say(app, "Permite instalar apps desconocidas a SmartDeck y vuelve a pulsar")
            try {
                app.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${app.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {
            }
            return@execute
        }
        install(app, file)
    }

    /** Ultima version publicada: (etiqueta sin la "v", URL de la APK). Null si no se pudo. */
    private fun latest(): Pair<String, String>? = try {
        val conn = URL(LATEST).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "SmartDeck")
        if (conn.responseCode != 200) return null
        val release = JSONObject(conn.inputStream.bufferedReader().readText())
        val tag = release.optString("tag_name").removePrefix("v")
        val assets = release.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length())
            .mapNotNull { assets.optJSONObject(it)?.optString("browser_download_url") }
            .firstOrNull { it.endsWith(".apk") }
            ?: return null
        tag to apk
    } catch (_: Exception) {
        null
    }

    /** Compara versiones al estilo "0.1.0" (-1 si [a] es menor). Ante duda, distinta. */
    private fun compare(a: String, b: String): Int = try {
        val pa = a.split('.').map { it.toInt() }
        val pb = b.split('.').map { it.toInt() }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        0
    } catch (_: Exception) {
        if (a == b) 0 else -1
    }

    private fun download(url: String, target: File): File? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "SmartDeck")
        if (conn.responseCode != 200) return null
        target.outputStream().use { out -> conn.inputStream.use { it.copyTo(out) } }
        if (target.length() < 1024) null else target
    } catch (_: Exception) {
        null
    } finally {
        // Si algo fallo a mitad, no se deja una APK a medias en el cache.
        if (target.exists() && target.length() < 1024) target.delete()
    }

    /** Entrega la APK al instalador del sistema; la confirmacion la pinta Android. */
    private fun install(ctx: Context, file: File) {
        try {
            val installer = ctx.packageManager.packageInstaller
            val session = installer.openSession(installer.createSession(SessionParams(SessionParams.MODE_FULL_INSTALL)))
            session.openWrite("smartdeck", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = PendingIntent.getBroadcast(
                ctx, 11,
                Intent(STATUS).setPackage(ctx.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(status.intentSender)
            session.close()
        } catch (t: Throwable) {
            say(ctx, "No se pudo iniciar la instalación: $t")
        }
    }

    private fun say(ctx: Context, text: String) {
        App.instance.mainExecutor.execute {
            Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
        }
    }
}

/** Resultado de la sesion de instalacion: confirma el dialogo del sistema e informa del final. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android pide que la app lance su dialogo de confirmacion.
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                try {
                    confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    confirm?.let { ctx.startActivity(it) }
                } catch (_: Exception) {
                }
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(ctx, "Actualización instalada", Toast.LENGTH_LONG).show()
            else -> Toast.makeText(
                ctx,
                "No se pudo instalar: " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
