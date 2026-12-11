package com.smartdeck.app.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Ventana flotante del sistema con contenido Compose. Compose necesita un ciclo de vida y un
 * registro de estado que normalmente da la Activity; aqui se aportan a mano.
 * Usar siempre desde el hilo principal.
 */
class ComposeOverlay(private val context: Context) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    var root: View? = null
        private set
    private var wm: WindowManager? = null

    /**
     * [context] debe ser el de la pantalla donde se quiere la ventana.
     * [onKey] recibe las teclas antes que el contenido; [onFocus] avisa de cambios de foco de la ventana.
     */
    fun attach(
        params: WindowManager.LayoutParams,
        onKey: (KeyEvent) -> Boolean = { false },
        onFocus: (Boolean) -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        val frame = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = onKey(event) || super.dispatchKeyEvent(event)
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                onFocus(hasWindowFocus)
            }
        }
        frame.setViewTreeLifecycleOwner(this)
        frame.setViewTreeSavedStateRegistryOwner(this)
        frame.setViewTreeViewModelStoreOwner(this)
        frame.addView(ComposeView(context).apply { setContent(content) })
        val manager = context.getSystemService(WindowManager::class.java)
        manager.addView(frame, params)
        registry.currentState = Lifecycle.State.RESUMED
        root = frame
        wm = manager
    }

    fun update(params: WindowManager.LayoutParams) {
        val v = root ?: return
        try {
            wm?.updateViewLayout(v, params)
        } catch (_: Exception) {
        }
    }

    fun detach() {
        val v = root ?: return
        root = null
        registry.currentState = Lifecycle.State.DESTROYED
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Exception) {
        }
        viewModelStore.clear()
    }
}
