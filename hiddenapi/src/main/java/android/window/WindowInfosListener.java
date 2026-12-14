package android.window;

/** Firma interna: avisa de las ventanas que compone la pantalla (posicion real en cada fotograma). */
public abstract class WindowInfosListener {
    public abstract void onWindowInfosChanged(android.view.InputWindowHandle[] windowHandles, DisplayInfo[] displayInfos);

    public android.util.Pair<android.view.InputWindowHandle[], DisplayInfo[]> register() {
        throw new RuntimeException("Stub!");
    }

    public void unregister() {
        throw new RuntimeException("Stub!");
    }

    public static final class DisplayInfo {
    }
}
