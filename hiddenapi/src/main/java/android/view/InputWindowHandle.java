package android.view;

/** Firma interna: una ventana tal como la ve la entrada (nombre, pantalla y marco en pantalla). */
public final class InputWindowHandle {
    public String name;
    public int displayId;
    public android.graphics.Rect frame;
}
