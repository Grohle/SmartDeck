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
import com.smartdeck.app.sys.Updater

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        askNotifications()
        setContent {
            MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                var tab by rememberSaveable { mutableIntStateOf(0) }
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
                            NavigationBarItem(tab == 0, { tab = 0 }, ImageVector.vectorResource(R.drawable.ic_set_deck), stringResource(R.string.tab_deck))
                            NavigationBarItem(tab == 1, { tab = 1 }, ImageVector.vectorResource(R.drawable.ic_set_search), stringResource(R.string.app_lupa))
                            NavigationBarItem(tab == 2, { tab = 2 }, ImageVector.vectorResource(R.drawable.ic_set_debloat), stringResource(R.string.tab_debloat))
                            NavigationBarItem(tab == 3, { tab = 3 }, ImageVector.vectorResource(R.drawable.ic_set_settings), stringResource(R.string.tab_settings))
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
