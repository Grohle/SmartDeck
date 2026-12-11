package com.smartdeck.app.dex

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/** Lo que se hace con un icono de app al soltarlo tras arrastrarlo. Posiciones en px de la ventana. */
class DragCallbacks(
    val start: (Offset) -> Unit = {},
    val move: (Offset) -> Unit = {},
    val end: (Offset) -> Unit = {},
    val cancel: () -> Unit = {},
)

private class Coords {
    var value: LayoutCoordinates? = null
    fun toWindow(p: Offset): Offset = value?.takeIf { it.isAttached }?.localToWindow(p) ?: p
}

/**
 * Gestos de un icono de app como en un escritorio de PC, con raton o con el dedo:
 *  - raton: clic abre, clic derecho saca el menu, pulsar y arrastrar lo lleva a otro sitio;
 *  - dedo: toque abre, mantener y soltar saca el menu, mantener y arrastrar lo lleva.
 * Las posiciones que se pasan van en px de la ventana (en las capas de SmartDeck, de la pantalla).
 */
fun Modifier.appGestures(
    onClick: () -> Unit,
    onMenu: (Offset) -> Unit,
    drag: DragCallbacks? = null,
): Modifier = composed {
    val coords = remember { Coords() }
    val click by rememberUpdatedState(onClick)
    val menu by rememberUpdatedState(onMenu)
    val dragging by rememberUpdatedState(drag)
    onGloballyPositioned { coords.value = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (currentEvent.buttons.isSecondaryPressed) {
                down.consume()
                menu(coords.toWindow(down.position))
                waitForUpOrCancellation()
                return@awaitEachGesture
            }
            val mouse = down.type == PointerType.Mouse
            val from = if (mouse) {
                down
            } else {
                val long = awaitLongPressOrCancellation(down.id)
                if (long == null) {
                    // Toque corto: abre. Si el dedo se movio, era un desplazamiento de la lista.
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    if (currentEvent.type == PointerEventType.Release && up != null && !up.isConsumed) {
                        up.consume()
                        click()
                    }
                    return@awaitEachGesture
                }
                long
            }
            val d = dragging
            if (d == null) {
                if (!mouse) {
                    menu(coords.toWindow(from.position))
                } else {
                    val up = waitForUpOrCancellation()
                    if (up != null) {
                        up.consume()
                        click()
                    }
                }
                return@awaitEachGesture
            }
            var last = from.position
            val slop = awaitTouchSlopOrCancellation(from.id) { c, _ -> c.consume(); last = c.position }
            if (slop == null) {
                // No hubo arrastre: un clic de raton abre; mantener el dedo y soltar saca el menu.
                if (currentEvent.type == PointerEventType.Release) {
                    currentEvent.changes.firstOrNull { it.id == from.id }?.consume()
                    if (mouse) click() else menu(coords.toWindow(from.position))
                }
                return@awaitEachGesture
            }
            d.start(coords.toWindow(from.position))
            d.move(coords.toWindow(last))
            val ended = drag(slop.id) { c ->
                c.consume()
                last = c.position
                d.move(coords.toWindow(c.position))
            }
            if (ended) d.end(coords.toWindow(last)) else d.cancel()
        }
    }
}
