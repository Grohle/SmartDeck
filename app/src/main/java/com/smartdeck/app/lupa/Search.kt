package com.smartdeck.app.lupa

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.smartdeck.app.App
import com.smartdeck.app.AppEntry
import com.smartdeck.app.Apps
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.deck.Layout
import com.smartdeck.app.fold
import com.smartdeck.app.svc.Actions
import com.smartdeck.app.sys.DesktopMode
import com.smartdeck.app.ui.MainActivity
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

enum class Kind(val header: String) {
    CALC("Calculadora"),
    APP("Aplicaciones"),
    ACTION("Acciones"),
    SETTING("Ajustes"),
    FILE("Archivos"),
    WEB("Web"),
}

/** Un resultado. [app] lleva el icono real; el resto usa un glifo segun [kind]. */
class Hit(
    val kind: Kind,
    val title: String,
    val subtitle: String?,
    val score: Int,
    val app: AppEntry? = null,
    val run: (Context) -> Unit,
)

enum class Engine(val label: String, val url: String) {
    GOOGLE("Google", "https://www.google.com/search?q="),
    DUCK("DuckDuckGo", "https://duckduckgo.com/?q="),
    BRAVE("Brave Search", "https://search.brave.com/search?q="),
}

object Search {
    var engine: Engine
        get() = try {
            Engine.valueOf(App.prefs.getString("engine", Engine.GOOGLE.name)!!)
        } catch (_: Exception) {
            Engine.GOOGLE
        }
        set(v) = App.prefs.edit().putString("engine", v.name).apply()

    /** Puntua [q] (ya normalizada) contra [text] (ya normalizado). 0 = no coincide. */
    private fun match(q: String, text: String): Int {
        if (text == q) return 100
        if (text.startsWith(q)) return 90
        if (text.split(' ', '-', '.', '_').any { it.startsWith(q) }) return 75
        if (text.contains(q)) return 55
        if (q.length >= 2) {
            // Iniciales: "ytm" encuentra "YouTube Music".
            val initials = text.split(' ', '-', '.', '_').filter { it.isNotEmpty() }.map { it[0] }.joinToString("")
            if (initials.length >= 2 && initials.startsWith(q)) return 45
        }
        return 0
    }

    private class Setting(val title: String, val words: String, val action: String)

    private val settings = listOf(
        Setting("Wi-Fi", "wifi red inalambrica internet", Settings.ACTION_WIFI_SETTINGS),
        Setting("Bluetooth", "bluetooth auriculares emparejar", Settings.ACTION_BLUETOOTH_SETTINGS),
        Setting("Pantalla", "pantalla brillo modo oscuro tasa refresco", Settings.ACTION_DISPLAY_SETTINGS),
        Setting("Sonido", "sonido volumen vibracion tono", Settings.ACTION_SOUND_SETTINGS),
        Setting("Batería", "bateria ahorro energia carga", Intent.ACTION_POWER_USAGE_SUMMARY),
        Setting("Almacenamiento", "almacenamiento espacio memoria interna", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        Setting("Aplicaciones", "aplicaciones apps instaladas desinstalar", Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        Setting("Notificaciones", "notificaciones avisos", Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS),
        Setting("Opciones de desarrollador", "desarrollador depuracion usb adb", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        Setting("Accesibilidad", "accesibilidad servicios", Settings.ACTION_ACCESSIBILITY_SETTINGS),
        Setting("Fecha y hora", "fecha hora zona horaria reloj", Settings.ACTION_DATE_SETTINGS),
        Setting("Idioma", "idioma region teclado lenguaje", Settings.ACTION_LOCALE_SETTINGS),
        Setting("Teclado", "teclado metodo entrada", Settings.ACTION_INPUT_METHOD_SETTINGS),
        Setting("Ubicación", "ubicacion gps localizacion", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        Setting("Seguridad", "seguridad bloqueo huella pin contrasena", Settings.ACTION_SECURITY_SETTINGS),
        Setting("Privacidad", "privacidad permisos", Settings.ACTION_PRIVACY_SETTINGS),
        Setting("VPN", "vpn red privada", Settings.ACTION_VPN_SETTINGS),
        Setting("Modo avión", "modo avion vuelo", Settings.ACTION_AIRPLANE_MODE_SETTINGS),
        Setting("NFC", "nfc pago contacto", Settings.ACTION_NFC_SETTINGS),
        Setting("Impresión", "imprimir impresora", Settings.ACTION_PRINT_SETTINGS),
        Setting("Apps predeterminadas", "predeterminadas navegador por defecto", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Setting("Información del dispositivo", "acerca informacion version sistema hyperos", Settings.ACTION_DEVICE_INFO_SETTINGS),
        Setting("Ajustes", "ajustes configuracion sistema", Settings.ACTION_SETTINGS),
    )

    private class Command(val title: String, val words: String, val subtitle: String, val run: (Context) -> Unit)

    private val commands = listOf(
        Command("Mosaico de ventanas", "mosaico ventanas ordenar tile dividir tres", "Reparte las ventanas abiertas") { Actions.tile(it) },
        Command("Mosaico: 3 columnas", "tres columnas tercios mosaico", "Tres tareas en paralelo") { Actions.tile(it, Layout.COLS3) },
        Command("Mosaico: 1 grande + 2 apiladas", "principal apiladas mosaico", "Una ventana principal y dos de apoyo") { Actions.tile(it, Layout.MAIN_STACK) },
        Command("Liberar RAM", "liberar ram memoria limpiar", "Cierra procesos en caché") { Actions.clean(it, false) },
        Command("Liberar RAM a fondo", "liberar ram memoria limpiar profunda fondo", "Detiene apps en segundo plano no protegidas") { Actions.clean(it, true) },
        Command("Modo escritorio", "modo escritorio ventanas dex workstation estacion trabajo", "Activar o desactivar") {
            DesktopMode.set(it, !DesktopMode.isOn(it))
        },
        Command("SmartDeck", "smartdeck deck espacios ajustes lupa", "Abrir el panel") {
            it.startActivity(Intent(it, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
    )

    private fun open(ctx: Context, intent: Intent) {
        try {
            // En una pantalla externa, lo que se abre desde la Lupa sale en esa pantalla.
            val d = LupaOverlay.displayId
            val opts = if (d != android.view.Display.DEFAULT_DISPLAY) {
                android.app.ActivityOptions.makeBasic().setLaunchDisplayId(d).toBundle()
            } else {
                null
            }
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts)
        } catch (_: Exception) {
            Toast.makeText(ctx, "No hay ninguna app que pueda abrirlo", Toast.LENGTH_SHORT).show()
        }
    }

    fun launch(ctx: Context, e: AppEntry) {
        Apps.bump(e)
        // En una pantalla con escritorio, como ventana del escritorio (igual que desde su barra).
        val d = LupaOverlay.displayId
        if (d != android.view.Display.DEFAULT_DISPLAY && com.smartdeck.app.dex.Dex.bar(d) != null) {
            com.smartdeck.app.dex.Dex.launch(ctx, e, d)
            return
        }
        open(ctx, Apps.launchIntent(e))
    }

    /** Apps sugeridas con la busqueda vacia: las que mas se abren desde Lupa y, despues, por orden alfabetico. */
    fun suggestions(ctx: Context, max: Int): List<AppEntry> =
        Apps.all.filter { it.pkg != ctx.packageName }
            .sortedByDescending { Apps.launches(it) }
            .distinctBy { it.pkg }
            .take(max)

    /** Resultados inmediatos (sin disco): calculo, apps, acciones, ajustes y web. */
    fun query(ctx: Context, raw: String): List<Hit> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()
        val q = fold(text)
        val hits = ArrayList<Hit>()

        Calc.eval(text)?.let { value ->
            val shown = Calc.format(value)
            hits.add(Hit(Kind.CALC, shown, "$text =  ·  toca para copiar", 200) { c ->
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("resultado", shown))
                Toast.makeText(c, "Copiado", Toast.LENGTH_SHORT).show()
            })
        }

        for (e in Apps.all) {
            val s = maxOf(match(q, e.norm), if (q.length >= 4 && e.pkg.contains(q)) 40 else 0)
            if (s > 0) hits.add(Hit(Kind.APP, e.label, null, s + minOf(Apps.launches(e), 9), e) { launch(it, e) })
        }
        for (c in commands) {
            val s = maxOf(match(q, fold(c.title)), if (c.words.split(' ').any { it.startsWith(q) }) 60 else 0)
            if (s > 0) hits.add(Hit(Kind.ACTION, c.title, c.subtitle, s, run = c.run))
        }
        for (st in settings) {
            val s = maxOf(match(q, fold(st.title)), if (st.words.split(' ').any { it.startsWith(q) }) 50 else 0)
            if (s > 0) hits.add(Hit(Kind.SETTING, st.title, "Ajustes del sistema", s) { open(it, Intent(st.action)) })
        }

        val looksLikeUrl = !text.contains(' ') && Regex("""^(https?://)?[\w-]+(\.[\w-]+)+(/\S*)?$""").matches(text)
        if (looksLikeUrl) {
            val url = if (text.startsWith("http")) text else "https://$text"
            hits.add(Hit(Kind.WEB, "Abrir $text", "Sitio web", 20) { open(it, Intent(Intent.ACTION_VIEW, Uri.parse(url))) })
        }
        val eng = engine
        hits.add(Hit(Kind.WEB, "Buscar «$text» en ${eng.label}", "Se abre en el navegador", 10) {
            open(it, Intent(Intent.ACTION_VIEW, Uri.parse(eng.url + Uri.encode(text))))
        })
        hits.add(Hit(Kind.WEB, "Buscar «$text» en la tienda de apps", null, 5) {
            open(it, Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(text))))
        })
        return hits
    }

    fun canSearchFiles(): Boolean = Bridge.isAlive

    /**
     * Archivos cuyo nombre contiene el texto. Se consulta el indice multimedia del sistema a
     * traves del puente (la app no tiene permiso de almacenamiento). Fuera del hilo principal.
     */
    fun files(ctx: Context, raw: String, max: Int = 6): List<Hit> {
        // Solo caracteres inocuos: el texto viaja dentro de un comando de shell.
        val text = raw.trim().filter { it.isLetterOrDigit() || it == ' ' || it == '.' || it == '-' || it == '_' }
        if (text.length < 2 || !Bridge.isAlive) return emptyList()
        val out = Bridge.exec(
            "content query --uri content://media/external/file --projection _id:_display_name:mime_type:relative_path " +
                "--where \"_display_name LIKE '%$text%' AND mime_type IS NOT NULL\" --sort \"date_modified DESC\" | head -n $max",
            6000,
        ) ?: return emptyList()
        val re = Regex("""_id=(\d+), _display_name=(.*?), mime_type=(.*?), relative_path=(.*)""")
        return out.lineSequence().mapNotNull { line ->
            val g = re.find(line)?.groupValues ?: return@mapNotNull null
            val id = g[1]
            val mime = g[3].ifBlank { "*/*" }
            Hit(Kind.FILE, g[2], g[4].trim().trimEnd('/').ifEmpty { "Almacenamiento" }, 15) {
                App.io.execute {
                    Bridge.exec(
                        "am start -a android.intent.action.VIEW -d content://media/external/file/$id -t '$mime' --grant-read-uri-permission"
                    )
                }
            }
        }.toList()
    }
}

/** Evaluador aritmetico: + - * / ^ %, parentesis y coma o punto decimal. */
object Calc {
    private val fmt = DecimalFormat("#,##0.########", DecimalFormatSymbols(Locale("es", "ES")))

    fun format(v: Double): String = fmt.format(v)

    fun eval(text: String): Double? {
        val s = text.replace(" ", "").replace('×', '*').replace('x', '*').replace('÷', '/').replace(',', '.')
        // Solo se considera una cuenta si hay un operador entre numeros.
        if (!Regex("""[\d.()+\-*/^%]+""").matches(s) || !Regex("""\d[)%]*[+\-*/^]""").containsMatchIn(s)) return null
        return try {
            val p = Parser(s)
            val v = p.expr()
            if (p.pos != s.length || v.isNaN() || v.isInfinite()) null else v
        } catch (_: Exception) {
            null
        }
    }

    private class Parser(val s: String) {
        var pos = 0

        fun expr(): Double {
            var v = term()
            while (pos < s.length) {
                when (s[pos]) {
                    '+' -> { pos++; v += term() }
                    '-' -> { pos++; v -= term() }
                    else -> return v
                }
            }
            return v
        }

        fun term(): Double {
            var v = power()
            while (pos < s.length) {
                when (s[pos]) {
                    '*' -> { pos++; v *= power() }
                    '/' -> { pos++; v /= power() }
                    else -> return v
                }
            }
            return v
        }

        fun power(): Double {
            val base = unary()
            if (pos < s.length && s[pos] == '^') {
                pos++
                return Math.pow(base, power())
            }
            return base
        }

        fun unary(): Double {
            if (pos < s.length && s[pos] == '-') { pos++; return -unary() }
            if (pos < s.length && s[pos] == '+') { pos++; return unary() }
            var v = atom()
            while (pos < s.length && s[pos] == '%') { pos++; v /= 100.0 }
            return v
        }

        fun atom(): Double {
            if (s[pos] == '(') {
                pos++
                val v = expr()
                if (s[pos] != ')') throw IllegalArgumentException()
                pos++
                return v
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            return s.substring(start, pos).toDouble()
        }
    }
}
