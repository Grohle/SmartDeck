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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import com.smartdeck.app.App
import com.smartdeck.app.R
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Actualizacion desde GitHub: consulta la ultima version publicada en github.com/Grohle/SmartDeck
 * (releases), descarga la APK y la entrega al instalador del sistema, que pide la confirmacion en
 * pantalla. Como se firma siempre con la misma clave, Android la aplica encima sin perder datos, y
 * el puente (que corre sobre una copia del APK instalado) queda tambien actualizado al reponerse.
 *
 * El estado es observable desde Compose ([state]): se comprueba al abrir la app, la descarga lleva
 * su progreso y la APK descargada solo se borra cuando consta que la version nueva esta instalada
 * (si se cancela la confirmacion, se guarda para reintentar sin volver a descargar).
 */
object Updater {
    private const val REPO = "Grohle/SmartDeck"
    private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val STATUS = "com.smartdeck.app.UPDATE_STATUS"
    private const val PREF_FILE = "updFile"
    private const val PREF_VERSION = "updVersion"

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val version: String) : State
        data class Available(val version: String, val url: String) : State
        /** [progress] de 0 a 1, o null si el servidor no dice el tamano. */
        data class Downloading(val version: String, val progress: Float?) : State
        data class NeedsPermission(val version: String, val url: String) : State
        data class Ready(val version: String, val file: File) : State
        data class Installing(val version: String) : State
        data class Failed(val message: String, val retry: State?) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    /** Ultima version publicada que se conoce (para mostrarla aunque haya un error despues). */
    var latestVersion by mutableStateOf<String?>(null)
        private set

    private val busy = AtomicBoolean(false)
    private var lastAutoCheck = 0L
    private const val AUTO_CHECK_EVERY_MS = 15 * 60_000L

    /** Version instalada ahora mismo, p.ej. "0.1.0". */
    fun current(ctx: Context): String =
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** Abre el ajuste de Android para permitir que SmartDeck instale APKs. */
    fun openInstallPermission(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Cada vez que se entra en la app: borra la APK si ya consta instalada y busca version nueva
     * (como mucho cada 15 minutos). Si se volvia del ajuste de instalar apps desconocidas con el
     * permiso ya concedido, la actualizacion que lo esperaba sigue sola.
     */
    fun onAppEntered(ctx: Context) {
        val app = ctx.applicationContext
        val s = state
        if (s is State.NeedsPermission) {
            if (canInstall(app)) download(app, s.version, s.url)
            return
        }
        // No se interrumpe una descarga o instalacion en curso.
        if (s is State.Downloading || s is State.Installing) return
        App.io.execute { cleanup(app) }
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastAutoCheck != 0L && now - lastAutoCheck < AUTO_CHECK_EVERY_MS) return
        lastAutoCheck = now
        check(app)
    }

    /** Busca la ultima version publicada. No bloquea. */
    fun check(ctx: Context) {
        val app = ctx.applicationContext
        if (!busy.compareAndSet(false, true)) return
        set(State.Checking)
        App.io.execute {
            try {
                val latest = latest()
                if (latest == null) {
                    set(State.Failed(app.getString(R.string.upd_github_fail), null))
                    return@execute
                }
                latestVersion = latest.first
                val installed = current(app)
                set(
                    when {
                        !newer(latest.first, installed) -> State.UpToDate(installed)
                        else -> readyFile(app, latest.first)?.let { State.Ready(latest.first, it) }
                            ?: State.Available(latest.first, latest.second)
                    },
                )
            } finally {
                busy.set(false)
            }
        }
    }

    /**
     * Actualiza a la version disponible: comprueba primero el permiso de instalar apps
     * desconocidas, descarga con progreso y lanza la instalacion.
     */
    fun update(ctx: Context) {
        val app = ctx.applicationContext
        when (val s = state) {
            is State.Available -> download(app, s.version, s.url)
            is State.NeedsPermission -> download(app, s.version, s.url)
            is State.Ready -> install(app, s.version, s.file)
            is State.Failed -> s.retry?.let { state = it; update(app) } ?: check(app)
            else -> check(app)
        }
    }

    private fun download(app: Context, version: String, url: String) {
        if (!canInstall(app)) {
            // Sin este permiso Android rechaza la instalacion: se pide antes de descargar nada.
            set(State.NeedsPermission(version, url))
            openInstallPermission(app)
            return
        }
        readyFile(app, version)?.let { return install(app, version, it) }
        if (!busy.compareAndSet(false, true)) return
        set(State.Downloading(version, 0f))
        App.io.execute {
            try {
                val target = File(app.cacheDir, "smartdeck-$version.apk")
                val file = fetch(url, target) { p -> set(State.Downloading(version, p)) }
                if (file == null || !isApkOf(app, file, version)) {
                    file?.delete()
                    set(State.Failed(app.getString(R.string.upd_download_fail), State.Available(version, url)))
                    return@execute
                }
                // Se recuerda cual es, para borrarla solo cuando conste instalada.
                App.prefs.edit().putString(PREF_FILE, file.path).putString(PREF_VERSION, version).apply()
                set(State.Ready(version, file))
                install(app, version, file)
            } finally {
                busy.set(false)
            }
        }
    }

    /** La APK ya descargada de [version], si esta completa; asi no se descarga dos veces. */
    private fun readyFile(app: Context, version: String): File? {
        val path = App.prefs.getString(PREF_FILE, null) ?: return null
        if (App.prefs.getString(PREF_VERSION, null) != version) return null
        val f = File(path)
        return if (f.exists() && isApkOf(app, f, version)) f else null
    }

    private fun isApkOf(app: Context, file: File, version: String): Boolean = try {
        val info = app.packageManager.getPackageArchiveInfo(file.path, 0)
        info != null && info.packageName == app.packageName && info.versionName == version
    } catch (_: Exception) {
        false
    }

    /**
     * Borra la APK descargada en cuanto la version instalada es ya la suya (o posterior): solo
     * entonces consta que la instalacion se confirmo. Tambien las de versiones viejas.
     */
    fun cleanup(ctx: Context) {
        val app = ctx.applicationContext
        val version = App.prefs.getString(PREF_VERSION, null)
        val installed = current(app)
        if (version != null && !newer(version, installed)) {
            App.prefs.getString(PREF_FILE, null)?.let { File(it).delete() }
            App.prefs.edit().remove(PREF_FILE).remove(PREF_VERSION).apply()
        }
        val keep = App.prefs.getString(PREF_FILE, null)
        app.cacheDir.listFiles { f -> f.name.startsWith("smartdeck-") && f.name.endsWith(".apk") }
            ?.filter { it.path != keep }
            ?.forEach { it.delete() }
    }

    /** "a" es posterior a "b" comparando numero a numero (0.1.10 > 0.1.9). */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").split('.', '-', '_').map { it.toIntOrNull() ?: -1 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /**
     * Ultima version publicada: (etiqueta sin la "v", URL de la APK). Null si no se pudo. Primero
     * la API de GitHub; si falla (sin conexion o, mas a menudo, por su limite de 60 consultas por
     * hora y direccion IP sin cuenta), la pagina normal de releases, que no tiene ese limite.
     */
    private fun latest(): Pair<String, String>? = latestFromApi() ?: latestFromPage()

    private fun latestFromApi(): Pair<String, String>? = try {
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

    /**
     * github.com/.../releases/latest redirige a .../releases/tag/vX.Y.Z; la APK de cada release
     * se publica siempre como SmartDeck.apk, asi que su direccion sale de la etiqueta.
     */
    private fun latestFromPage(): Pair<String, String>? = try {
        val conn = URL("https://github.com/$REPO/releases/latest").openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.requestMethod = "HEAD"
        conn.setRequestProperty("User-Agent", "SmartDeck")
        val location = conn.getHeaderField("Location")
        conn.disconnect()
        val tag = location?.substringAfter("/releases/tag/", "")?.takeIf { it.isNotBlank() }
        tag?.let { it.removePrefix("v") to "https://github.com/$REPO/releases/download/$it/SmartDeck.apk" }
    } catch (_: Exception) {
        null
    }

    /** Descarga a [target] avisando del progreso (como mucho una vez por punto porcentual). */
    private fun fetch(url: String, target: File, progress: (Float?) -> Unit): File? {
        val partial = File(target.path + ".part")
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "SmartDeck")
            if (conn.responseCode != 200) return null
            val total = conn.contentLengthLong.takeIf { it > 0 }
            var done = 0L
            var lastPct = -1
            partial.outputStream().use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total != null) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                progress(done.toFloat() / total)
                            }
                        } else if (lastPct < 0) {
                            lastPct = 0
                            progress(null)
                        }
                    }
                }
            }
            if (partial.length() < 1024 || (total != null && partial.length() != total)) return null
            target.delete()
            if (!partial.renameTo(target)) return null
            target
        } catch (_: Exception) {
            null
        } finally {
            // Si algo fallo a mitad, no se deja una APK a medias en el cache.
            partial.delete()
        }
    }

    /** Entrega la APK al instalador del sistema; la confirmacion la pinta Android. */
    private fun install(ctx: Context, version: String, file: File) {
        if (!canInstall(ctx)) {
            set(State.Ready(version, file))
            openInstallPermission(ctx)
            return
        }
        set(State.Installing(version))
        App.io.execute {
            try {
                val installer = ctx.packageManager.packageInstaller
                val session = installer.openSession(installer.createSession(SessionParams(SessionParams.MODE_FULL_INSTALL)))
                session.openWrite("smartdeck", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = PendingIntent.getBroadcast(
                    ctx, 11,
                    Intent(STATUS).setPackage(ctx.packageName).putExtra("version", version),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(status.intentSender)
                session.close()
            } catch (t: Throwable) {
                set(State.Failed(ctx.getString(R.string.upd_install_fail, t.message ?: t.toString()), State.Ready(version, file)))
            }
        }
    }

    /** Resultado de la instalacion (ver UpdateReceiver). */
    internal fun onInstallResult(ctx: Context, status: Int, message: String?) {
        val s = state
        val version = (s as? State.Installing)?.version ?: App.prefs.getString(PREF_VERSION, null) ?: return
        val file = App.prefs.getString(PREF_FILE, null)?.let { File(it) }
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                // Confirmada: ahora si se borra la APK.
                cleanup(ctx)
                file?.delete()
                App.prefs.edit().remove(PREF_FILE).remove(PREF_VERSION).apply()
                set(State.UpToDate(version))
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                say(ctx, ctx.getString(R.string.upd_cancelled))
                set(if (file != null && file.exists()) State.Ready(version, file) else State.Idle)
            }
            else -> set(
                State.Failed(
                    ctx.getString(R.string.upd_install_error, message ?: status.toString()),
                    if (file != null && file.exists()) State.Ready(version, file) else null,
                ),
            )
        }
    }

    private fun set(s: State) {
        App.instance.mainExecutor.execute { state = s }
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
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Android pide que la app lance su dialogo de confirmacion.
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            try {
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                confirm?.let { ctx.startActivity(it) }
            } catch (_: Exception) {
            }
            return
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(ctx, ctx.getString(R.string.upd_installed), Toast.LENGTH_LONG).show()
        }
        Updater.onInstallResult(ctx, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
