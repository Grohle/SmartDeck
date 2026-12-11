package com.smartdeck.app.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Arranca el puente sin PC. El puente necesita los privilegios del shell de adb, y lo unico que
 * puede dar ese shell es el servicio de depuracion de la tablet; asi que la app se conecta a el
 * por la red local de la propia tablet (127.0.0.1), como haria un PC, y lanza el puente.
 *
 * Como el sistema mata el puente cada vez que reinicia ese servicio (al cambiar lo que hay en el
 * USB-C, por ejemplo), la app lo repone sola en cuanto nota que falta.
 *
 * La primera vez Android pregunta "¿Permitir depuracion?" para la clave de SmartDeck: hay que
 * aceptar marcando "Permitir siempre". Esa pregunta solo sale por la via clasica (puerto 5555,
 * que se abre desde el PC con iniciar_puente); una vez aceptada, vale tambien la "Depuracion
 * inalambrica" de Android, que la app activa sola cuando hay Wi-Fi.
 */
object AutoBridge {
    private const val TAG = "SmartDeck"
    private const val CLASSIC_PORT = 5555
    private const val WIFI_ADB = "adb_wifi_enabled"
    private const val TLS_SERVICE = "_adb-tls-connect._tcp"
    private val retryDelays = longArrayOf(4_000, 10_000, 25_000, 60_000, 120_000)

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "smartdeck-autopuente").apply { isDaemon = true } }
    private val busy = AtomicBoolean(false)
    private var attempt = 0

    /** Este intento lo pidio el usuario a mano: puede mostrar el aviso del sistema y buscar a fondo. */
    @Volatile
    private var manual = false

    /** Arrancar aunque ya haya un puente: tras actualizar la app, el que queda es de la version anterior. */
    @Volatile
    private var forced = false
    private var lastAuto = 0L
    private const val PROMPT_WAIT_MS = 10 * 60_000

    private val prefs get() = app.getSharedPreferences("deck", Context.MODE_PRIVATE)
    private var retry: Runnable? = null

    /** Texto de estado para la interfaz. */
    var status by mutableStateOf("")
        private set

    /** Android esta mostrando su aviso de permitir la depuracion y espera al usuario. */
    var waitingUser by mutableStateOf(false)
        private set

    var enabled: Boolean
        get() = app.getSharedPreferences("deck", Context.MODE_PRIVATE).getBoolean("autoBridge", true)
        set(v) {
            app.getSharedPreferences("deck", Context.MODE_PRIVATE).edit().putBoolean("autoBridge", v).apply()
            if (v) ensure("activado") else cancelRetry()
        }

    /** Mantener abierto el puerto local de depuracion (5555) para reponer el puente sin Wi-Fi. */
    var keepLocalPort: Boolean
        get() = app.getSharedPreferences("deck", Context.MODE_PRIVATE).getBoolean("autoBridgeLocalPort", true)
        set(v) = app.getSharedPreferences("deck", Context.MODE_PRIVATE).edit().putBoolean("autoBridgeLocalPort", v).apply()

    /**
     * Pide al servicio de depuracion que escuche tambien en el puerto clasico y se conecta por
     * el. El servicio se reinicia para hacerlo, asi que [current] deja de valer (se cierra).
     * Devuelve la conexion nueva, o null si no se pudo.
     */
    private fun classic(current: AdbClient, id: Identity, cert: java.security.cert.X509Certificate): AdbClient? {
        try {
            current.service("tcpip:$CLASSIC_PORT", 4000)
        } catch (_: Exception) {
            // El servicio corta la conexion al reiniciarse: es lo esperado.
        }
        current.close()
        for (i in 0 until 40) {
            Thread.sleep(250)
            if (!portOpen(CLASSIC_PORT)) continue
            return try {
                AdbClient.connect("127.0.0.1", CLASSIC_PORT, id.key, id.pub, cert, "SmartDeck@tablet", 3000, 8000, null)
            } catch (e: Exception) {
                Log.w(TAG, "autopuente: el puerto clasico no acepto la conexion", e)
                null
            }
        }
        return null
    }

    /** Vuelve a entrar por la depuracion inalambrica (tras un intento fallido de abrir la via clasica). */
    private fun reconnect(id: Identity, cert: java.security.cert.X509Certificate): AdbClient? {
        Thread.sleep(1500)
        val port = wirelessPort() ?: return null
        return try {
            AdbClient.connect("127.0.0.1", port, id.key, id.pub, cert, "SmartDeck@tablet", 3000, 5000, null)
        } catch (_: Exception) {
            null
        }
    }

    fun init(context: Context) {
        app = context.applicationContext
        Bridge.onDeath = { main.postDelayed({ ensure("el puente se cerro") }, 1200) }
        Bridge.onMissing = {
            // Algo necesita el puente y no esta. Como mucho un intento por minuto por esta via.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastAuto > 60_000) {
                lastAuto = now
                main.post { ensure("hace falta") }
            }
        }
        main.postDelayed({ ensure("inicio de la app") }, 1500)
    }

    /** Arranca el puente si no esta. No bloquea; se puede llamar las veces que haga falta. */
    fun ensure(reason: String, userAction: Boolean = false, force: Boolean = false) {
        if (!::app.isInitialized) return
        forced = force
        if (Bridge.isAlive && !force) {
            status = "Puente en marcha"
            return
        }
        if (!enabled && !userAction) return
        if (userAction) attempt = 0
        cancelRetry()
        if (!busy.compareAndSet(false, true)) return
        manual = userAction
        worker.execute {
            try {
                Log.i(TAG, "autopuente: intento ${attempt + 1} ($reason)")
                val error = start()
                if (error == null) {
                    attempt = 0
                    say("Puente en marcha")
                } else {
                    Log.w(TAG, "autopuente: $error")
                    say(error)
                    scheduleRetry()
                }
            } catch (e: Throwable) {
                Log.w(TAG, "autopuente: fallo", e)
                say("No se pudo arrancar el puente: ${e.message ?: e.javaClass.simpleName}")
                scheduleRetry()
            } finally {
                waitingUser = false
                busy.set(false)
            }
        }
    }

    /**
     * Con el puente ya en marcha (lo arranco un PC), aprovecha que el puerto clasico esta abierto
     * para que Android pregunte ya por la clave de SmartDeck. Asi, la proxima vez que el puente
     * caiga, la app podra reponerlo sola.
     */
    fun authorizeIfNeeded() {
        if (!::app.isInitialized) return
        if (prefs.getBoolean("adbKeyAuthorized", false) || prefs.getBoolean("adbPrompted", false)) return
        worker.execute {
            if (!portOpen(CLASSIC_PORT)) return@execute
            try {
                val id = identity()
                AdbClient.connect("127.0.0.1", CLASSIC_PORT, id.key, id.pub, null, "SmartDeck@tablet", 3000, PROMPT_WAIT_MS) {
                    prefs.edit().putBoolean("adbPrompted", true).apply()
                    waitingUser = true
                    say("Acepta en la tablet el aviso «¿Permitir depuración?» marcando «Permitir siempre»")
                }.close()
                prefs.edit().putBoolean("adbKeyAuthorized", true).apply()
                say("Puente en marcha")
            } catch (e: Exception) {
                Log.w(TAG, "autopuente: la clave no quedo autorizada", e)
            } finally {
                waitingUser = false
            }
        }
    }

    private fun say(text: String) {
        main.post { status = text }
    }

    private fun cancelRetry() {
        retry?.let { main.removeCallbacks(it) }
        retry = null
    }

    private fun scheduleRetry() {
        if (attempt >= retryDelays.size || !enabled) return
        val r = Runnable { ensure("reintento") }
        retry = r
        main.postDelayed(r, retryDelays[attempt++])
    }

    // ------------------------------------------------------------------ clave

    private class Identity(val key: PrivateKey, val pub: RSAPublicKey)

    /** Clave RSA propia de SmartDeck, guardada en su carpeta privada. Se crea la primera vez. */
    private fun identity(): Identity {
        val file = File(app.filesDir, "adb_key.pk8")
        val factory = KeyFactory.getInstance("RSA")
        if (!file.exists()) {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            file.writeBytes(pair.private.encoded)
        }
        val key = factory.generatePrivate(PKCS8EncodedKeySpec(file.readBytes())) as RSAPrivateCrtKey
        val pub = factory.generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent)) as RSAPublicKey
        return Identity(key, pub)
    }

    // ------------------------------------------------------------------ arranque

    /** Devuelve null si el puente quedo en marcha, o el motivo por el que no. */
    private fun start(): String? {
        val replace = forced
        forced = false
        if (Bridge.isAlive && !replace) return null
        say("Arrancando el puente…")

        // 0) Con root no hace falta el servicio de depuracion. Si su falla, se sigue por adb.
        var rootWhy = ""
        if (Root.enabled(app)) {
            rootWhy = startWithRoot(replace) ?: return null
            Log.w(TAG, "autopuente: root: $rootWhy")
        }

        val id = identity()
        val cert = AdbClient.selfSigned(id.key, id.pub, "SmartDeck")
        var client: AdbClient? = null
        var why = ""

        // 1) Via clasica: solo existe si se abrio desde un PC ("adb tcpip") o la abrio la app, y dura hasta reiniciar.
        if (portOpen(CLASSIC_PORT)) {
            // El aviso "¿Permitir depuracion?" se muestra una sola vez por iniciativa de la app; si
            // no se acepta, solo vuelve a salir cuando el usuario pulsa "Arrancar el puente ahora".
            // (Repetirlo en cada reintento apilaba decenas de avisos.)
            val mayPrompt = manual || !prefs.getBoolean("adbPrompted", false)
            try {
                client = AdbClient.connect(
                    "127.0.0.1", CLASSIC_PORT, id.key, id.pub, cert, "SmartDeck@tablet", 3000, PROMPT_WAIT_MS,
                    if (!mayPrompt) null else AdbClient.Prompt {
                        prefs.edit().putBoolean("adbPrompted", true).apply()
                        waitingUser = true
                        say("Acepta en la tablet el aviso «¿Permitir depuración?» marcando «Permitir siempre»")
                    },
                )
            } catch (e: AdbClient.UnknownKeyException) {
                why = "(la clave de SmartDeck aún no está autorizada)"
            } catch (e: Exception) {
                why = "(puerto local: ${e.message})"
            }
            waitingUser = false
        }

        // 2) Depuracion inalambrica de Android: la app la enciende sola, pero necesita Wi-Fi.
        if (client == null) {
            val port = wirelessPort()
            if (port == null) {
                if (rootWhy.isNotEmpty()) return rootWhy
                return "Sin acceso al servicio de depuración. Conecta la tablet a una Wi‑Fi (o al PC y ejecuta iniciar_puente) $why".trim()
            }
            val wireless = try {
                AdbClient.connect("127.0.0.1", port, id.key, id.pub, cert, "SmartDeck@tablet", 3000, 5000, null)
            } catch (e: Exception) {
                return if (portOpen(CLASSIC_PORT)) {
                    "Falta autorizar a SmartDeck: pulsa «Arrancar el puente ahora» y acepta el aviso «¿Permitir depuración?» marcando «Permitir siempre»"
                } else {
                    "Falta autorizar a SmartDeck. Conecta una vez la tablet al PC y ejecuta iniciar_puente; después acepta el aviso marcando «Permitir siempre»"
                }
            }
            // Ya dentro, se abre tambien la via clasica en la propia tablet. La inalambrica se
            // apaga en cuanto se pierde la Wi-Fi; la clasica sigue hasta reiniciar, y con ella la
            // app puede reponer el puente aunque despues no haya red.
            client = if (keepLocalPort) classic(wireless, id, cert) ?: reconnect(id, cert) else wireless
        }

        val connected = client ?: return "No se pudo conectar con el servicio de depuración"
        prefs.edit().putBoolean("adbKeyAuthorized", true).apply()
        connected.use { c ->
            val script = app.assets.open("puente.sh").use { it.readBytes() }
            val b64 = Base64.encodeToString(script, Base64.NO_WRAP)
            val out = c.shell(
                "echo $b64 | base64 -d > /data/local/tmp/smartdeck-puente.sh && sh /data/local/tmp/smartdeck-puente.sh", 25_000
            )
            Log.i(TAG, "autopuente: ${out.trim()}")
            // El puente se presenta a la app por su cuenta; se le da un momento.
            if (replace) Thread.sleep(1200)
            for (i in 0 until 30) {
                if (Bridge.isAlive) return null
                Thread.sleep(100)
            }
            return "El puente no respondió: ${out.trim().takeLast(160)}"
        }
    }

    /**
     * Arranca el puente con su: el mismo guion que por adb, ejecutado como root (ver Root).
     * Devuelve null si quedo en marcha, o el motivo por el que no.
     */
    private fun startWithRoot(replace: Boolean): String? {
        val script = File(app.filesDir, "puente.sh")
        app.assets.open("puente.sh").use { input -> script.outputStream().use { input.copyTo(it) } }
        val out = Root.run("sh ${script.path}", 30_000)
            ?: return "Root no disponible o denegado; se usa la depuración"
        Log.i(TAG, "autopuente (root): ${out.trim()}")
        if (replace) Thread.sleep(1200)
        for (i in 0 until 30) {
            if (Bridge.isAlive) return null
            Thread.sleep(100)
        }
        return "El puente no respondió (root): ${out.trim().takeLast(160)}"
    }

    private fun portOpen(port: Int, timeoutMs: Int = 400): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), timeoutMs) }
        true
    } catch (_: Exception) {
        false
    }

    /** Enciende la depuracion inalambrica si hace falta y devuelve su puerto, o null. */
    private fun wirelessPort(): Int? {
        val resolver = app.contentResolver
        val was = Settings.Global.getInt(resolver, WIFI_ADB, 0)
        if (was != 1) {
            try {
                Settings.Global.putInt(resolver, WIFI_ADB, 1)
            } catch (e: Exception) {
                Log.w(TAG, "autopuente: no se pudo activar la depuracion inalambrica", e)
                return null
            }
            Thread.sleep(1500)
            // Sin Wi-Fi, o en una red no autorizada, Android lo vuelve a apagar.
            if (Settings.Global.getInt(resolver, WIFI_ADB, 0) != 1) return null
        }
        // El barrido de puertos es caro: solo cuando lo pide el usuario.
        return discover(4500) ?: if (manual) scan() else null
    }

    /** Busca el puerto anunciado por el servicio en la red local (mDNS). */
    private fun discover(timeoutMs: Long): Int? {
        val nsd = app.getSystemService(NsdManager::class.java) ?: return null
        val found = CountDownLatch(1)
        var port: Int? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) = found.countDown()
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) {}
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        // Puede haber otros aparatos con depuracion inalambrica en la red: solo vale el propio.
                        if (portOpen(i.port)) {
                            port = i.port
                            found.countDown()
                        }
                    }
                })
            }
        }
        return try {
            nsd.discoverServices(TLS_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
            found.await(timeoutMs, TimeUnit.MILLISECONDS)
            port
        } catch (e: Exception) {
            null
        } finally {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
    }

    /** Ultimo recurso: probar los puertos locales donde el sistema suele abrir ese servicio. */
    private fun scan(): Int? {
        val deadline = System.currentTimeMillis() + 8000
        for (port in 30000..49999) {
            if (System.currentTimeMillis() > deadline) break
            if (port == CLASSIC_PORT) continue
            if (portOpen(port, 60) && looksLikeAdb(port)) return port
        }
        return null
    }

    private fun looksLikeAdb(port: Int): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 300)
            s.soTimeout = 500
            val hello = java.nio.ByteBuffer.allocate(24 + 7).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val data = "host::\u0000".toByteArray()
            hello.putInt(0x4e584e43).putInt(0x01000000).putInt(256 * 1024).putInt(data.size)
                .putInt(data.sumOf { it.toInt() and 0xff }).putInt(0x4e584e43.inv()).put(data)
            s.getOutputStream().write(hello.array())
            val head = ByteArray(4)
            s.getInputStream().read(head) == 4 && String(head) == "STLS"
        }
    } catch (_: Exception) {
        false
    }
}

/** Al encender la tablet: basta con que el proceso de la app arranque para que reponga el puente. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("SmartDeck", "arranque del sistema: ${intent.action}")
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // El puente que siga vivo ejecuta el codigo de la version anterior: se sustituye.
            Handler(Looper.getMainLooper()).postDelayed({ AutoBridge.ensure("app actualizada", force = true) }, 2500)
        }
    }
}
