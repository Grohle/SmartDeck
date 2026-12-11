package android.view;

import android.os.Looper;

/** Firma de la clase interna de Android que lee un canal de entrada. Solo para compilar. */
public abstract class InputEventReceiver {
    public InputEventReceiver(InputChannel inputChannel, Looper looper) {
        throw new RuntimeException("Stub");
    }

    public void onInputEvent(InputEvent event) {
        throw new RuntimeException("Stub");
    }

    public final void finishInputEvent(InputEvent event, boolean handled) {
        throw new RuntimeException("Stub");
    }

    public void dispose() {
        throw new RuntimeException("Stub");
    }
}
