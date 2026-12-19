package com.smartdeck.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import com.smartdeck.app.R
import com.smartdeck.app.sys.Device
import com.smartdeck.app.sys.Updater

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        askNotifications()
        setContent {
            MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                // En el movil la Lupa va primero y el escritorio (pensado para tablet) despues del debloat.
                val order = remember { if (Device.isPhone) listOf(1, 2, 0, 3) else listOf(0, 1, 2, 3) }
                // "tab" (0 Deck, 1 Lupa, 2 Debloat, 3 Ajustes) abre una pestana concreta (atajos y pruebas por adb).
                var tab by rememberSaveable { mutableIntStateOf(intent.getIntExtra("tab", order[0])) }
                if (tab > 3) tab = 3
                // Los desplegables y dialogos de miuix registran aqui su "atras"; sin esto se cierran con error.
                val navOwner = remember {
                    object : NavigationEventDispatcherOwner {
                        override val navigationEventDispatcher = NavigationEventDispatcher()
                    }
                }
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides navOwner) {
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            for (t in order) {
                                val (icon, label) = when (t) {
                                    0 -> R.drawable.ic_set_deck to R.string.tab_deck
                                    1 -> R.drawable.ic_set_search to R.string.app_lupa
                                    2 -> R.drawable.ic_set_debloat to R.string.tab_debloat
                                    else -> R.drawable.ic_set_settings to R.string.tab_settings
                                }
                                NavigationBarItem(tab == t, { tab = t }, ImageVector.vectorResource(icon), stringResource(label))
                            }
                        }
                    },
                ) { padding: PaddingValues ->
                    Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                        when (tab) {
                            0 -> DeckScreen(onOpenSettings = { tab = 3 })
                            1 -> LupaScreen()
                            2 -> DebloatScreen()
                            else -> SettingsScreen()
                        }
                    }
                }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Al entrar: busca version nueva y, si se fue a conceder el permiso de instalar apps,
        // la actualizacion sigue sola al volver.
        Updater.onAppEntered(this)
    }

    /**
     * Permiso de avisos para el "pantalla externa conectada". Android 13+ lo pide explicito; se
     * pregunta una sola vez (la preferencia se recuerda) para no molestar en cada apertura.
     */
    private fun askNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val p = getSharedPreferences("deck", android.content.Context.MODE_PRIVATE)
        if (p.getBoolean("notifAsked", false)) return
        p.edit().putBoolean("notifAsked", true).apply()
        if (androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        androidx.core.app.ActivityCompat.requestPermissions(
            this, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7,
        )
    }
}
