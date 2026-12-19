package com.smartdeck.app.bridge;

import android.content.AttributionSource;
import android.annotation.SuppressLint;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.view.View;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/**
 * Puente con privilegios de shell. No es parte de la app en ejecucion: lo arranca adb con
 * app_process (uid 2000) y entrega un Binder a SmartDeck a traves de su ContentProvider.
 * Solo acepta llamadas del uid de SmartDeck, asi que ninguna otra app puede usarlo.
 */
public final class Daemon {
    static final String AUTHORITY = "com.smartdeck.app.bridge";
    static final int TX_EXEC = 1;
    static final int TX_PING = 2;
    /** Hacia la app: nombre de la accion de un atajo de teclado. */
    static final int TX_HOTKEY = 10;
    /** Hacia la app: deslizamiento rapido de un dedo (x0, y0, x1, y1 en diezmilesimas del panel, ms). */
    static final int TX_SWIPE = 11;
    /** Asocia (o desasocia, con pantalla vacia) un dispositivo de entrada a una pantalla. */
    static final int TX_ASSOC = 20;
    static final int TX_PAD_START = 30;
    static final int TX_PAD_EVENTS = 31;
    static final int TX_PAD_STOP = 32;
    /** Gestion nativa de ventanas: listar tareas y minimizar, restaurar, mover, redimensionar o cerrar. */
    static final int TX_WM = 40;
    /** Pantalla virtual: "create ANCHO ALTO DPI HERTZ", "resize ID ANCHO ALTO DPI", "surface ID",
     *  "release ID". El Surface va en el Parcel detras de la orden cuando hace falta. */
    static final int TX_DISPLAY = 50;
    /** Hacia el puente: inyectar un evento de entrada (MotionEvent o KeyEvent) en una pantalla. */
    static final int TX_INPUT = 51;
    /**
     * Ventanas fijas (barra de tareas, barras de titulo): la app da de alta su ventana a traves
     * del puente. Modo 0: devuelve los codigos de alta de IWindowSession. Modo 1: reenvia tal cual
     * una llamada de alta a la sesion de la app (ver sessionAdd).
     */
    static final int TX_SESSION = 61;
    /** Puerto ficticio del panel tactil virtual; la asociacion a pantalla se hace por este nombre. */
    static final String PAD_PORT = "smartdeck/touchpad";

    private static int appUid;
    private static final java.util.List<java.lang.Process> CHILDREN =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    private static volatile IBinder appBinder;
    private static final IBinder SERVICE = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (Binder.getCallingUid() != appUid) return false;
            if (code == TX_PING) {
                reply.writeInt(Process.myUid());
                return true;
            }
            if (code == TX_ASSOC) {
                boolean byPort = data.readInt() == 1;
                String device = data.readString();
                String display = data.readString();
                reply.writeString(associate(byPort, device, display));
                return true;
            }
            if (code == TX_WM) {
                reply.writeString(wm(data.readString()));
                return true;
            }
            if (code == TX_DISPLAY) {
                reply.writeString(displayCmd(data.readString(), data));
                return true;
            }
            if (code == TX_SESSION) {
                if (data.readInt() == 0) reply.writeString(sessionCodes());
                else sessionAdd(data, reply);
                return true;
            }
            if (code == TX_INPUT) {
                int displayId = data.readInt();
                android.view.InputEvent ev = (android.view.InputEvent)
                        data.readParcelable(android.view.InputEvent.class.getClassLoader());
                if (ev != null) inject(displayId, ev);
                return true;
            }
            if (code == TX_PAD_START) {
                reply.writeString(padStart());
                return true;
            }
            if (code == TX_PAD_EVENTS) {
                padEvents(data.createIntArray());
                return true;
            }
            if (code == TX_PAD_STOP) {
                padStop();
                return true;
            }
            if (code == TX_EXEC) {
                String cmd = data.readString();
                int timeoutMs = data.readInt();
                String[] out = new String[1];
                int exit = exec(cmd, timeoutMs, out);
                reply.writeInt(exit);
                reply.writeString(out[0]);
                return true;
            }
            return false;
        }
    };

    public static void main(String[] args) throws Exception {
        exemptHiddenApis();
        appUid = Integer.parseInt(args[0]);
        System.out.println("smartdeck bridge: uid propio " + Process.myUid() + ", app " + appUid);
        // Al terminar, se lleva consigo los procesos auxiliares (lectores de teclas y toques, raton virtual).
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // Si se cierra en mitad de un gesto, que no quede puesta la guarda de arranques.
            if (guardInstalled) {
                try {
                    setController(null);
                } catch (Throwable ignored) {
                }
            }
            for (java.lang.Process c : CHILDREN) {
                try {
                    c.destroyForcibly();
                } catch (Throwable ignored) {
                }
            }
        }));
        Thread keys = new Thread(Daemon::hotkeys, "hotkeys");
        keys.setDaemon(true);
        keys.start();
        Thread touch = new Thread(Daemon::touches, "touches");
        touch.setDaemon(true);
        touch.start();
        startDisplayThread();
        while (true) {
            try {
                IBinder app = send();
                if (app != null) {
                    appBinder = app;
                    System.out.println("smartdeck bridge: binder entregado a la app");
                    final Object gate = new Object();
                    final boolean[] dead = {false};
                    app.linkToDeath(() -> {
                        synchronized (gate) {
                            dead[0] = true;
                            gate.notifyAll();
                        }
                    }, 0);
                    synchronized (gate) {
                        while (!dead[0]) gate.wait();
                    }
                    appBinder = null;
                }
            } catch (Throwable t) {
                System.out.println("smartdeck bridge: " + t);
            }
            // La app murio o no respondio: se le vuelve a entregar el binder al rato.
            Thread.sleep(1500);
        }
    }

    /** Entrega el binder al provider de la app y devuelve el token de vida de la app. */
    private static IBinder send() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder amBinder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "activity");
        Object am = Class.forName("android.app.IActivityManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, amBinder);
        IBinder token = new Binder();
        Object holder = am.getClass()
                .getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(am, AUTHORITY, 0, token, "smartdeck");
        if (holder == null) return null;
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            if (provider == null) return null;
            Bundle extras = new Bundle();
            extras.putBinder("b", SERVICE);
            AttributionSource source = new AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
            Method call = provider.getClass().getMethod("call",
                    AttributionSource.class, String.class, String.class, String.class, Bundle.class);
            Bundle result = (Bundle) call.invoke(provider, source, AUTHORITY, "bridge", null, extras);
            return result == null ? null : result.getBinder("app");
        } finally {
            try {
                am.getClass().getMethod("removeContentProviderExternalAsUser",
                        String.class, IBinder.class, int.class).invoke(am, AUTHORITY, token, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Atajos de teclado globales. Lee los eventos de tecla del sistema (getevent) solo para
     * reconocer las combinaciones de abajo; no guarda ni reenvia ninguna otra pulsacion: a la
     * app unicamente le llega el nombre de la accion.
     */
    private static void hotkeys() {
        while (true) {
            try {
                java.lang.Process p = new ProcessBuilder("getevent", "-lq").redirectErrorStream(true).start();
                CHILDREN.add(p);
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                boolean ctrl = false, alt = false;
                String line;
                while ((line = r.readLine()) != null) {
                    String[] t = line.trim().split("\\s+");
                    if (t.length < 4 || !"EV_KEY".equals(t[1])) continue;
                    String key = t[2];
                    boolean down = "DOWN".equals(t[3]);
                    boolean up = "UP".equals(t[3]);
                    if (key.equals("KEY_LEFTCTRL") || key.equals("KEY_RIGHTCTRL")) {
                        if (down) ctrl = true; else if (up) ctrl = false;
                        continue;
                    }
                    if (key.equals("KEY_LEFTALT") || key.equals("KEY_RIGHTALT")) {
                        if (down) alt = true; else if (up) alt = false;
                        continue;
                    }
                    if (!down || !alt) continue;
                    String action = null;
                    if (!ctrl) {
                        if (key.equals("KEY_SPACE")) action = "lupa";
                        // Alt + º (la tecla de debajo de Esc): raton y teclado a la otra pantalla.
                        else if (key.equals("KEY_GRAVE")) action = "pointer";
                    } else {
                        switch (key) {
                            case "KEY_T": action = "tile"; break;
                            case "KEY_G": action = "grid"; break;
                            case "KEY_LEFT": action = "left"; break;
                            case "KEY_RIGHT": action = "right"; break;
                            case "KEY_UP": action = "max"; break;
                            case "KEY_1": action = "col1"; break;
                            case "KEY_2": action = "col2"; break;
                            case "KEY_3": action = "col3"; break;
                            case "KEY_M": action = "pointer"; break;
                            case "KEY_D": action = "desktop"; break;
                            case "KEY_DOWN": action = "minimize"; break;
                            case "KEY_W": action = "close"; break;
                            case "KEY_P": action = "touchpad"; break;
                            default: break;
                        }
                    }
                    IBinder app = appBinder;
                    if (action == null || app == null) continue;
                    Parcel data = Parcel.obtain();
                    try {
                        data.writeString(action);
                        app.transact(TX_HOTKEY, data, null, IBinder.FLAG_ONEWAY);
                    } catch (Exception ignored) {
                    } finally {
                        data.recycle();
                    }
                }
            } catch (Throwable t) {
                System.out.println("smartdeck bridge (teclas): " + t);
            }
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    // ------------------------------------------------------------------ ventanas

    private static Object atm() throws Exception {
        return Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
    }

    /** Escala con la que HyperOS dibuja cada ventana libre, por id de tarea. */
    private static java.util.Map<Integer, Float> scales() {
        java.util.Map<Integer, Float> out = new java.util.HashMap<>();
        for (String name : new String[]{"miui.app.MiuiFreeFormManager", "android.app.MiuiFreeFormManager"}) {
            try {
                Class<?> c = Class.forName(name);
                java.util.List<?> list = (java.util.List<?>) c
                        .getMethod("getAllFreeFormStackInfosOnDisplay", int.class).invoke(null, -1);
                if (list == null) continue;
                for (Object o : list) {
                    int id = o.getClass().getField("stackId").getInt(o);
                    float scale = o.getClass().getField("freeFormScale").getFloat(o);
                    out.put(id, scale);
                }
                return out;
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** Datos de una tarea raiz por id, o null. */
    private static Object rootTask(Object atm, int id) throws Exception {
        java.util.List<?> roots = (java.util.List<?>) atm.getClass().getMethod("getAllRootTaskInfos").invoke(atm);
        for (Object r : roots) if (r.getClass().getField("taskId").getInt(r) == id) return r;
        return null;
    }

    private static Object windowConf(Object task) throws Exception {
        Object conf = task.getClass().getField("configuration").get(task);
        return conf.getClass().getField("windowConfiguration").get(conf);
    }

    private static int modeOf(Object task) throws Exception {
        Object wc = windowConf(task);
        return (Integer) wc.getClass().getMethod("getWindowingMode").invoke(wc);
    }

    private static int typeOf(Object task) throws Exception {
        Object wc = windowConf(task);
        return (Integer) wc.getClass().getMethod("getActivityType").invoke(wc);
    }

    private static final Class<?> WCT;
    private static final Class<?> TOKEN;

    static {
        Class<?> a = null, b = null;
        try {
            a = Class.forName("android.window.WindowContainerTransaction");
            b = Class.forName("android.window.WindowContainerToken");
        } catch (Throwable ignored) {
        }
        WCT = a;
        TOKEN = b;
    }

    private static void apply(Object wct) throws Exception {
        Class<?> woC = Class.forName("android.window.WindowOrganizer");
        woC.getMethod("applyTransaction", WCT).invoke(woC.getConstructor().newInstance(), wct);
    }

    private static Object token(Object task) throws Exception {
        return task.getClass().getField("token").get(task);
    }

    // ------------------------------------------------------------------ posicion real de las ventanas

    /*
     * Cada cambio de limites de una tarea es una transicion de Android que espera a que la app se
     * redibuje (unos 40 ms medidos en la tablet) y las transiciones van en cola. Si al arrastrar
     * se mandan posiciones mas deprisa de lo que el sistema las pinta, la ventana se va quedando
     * cada vez mas atras. Por eso "move" espera a ver la ventana en su sitio: un escuchador de las
     * ventanas que compone la pantalla (las mismas que usa la entrada) dice donde esta de verdad.
     * Asi se manda la siguiente posicion justo cuando cabe, y la app pega el marco en ese momento.
     */
    private static final Object FRAMES = new Object();
    private static android.view.InputWindowHandle[] frames = new android.view.InputWindowHandle[0];
    private static long framesSeq;
    private static volatile boolean framesOk, framesTried;
    private static FrameWatch frameWatch;

    private static final class FrameWatch extends android.window.WindowInfosListener {
        @Override
        public void onWindowInfosChanged(android.view.InputWindowHandle[] handles, DisplayInfo[] displays) {
            synchronized (FRAMES) {
                frames = handles;
                framesSeq++;
                FRAMES.notifyAll();
            }
        }
    }

    private static void startFrames() {
        if (framesTried) return;
        synchronized (FRAMES) {
            if (framesTried) return;
            framesTried = true;
            try {
                // Guardado en un campo: si no, el recolector se lo lleva y dejan de llegar avisos
                // (pasaba en el puente, que vive horas; en una prueba corta no se notaba).
                frameWatch = new FrameWatch();
                android.util.Pair<android.view.InputWindowHandle[], android.window.WindowInfosListener.DisplayInfo[]> now =
                        frameWatch.register();
                if (now != null && now.first != null && framesSeq == 0) frames = now.first;
                framesOk = true;
            } catch (Throwable t) {
                System.out.println("smartdeck bridge: sin posiciones de ventana (" + t + ")");
            }
        }
    }

    private static long frameSeq() {
        startFrames();
        synchronized (FRAMES) {
            return framesSeq;
        }
    }

    /**
     * Espera (como mucho 160 ms) a que alguna ventana se componga con su esquina en la de [r],
     * en un aviso posterior a [after]. Devuelve false si no se pudo saber.
     */
    private static boolean awaitFrame(android.graphics.Rect r, long after) {
        if (!framesOk) return false;
        long until = android.os.SystemClock.uptimeMillis() + 160;
        synchronized (FRAMES) {
            while (true) {
                if (framesSeq > after) {
                    for (android.view.InputWindowHandle h : frames) {
                        android.graphics.Rect f = h.frame;
                        if (f != null && f.left == r.left && f.top == r.top) return true;
                    }
                }
                long left = until - android.os.SystemClock.uptimeMillis();
                if (left <= 0) return false;
                try {
                    FRAMES.wait(left);
                } catch (InterruptedException e) {
                    return false;
                }
            }
        }
    }

    private static java.lang.reflect.Method resizeTask;

    private static void resize(Object atm, int id, android.graphics.Rect r) throws Exception {
        java.lang.reflect.Method m = resizeTask;
        if (m == null || m.getDeclaringClass() != atm.getClass()) {
            m = atm.getClass().getMethod("resizeTask", int.class, android.graphics.Rect.class, int.class);
            resizeTask = m;
        }
        m.invoke(atm, id, r, 0);
    }

    /**
     * Abre una app directamente como ventana (modo multiventana de Android, a tamano real) en la
     * pantalla y con los limites dados. Se hace desde aqui porque solo el sistema o adb pueden
     * elegir el modo de ventana al lanzar.
     */
    private static String start(String component, int display, android.graphics.Rect bounds) throws Exception {
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                .setComponent(android.content.ComponentName.unflattenFromString(component))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        return startIntent(i, display, bounds);
    }

    private static String startIntent(android.content.Intent i, int display, android.graphics.Rect bounds) throws Exception {
        android.app.ActivityOptions o = quickOptions();
        o.setLaunchDisplayId(display);
        if (bounds != null) {
            android.app.ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(o, 6);
            o.setLaunchBounds(bounds);
        }
        android.os.Bundle b = o.toBundle();
        Object atm = atm();
        for (java.lang.reflect.Method m : atm.getClass().getMethods()) {
            if (!m.getName().equals("startActivityAsUser")) continue;
            Class<?>[] p = m.getParameterTypes();
            Object[] args = new Object[p.length];
            int strings = 0;
            for (int k = 0; k < p.length; k++) {
                if (p[k] == android.content.Intent.class) args[k] = i;
                else if (p[k] == android.os.Bundle.class) args[k] = b;
                else if (p[k] == String.class) args[k] = strings++ == 0 ? "com.android.shell" : null;
                else if (p[k] == int.class) args[k] = 0;
                else args[k] = null;
            }
            Object res = m.invoke(atm, args);
            return (res instanceof Integer && (Integer) res >= 0 && (Integer) res < 100) ? "ok" : "ERR inicio " + res;
        }
        return "ERR sin startActivityAsUser";
    }

    /**
     * Escribe un ajuste del sistema (tabla system, secure o global), o lo borra si [value] es
     * nulo, igual que "settings put" pero sin lanzar un proceso. Es el respaldo de la app para
     * los ajustes que Android no le deja escribir directamente.
     */
    private static String setting(String table, String key, String value) throws Exception {
        if (!table.equals("system") && !table.equals("secure") && !table.equals("global")) return "ERR tabla desconocida";
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder amBinder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "activity");
        Object am = Class.forName("android.app.IActivityManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, amBinder);
        IBinder token = new Binder();
        Object holder = am.getClass()
                .getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(am, "settings", 0, token, "smartdeck");
        if (holder == null) return "ERR sin proveedor de ajustes";
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            Bundle extras = new Bundle();
            extras.putInt("_user", 0);
            if (value != null) extras.putString("value", value);
            AttributionSource source = new AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
            Method call = provider.getClass().getMethod("call",
                    AttributionSource.class, String.class, String.class, String.class, Bundle.class);
            call.invoke(provider, source, "settings", (value == null ? "DELETE_" : "PUT_") + table, key, extras);
            return "ok";
        } finally {
            try {
                am.getClass().getMethod("removeContentProviderExternalAsUser",
                        String.class, IBinder.class, int.class).invoke(am, "settings", token, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Fija por donde suena lo multimedia (musica, video, juegos): "audio auto" deja decidir a
     * Android; "audio TIPO [DIRECCION]" fuerza un dispositivo (tipo de AudioDeviceInfo).
     */
    private static String audio(String[] a) throws Exception {
        Class<?> system = Class.forName("android.media.AudioSystem");
        Class<?> strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy");
        java.util.List<?> strategies = (java.util.List<?>) strategyClass.getMethod("getAudioProductStrategies").invoke(null);
        int[] usages = {android.media.AudioAttributes.USAGE_MEDIA, android.media.AudioAttributes.USAGE_GAME};
        java.util.Set<Integer> ids = new java.util.LinkedHashSet<>();
        for (Object s : strategies) {
            for (int usage : usages) {
                Object attrs = new android.media.AudioAttributes.Builder().setUsage(usage).build();
                if ((Boolean) strategyClass.getMethod("supportsAudioAttributes", android.media.AudioAttributes.class).invoke(s, attrs)) {
                    ids.add((Integer) strategyClass.getMethod("getId").invoke(s));
                }
            }
        }
        if (ids.isEmpty()) return "ERR sin estrategia de audio multimedia";
        boolean auto = a.length < 2 || a[1].equals("auto");
        java.util.List<Object> devices = new java.util.ArrayList<>();
        if (!auto) {
            devices.add(Class.forName("android.media.AudioDeviceAttributes").getConstructor(int.class, int.class, String.class)
                    .newInstance(2, Integer.parseInt(a[1]), a.length > 2 ? a[2] : ""));
        }
        for (int id : ids) {
            if (auto) {
                system.getMethod("clearDevicesRoleForStrategy", int.class, int.class).invoke(null, id, 1);
            } else {
                Object r = system.getMethod("setDevicesRoleForStrategy", int.class, int.class, java.util.List.class)
                        .invoke(null, id, 1, devices);
                if (!Integer.valueOf(0).equals(r)) return "ERR el sistema rechazo la salida de sonido (" + r + ")";
            }
        }
        return "ok";
    }

    /**
     * Operaciones de ventana con el gestor de ventanas de Android, sin lanzar comandos:
     *   list                       una linea por tarea, de delante a atras:
     *                              id;pantalla;visible;foco;modo;l,t,r,b;escala;componente
     *   start COMP PANT L T R B    abrir una app ya como ventana en esa pantalla
     *   win ID L T R B             convertir en ventana (modo multiventana) con esos limites
     *   bounds ID L T R B          mover y redimensionar
     *   hide ID / show ID          minimizar / restaurar y traer al frente
     *   front ID                   traer al frente
     *   mode ID N                  modo de ventana (1 pantalla completa, 5 libre, 6 multiventana)
     *   close ID                   cerrar la tarea
     *   display ID N               llevar la tarea a otra pantalla
     *   deskinit ID                preparar el fondo de escritorio ID: no enfocable (asi tocarlo no
     *                              lo trae delante), oculta el inicio de HyperOS de esa pantalla
     *                              y deja las apps por encima
     * Devuelve "ok", la lista, o "ERR motivo".
     */
    /**
     * Silencia el aviso fijo "X se muestra sobre otras aplicaciones" que pone el sistema mientras
     * una app tiene capas flotantes. Es un canal del paquete "android" (uno por app): se deja en
     * importancia NONE como si lo hubiera apagado el usuario, sin tocar las notificaciones de la
     * propia app. NotificationManagerService admite al shell para esto.
     */
    private static String quietOverlayNotice(String pkg) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "notification");
            Object nm = Class.forName("android.app.INotificationManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, b);
            String id = "com.android.server.wm.AlertWindowNotification - " + pkg;
            // El sistema borra el canal cada vez que la app se queda sin capas y lo recupera al
            // volver a avisar; borrado no se deja cambiar. Asi que primero se recupera (crearlo de
            // nuevo lo hace) y luego se apaga. Leerlo no se le permite al shell; esto si.
            android.app.NotificationChannel ch = new android.app.NotificationChannel(
                    id, pkg, android.app.NotificationManager.IMPORTANCE_MIN);
            ch.setGroup("com.android.server.wm.AlertWindowNotification - ");
            Class<?> slice = Class.forName("android.content.pm.ParceledListSlice");
            nm.getClass().getMethod("createNotificationChannelsForPackage", String.class, int.class, slice)
                    .invoke(nm, "android", 1000, slice.getConstructor(java.util.List.class)
                            .newInstance(java.util.Collections.singletonList(ch)));
            ch.setImportance(android.app.NotificationManager.IMPORTANCE_NONE);
            ch.setShowBadge(false);
            nm.getClass().getMethod("updateNotificationChannelForPackage", String.class, int.class,
                    android.app.NotificationChannel.class).invoke(nm, "android", 1000, ch);
            return "ok";
        } catch (java.lang.reflect.InvocationTargetException e) {
            return "ERR " + e.getCause();
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    private static String wm(String command) {
        try {
            String[] a = command.trim().split(" ");
            if (a[0].equals("gesture")) return gestureConfig(a);
            if (a[0].equals("edge")) return edgeConfig(a);
            if (a[0].equals("quiet-overlay")) return quietOverlayNotice(a[1]);
            Object atm = atm();
            if (a[0].equals("move")) {
                // Solo mover o cambiar el tamano de una ventana que ya lo es, sin comprobaciones:
                // es lo que se manda en cada fotograma al arrastrarla. Antes de pedir la lista de
                // tareas, que tarda mas que el propio movimiento.
                android.graphics.Rect r = new android.graphics.Rect(Integer.parseInt(a[2]),
                        Integer.parseInt(a[3]), Integer.parseInt(a[4]), Integer.parseInt(a[5]));
                long sent = frameSeq();
                resize(atm, Integer.parseInt(a[1]), r);
                // No vuelve hasta que la ventana se ve en su sitio (ver awaitFrame).
                return awaitFrame(r, sent) ? "ok" : "ok sin confirmar";
            }
            java.util.List<?> roots = (java.util.List<?>) atm.getClass().getMethod("getAllRootTaskInfos").invoke(atm);
            if (a[0].equals("list")) {
                java.util.Map<Integer, Float> scale = scales();
                // Orden real de delante a atras: el de las ventanas que compone la pantalla.
                startFrames();
                android.view.InputWindowHandle[] zs;
                synchronized (FRAMES) {
                    zs = frames;
                }
                StringBuilder sb = new StringBuilder();
                for (Object r : roots) {
                    Class<?> k = r.getClass();
                    Object top = k.getField("topActivity").get(r);
                    if (top == null) continue;
                    int id = k.getField("taskId").getInt(r);
                    android.graphics.Rect b = (android.graphics.Rect) k.getField("bounds").get(r);
                    int mode = modeOf(r);
                    if (typeOf(r) != 1) continue; // solo apps normales: ni el inicio ni recientes
                    boolean focused = false;
                    try {
                        focused = k.getField("isFocused").getBoolean(r);
                    } catch (Throwable ignored) {
                    }
                    Float sc = mode == 5 ? scale.get(id) : null;
                    // Su ventana en la pila: de su app, en su pantalla y, si hay varias de la
                    // misma app, la que tiene la esquina en la de la tarea. Por el paquete y no
                    // por la actividad: con un alias (Ajustes) el nombre de la ventana es otro.
                    int z = -1, zAny = -1, zCount = 0;
                    String pkgSlash = " " + ((android.content.ComponentName) top).getPackageName() + "/";
                    int disp = k.getField("displayId").getInt(r);
                    for (int zi = 0; zi < zs.length; zi++) {
                        android.view.InputWindowHandle h = zs[zi];
                        if (h.name == null || h.displayId != disp || !h.name.contains(pkgSlash)) continue;
                        if (zAny < 0) zAny = zi;
                        zCount++;
                        if (h.frame != null && h.frame.left == b.left && h.frame.top == b.top) {
                            z = zi;
                            break;
                        }
                    }
                    if (z < 0 && zCount == 1) z = zAny;
                    long active = 0;
                    try {
                        active = k.getField("lastActiveTime").getLong(r);
                    } catch (Throwable ignored) {
                    }
                    sb.append(id).append(';').append(k.getField("displayId").getInt(r)).append(';')
                            .append(k.getField("visible").getBoolean(r) ? 1 : 0).append(';')
                            .append(focused ? 1 : 0).append(';').append(mode).append(';')
                            .append(b.left).append(',').append(b.top).append(',').append(b.right).append(',').append(b.bottom)
                            .append(';').append(sc == null ? 1f : sc).append(';')
                            .append(((android.content.ComponentName) top).flattenToShortString()).append(';').append(active).append(';').append(z).append('\n');
                }
                return sb.toString();
            }
            if (a[0].equals("audio")) return audio(a);
            if (a[0].equals("setting")) {
                // setting TABLA CLAVE [VALOR]: sin valor, borra el ajuste. El valor puede llevar espacios.
                String[] p = command.trim().split(" ", 4);
                return setting(p[1], p[2], p.length > 3 ? p[3] : null);
            }
            if (a[0].equals("start")) {
                android.graphics.Rect r = a.length >= 7 ? new android.graphics.Rect(Integer.parseInt(a[3]),
                        Integer.parseInt(a[4]), Integer.parseInt(a[5]), Integer.parseInt(a[6])) : null;
                return start(a[1], Integer.parseInt(a[2]), r);
            }
            if (a[0].equals("intent")) {
                // intent PANT L T R B URI: cualquier intent (ficha de una app, ajustes...) ya como
                // ventana. La URI va al final y puede llevar espacios.
                String[] p = command.trim().split(" ", 7);
                android.graphics.Rect r = new android.graphics.Rect(Integer.parseInt(p[2]),
                        Integer.parseInt(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5]));
                android.content.Intent i = android.content.Intent.parseUri(p[6], android.content.Intent.URI_INTENT_SCHEME);
                return startIntent(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK), Integer.parseInt(p[1]), r);
            }
            if (a[0].equals("move")) {
                // Solo mover o cambiar el tamano de una ventana que ya lo es, sin comprobaciones:
                // es lo que se manda en cada fotograma al arrastrarla.
                resize(atm, Integer.parseInt(a[1]), new android.graphics.Rect(Integer.parseInt(a[2]),
                        Integer.parseInt(a[3]), Integer.parseInt(a[4]), Integer.parseInt(a[5])));
                return "ok";
            }
            int id = Integer.parseInt(a[1]);
            Object task = null;
            for (Object r : roots) if (r.getClass().getField("taskId").getInt(r) == id) task = r;
            if (a[0].equals("close")) {
                // Primero se oculta (desaparece en el acto) y despues se cierra: si no, en una
                // pantalla de escritorio la animacion de cierre deja su contenido unos segundos.
                if (task != null) {
                    try {
                        Object hide = WCT.getConstructor().newInstance();
                        WCT.getMethod("setHidden", TOKEN, boolean.class).invoke(hide, token(task), true);
                        apply(hide);
                    } catch (Throwable ignored) {
                    }
                }
                atm.getClass().getMethod("removeTask", int.class).invoke(atm, id);
                return "ok";
            }
            if (task == null) return "ERR no existe la tarea " + id;
            Object token = token(task);
            int display = task.getClass().getField("displayId").getInt(task);
            Object wct = WCT.getConstructor().newInstance();
            switch (a[0]) {
                case "display": {
                    int to = Integer.parseInt(a[2]);
                    atm.getClass().getMethod("moveRootTaskToDisplay", int.class, int.class).invoke(atm, id, to);
                    if (to == 0 && modeOf(task) == 6) {
                        // De vuelta en la tablet deja de ser ventana: pantalla completa, como cualquier app.
                        Thread.sleep(200);
                        WCT.getMethod("setWindowingMode", TOKEN, int.class).invoke(wct, token, 0);
                        WCT.getMethod("setBounds", TOKEN, android.graphics.Rect.class).invoke(wct, token, new android.graphics.Rect());
                        apply(wct);
                    }
                    return "ok";
                }
                case "bounds":
                case "win": {
                    android.graphics.Rect r = new android.graphics.Rect(Integer.parseInt(a[2]), Integer.parseInt(a[3]),
                            Integer.parseInt(a[4]), Integer.parseInt(a[5]));
                    if (a[0].equals("win") && modeOf(task) != 6) {
                        // El cambio de modo se pide con unos limites un pixel distintos: el ajuste final
                        // va por resizeTask, que es lo que hace que el sistema recoloque de verdad.
                        android.graphics.Rect near = new android.graphics.Rect(r.left + 1, r.top + 1, r.right, r.bottom);
                        WCT.getMethod("setWindowingMode", TOKEN, int.class).invoke(wct, token, 6);
                        WCT.getMethod("setBounds", TOKEN, android.graphics.Rect.class).invoke(wct, token, near);
                        apply(wct);
                        for (int n = 0; n < 15; n++) {
                            Thread.sleep(100);
                            Object now = rootTask(atm, id);
                            if (now == null) return "ERR la tarea desaparecio";
                            if (modeOf(now) == 6) break;
                        }
                        Thread.sleep(250);
                    }
                    if (a[0].equals("win")) {
                        // Las ventanas flotantes de HyperOS van "siempre encima": convertidas en
                        // ventana normal, sin esto se quedaban delante de todas las demas aunque
                        // se pulsara otra.
                        Object conf = windowConf(rootTask(atm, id) != null ? rootTask(atm, id) : task);
                        boolean onTop = false;
                        try {
                            onTop = (Boolean) conf.getClass().getMethod("isAlwaysOnTop").invoke(conf);
                        } catch (Throwable ignored) {
                        }
                        if (onTop) {
                            Object clear = WCT.getConstructor().newInstance();
                            WCT.getMethod("setAlwaysOnTop", TOKEN, boolean.class).invoke(clear, token, false);
                            apply(clear);
                        }
                    }
                    resize(atm, id, r);
                    for (int n = 0; n < 2; n++) {
                        Thread.sleep(150);
                        Object now = rootTask(atm, id);
                        if (now == null) break;
                        if (r.equals(now.getClass().getField("bounds").get(now))) break;
                        resize(atm, id, r);
                    }
                    return "ok";
                }
                case "deskinit": {
                    WCT.getMethod("setFocusable", TOKEN, boolean.class).invoke(wct, token, false);
                    for (int n = roots.size() - 1; n >= 0; n--) {
                        Object r = roots.get(n);
                        if (r == task || r.getClass().getField("displayId").getInt(r) != display) continue;
                        int type = typeOf(r);
                        if (type == 2) {
                            WCT.getMethod("setHidden", TOKEN, boolean.class).invoke(wct, token(r), true);
                        } else if (type == 1 && r.getClass().getField("topActivity").get(r) != null) {
                            WCT.getMethod("reorder", TOKEN, boolean.class).invoke(wct, token(r), true);
                        }
                    }
                    break;
                }
                case "hide":
                    WCT.getMethod("setHidden", TOKEN, boolean.class).invoke(wct, token, true);
                    break;
                case "show":
                    // Primero deja de estar oculta y luego se trae con la transicion rapida: con
                    // un simple reorder, HyperOS a veces la deja invisible.
                    WCT.getMethod("setHidden", TOKEN, boolean.class).invoke(wct, token, false);
                    apply(wct);
                    if (quickFront(atm, id)) return "ok";
                    wct = WCT.getConstructor().newInstance();
                    WCT.getMethod("reorder", TOKEN, boolean.class).invoke(wct, token, true);
                    break;
                case "front":
                    if (quickFront(atm, id)) return "ok";
                    WCT.getMethod("reorder", TOKEN, boolean.class).invoke(wct, token, true);
                    break;
                case "mode":
                    WCT.getMethod("setWindowingMode", TOKEN, int.class).invoke(wct, token, Integer.parseInt(a[2]));
                    break;
                default:
                    return "ERR operacion desconocida";
            }
            apply(wct);
            return "ok";
        } catch (java.lang.reflect.InvocationTargetException e) {
            return "ERR " + e.getCause();
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    // --------------------------------------------------------- pantalla virtual

    /** Flags de VirtualDisplay (DisplayManager.VIRTUAL_DISPLAY_FLAG_*; casi todos @hide). */
    static final int VD_PUBLIC = 1;                  // visible para las apps: si no, es privada
    static final int VD_SECURE = 1 << 2;
    static final int VD_OWN_CONTENT_ONLY = 1 << 3;  // no duplica el contenido de la tablet
    static final int VD_SUPPORTS_TOUCH = 1 << 6;
    static final int VD_DECORATIONS = 1 << 9;       // como un monitor de verdad: admite overlays (barra)
    static final int VD_TRUSTED = 1 << 10;
    static final int VD_OWN_DISPLAY_GROUP = 1 << 11;
    static final int VD_ALWAYS_UNLOCKED = 1 << 12;
    static final int VD_TOUCH_FEEDBACK_DISABLED = 1 << 13;
    static final int VD_OWN_FOCUS = 1 << 14;
    static final int VD_DEVICE_DISPLAY_GROUP = 1 << 15;
    static final int VD_STEAL_TOP_FOCUS_DISABLED = 1 << 16;

    /** De mas completo a mas simple: el primero que acepte el sistema gana. */
    static final int[] VD_TIERS = {
            VD_PUBLIC | VD_OWN_CONTENT_ONLY | VD_SUPPORTS_TOUCH | VD_TRUSTED | VD_OWN_DISPLAY_GROUP |
                    VD_ALWAYS_UNLOCKED | VD_TOUCH_FEEDBACK_DISABLED | VD_OWN_FOCUS |
                    VD_DEVICE_DISPLAY_GROUP | VD_STEAL_TOP_FOCUS_DISABLED,
            VD_PUBLIC | VD_DECORATIONS | VD_OWN_CONTENT_ONLY | VD_SUPPORTS_TOUCH | VD_TRUSTED |
                    VD_ALWAYS_UNLOCKED | VD_TOUCH_FEEDBACK_DISABLED | VD_OWN_FOCUS |
                    VD_DEVICE_DISPLAY_GROUP | VD_STEAL_TOP_FOCUS_DISABLED,
            VD_PUBLIC | VD_OWN_CONTENT_ONLY | VD_SUPPORTS_TOUCH | VD_TRUSTED,
    };

    private static android.content.Context shellCtx;
    private static Object displayMgr;
    private static final java.util.Map<Integer, Object> VDISPLAYS =
            java.util.Collections.synchronizedMap(new java.util.HashMap<Integer, Object>());
    private static volatile android.os.Handler displayHandler;
    private static String vdFailure = "";
    private static int vdSerial = 0;

    /**
     * Hilo con Looper para las operaciones de pantalla: VirtualDisplay crea un Handler en el hilo
     * que la crea, y los hilos de binder del puente no tienen uno. Todo (crear DisplayManager,
     * crear, redimensionar, soltar) pasa por aqui.
     */
    private static void startDisplayThread() throws InterruptedException {
        final java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        Thread t = new Thread(() -> {
            android.os.Looper.prepare();
            displayHandler = new android.os.Handler(android.os.Looper.myLooper());
            ready.countDown();
            android.os.Looper.loop();
        }, "pantallas");
        t.setDaemon(true);
        t.start();
        ready.await(2, java.util.concurrent.TimeUnit.SECONDS);
    }

    /**
     * Crea una pantalla con contenido propio que se pinta en el Surface dado (un SurfaceView de
     * la app, normalmente). Solo el shell puede: una app normal no tiene CAPTURE_VIDEO_OUTPUT.
     * Tras crearla, el teclado en pantalla se queda en la tablet aunque el foco este alli.
     */
    private static String displayCmd(String command, Parcel data) {
        android.os.Handler h = displayHandler;
        if (h == null) return "ERR sin hilo de pantallas";
        final String[] out = new String[1];
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        boolean posted = h.post(() -> {
            try {
                out[0] = displayCmd0(command, data);
            } catch (Throwable t) {
                out[0] = "ERR " + t;
            } finally {
                done.countDown();
            }
        });
        if (!posted) return "ERR no se pudo encolar";
        try {
            if (!done.await(15, java.util.concurrent.TimeUnit.SECONDS)) return "ERR tiempo agotado";
        } catch (InterruptedException e) {
            return "ERR interrumpido";
        }
        String r = out[0] == null ? "ERR sin resultado" : out[0];
        if (!r.startsWith("ok")) System.out.println("smartdeck bridge: pantalla virtual: " + r);
        return r;
    }

    private static String displayCmd0(String command, Parcel data) {
        try {
            String[] a = command.trim().split(" ");
            if (a[0].equals("create")) {
                // Pantallas de una app anterior que murio sin soltarlas: no sirven y ocupan sitio.
                for (java.util.Map.Entry<Integer, Object> e :
                        new java.util.ArrayList<>(VDISPLAYS.entrySet())) {
                    try {
                        Object d = e.getValue().getClass().getMethod("getDisplay").invoke(e.getValue());
                        if (!(Boolean) d.getClass().getMethod("isValid").invoke(d)) {
                            try { e.getValue().getClass().getMethod("release").invoke(e.getValue()); } catch (Throwable ignored) {}
                            VDISPLAYS.remove(e.getKey());
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (VDISPLAYS.size() >= 4) return "ERR ya hay demasiadas pantallas";
                android.view.Surface s = (android.view.Surface)
                        data.readParcelable(android.view.Surface.class.getClassLoader());
                if (s == null || !s.isValid()) return "ERR surface invalida";
                int w = Integer.parseInt(a[1]), h = Integer.parseInt(a[2]), dpi = Integer.parseInt(a[3]);
                float hz = a.length > 4 ? Float.parseFloat(a[4]) : 0f;
                String name = "SmartDesk-" + (++vdSerial);
                Object vd = null;
                String flags = "";
                for (int f : VD_TIERS) {
                    vd = createViaConfig(name, w, h, dpi, s, f, hz);
                    if (vd == null) vd = createLegacy(name, w, h, dpi, s, f);
                    if (vd != null) { flags = "0x" + Integer.toHexString(f); break; }
                }
                if (vd == null) return "ERR el sistema no creo la pantalla (" + vdFailure + ")";
                vdFailure = "";
                Object d = vd.getClass().getMethod("getDisplay").invoke(vd);
                int id = (Integer) d.getClass().getMethod("getDisplayId").invoke(d);
                VDISPLAYS.put(id, vd);
                System.out.println("smartdeck bridge: pantalla virtual " + id + " " + w + "x" + h +
                        "@" + dpi + " flags " + flags);
                imePolicy(id, 1);
                return "ok " + id;
            }
            int id = Integer.parseInt(a[1]);
            Object vd = VDISPLAYS.get(id);
            if (a[0].equals("ime")) {
                // Politica de IME de cualquier pantalla (0 local, 1 teclado en la tablet, 2 oculto).
                imePolicy(id, a.length > 2 ? Integer.parseInt(a[2]) : 1);
                return "ok";
            }
            if (a[0].equals("release")) {
                if (vd != null) {
                    try { vd.getClass().getMethod("release").invoke(vd); } catch (Throwable ignored) {}
                    VDISPLAYS.remove(id);
                }
                if (touchDisplay == id) touchStop();
                return "ok";
            }
            if (vd == null) return "ERR no existe la pantalla " + id;
            if (a[0].equals("resize")) {
                vd.getClass().getMethod("resize", int.class, int.class, int.class)
                        .invoke(vd, Integer.parseInt(a[2]), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
                return "ok";
            }
            if (a[0].equals("surface")) {
                android.view.Surface s = (android.view.Surface)
                        data.readParcelable(android.view.Surface.class.getClassLoader());
                vd.getClass().getMethod("setSurface", android.view.Surface.class).invoke(vd, s);
                return "ok";
            }
            return "ERR orden desconocida";
        } catch (java.lang.reflect.InvocationTargetException e) {
            return "ERR " + e.getCause();
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    /** Creacion moderna (API 31+): VirtualDisplayConfig permite pedir el refresco. */
    private static Object createViaConfig(String name, int w, int h, int dpi,
                                          android.view.Surface s, int flags, float hz) {
        if (hz <= 0f) return null;
        try {
            Class<?> b = Class.forName("android.hardware.display.VirtualDisplayConfig$Builder");
            Object builder = b.getConstructor(String.class, int.class, int.class, int.class)
                    .newInstance(name, w, h, dpi);
            b.getMethod("setSurface", android.view.Surface.class).invoke(builder, s);
            b.getMethod("setFlags", int.class).invoke(builder, flags);
            b.getMethod("setRequestedRefreshRate", float.class).invoke(builder, hz);
            Object config = b.getMethod("build").invoke(builder);
            Class<?> configClass = Class.forName("android.hardware.display.VirtualDisplayConfig");
            Object dm = displayManager();
            for (java.lang.reflect.Method m : dm.getClass().getMethods()) {
                if (!m.getName().equals("createVirtualDisplay")) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 0 || p[0] != configClass) continue;
                return m.invoke(dm, fill(m, config));
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            vdFailure = String.valueOf(e.getCause());
        } catch (Throwable t) {
            vdFailure = String.valueOf(t);
        }
        return null;
    }

    /** Creacion antigua por si el sistema no conoce VirtualDisplayConfig. */
    private static Object createLegacy(String name, int w, int h, int dpi,
                                        android.view.Surface s, int flags) {
        try {
            Object dm = displayManager();
            for (java.lang.reflect.Method m : dm.getClass().getMethods()) {
                if (!m.getName().equals("createVirtualDisplay")) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length < 6 || p[0] != String.class) continue;
                Object[] args = new Object[p.length];
                args[0] = name;
                args[1] = w;
                args[2] = h;
                args[3] = dpi;
                args[4] = s;
                args[5] = flags;
                for (int k = 6; k < p.length; k++) args[k] = zero(p[k]);
                return m.invoke(dm, args);
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            vdFailure = String.valueOf(e.getCause());
        } catch (Throwable t) {
            vdFailure = String.valueOf(t);
        }
        return null;
    }

    /** [first] en la posicion 0 y el resto a cero o null, segun pida la firma. */
    private static Object[] fill(java.lang.reflect.Method m, Object first) {
        Class<?>[] p = m.getParameterTypes();
        Object[] args = new Object[p.length];
        for (int k = 0; k < p.length; k++) args[k] = k == 0 ? first : zero(p[k]);
        return args;
    }

    private static Object zero(Class<?> c) {
        if (c == int.class) return 0;
        if (c == long.class) return 0L;
        if (c == float.class) return 0f;
        if (c == boolean.class) return Boolean.FALSE;
        if (c == short.class) return (short) 0;
        if (c == byte.class) return (byte) 0;
        if (c == char.class) return (char) 0;
        return null;
    }

    /**
     * Contexto de sistema para un app_process sin app: un ActivityThread a mano que se presenta
     * como com.android.shell, que es la identidad a la que los gestores dan paso.
     */
    @SuppressLint("BlockedPrivateApi")
    private static synchronized android.content.Context shellContext() throws Exception {
        if (shellCtx != null) return shellCtx;
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = null;
        try {
            thread = at.getMethod("currentActivityThread").invoke(null);
        } catch (Throwable ignored) {
        }
        if (thread == null) {
            java.lang.reflect.Constructor<?> c = at.getDeclaredConstructor();
            c.setAccessible(true);
            thread = c.newInstance();
            java.lang.reflect.Field current = at.getDeclaredField("sCurrentActivityThread");
            current.setAccessible(true);
            current.set(null, thread);
            java.lang.reflect.Field systemThread = at.getDeclaredField("mSystemThread");
            systemThread.setAccessible(true);
            systemThread.setBoolean(thread, true);
            try {
                Class<?> cc = Class.forName("android.app.ConfigurationController");
                java.lang.reflect.Constructor<?> ctor =
                        cc.getDeclaredConstructor(Class.forName("android.app.ActivityThreadInternal"));
                ctor.setAccessible(true);
                java.lang.reflect.Field controller = at.getDeclaredField("mConfigurationController");
                controller.setAccessible(true);
                controller.set(thread, ctor.newInstance(thread));
            } catch (Throwable ignored) {
            }
        }
        android.content.Context system = (android.content.Context)
                at.getMethod("getSystemContext").invoke(thread);
        return shellCtx = new ShellCtx(system);
    }

    /** Contexto que dice ser el shell: los gestores comprueban paquete y uid juntos. */
    private static final class ShellCtx extends android.content.ContextWrapper {
        ShellCtx(android.content.Context base) { super(base); }

        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public android.content.Context getApplicationContext() { return this; }
        @Override public android.content.Context createPackageContext(String packageName, int flags) { return this; }
        @Override public android.content.AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
        }
    }

    private static synchronized Object displayManager() throws Exception {
        if (displayMgr != null) return displayMgr;
        android.content.Context ctx = shellContext();
        try {
            java.lang.reflect.Constructor<?> c = Class.forName("android.hardware.display.DisplayManager")
                    .getDeclaredConstructor(android.content.Context.class);
            c.setAccessible(true);
            displayMgr = c.newInstance(ctx);
        } catch (Throwable t) {
            displayMgr = ctx.getSystemService("display");
        }
        if (displayMgr == null) throw new IllegalStateException("sin DisplayManager");
        return displayMgr;
    }

    /**
     * Politica de IME: con 1 ("fallback") el teclado en pantalla se muestra en la tablet aunque
     * el foco este en la pantalla virtual. Sin esto se escribe sin ver nada.
     */
    private static void imePolicy(int displayId, int policy) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "window");
            Object wm = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, b);
            for (java.lang.reflect.Method m : wm.getClass().getMethods()) {
                if (!m.getName().equals("setDisplayImePolicy")) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2 || p[0] != int.class || p[1] != int.class) continue;
                m.invoke(wm, displayId, policy);
                return;
            }
        } catch (Throwable t) {
            System.out.println("smartdeck bridge: politica de IME para " + displayId + ": " + t);
        }
    }

    // ------------------------------------------------------------- inyeccion

    private static Object inputManager;   // InputManager o InputManagerGlobal
    private static java.lang.reflect.Method injectMethod;
    private static boolean injectThreeArgs;
    private static java.lang.reflect.Method setDisplayId;   // InputEvent.setDisplayId, @hide

    /** Inyecta un evento de la app en una pantalla (virtual o real). Si falla, se pierde ese evento. */
    private static void inject(int displayId, android.view.InputEvent ev) {
        if (displayId < 0) return;
        if (!injectBlocked) {
            try {
                synchronized (Daemon.class) {
                    if (injectMethod == null) initInjector();
                }
                if (setDisplayId != null) setDisplayId.invoke(ev, displayId);
                if (injectThreeArgs) injectMethod.invoke(inputManager, ev, 0, -1);
                else injectMethod.invoke(inputManager, ev, 0);
                return;
            } catch (java.lang.reflect.InvocationTargetException e) {
                // HyperOS sin "Depuracion USB (ajustes de seguridad)" niega inyectar al shell.
                if (!(e.getCause() instanceof SecurityException)) return;
                injectBlocked = true;
                System.out.println("smartdeck bridge: inyeccion denegada; toques por uinput");
            } catch (Throwable ignored) {
                return;
            }
        }
        touchFallback(displayId, ev);
    }

    // ------------------------------------------------- pantalla tactil virtual (sin inyeccion)

    /** El sistema no deja inyectar eventos al shell: se usa una pantalla tactil uinput. */
    private static volatile boolean injectBlocked;
    static final String TOUCH_PORT = "smartdeck/touch";
    private static java.lang.Process touch;
    private static java.io.OutputStream touchIn;
    private static int touchDisplay = -1, touchW, touchH;
    private static final int SLOTS = 10;
    private static int trackingSeq = 1;

    /** Teclas de Android que tambien sabe pulsar la pantalla tactil virtual (codigo Linux). */
    private static int linuxKey(int keyCode) {
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_BACK: return 158;
            case android.view.KeyEvent.KEYCODE_ESCAPE: return 1;
            case android.view.KeyEvent.KEYCODE_ENTER: return 28;
            case android.view.KeyEvent.KEYCODE_DEL: return 14;
            case android.view.KeyEvent.KEYCODE_TAB: return 15;
            case android.view.KeyEvent.KEYCODE_DPAD_UP: return 103;
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN: return 108;
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT: return 105;
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT: return 106;
            default: return -1;
        }
    }

    private static final int[] TOUCH_KEYS = {330, 158, 1, 28, 14, 15, 103, 108, 105, 106};

    /** Crea (o rehace al cambiar de pantalla o de tamano) la pantalla tactil de [displayId]. */
    private static synchronized boolean touchFor(int displayId) {
        int w, h;
        String uid;
        try {
            android.view.Display d = ((android.hardware.display.DisplayManager) displayManager()).getDisplay(displayId);
            if (d == null) return false;
            android.graphics.Point p = new android.graphics.Point();
            d.getRealSize(p);
            w = p.x;
            h = p.y;
            uid = (String) d.getClass().getMethod("getUniqueId").invoke(d);
        } catch (Throwable t) {
            System.out.println("smartdeck bridge: tactil virtual: " + t);
            return false;
        }
        if (touch != null && touch.isAlive() && touchDisplay == displayId && touchW == w && touchH == h) return true;
        touchStop();
        // La asociacion va antes del alta: el dispositivo nace ya atado a esa pantalla.
        String err = associate(true, TOUCH_PORT, uid);
        if (err != null) System.out.println("smartdeck bridge: tactil virtual -> " + uid + ": " + err);
        try {
            touch = new ProcessBuilder("uinput", "-").redirectErrorStream(true).start();
            CHILDREN.add(touch);
            touchIn = touch.getOutputStream();
            final InputStream out = touch.getInputStream();
            Thread drain = new Thread(() -> {
                try {
                    byte[] buf = new byte[1024];
                    while (out.read(buf) > 0) { /* se descarta */ }
                } catch (Exception ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();
            StringBuilder keys = new StringBuilder();
            for (int i = 0; i < TOUCH_KEYS.length; i++) keys.append(i > 0 ? "," : "").append(TOUCH_KEYS[i]);
            // 100 EVBIT (EV_KEY, EV_ABS), 101 KEYBIT, 103 ABSBIT (slot, x, y, tracking id), 110 PROPBIT (directa).
            String register = "{\"id\":2,\"command\":\"register\",\"name\":\"SmartDeck Touch\","
                    + "\"vid\":6353,\"pid\":20002,\"bus\":\"usb\",\"port\":\"" + TOUCH_PORT + "\","
                    + "\"configuration\":[{\"type\":100,\"data\":[1,3]},"
                    + "{\"type\":101,\"data\":[" + keys + "]},"
                    + "{\"type\":103,\"data\":[47,53,54,57]},"
                    + "{\"type\":110,\"data\":[1]}],"
                    + "\"abs_info\":["
                    + "{\"code\":47,\"info\":{\"value\":0,\"minimum\":0,\"maximum\":" + (SLOTS - 1) + ",\"fuzz\":0,\"flat\":0,\"resolution\":0}},"
                    + "{\"code\":53,\"info\":{\"value\":0,\"minimum\":0,\"maximum\":" + (w - 1) + ",\"fuzz\":0,\"flat\":0,\"resolution\":0}},"
                    + "{\"code\":54,\"info\":{\"value\":0,\"minimum\":0,\"maximum\":" + (h - 1) + ",\"fuzz\":0,\"flat\":0,\"resolution\":0}},"
                    + "{\"code\":57,\"info\":{\"value\":0,\"minimum\":0,\"maximum\":65535,\"fuzz\":0,\"flat\":0,\"resolution\":0}}]}\n";
            touchIn.write(register.getBytes("UTF-8"));
            touchIn.flush();
            touchDisplay = displayId;
            touchW = w;
            touchH = h;
            // Android tarda un poco en dar de alta el dispositivo: el primer toque se perderia.
            Thread.sleep(300);
            System.out.println("smartdeck bridge: tactil virtual en " + displayId + " (" + w + "x" + h + ")");
            return true;
        } catch (Throwable t) {
            System.out.println("smartdeck bridge: tactil virtual: " + t);
            touchStop();
            return false;
        }
    }

    private static synchronized void touchStop() {
        try {
            if (touchIn != null) touchIn.close();
        } catch (Exception ignored) {
        }
        if (touch != null) touch.destroy();
        touch = null;
        touchIn = null;
        touchDisplay = -1;
    }

    private static synchronized void touchEvents(java.util.List<Integer> ev) {
        if (touchIn == null || ev.isEmpty()) return;
        StringBuilder sb = new StringBuilder("{\"id\":2,\"command\":\"inject\",\"events\":[");
        for (int i = 0; i < ev.size(); i++) sb.append(i > 0 ? "," : "").append(ev.get(i));
        sb.append("]}\n");
        try {
            touchIn.write(sb.toString().getBytes("UTF-8"));
            touchIn.flush();
        } catch (Exception e) {
            touchStop();
        }
    }

    /** Traduce el evento de la app a eventos multitactiles de Linux para la pantalla tactil virtual. */
    private static void touchFallback(int displayId, android.view.InputEvent ev) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (ev instanceof android.view.KeyEvent) {
            android.view.KeyEvent k = (android.view.KeyEvent) ev;
            int code = linuxKey(k.getKeyCode());
            if (code < 0 || k.getRepeatCount() > 0) return;
            if (!touchFor(displayId)) return;
            add(out, 1, code, k.getAction() == android.view.KeyEvent.ACTION_DOWN ? 1 : 0);
            add(out, 0, 0, 0);
            touchEvents(out);
            return;
        }
        if (!(ev instanceof android.view.MotionEvent)) return;
        android.view.MotionEvent m = (android.view.MotionEvent) ev;
        // Solo el dedo: raton y teclado fisicos ya van asociados a la pantalla por su cuenta.
        if (!m.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)) return;
        int action = m.getActionMasked();
        // El tamano de la pantalla solo se vuelve a mirar al empezar cada toque.
        boolean fresh = action == android.view.MotionEvent.ACTION_DOWN || touchDisplay != displayId || touchIn == null;
        if (fresh && !touchFor(displayId)) return;
        int index = m.getActionIndex();
        switch (action) {
            case android.view.MotionEvent.ACTION_DOWN:
            case android.view.MotionEvent.ACTION_POINTER_DOWN: {
                int slot = m.getPointerId(index) % SLOTS;
                add(out, 3, 47, slot);
                add(out, 3, 57, trackingSeq++ & 0xFFFF);
                add(out, 3, 53, clamp(m.getX(index), touchW));
                add(out, 3, 54, clamp(m.getY(index), touchH));
                if (action == android.view.MotionEvent.ACTION_DOWN) add(out, 1, 330, 1);
                break;
            }
            case android.view.MotionEvent.ACTION_MOVE:
                for (int i = 0; i < m.getPointerCount(); i++) {
                    add(out, 3, 47, m.getPointerId(i) % SLOTS);
                    add(out, 3, 53, clamp(m.getX(i), touchW));
                    add(out, 3, 54, clamp(m.getY(i), touchH));
                }
                break;
            case android.view.MotionEvent.ACTION_POINTER_UP:
                add(out, 3, 47, m.getPointerId(index) % SLOTS);
                add(out, 3, 57, -1);
                break;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                for (int i = 0; i < m.getPointerCount(); i++) {
                    add(out, 3, 47, m.getPointerId(i) % SLOTS);
                    add(out, 3, 57, -1);
                }
                add(out, 1, 330, 0);
                break;
            default:
                return;
        }
        add(out, 0, 0, 0);
        touchEvents(out);
    }

    private static void add(java.util.List<Integer> out, int type, int code, int value) {
        out.add(type);
        out.add(code);
        out.add(value);
    }

    private static int clamp(float v, int size) {
        return Math.max(0, Math.min(size - 1, Math.round(v)));
    }

    private static void initInjector() throws Exception {
        try {
            setDisplayId = Class.forName("android.view.InputEvent").getMethod("setDisplayId", int.class);
        } catch (Throwable ignored) {
        }
        Object target = null;
        try {
            target = shellContext().getSystemService("input");
        } catch (Throwable ignored) {
        }
        if (target == null) {
            Class<?> g = Class.forName("android.hardware.input.InputManagerGlobal");
            target = g.getMethod("getInstance").invoke(null);
        }
        inputManager = target;
        Class<?> evClass = Class.forName("android.view.InputEvent");
        for (java.lang.reflect.Method m : target.getClass().getMethods()) {
            if (!m.getName().equals("injectInputEvent")) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 2 && p[0] == evClass && p[1] == int.class) {
                injectMethod = m;
                injectThreeArgs = false;
                return;
            }
        }
        for (java.lang.reflect.Method m : target.getClass().getMethods()) {
            if (!m.getName().equals("injectInputEvent")) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3 && p[0] == evClass && p[1] == int.class && p[2] == int.class) {
                injectMethod = m;
                injectThreeArgs = true;
                return;
            }
        }
        throw new IllegalStateException("sin injectInputEvent");
    }

    /**
     * Libera el filtro de API oculta de este proceso (la "meta reflexion" que tambien usa
     * Shizuku): el puente habla con API interna por reflexion y asi ninguna version se pone
     * quisquillosa con el paquete desde el que se carga.
     */
    private static void exemptHiddenApis() {
        try {
            java.lang.reflect.Method forName = Class.class.getDeclaredMethod("forName", String.class);
            java.lang.reflect.Method getDeclared = Class.class
                    .getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
            Class<?> vmRuntime = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            java.lang.reflect.Method getRuntime = (java.lang.reflect.Method)
                    getDeclared.invoke(vmRuntime, "getRuntime", new Class<?>[0]);
            java.lang.reflect.Method setExemptions = (java.lang.reflect.Method) getDeclared
                    .invoke(vmRuntime, "setHiddenApiExemptions", new Class<?>[]{String[].class});
            setExemptions.invoke(getRuntime.invoke(null), new Object[]{new String[]{"L"}});
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ entrada

    /**
     * Asocia un dispositivo de entrada (por puerto o por descriptor) a una pantalla, de modo
     * que su puntero nativo aparezca en ella. Con [display] vacio se quita la asociacion y el
     * puntero vuelve a la pantalla de la tablet. Devuelve null si fue bien, o el error.
     */
    private static String associate(boolean byPort, String device, String display) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "input");
            Object im = Class.forName("android.hardware.input.IInputManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, b);
            boolean remove = display == null || display.isEmpty();
            String name = (remove ? "remove" : "add") + "UniqueIdAssociationBy" + (byPort ? "Port" : "Descriptor");
            if (remove) {
                im.getClass().getMethod(name, String.class).invoke(im, device);
            } else {
                im.getClass().getMethod(name, String.class, String.class).invoke(im, device, display);
            }
            return null;
        } catch (java.lang.reflect.InvocationTargetException e) {
            return String.valueOf(e.getCause());
        } catch (Throwable t) {
            return String.valueOf(t);
        }
    }

    private static java.lang.Process pad;
    private static java.io.OutputStream padIn;

    /**
     * Crea un raton virtual con la herramienta uinput del sistema. Para Android es un raton
     * real: dibuja su propio cursor y admite clic, clic derecho y rueda.
     */
    private static synchronized String padStart() {
        if (pad != null && pad.isAlive()) return null;
        try {
            pad = new ProcessBuilder("uinput", "-").redirectErrorStream(true).start();
            CHILDREN.add(pad);
            padIn = pad.getOutputStream();
            final InputStream out = pad.getInputStream();
            Thread drain = new Thread(() -> {
                try {
                    byte[] buf = new byte[1024];
                    while (out.read(buf) > 0) { /* se descarta */ }
                } catch (Exception ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();
            // 100/101/102 = UI_SET_EVBIT/KEYBIT/RELBIT. EV_KEY, EV_REL; botones izq/der/medio; X, Y, rueda, rueda horizontal.
            String register = "{\"id\":1,\"command\":\"register\",\"name\":\"SmartDeck Touchpad\","
                    + "\"vid\":6353,\"pid\":20001,\"bus\":\"usb\",\"port\":\"" + PAD_PORT + "\","
                    + "\"configuration\":[{\"type\":100,\"data\":[1,2]},"
                    + "{\"type\":101,\"data\":[272,273,274]},"
                    + "{\"type\":102,\"data\":[0,1,8,6]}]}\n";
            padIn.write(register.getBytes("UTF-8"));
            padIn.flush();
            return null;
        } catch (Throwable t) {
            pad = null;
            padIn = null;
            return String.valueOf(t);
        }
    }

    /** Eventos crudos de Linux en ternas (tipo, codigo, valor). */
    private static synchronized void padEvents(int[] events) {
        if (padIn == null || events == null || events.length == 0) return;
        StringBuilder sb = new StringBuilder("{\"id\":1,\"command\":\"inject\",\"events\":[");
        for (int i = 0; i < events.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(events[i]);
        }
        sb.append("]}\n");
        try {
            padIn.write(sb.toString().getBytes("UTF-8"));
            padIn.flush();
        } catch (Exception e) {
            padStop();
        }
    }

    private static synchronized void padStop() {
        try {
            if (padIn != null) padIn.close();
        } catch (Exception ignored) {
        }
        if (pad != null) pad.destroy();
        pad = null;
        padIn = null;
    }

    // ------------------------------------------------------------------ ventanas fijas

    /*
     * Android oculta las capas flotantes de las apps (TYPE_APPLICATION_OVERLAY) mientras esta a
     * la vista una ventana que lo pide: Ajustes (Sobre la tablet, por ejemplo), el instalador,
     * los permisos, los dialogos de huella. Solo oculta las de tipo "alerta del sistema"; las de
     * otros tipos de sistema no. Una app normal no puede crear esas otras, pero el permiso lo
     * mira WMS sobre quien hace la llamada de alta, no sobre la sesion: si el alta la hace el
     * puente (shell, con INTERNAL_SYSTEM_WINDOW) en nombre de la ventana de la app, la ventana
     * queda de un tipo que nadie oculta. Todo lo demas (dibujar, cambiar tamano, toques, quitarla)
     * sigue yendo directo de la app a WMS. Aqui solo se reenvia esa llamada, byte a byte.
     */

    private static String sessionCodes() {
        try {
            Class<?> stub = Class.forName("android.view.IWindowSession$Stub");
            StringBuilder out = new StringBuilder();
            for (String name : new String[]{"TRANSACTION_addToDisplay", "TRANSACTION_addToDisplayAsUser",
                    "TRANSACTION_addToDisplayWithoutInputChannel"}) {
                try {
                    java.lang.reflect.Field f = stub.getDeclaredField(name);
                    f.setAccessible(true);
                    if (out.length() > 0) out.append(' ');
                    out.append(f.getInt(null));
                } catch (NoSuchFieldException ignored) {
                }
            }
            return out.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Datos: sesion de la app, codigo y la llamada original. Respuesta: 1 + la respuesta original, o 0. */
    private static void sessionAdd(Parcel data, Parcel reply) {
        Parcel call = Parcel.obtain();
        Parcel answer = Parcel.obtain();
        try {
            IBinder session = data.readStrongBinder();
            int code = data.readInt();
            call.appendFrom(data, data.dataPosition(), data.dataAvail());
            call.setDataPosition(0);
            session.transact(code, call, answer, 0);
            reply.writeInt(1);
            reply.appendFrom(answer, 0, answer.dataSize());
            // Para el registro: excepcion (0 si no hubo) y resultado del alta (negativo = rechazada).
            answer.setDataPosition(0);
            int ex = answer.readInt();
            log("ventana fija: alta " + (ex == 0 ? "resultado " + answer.readInt() : "con excepcion " + ex));
        } catch (Throwable t) {
            reply.writeInt(0);
            log("ventana fija: no se pudo dar de alta (" + t + ")");
        } finally {
            call.recycle();
            answer.recycle();
        }
    }

    // ------------------------------------------------------------------ transiciones rapidas

    /*
     * HyperOS anima las aperturas y los cambios de ventana del escritorio con su propio gestor,
     * que en estas pantallas falla: al abrir una app oculta el fondo del escritorio un par de
     * fotogramas (parpadeo negro), y al traer una ventana al frente o recuperarla tras minimizar
     * a veces la deja invisible aunque el sistema la da por visible. Cuando el puente abre o trae
     * una ventana pasa su propia "transicion remota": aplica el estado inicial tal cual, sin
     * animacion, y la da por terminada en el acto. Probado en la tablet: cero fotogramas negros
     * y las ventanas siempre a la vista.
     */
    private static final IBinder QUICK = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            // 1 startAnimation, 2 mergeAnimation: (token, info, transaccion, [destino], aviso de fin).
            if (code != 1 && code != 2) return true;
            try {
                data.enforceInterface("android.window.IRemoteTransition");
                data.readStrongBinder();
                if (data.readInt() != 0) transitionInfoCreator().createFromParcel(data);
                android.view.SurfaceControl.Transaction t = data.readInt() != 0
                        ? android.view.SurfaceControl.Transaction.CREATOR.createFromParcel(data) : null;
                if (code == 2) data.readStrongBinder();
                IBinder done = data.readStrongBinder();
                // Sincrono: si el aviso de fin llegara antes que el estado inicial, la ventana se
                // quedaria colgando fuera de la pantalla (lo hace la propia transicion al acabar).
                if (t != null) android.view.SurfaceControl.Transaction.class.getMethod("apply", boolean.class).invoke(t, true);
                if (done != null) {
                    Parcel p = Parcel.obtain();
                    Parcel r = Parcel.obtain();
                    try {
                        p.writeInterfaceToken("android.window.IRemoteTransitionFinishedCallback");
                        p.writeInt(0);
                        p.writeInt(0);
                        done.transact(1, p, r, 0);
                    } finally {
                        p.recycle();
                        r.recycle();
                    }
                }
            } catch (Throwable e) {
                log("transicion rapida: " + e);
            }
            return true;
        }
    };

    private static android.os.Parcelable.Creator<?> transitionInfoCreator;

    private static android.os.Parcelable.Creator<?> transitionInfoCreator() throws Exception {
        if (transitionInfoCreator == null) {
            transitionInfoCreator = (android.os.Parcelable.Creator<?>)
                    Class.forName("android.window.TransitionInfo").getField("CREATOR").get(null);
        }
        return transitionInfoCreator;
    }

    /** Opciones de inicio con la transicion rapida; si el sistema no la admite, las normales. */
    private static android.app.ActivityOptions quickOptions() {
        try {
            Object remote = Class.forName("android.window.IRemoteTransition$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, QUICK);
            Class<?> type = Class.forName("android.window.IRemoteTransition");
            Object rt = Class.forName("android.window.RemoteTransition")
                    .getConstructor(type, String.class).newInstance(remote, "smartdeck");
            return (android.app.ActivityOptions) android.app.ActivityOptions.class
                    .getMethod("makeRemoteTransition", rt.getClass()).invoke(null, rt);
        } catch (Throwable t) {
            log("transicion rapida no disponible: " + t);
            return android.app.ActivityOptions.makeBasic();
        }
    }

    /** Trae una tarea al frente con la transicion rapida. Devuelve false si no se pudo. */
    private static boolean quickFront(Object atm, int id) {
        try {
            Object res = atm.getClass().getMethod("startActivityFromRecents", int.class, Bundle.class)
                    .invoke(atm, id, quickOptions().toBundle());
            if (!(res instanceof Integer && (Integer) res >= 0 && (Integer) res < 100)) return false;
            // En una pantalla que no es la de la tablet el sistema la pone delante y le da las
            // teclas, pero no la apunta como app enfocada: la barra la seguiria viendo de fondo.
            try {
                atm.getClass().getMethod("setFocusedTask", int.class).invoke(atm, id);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            log("traer al frente " + id + ": " + t);
            return false;
        }
    }

    // ------------------------------------------------------------------ gesto de la Lupa (monitor)

    /*
     * Leer los toques con getevent no basta para que el gesto se sienta nativo: el launcher
     * tambien recibe el deslizamiento y, si empezo sobre un icono, al soltar lo cuenta como clic
     * y se ve un instante la animacion de abrir la app. Los gestos del sistema (atras, inicio)
     * lo evitan con un "monitor de gestos": recibe los toques de la pantalla a la vez que las
     * ventanas y, cuando reconoce el gesto, se los quita (pilferPointers). La ventana que los
     * tenia recibe una cancelacion, asi que el icono se suelta sin abrir nada.
     *
     * Un clic es una pulsacion corta sin desplazamiento; el gesto de la Lupa es pulsar, arrastrar
     * en vertical y soltar. Asi que el toque se quita en cuanto el dedo se ha desplazado en
     * vertical y deprisa unos milimetros (STEAL_FRACTION de la pantalla), mucho antes de soltar:
     * el launcher nunca llega a ver un clic. Para no tener que preguntar nada al sistema en ese
     * momento, se lleva precalculado si el launcher tiene el foco (ver refreshFocus); con la
     * cortina de avisos, recientes, la Lupa o una app encima no se toca ningun toque.
     */

    /** Desplazamiento vertical (fraccion del alto) a partir del cual el toque deja de ser un clic. */
    private static final float STEAL_FRACTION = 0.04f;
    /** Tiempo maximo para llegar a ese desplazamiento: mas lento es arrastrar, no el gesto. */
    private static final long STEAL_MS = 300;
    /** Desplazamiento con el que la Lupa sale ya con el dedo abajo, y el minimo al soltar. */
    private static final float SHOW_FRACTION = 0.13f;
    private static final float RELEASE_FRACTION = 0.06f;

    /** Lo que la app cuenta del gesto (orden "gesture" de wm). Hasta recibirlo, no se toca nada. */
    private static volatile boolean gestureArmed, gestureDown, gestureUp, homeShown, lupaShown;
    private static volatile String homePkg = "";
    /** El launcher tiene el foco; precalculado para decidir sin esperas (ver refreshFocus). */
    private static volatile boolean homeFocused = true;
    /** El monitor esta en marcha: entonces el deslizamiento en pantalla lo avisa el, no getevent. */
    private static volatile boolean monitorOk;
    private static volatile Object gestureMonitor;
    private static volatile Object gestureReceiver;
    private static volatile Method pilferMethod;
    private static boolean monitorStarted;
    private static final java.util.concurrent.ScheduledExecutorService gestureWorker =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "gesto-lupa");
                t.setDaemon(true);
                return t;
            });

    // Estado del gesto en curso; solo lo toca el hilo del monitor.
    private static boolean gTracking, gStolen, gSent;
    private static long gDownTime;
    private static float gx0, gy0;
    private static int gWidth = 1, gHeight = 1;

    /**
     * "gesture ABAJO ARRIBA INICIO PAQUETE LUPA": sentidos activos (1/0), launcher en su
     * pantalla de inicio (1/0), su paquete ("-" si no se sabe) y si la Lupa esta abierta (1/0).
     */
    private static String gestureConfig(String[] a) {
        if (a.length < 4) return "ERR uso: gesture abajo arriba inicio [paquete] [lupa]";
        gestureDown = a[1].equals("1");
        gestureUp = a[2].equals("1");
        homeShown = a[3].equals("1");
        if (a.length >= 5) homePkg = a[4].equals("-") ? "" : a[4];
        if (a.length >= 6) lupaShown = a[5].equals("1");
        gestureArmed = true;
        synchronized (Daemon.class) {
            if (!monitorStarted) {
                monitorStarted = true;
                startGestureMonitor();
            }
        }
        refreshFocus(0);
        refreshFocus(700); // tras una transicion (abrir o cerrar algo) el foco tarda un poco en asentarse
        if (guardAllowed == null) gestureWorker.execute(Daemon::checkGuardAllowed);
        return monitorOk ? "ok" : "ok sin monitor";
    }

    private static Object inputManager() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "input");
        return Class.forName("android.hardware.input.IInputManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, b);
    }

    /** Lee el canal del monitor en un hilo propio; avisa por el registro si el sistema no lo da. */
    private static void startGestureMonitor() {
        final java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        Thread t = new Thread(() -> {
            try {
                android.os.Looper.prepare();
                Object im = inputManager();
                Object monitor = null;
                for (Method m : im.getClass().getMethods()) {
                    if (!m.getName().equals("monitorGestureInput")) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 3) monitor = m.invoke(im, new Binder(), "smartdeck-lupa", 0);
                    else if (p.length == 2) monitor = m.invoke(im, "smartdeck-lupa", 0);
                    if (monitor != null) break;
                }
                if (monitor == null) throw new IllegalStateException("monitorGestureInput no disponible");
                android.view.InputChannel channel = (android.view.InputChannel)
                        monitor.getClass().getMethod("getInputChannel").invoke(monitor);
                gestureMonitor = monitor;
                gestureReceiver = new GestureReceiver(channel, android.os.Looper.myLooper());
                monitorOk = true;
                System.out.println("smartdeck bridge: monitor de gestos en marcha");
                ready.countDown();
                android.os.Looper.loop();
            } catch (Throwable e) {
                Throwable cause = e instanceof java.lang.reflect.InvocationTargetException ? e.getCause() : e;
                System.out.println("smartdeck bridge: sin monitor de gestos (" + cause + "); se usa getevent");
            } finally {
                monitorOk = false;
                ready.countDown();
            }
        }, "monitor-gestos");
        t.setDaemon(true);
        t.start();
        try {
            ready.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private static final class GestureReceiver extends android.view.InputEventReceiver {
        GestureReceiver(android.view.InputChannel channel, android.os.Looper looper) {
            super(channel, looper);
        }

        @Override
        public void onInputEvent(android.view.InputEvent event) {
            try {
                if (event instanceof android.view.MotionEvent) onGestureMotion((android.view.MotionEvent) event);
            } catch (Throwable ignored) {
            } finally {
                // Un monitor no consume nada: las ventanas reciben el mismo toque a la vez.
                finishInputEvent(event, false);
            }
        }
    }

    // ------------------------------------------------------------------ borde de la tablet (raton)

    /** Borde de la tablet que lleva al monitor y que vigila el puente: 0 ninguno, 1 arriba, 2 abajo, 3 izquierda, 4 derecha. */
    private static volatile int edgeSide;
    private static long lastEdgeHit, edgeSizeAt;
    private static int edgeHeight = 1, edgeWidth = 1;

    /**
     * "edge top|bottom|none". Arriba y abajo de la tablet estan la barra de estado y la de gestos,
     * que quedan por encima de cualquier capa de una app y se quedarian el raton; el monitor de
     * gestos, en cambio, recibe el puntero de toda la pantalla.
     */
    private static String edgeConfig(String[] a) {
        String side = a.length < 2 ? "" : a[1];
        edgeSide = side.equals("top") ? 1 : side.equals("bottom") ? 2 : side.equals("left") ? 3 : side.equals("right") ? 4 : 0;
        synchronized (Daemon.class) {
            if (!monitorStarted) {
                monitorStarted = true;
                startGestureMonitor();
            }
        }
        return monitorOk ? "ok" : "ok sin monitor";
    }

    /** Raton (o panel tactil de la funda) en la tablet: si toca el borde del monitor, avisa a la app. */
    private static boolean onPointerMotion(android.view.MotionEvent ev) {
        // El panel tactil de la funda mueve el puntero como un raton (origen MOUSE o TOUCHPAD);
        // la pantalla tactil y el lapiz tienen otros origenes y siguen hacia el gesto.
        boolean pointer = ev.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                || ev.isFromSource(android.view.InputDevice.SOURCE_TOUCHPAD);
        if (!pointer) return false;
        int side = edgeSide;
        if (side == 0) return true;
        int action = ev.getActionMasked();
        if (action != android.view.MotionEvent.ACTION_HOVER_MOVE && action != android.view.MotionEvent.ACTION_MOVE) return true;
        android.view.InputDevice dev = ev.getDevice();
        if (dev != null && dev.getName() != null && dev.getName().contains("SmartDeck")) return true; // el panel tactil propio
        float x = ev.getX(), y = ev.getY();
        long t = android.os.SystemClock.uptimeMillis();
        if (t - edgeSizeAt > 2000) { // el tamano cambia al girar; no hace falta mirarlo en cada evento
            int[] size = displaySize();
            edgeWidth = size[0];
            edgeHeight = size[1];
            edgeSizeAt = t;
        }
        boolean hit;
        switch (side) {
            case 1: hit = y <= 1f; break;
            case 2: hit = y >= edgeHeight - 2f; break;
            case 3: hit = x <= 1f; break;
            default: hit = x >= edgeWidth - 2f; break;
        }
        if (!hit) return true;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastEdgeHit < 900) return true;
        lastEdgeHit = now;
        IBinder app = appBinder;
        if (app == null) return true;
        Parcel data = Parcel.obtain();
        try {
            data.writeString("edge");
            app.transact(TX_HOTKEY, data, null, IBinder.FLAG_ONEWAY);
        } catch (Exception ignored) {
        } finally {
            data.recycle();
        }
        return true;
    }

    private static void onGestureMotion(android.view.MotionEvent ev) {
        // El puntero del raton no es un gesto: solo sirve para el borde que lleva al monitor.
        if (onPointerMotion(ev)) return;
        switch (ev.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN: {
                gStolen = false;
                gSent = false;
                gTracking = gestureArmed && homeShown && !lupaShown && homeFocused && (gestureDown || gestureUp)
                        && ev.getToolType(0) == android.view.MotionEvent.TOOL_TYPE_FINGER;
                if (!gTracking) return;
                int[] size = displaySize();
                gWidth = size[0];
                gHeight = size[1];
                gx0 = ev.getX();
                gy0 = ev.getY();
                gDownTime = ev.getEventTime();
                // No los que nacen en la barra de estado o en la de navegacion.
                float fy = gy0 / gHeight;
                if (fy < 0.07f || fy > 0.90f) {
                    gTracking = false;
                    return;
                }
                // La guarda se pone ya, pero permisiva: decide en el momento en que el launcher
                // pida abrir algo, segun cuanto se haya desplazado el dedo (ver GUARD).
                liveDx = 0;
                liveDy = 0;
                liveHeight = gHeight;
                liveDown = true;
                guardKeep(5000);
                return;
            }
            case android.view.MotionEvent.ACTION_POINTER_DOWN:
                if (!gStolen) stopTracking(); // dos dedos: no es la Lupa
                return;
            case android.view.MotionEvent.ACTION_MOVE: {
                if (!gTracking) return;
                long dt = ev.getEventTime() - gDownTime;
                float x = ev.getX(), y = ev.getY();
                float dx = Math.abs(x - gx0), dy = y - gy0, ady = Math.abs(dy);
                liveDx = dx;
                liveDy = ady;
                if (!gStolen) {
                    if (dt > STEAL_MS) {
                        stopTracking(); // arrastre lento: no es el gesto
                        return;
                    }
                    // Aun puede ser un clic (o el principio de otra cosa): se deja pasar.
                    if (ady < gHeight * STEAL_FRACTION || ady < dx * 2.2f) return;
                    boolean upward = dy < 0;
                    // Hacia arriba no valen los que empiezan arriba del todo: ahi van los avisos flotantes.
                    if ((upward ? !gestureUp : !gestureDown) || (upward && gy0 < gHeight * 0.15f)) {
                        stopTracking();
                        return;
                    }
                    // Primero el bloqueo (que ninguna app arranque), despues quitar el toque: si el
                    // launcher abre algo al recibir la cancelacion, ya no puede.
                    blockUntil = android.os.SystemClock.uptimeMillis() + 5000;
                    if (!pilfer()) {
                        blockUntil = 0;
                        stopTracking();
                        return;
                    }
                    gStolen = true;
                    log("gesto: toque quitado al launcher a los " + dt + " ms (" + (int) (ady * 100 / gHeight) + " % de recorrido)");
                }
                if (!gSent && ady >= gHeight * SHOW_FRACTION && ady >= dx * 1.5f) send(x, y, dt);
                return;
            }
            case android.view.MotionEvent.ACTION_UP: {
                if (gTracking && gStolen && !gSent) {
                    // Gesto corto pero ya quitado al launcher: si fue un deslizamiento, sale la Lupa.
                    long dt = ev.getEventTime() - gDownTime;
                    float x = ev.getX(), y = ev.getY();
                    if (Math.abs(y - gy0) >= gHeight * RELEASE_FRACTION && dt <= 600) send(x, y, dt);
                }
                // El launcher abre la app al soltar (o justo despues): el bloqueo dura un poco mas.
                fingerLifted();
                gTracking = false;
                if (homeShown) refreshFocus(500);
                return;
            }
            case android.view.MotionEvent.ACTION_CANCEL:
                fingerLifted();
                gTracking = false;
                if (homeShown) refreshFocus(500);
                return;
            default:
        }
    }

    // ------------------------------------------------------------------ guarda de arranques

    /*
     * Quitar el toque basta para los iconos sueltos, pero algunos elementos del launcher (los
     * iconos visibles de una carpeta grande, por ejemplo) abren su app por otra via, aunque
     * reciban la cancelacion. Para que ningun clic se cuele, mientras dura el gesto de la Lupa (y
     * un momento despues de soltar) el puente le dice a Android que no arranque ninguna app:
     * IActivityController, lo mismo que usa "am monitor". Se quita en cuanto acaba la ventana.
     * Si el sistema ya tuviera otro vigilante de arranques puesto, no se toca (se pisaria).
     */

    private static final String CONTROLLER = "android.app.IActivityController";
    private static final long GUARD_AFTER_UP_MS = 700;
    /** Desplazamiento vertical (fraccion del alto) a partir del cual un toque ya no es un clic. */
    private static final float DRAG_FRACTION = 0.015f;
    /** Bloqueo seguro: el gesto ya se reconocio (y un momento tras soltar). */
    private static volatile long blockUntil;
    /** Hasta cuando sigue puesta la guarda (aunque no bloquee). */
    private static volatile long guardKeepUntil;
    private static volatile boolean guardInstalled;
    /** Dedo abajo en un posible gesto, y cuanto se ha desplazado: lo consulta la guarda. */
    private static volatile boolean liveDown;
    private static volatile float liveDx, liveDy;
    private static volatile int liveHeight = 1;
    /** null = aun no se sabe si se puede usar; se mira una vez (ver checkGuardAllowed). */
    private static volatile Boolean guardAllowed;
    private static Object guardProxy;

    /**
     * Vigilante de arranques. Android le pregunta por cada app que va a arrancar; mientras dura
     * un posible gesto en el inicio, la respuesta depende del dedo: si ya se ha desplazado en
     * vertical (no es un clic) o el gesto ya se reconocio, no se deja arrancar nada; si apenas se
     * ha movido, es un toque normal y se deja. Cada consulta queda en el registro del puente.
     */
    private static final Binder GUARD = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(CONTROLLER);
                return true;
            }
            int m = code - FIRST_CALL_TRANSACTION;
            if (m < 0 || m > 5) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(CONTROLLER);
            // Orden del AIDL: activityStarting, activityResuming, appCrashed,
            // appEarlyNotResponding, appNotResponding, systemNotResponding.
            boolean allow = true;
            int value = m == 5 ? -1 : 0; // -1 / 0: que el sistema siga como siempre
            if (m == 0) {
                if (data.readInt() != 0) android.content.Intent.CREATOR.createFromParcel(data);
                String pkg = data.readString();
                allow = !shouldBlock(pkg);
            }
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(m <= 2 ? (allow ? 1 : 0) : value);
            }
            return true;
        }
    };

    private static boolean shouldBlock(String pkg) {
        if ("com.smartdeck.app".equals(pkg)) return false;
        long now = android.os.SystemClock.uptimeMillis();
        int h = Math.max(liveHeight, 1);
        float dy = liveDy, dx = liveDx;
        String why = null;
        if (now < blockUntil) why = "gesto reconocido";
        else if (liveDown && dy >= h * DRAG_FRACTION && dy >= dx * 1.5f) why = "el dedo se esta arrastrando";
        log("arranque de " + pkg + ": " + (why != null ? "BLOQUEADO (" + why + ")" : "permitido")
                + " · dedo " + (liveDown ? "abajo" : "arriba") + ", " + (int) (dy * 1000 / h) / 10f + " % en vertical");
        return why != null;
    }

    private static void stopTracking() {
        gTracking = false;
        liveDown = false;
    }

    private static void fingerLifted() {
        liveDown = false;
        long now = android.os.SystemClock.uptimeMillis();
        if (gStolen) blockUntil = now + GUARD_AFTER_UP_MS;
        // Se deja un momento mas, permisiva, para anotar en el registro lo que arranque al soltar.
        if (guardInstalled) guardKeep(GUARD_AFTER_UP_MS + 100);
    }

    /** Mantiene puesta la guarda [ms] desde ahora; se quita sola despues. */
    private static void guardKeep(long ms) {
        if (!guardAllowed()) return;
        final long until = android.os.SystemClock.uptimeMillis() + ms;
        guardKeepUntil = until;
        if (!guardInstalled) {
            try {
                setController(guardProxy());
                guardInstalled = true;
            } catch (Throwable e) {
                log("guarda de arranques: no se pudo poner (" + e + "); desactivada");
                guardAllowed = false;
                return;
            }
        }
        gestureWorker.schedule(() -> {
            // Solo la quita la ultima programacion: si otro toque la alargo, sigue.
            if (guardKeepUntil != until || !guardInstalled) return;
            try {
                setController(null);
            } catch (Throwable ignored) {
            }
            guardInstalled = false;
        }, ms + 50, TimeUnit.MILLISECONDS);
    }

    /** Linea del registro del puente con la hora del sistema, para seguir el orden de los hechos. */
    private static void log(String text) {
        System.out.println("smartdeck bridge [" + android.os.SystemClock.uptimeMillis() % 100000 + "] " + text);
    }

    private static Object guardProxy() throws Exception {
        if (guardProxy == null) {
            guardProxy = Class.forName(CONTROLLER + "$Stub").getMethod("asInterface", IBinder.class).invoke(null, GUARD);
        }
        return guardProxy;
    }

    private static void setController(Object controller) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder amBinder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "activity");
        Object am = Class.forName("android.app.IActivityManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, amBinder);
        Class<?> type = Class.forName(CONTROLLER);
        am.getClass().getMethod("setActivityController", type, boolean.class).invoke(am, controller, false);
    }

    /**
     * La guarda solo se usa si nadie mas vigila los arranques (mController=null en el volcado
     * del gestor de actividades). Se mira una vez, fuera del hilo del monitor (ver gestureConfig);
     * mientras no se sepa, no se usa.
     */
    private static boolean guardAllowed() {
        Boolean ok = guardAllowed;
        return ok != null && ok;
    }

    private static void checkGuardAllowed() {
        if (guardAllowed != null) return;
        String dump = dumpService("activity", 5000, "processes");
        int i = dump.indexOf("mController=");
        if (i < 0) {
            dump = dumpService("activity", 8000);
            i = dump.indexOf("mController=");
        }
        int end = i < 0 ? -1 : dump.indexOf('\n', i);
        String line = i < 0 ? "" : dump.substring(i, end < 0 ? dump.length() : end);
        boolean free = i < 0 || line.startsWith("mController=null");
        guardAllowed = free;
        System.out.println("smartdeck bridge: guarda de arranques " + (free ? "disponible" : "desactivada (" + line.trim() + ")"));
    }

    /** Quita el toque en curso a las ventanas (el launcher recibe una cancelacion). */
    private static boolean pilfer() {
        try {
            Method m = pilferMethod;
            if (m == null) {
                m = gestureMonitor.getClass().getMethod("pilferPointers");
                pilferMethod = m;
            }
            m.invoke(gestureMonitor);
            return true;
        } catch (Throwable e) {
            System.out.println("smartdeck bridge: pilferPointers: " + e);
            return false;
        }
    }

    /** Avisa a la app (v[7] = 1: toque ya quitado al launcher, la Lupa sale sin mas). */
    private static void send(float x, float y, long dt) {
        gSent = true;
        lupaShown = true; // hasta que la app confirme; asi no se quitan toques a la Lupa
        sendSwipe(new int[]{
                (int) (gx0 * 10000 / gWidth), (int) (gy0 * 10000 / gHeight),
                (int) (x * 10000 / gWidth), (int) (y * 10000 / gHeight), (int) dt, 1, 0, 1});
    }

    /**
     * Vuelve a mirar, fuera del hilo del monitor, si el launcher tiene el foco. Se hace al
     * cambiar el estado del launcher o de la Lupa y tras cada toque en el inicio, para que al
     * llegar el siguiente gesto la respuesta ya este lista.
     */
    private static void refreshFocus(long delayMs) {
        gestureWorker.schedule(() -> {
            homeFocused = computeHomeFocused();
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private static boolean computeHomeFocused() {
        String pkg = homePkg;
        if (pkg == null || pkg.isEmpty()) return homeShown;
        String line = focusLine(dumpService("window", 1500, "displays"));
        if (line == null) line = focusLine(dumpService("window", 2500));
        // Sin dato (o sin foco en plena transicion) vale lo que dice el launcher.
        if (line == null || line.contains("=null")) return homeShown;
        return line.contains(pkg + "/");
    }

    /** Primera linea "mCurrentFocus=..." de un volcado del gestor de ventanas. */
    private static String focusLine(String dump) {
        int i = dump.indexOf("mCurrentFocus=");
        if (i < 0) return null;
        int end = dump.indexOf('\n', i);
        return dump.substring(i, end < 0 ? dump.length() : end);
    }

    private static void sendSwipe(int[] v) {
        IBinder app = appBinder;
        if (app == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeIntArray(v);
            app.transact(TX_SWIPE, data, null, IBinder.FLAG_ONEWAY);
        } catch (Exception ignored) {
        } finally {
            data.recycle();
        }
    }

    /** Tamano de la pantalla de la tablet tal como esta girada ahora. */
    private static int[] displaySize() {
        try {
            Object dmg = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null);
            android.view.Display d = (android.view.Display) dmg.getClass()
                    .getMethod("getRealDisplay", int.class).invoke(dmg, 0);
            android.graphics.Point p = new android.graphics.Point();
            d.getRealSize(p);
            if (p.x > 0 && p.y > 0) return new int[]{p.x, p.y};
        } catch (Throwable ignored) {
        }
        return new int[]{Math.max(gWidth, 1), Math.max(gHeight, 1)};
    }

    /** Volcado de un servicio del sistema por binder, sin lanzar el proceso dumpsys. */
    private static String dumpService(String name, int timeoutMs, String... args) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            final IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, name);
            if (b == null) return "";
            final android.os.ParcelFileDescriptor[] pipe = android.os.ParcelFileDescriptor.createPipe();
            Thread writer = new Thread(() -> {
                try {
                    b.dump(pipe[1].getFileDescriptor(), args);
                } catch (Throwable ignored) {
                } finally {
                    try {
                        pipe[1].close();
                    } catch (Throwable ignored) {
                    }
                }
            }, "volcado-" + name);
            writer.setDaemon(true);
            writer.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);
            long deadline = System.currentTimeMillis() + timeoutMs;
            try (InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (System.currentTimeMillis() > deadline) break;
                }
            }
            return out.toString("UTF-8");
        } catch (Throwable e) {
            return "";
        }
    }

    /**
     * Detecta deslizamientos rapidos, para abrir la Lupa desde el Home sin depender del launcher:
     * de un dedo en la pantalla tactil y de dos dedos en un panel tactil (el del teclado u otro).
     * Solo se sigue la trayectoria del gesto en curso y a la app le llega su principio, su final,
     * su duracion, cuantos dedos y de que clase de dispositivo; no se guarda nada.
     *
     * Los paneles tactiles van y vienen (la funda teclado se quita y se pone), asi que se vuelve
     * a mirar cada poco que dispositivos hay y se abre un lector por cada uno nuevo.
     */
    private static void touches() {
        final java.util.Set<String> watching = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
        while (true) {
            try {
                String curPath = null, curName = "";
                long cx = 0, cy = 0;
                boolean direct = false, pointer = false;
                java.lang.Process probe = new ProcessBuilder("getevent", "-pl").redirectErrorStream(true).start();
                BufferedReader pr = new BufferedReader(new InputStreamReader(probe.getInputStream()));
                String line;
                while (true) {
                    line = pr.readLine();
                    boolean boundary = line == null || line.startsWith("add device");
                    if (boundary && curPath != null && (direct || pointer) && cx > 0 && cy > 0
                            && !curName.contains("Pen") && !curName.contains("SmartDeck") && watching.add(curPath)) {
                        final String path = curPath;
                        final long maxX = cx, maxY = cy;
                        final boolean pad = !direct;
                        Thread t = new Thread(() -> {
                            try {
                                watch(path, maxX, maxY, pad);
                            } catch (Throwable e) {
                                System.out.println("smartdeck bridge (toques " + path + "): " + e);
                            } finally {
                                watching.remove(path);
                            }
                        }, "toques-" + path);
                        t.setDaemon(true);
                        t.start();
                    }
                    if (line == null) break;
                    if (boundary) {
                        curPath = line.substring(line.indexOf('/')).trim();
                        curName = "";
                        cx = 0;
                        cy = 0;
                        direct = false;
                        pointer = false;
                    } else if (line.contains("name:")) {
                        curName = line;
                    } else if (line.contains("ABS_MT_POSITION_X")) {
                        cx = field(line, "max ");
                    } else if (line.contains("ABS_MT_POSITION_Y")) {
                        cy = field(line, "max ");
                    } else if (line.contains("INPUT_PROP_DIRECT")) {
                        direct = true;
                    } else if (line.contains("INPUT_PROP_POINTER")) {
                        pointer = true;
                    }
                }
                probe.destroy();
            } catch (Throwable t) {
                System.out.println("smartdeck bridge (toques): " + t);
            }
            try {
                Thread.sleep(15000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * Sigue los contactos de un dispositivo multitactil y avisa a la app de cada deslizamiento
     * rapido: de un dedo si es la pantalla, de dos si es un panel tactil ([pad]). Termina
     * cuando el dispositivo desaparece.
     */
    private static void watch(String path, long maxX, long maxY, boolean pad) throws Exception {
        java.lang.Process p = new ProcessBuilder("getevent", "-l", path).redirectErrorStream(true).start();
        CHILDREN.add(p);
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            boolean[] active = new boolean[32];
            int slot = 0, count = 0, most = 0, primary = 0;
            long x = 0, y = 0, x0 = 0, y0 = 0, t0 = 0;
            boolean haveX = false, haveY = false, sent = false;
            String line;
            while ((line = r.readLine()) != null) {
                int at = line.indexOf("ABS_MT_");
                if (at < 0) continue;
                String[] t = line.substring(at).trim().split("\\s+");
                if (t.length < 2) continue;
                // Algunos campos traen un nombre en vez de un numero (ABS_MT_TOOL_TYPE MT_TOOL_PALM
                // al apoyar la palma): antes eso tiraba el lector entero y se perdian gestos.
                long value;
                try {
                    value = Long.parseLong(t[1], 16);
                } catch (NumberFormatException e) {
                    continue;
                }
                switch (t[0]) {
                    case "ABS_MT_SLOT":
                        slot = (int) Math.min(value, 31);
                        break;
                    case "ABS_MT_TRACKING_ID":
                        if (value == 0xffffffffL) {
                            if (active[slot]) {
                                active[slot] = false;
                                count--;
                            }
                            if (count <= 0) {
                                count = 0;
                                long dt = System.currentTimeMillis() - t0;
                                IBinder app = appBinder;
                                // En el panel tactil solo cuentan dos dedos: el de tres es
                                // la multitarea de HyperOS y no hay que tomarlo. El gesto puede
                                // durar mas que en la pantalla: las fundas son pequenas.
                                boolean fingers = pad ? most == 2 : most == 1;
                                // Con el monitor de gestos en marcha, los de la pantalla los avisa el.
                                boolean byMonitor = !pad && monitorOk && gestureArmed;
                                if (!sent && !byMonitor && fingers && haveX && haveY && dt < (pad ? 1000 : 700) && app != null) {
                                    double dx = Math.abs(x - x0) / (double) maxX;
                                    double dy = Math.abs(y - y0) / (double) maxY;
                                    if (dx > 0.05 || dy > 0.05) {
                                        Parcel data = Parcel.obtain();
                                        try {
                                            data.writeIntArray(new int[]{
                                                    (int) (x0 * 10000 / maxX), (int) (y0 * 10000 / maxY),
                                                    (int) (x * 10000 / maxX), (int) (y * 10000 / maxY), (int) dt,
                                                    most, pad ? 1 : 0});
                                            app.transact(TX_SWIPE, data, null, IBinder.FLAG_ONEWAY);
                                        } catch (Exception ignored) {
                                        } finally {
                                            data.recycle();
                                        }
                                    }
                                }
                            }
                        } else if (!active[slot]) {
                            active[slot] = true;
                            count++;
                            if (count == 1) {
                                primary = slot;
                                most = 1;
                                haveX = false;
                                haveY = false;
                                sent = false;
                                t0 = System.currentTimeMillis();
                            } else {
                                most = Math.max(most, count);
                            }
                        }
                        break;
                    case "ABS_MT_POSITION_X":
                        if (slot == primary) {
                            x = value;
                            if (!haveX) {
                                x0 = value;
                                haveX = true;
                            }
                        }
                        break;
                    case "ABS_MT_POSITION_Y":
                        if (slot == primary) {
                            y = value;
                            if (!haveY) {
                                y0 = value;
                                haveY = true;
                            } else if (!pad && !sent && !(monitorOk && gestureArmed)) {
                                // En la pantalla el gesto se avisa en marcha, con el dedo aun
                                // abajo: la Lupa sale antes de que el launcher pueda tratar el
                                // deslizamiento como clic de un icono. Mismos umbrales que al
                                // soltar (13% de la pantalla, vertical, rapido), para no colar
                                // gestos que al final no valdrian.
                                long dt = System.currentTimeMillis() - t0;
                                long dy = Math.abs(y - y0) * 10000 / maxY;
                                long dx = Math.abs(x - x0) * 10000 / maxX;
                                IBinder app = appBinder;
                                if (haveX && app != null && dt >= 30 && dt <= 480 &&
                                        dy >= 1300 && dy * 10 >= dx * 22) {
                                    Parcel data = Parcel.obtain();
                                    try {
                                        data.writeIntArray(new int[]{
                                                (int) (x0 * 10000 / maxX), (int) (y0 * 10000 / maxY),
                                                (int) (x * 10000 / maxX), (int) (y * 10000 / maxY), (int) dt,
                                                most, 0});
                                        app.transact(TX_SWIPE, data, null, IBinder.FLAG_ONEWAY);
                                        sent = true;
                                    } catch (Exception ignored) {
                                    } finally {
                                        data.recycle();
                                    }
                                }
                            }
                        }
                        break;
                    default:
                        break;
                }
            }
        } finally {
            CHILDREN.remove(p);
            p.destroy();
        }
    }

    /** Numero que sigue a [key] en una linea de "getevent -pl" (por ejemplo "max 213599,"). */
    private static long field(String line, String key) {
        int i = line.indexOf(key);
        if (i < 0) return 0;
        int j = i + key.length();
        int k = j;
        while (k < line.length() && Character.isDigit(line.charAt(k))) k++;
        try {
            return Long.parseLong(line.substring(j, k));
        } catch (Exception e) {
            return 0;
        }
    }

    private static int exec(String cmd, int timeoutMs, String[] out) {
        try {
            java.lang.Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            p.getOutputStream().close();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = p.getInputStream()) {
                    byte[] b = new byte[8192];
                    int n;
                    // Tope de 512 KB: el resultado viaja por binder.
                    while ((n = in.read(b)) > 0) {
                        if (buf.size() < 512 * 1024) buf.write(b, 0, n);
                    }
                } catch (Exception ignored) {
                }
            });
            reader.start();
            boolean done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!done) p.destroyForcibly();
            reader.join(500);
            synchronized (buf) {
                out[0] = buf.toString("UTF-8");
            }
            return done ? p.exitValue() : -1;
        } catch (Exception e) {
            out[0] = String.valueOf(e);
            return -2;
        }
    }
}
