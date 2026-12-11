package com.smartdeck.app.ram

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.smartdeck.app.App
import com.smartdeck.app.Apps
import com.smartdeck.app.bridge.Bridge
import com.smartdeck.app.sys.Sys
import com.smartdeck.app.sys.Table
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Mem(val totalKb: Long, val availKb: Long, val swapTotalKb: Long, val swapFreeKb: Long) {
    val usedKb get() = totalKb - availKb
    val swapUsedKb get() = swapTotalKb - swapFreeKb
}

/** Memoria de una app (suma de sus procesos). [adj] es la prioridad mas alta: menor = mas importante. */
class Proc(val pkg: String, val label: String, val rssKb: Long, val procs: Int, val adj: Int, val user: Boolean)

class CleanResult(val freedKb: Long, val closed: Int, val bridge: Boolean)

object Ram {
    /** A partir de esta prioridad HyperOS considera la app en segundo plano y prescindible. */
    private const val BACKGROUND_ADJ = 700

    fun mem(): Mem {
        val m = HashMap<String, Long>()
        try {
            File("/proc/meminfo").forEachLine { line ->
                val i = line.indexOf(':')
                if (i > 0) m[line.substring(0, i)] = line.substring(i + 1).trim().substringBefore(' ').toLongOrNull() ?: 0
            }
        } catch (_: Exception) {
        }
        return Mem(m["MemTotal"] ?: 0, m["MemAvailable"] ?: 0, m["SwapTotal"] ?: 0, m["SwapFree"] ?: 0)
    }

    var protectedApps: Set<String>
        get() = App.prefs.getStringSet("protected", emptySet()) ?: emptySet()
        private set(v) = App.prefs.edit().putStringSet("protected", v).apply()

    private fun isUserApp(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM == 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Apps en memoria ordenadas por consumo. Null si no hay puente (Android no deja verlo a una app normal). */
    fun top(ctx: Context): List<Proc>? {
        val out = Bridge.exec(
            "ps -A -o PID,RSS,NAME; echo @@; for d in /proc/[0-9]*; do read a 2>/dev/null < \$d/oom_score_adj && echo \"\${d#/proc/} \$a\"; done"
        ) ?: return null
        val parts = out.split("@@")
        if (parts.size < 2) return emptyList()
        val adj = HashMap<Int, Int>()
        for (line in parts[1].lineSequence()) {
            val f = line.trim().split(' ')
            if (f.size == 2) adj[f[0].toIntOrNull() ?: continue] = f[1].toIntOrNull() ?: continue
        }
        class Acc(var rss: Long = 0, var n: Int = 0, var adj: Int = 1001)
        val acc = HashMap<String, Acc>()
        for (line in parts[0].lineSequence()) {
            val f = line.trim().split(Regex("\\s+"), 3)
            if (f.size < 3) continue
            val pid = f[0].toIntOrNull() ?: continue
            val rss = f[1].toLongOrNull() ?: continue
            val name = f[2]
            // Solo procesos de apps (nombre de paquete); los nativos no se pueden gestionar.
            if (!name.contains('.') || name.startsWith("/") || name.startsWith("[")) continue
            val pkg = name.substringBefore(':')
            val a = acc.getOrPut(pkg) { Acc() }
            a.rss += rss
            a.n++
            a.adj = minOf(a.adj, adj[pid] ?: 1001)
        }
        val pm = ctx.packageManager
        return acc.mapNotNull { (pkg, a) ->
            val info = try {
                pm.getApplicationInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            val label = Apps.byPackage(pkg)?.label ?: pm.getApplicationLabel(info).toString()
            Proc(pkg, label, a.rss, a.n, a.adj, info.flags and ApplicationInfo.FLAG_SYSTEM == 0)
        }.sortedByDescending { it.rssKb }
    }

    /** Paquetes que nunca se cierran: protegidos, visibles, teclado, servicios de accesibilidad y la propia app. */
    private fun untouchable(ctx: Context, keep: Set<String>): Set<String> {
        val set = HashSet<String>(protectedApps)
        set.addAll(keep)
        set.add(ctx.packageName)
        Sys.get(ctx, Table.SECURE, "default_input_method")?.substringBefore('/')?.let { set.add(it) }
        Sys.get(ctx, Table.SECURE, "enabled_accessibility_services")?.split(':')?.forEach {
            if (it.isNotBlank()) set.add(it.substringBefore('/'))
        }
        return set
    }

    /**
     * Libera memoria. Suave: cierra solo procesos en cache (lo que Android considera seguro).
     * Profunda: ademas detiene apps de usuario que estan en segundo plano y no protegidas.
     * Nunca toca apps visibles, con servicio en primer plano (musica, VPN) ni protegidas.
     */
    fun clean(ctx: Context, deep: Boolean, keep: Set<String> = emptySet()): CleanResult {
        val before = mem().availKb
        val skip = untouchable(ctx, keep)
        var closed = 0
        if (Bridge.isAlive) {
            if (deep) {
                val victims = top(ctx).orEmpty().filter { it.user && it.adj >= BACKGROUND_ADJ && it.pkg !in skip }
                if (victims.isNotEmpty()) {
                    Bridge.exec(victims.joinToString("; ") { "am force-stop ${it.pkg}" })
                    closed = victims.size
                }
            }
            Bridge.exec("am kill-all")
        } else {
            val am = ctx.getSystemService(ActivityManager::class.java)
            for (info in ctx.packageManager.getInstalledApplications(0)) {
                if (info.flags and ApplicationInfo.FLAG_SYSTEM != 0 || info.packageName in skip) continue
                am.killBackgroundProcesses(info.packageName)
            }
        }
        Thread.sleep(900)
        return CleanResult(mem().availKb - before, closed, Bridge.isAlive)
    }

    /** Comprime en zram la memoria de las apps en segundo plano sin cerrarlas. Solo con puente. */
    fun compact(): Long? {
        if (!Bridge.isAlive) return null
        val before = mem().availKb
        Bridge.exec("am compact system", 40_000) ?: return null
        Thread.sleep(600)
        return mem().availKb - before
    }

    /**
     * Protege o desprotege una app: SmartDeck no la cierra, queda en la lista de apps
     * bloqueadas del limpiador de HyperOS (se aplica al reiniciar) y, con puente, exenta de
     * las restricciones de bateria y con inicio automatico.
     */
    fun protect(ctx: Context, pkg: String, on: Boolean) {
        val mine = protectedApps
        val next = if (on) mine + pkg else mine - pkg
        protectedApps = next
        try {
            val raw = Sys.get(ctx, Table.SYSTEM, "locked_apps")
            val arr = if (raw.isNullOrBlank()) JSONArray() else JSONArray(raw)
            var user0: JSONObject? = null
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optInt("u", -1) == 0) user0 = o
            }
            if (user0 == null) {
                user0 = JSONObject().put("u", 0).put("pkgs", JSONArray())
                arr.put(user0)
            }
            val old = user0.optJSONArray("pkgs") ?: JSONArray()
            val set = LinkedHashSet<String>()
            for (i in 0 until old.length()) set.add(old.getString(i))
            if (on) set.add(pkg) else set.remove(pkg)
            user0.put("pkgs", JSONArray(set))
            Sys.put(ctx, Table.SYSTEM, "locked_apps", arr.toString())
        } catch (_: Exception) {
        }
        if (Bridge.isAlive) {
            App.io.execute {
                if (on) {
                    Bridge.exec(
                        "dumpsys deviceidle whitelist +$pkg; appops set $pkg RUN_ANY_IN_BACKGROUND allow; " +
                            "appops set $pkg RUN_IN_BACKGROUND allow; appops set $pkg 10008 allow"
                    )
                } else {
                    Bridge.exec("dumpsys deviceidle whitelist -$pkg; appops set $pkg RUN_ANY_IN_BACKGROUND default")
                }
            }
        }
    }

    fun userApp(ctx: Context, pkg: String) = isUserApp(ctx, pkg)
}
