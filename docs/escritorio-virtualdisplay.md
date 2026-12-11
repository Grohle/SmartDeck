# Escritorio en un VirtualDisplay: qué copiar de android-desk y NEXUS-Desktop

Nota de desarrollo. Fecha: 2026-12-10. Tablet: Xiaomi Pad 8 Pro (25091RP04G),
Snapdragon 8 Elite, 8 GB, Android 16 / HyperOS 3, panel 3:2 3200×2136, USB-C con DP Alt Mode.

Objetivo: poder montar el escritorio de SmartDeck en una pantalla que no existe de serie
(HyperOS solo duplica por HDMI), sin depender de Xiaomi y sin root.

## 1. Veredicto

| Proyecto | Qué aporta | Qué no aporta |
| --- | --- | --- |
| [android-desk](https://github.com/jitunayak/android-desk) | La ruta `scrcpy --new-display` (pantalla virtual creada por un servidor que corre como shell), los detalles operativos: id lógico vs id físico, `input -d`, modo freeform 5, comprobación de features, qué pasa con el launcher de pantalla secundaria. | Nada de código Android: es un CLI en Python para macOS que conduce scrcpy desde el PC. |
| [NEXUS-Desktop](https://github.com/Alonef4/NEXUS-Desktop) | La receta que nos sirve: `VirtualDisplay` creado en un proceso shell con el `Surface` de un `SurfaceView` de la app (composición GPU directa, sin captura ni vídeo), política de IME, inyección de input con `displayId`, lanzamiento de apps en esa pantalla, flags por niveles. | Depende de Shizuku y de un AIDL; su app es un prototipo con taskbar propia y modos experimentales (thai, game). |

La conclusión importante: **NEXUS usa Shizuku solo para conseguir un proceso con uid shell y un
Binder entre app y servicio. SmartDeck ya tiene eso** (`Daemon` + `Bridge`/`BridgeProvider`), así
que la receta se traslada casi literalmente, sin Shizuku, sin AIDL y sin `rikka.shizuku`.

## 2. Por qué encaja con lo que ya hay

- `Daemon` corre con `app_process` como uid 2000 y entrega un `Binder` a la app por el
  `ContentProvider` (`getContentProviderExternal` + `call`/`putBinder`). Es el mismo modelo que un
  *user service* de Shizuku, pero propio.
- `Bridge` ya llama a ese binder con `transact` y `Parcel`. Un `Surface` es `Parcelable`, así que
  puede viajar por ahí sin inventar nada.
- `Dex` escucha `DisplayManager.DisplayListener` y por cada pantalla "externa" monta una `Taskbar`
  (`Dex.sync`, `isExternal`). Una pantalla virtual nueva dispara ese camino automáticamente.
- `Taskbar` crea su contexto con `createDisplayContext(display).createWindowContext(TYPE_APPLICATION_OVERLAY)`:
  una overlay por pantalla, también en la virtual.
- `Windows` ya es multi-pantalla: `workArea(display)`, `place`, `moveToDisplay`, `start COMP
  DISPLAY ...` con modo 6 y bounds. `external(display)` es `display != DEFAULT_DISPLAY`, así que la
  virtual entra sola por la rama "monitor" (bounds reales, sin la escala de HyperOS).
- `Dex.launch` y `Dex.showDesktop` ya reciben `displayId`; `DesktopActivity` ya se pinta en la
  pantalla donde se lanza (`Activity.display`).

O sea: el trabajo nuevo es **crear la pantalla y darle un `Surface`**, no reescribir el escritorio.

## 3. Diseño propuesto

```
App (uid app)                         Daemon (uid shell)                  Sistema
─────────────                         ──────────────────                  ───────
DexDisplayActivity (SurfaceView) ──►  TX_DISPLAY_CREATE(Surface, w,h,dpi) ──► DisplayManager
                                      createVirtualDisplay(PUBLIC|...)        │
                                      setDisplayImePolicy(id, FALLBACK)       │
                                      ◄── displayId ──────────────────────────┘
Dex.sync() ve la pantalla ──► Taskbar sobre displayId ──► Windows.workArea(id)
Dex.launch(app, id) ──► wm start COMP id L T R B  (modo 6, bounds reales)
Toque en el SurfaceView ──► TX_INPUT(displayId, MotionEvent) ──► injectInputEvent
```

Fases:

1. **Probar el escritorio actual en una pantalla simulada.** Ya está implementado
   (`Dex.setSimulated`, `overlay_display_devices`). Si la Taskbar y `Windows` funcionan ahí, el
   90 % del camino está validado sin escribir nada.
2. **Pantalla virtual real.** Añadir al `Daemon` crear/redimensionar/soltar y recibir el `Surface`.
3. **Host.** Activity nueva con `SurfaceView` que reenvía toques/teclas y se adapta al tamaño.
4. **Integración.** `Dex`/`Windows` sin cambios salvo excluir la pantalla virtual de `adapt()`
   (no tiene modos ni densidad que ajustar con `cmd display`/`wm density`).
5. **Monitor real.** Si algún día HyperOS expone extender, la pantalla virtual no hace falta: se
   usa el `displayId` físico como ya se hace hoy. Si solo duplica, el host a pantalla completa se
   ve en el monitor tal cual (con bandas 3:2 → 16:9; ver §7).

## 4. Código a trasladar

### 4.1 Flags y creación (de NEXUS `DeskService.kt`)

Constantes tal cual (son `VIRTUAL_DISPLAY_FLAG_*`, varias @hide):

```java
static final int PUBLIC = 1;                 // visible para apps: hace falta para que
                                             // Dex.isExternal() la acepte (FLAG_PRIVATE == 0)
static final int OWN_CONTENT_ONLY = 1 << 3;
static final int SUPPORTS_TOUCH = 1 << 6;
static final int DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
static final int TRUSTED = 1 << 10;
static final int OWN_DISPLAY_GROUP = 1 << 11;
static final int ALWAYS_UNLOCKED = 1 << 12;
static final int TOUCH_FEEDBACK_DISABLED = 1 << 13;
static final int OWN_FOCUS = 1 << 14;
static final int DEVICE_DISPLAY_GROUP = 1 << 15;
static final int STEAL_TOP_FOCUS_DISABLED = 1 << 16;
static final int SECURE = 1 << 2;            // apps con FLAG_SECURE / DRM pueden pintar
```

Niveles que usa NEXUS (empieza por el completo y baja si el ROM lo rechaza):

```java
int MINIMAL = OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL |
              TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED;
int FULL    = MINIMAL | OWN_FOCUS | DEVICE_DISPLAY_GROUP | STEAL_TOP_FOCUS_DISABLED;
```

Creación con refresco (API 31+, por reflexión porque `VirtualDisplayConfig` no es SDK público):

```java
VirtualDisplayConfig.Builder b =
        new VirtualDisplayConfig.Builder(name, w, h, dpi);
b.setSurface(surface);
b.setFlags(flags);
b.setRequestedRefreshRate(rate);          // 60/90/120; el ROM puede ignorarlo
VirtualDisplay vd = displayManager.createVirtualDisplay(b.build());
// Fallback: displayManager.createVirtualDisplay(name, w, h, dpi, surface, flags);
```

Notas para nuestro caso:
- Añadir `PUBLIC` a los flags. Sin eso la pantalla es privada (`Display.FLAG_PRIVATE`), y
  `Dex.isExternal` (`Dex.kt:219`) la descarta: no habría Taskbar.
- `DESTROY_CONTENT_ON_REMOVAL` mata las apps al soltar la pantalla. Para un "cerrar escritorio"
  amable, quitarlo y mover las tareas a la tablet con `wm display ID 0` antes de `release()`.
- `SECURE` solo si se quiere intentar DRM; Widevine L1 seguirá en negro (una pantalla virtual no
  es una salida HDCP).
- Guardar el `VirtualDisplay` y el `Surface` en el daemon mientras vivan (el `Surface` debe
  mantenerse referenciado).

### 4.2 Handoff del Surface por el puente actual

En `Daemon.java`, un `TX_DISPLAY = 41` en `SERVICE.onTransact`:

```java
if (code == TX_DISPLAY) {
    int op = data.readInt();                       // 0 crear, 1 redimensionar, 2 soltar, 3 setSurface
    ...
    Surface s = data.readParcelable(Surface.class.getClassLoader());
    reply.writeInt(displayId);
    return true;
}
```

En `Bridge.kt`, un método análogo a `exec()` que escriba el `Surface` con
`parcel.writeParcelable(surface, 0)`. No hace falta AIDL: el binder ya existe y el guard
`getCallingUid() != appUid` sigue protegiendo la interfaz.

### 4.3 IME (de NEXUS `applyImePolicy`)

Sin esto el teclado aparece en la tablet pero no se ve al escribir en la pantalla virtual:

```java
IBinder wb = (IBinder) ServiceManager.getService("window");
Object wm = Class.forName("android.view.IWindowManager$Stub")
        .getMethod("asInterface", IBinder.class).invoke(null, wb);
Method set = /* el método setDisplayImePolicy(int, int) */;
set.invoke(wm, displayId, 1);  // 0 local, 1 mostrar en la pantalla por defecto, 2 ocultar
```

Es exactamente el tipo de llamada que ya se hace en `Daemon` con `"input"` y `"activity"`.

### 4.4 Input (de NEXUS `inject`)

```java
event.setDisplayId(displayId);                    // InputEvent, @hide
inputManager.injectInputEvent(event, 0, -1);      // firma de 3 args si existe; si no, (event, 0)
```

`injectInputEvent` exige `INJECT_EVENTS`, que tiene el uid shell; por eso va en el daemon y no en
la app. Para el `SurfaceView`, reenviar `MotionEvent` tal cual (las coordenadas ya están en el
espacio de la pantalla si el `Surface` mide lo mismo que el display). Para teclado, `KeyEvent`
con `displayId`. Para probar sin código, desde adb: `input -d <id> tap X Y`.

Alternativa/complemento que ya tenemos: `associate()` mueve ratones y paneles físicos a la
pantalla por `uniqueId`; sirve igual para la virtual (el `uniqueId` sale de `Dex.uniqueId`, que
parsea `dumpsys display`).

### 4.5 Lanzar apps (de android-desk, mejorado por lo que ya hay)

- Android: `WINDOWING_MODE_FREEFORM = 5`, `WINDOWING_MODE_MULTI_WINDOW = 6`. En la tablet se usa 5
  (HyperOS escala), en pantallas externas 6 con bounds reales. La virtual entra por "externa".
- Ya tenemos mejor que `am`: `Daemon.start()` usa `ActivityOptions.setLaunchDisplayId` +
  `setLaunchWindowingMode(6)` + `setLaunchBounds`. Es el camino a usar.
- Si una app se resiste: `am start --display <id> --windowingMode 6 -a MAIN -c LAUNCHER -n pkg/cls`
  (recordar `-f 0x18000000` = NEW_TASK|MULTIPLE_TASK si se quiere tarea nueva).
- `am` parsea `--windowingMode` como entero; `freeform` como texto revienta con
  `NumberFormatException` (lo documenta android-desk).

### 4.6 Host en la app (de NEXUS `DesktopActivity`)

```kotlin
surfaceView.setOnTouchListener { _, ev -> service.injectMotion(displayId, ev); true }
surfaceView.setOnGenericMotionListener { _, ev -> service.injectMotion(displayId, ev); true }

override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {
    if (displayId < 0) displayId = service.createDisplay(h.surface, w, hh, dpi, hz, false)
    else { service.resizeDisplay(displayId, w, hh, dpi); service.setSurface(displayId, h.surface) }
}

override fun surfaceDestroyed(h: SurfaceHolder) {
    service.setSurface(displayId, null)   // la pantalla y sus apps siguen vivas
}
```

Detalles que NEXUS resuelve y conviene copiar:
- `FLAG_KEEP_SCREEN_ON`, edge-to-edge, ocultar barras con `WindowInsetsController`.
- `resizeableActivity=true`, `configChanges` amplios, orientación fija (su prototipo fuerza
  `sensorLandscape`).
- `setFrameRate(hz)` en el `Surface` y `preferredDisplayModeId` en la ventana.
- Modo juego con `requestPointerCapture()` para ratón relativo (opcional).
- `FLAG_SECURE` + `setSecure(true)` si se activa el modo seguro.

Lo que **no** hay que copiar: el `ShizukuProvider`, el AIDL, `ServiceClient`, el "secondary home"
de Motorola, el modo thai y la taskbar de NEXUS (la nuestra es mejor y ya es multi-pantalla).

## 5. Gotchas verificados en nuestro código

1. **`Dex.isExternal` filtra `FLAG_PRIVATE == 0`** (`Dex.kt:219-220`). Usar `PUBLIC` o relajar el
   filtro; si no, la pantalla existe pero no se le monta nada.
2. **`Dex.adapt()` no aplica a virtuales**: `cmd display set-user-preferred-display-mode` y
   `wm density -d` no tienen sentido ahí (un modo, densidad fija). Excluir por tipo/nombre antes
   de llamar, o cada `sync()` gastará dos comandos y un `sleep`.
3. **`Taskbar` es overlay por pantalla**; en la virtual necesita `PUBLIC` o al menos que el
   creador sea el mismo uid. Probar `attach()` y mirar `Dex.sync` logs.
4. **`DesktopActivity` ya sabe pintarse en `display`**; para la virtual se lanza con
   `setLaunchDisplayId(id)` + `windowingMode` pantalla completa, igual que hoy.
5. **Ciclo de vida**: la pantalla muere con el proceso que la creó (el daemon). Si HyperOS mata
   el puente, se van las apps. Al reconectar (`onAttach`) hay que decidir: recrear o mover tareas
   a la tablet (`wm display ID 0`) y avisar.
6. **Apps no resizeables / orientación fija** fallan con *"App does not support launch on
   secondary displays"*. `settings put global force_resizable_activities 1` lo mitiga (cambio
   global; NEXUS lo expone como botón).
7. **DRM**: negros con Netflix y similares; `SECURE` no arregla Widevine L1.
8. **IME**: sin `setDisplayImePolicy(FALLBACK)` el teclado no se ve aunque escriba.
9. **Sin barra de navegación ni decoraciones** en la virtual: la UI es nuestra Taskbar. No esperar
   `SECONDARY_HOME` (eso es de Moto).
10. **Rendimiento**: 8 GB y Adreno 830 dan para 1920×1200 o 2560×1600 @60 Hz sobrados; 3200×2136
    es gastar GPU para nada si luego se escala. Pedir el refresco con `VirtualDisplayConfig`.
11. **Rotación**: crear la pantalla al tamaño del `Surface` y redimensionar en `surfaceChanged`
    evita desajustes de coordenadas táctiles.
12. **Diagnóstico**: `dumpsys display`, `dumpsys SurfaceFlinger --display-id` (id físico para
    `screencap -d`), `input -d <id>`, `am start --display <id>`. El log que ya escribe `Dex` en
    `/data/local/tmp/smartdeck-display.log` sirve tal cual.

## 6. Checklist de pruebas (sin escribir código primero)

```bash
# 1. ¿El ROM declara las features que hacen falta?
adb shell pm list features | grep -E 'freeform_window_management|activities_on_secondary_displays'

# 2. Pantalla simulada con lo que ya hay (Dex.setSimulated -> settings put global overlay_display_devices)
adb shell settings put global overlay_display_devices 1920x1080/160
adb shell dumpsys display | grep -E 'mDisplayId|uniqueId|DisplayDeviceInfo'
# mirar /data/local/tmp/smartdeck-display.log y que salga la Taskbar

# 3. Input y lanzamiento en esa pantalla
adb shell input -d 2 tap 400 300
adb shell am start --display 2 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n <pkg>/<act>

# 4. Limpiar
adb shell settings delete global overlay_display_devices
```

Si (2) funciona, el VirtualDisplay real solo tiene que producir lo mismo con otro id.

## 7. Pantalla externa real

- La Pad 8 Pro **sí** saca DP por USB-C. Con HyperOS 3, las reviews discrepan entre duplicar y
  extender; hay que comprobarlo en la unidad: con el monitor puesto,
  `dumpsys display | grep -E 'mDisplayId|DisplayDeviceInfo'` y `settings get system external_display_connected`.
  Si aparece una pantalla con id propio, el código actual ya la usa y no hace falta nada de esto.
- Si solo duplica, el host a pantalla completa se ve en el monitor con bandas (3:2 en 16:9). Dos
  experimentos, ninguno gratis:
  - `wm size 1920x1080` mientras hay monitor y restaurar al quitarlo (cambia la resolución lógica
    de toda la tablet; el espejo sale 16:9).
  - Asumir las bandas y usar la pantalla virtual a 3:2.
- Forzar extender con módulo LSPosed (HyperDesktopUnlock) es para HyperOS 4/Android 17 y root;
  hoy no aplica a esta tablet.

## 8. Plan B si HyperOS rechaza crear la pantalla virtual

Empaquetar el servidor de scrcpy (Apache-2.0) y hablarlo desde el daemon: `--new-display` crea la
pantalla igual (como shell), y el vídeo llega por socket. Coste: decodificar con `MediaCodec` en
la app y renderizar en un `SurfaceView`; es lo que hace android-desk pero contra un PC. Solo como
último recurso: más latencia, más batería y más código que la composición directa de NEXUS.

## 9. Decisiones abiertas

- ¿El escritorio virtual vive en la tablet (SurfaceView) o solo se activa con monitor?
- ¿Pantalla pública (apps de terceros pueden lanzarse) o privada (solo nosotros)?
- ¿Un escritorio por pantalla o uno global que se mueve?
- ¿Al cerrar: destruir contenido o devolver tareas a la tablet?
- ¿Tamaño del escritorio: 1920×1200, 2560×1600 o el nativo del panel?

## 10. Referencias

- android-desk: `README.md`, `desk` (CLI). Detalles: `--new-display`, id físico vía
  `dumpsys SurfaceFlinger --display-id`, `input -d`, `--windowingMode 5`, `--bounds`, `desk doctor`.
- NEXUS-Desktop: `app/src/main/java/dev/freedesk/DeskService.kt` (flags, tiers, IME, injector,
  launch), `DesktopActivity.kt` (SurfaceView, input, taskbar), `ShellContext.kt` (contexto shell),
  `IDeskService.aidl` (superficie de la API).
- SmartDeck: `bridge/Daemon.java` (`SERVICE`, `send`, `wm`, `associate`, `padStart`),
  `bridge/Bridge.kt`, `dex/Dex.kt` (`sync`, `isExternal`, `adapt`, `uniqueId`, `launch`),
  `dex/Taskbar.kt`, `deck/Windows.kt`, `dex/Desktop.kt`.

## 11. Implementado (2026-12-10)

- `Daemon.java`: ordenes `TX_DISPLAY` ("create/resize/surface/release") con el `Surface` viajero
  en el binder actual (sin Shizuku ni AIDL), creacion por niveles con `VD_DECORATIONS` primero,
  contexto shell a mano (`ShellCtx`), politica de IME, `TX_INPUT` con `InputEvent.setDisplayId` +
  `injectInputEvent`, y exencion de API oculta al arrancar.
- `Bridge.kt`: `displayCreate/displayResize/displaySurface/displayRelease`, `injectMotion`,
  `injectKey`.
- `dex/DexHostActivity.kt` (nueva): SurfaceView a pantalla completa, reenvio de toques y teclas,
  rehace la pantalla si el puente cayo y volvio, y al salir devuelve las apps a la tablet antes de
  soltarla. Atras con el escritorio limpio = salir del modo.
- `Dex.kt`: `virtualId`, `openVirtualDesk` (activa Dex si hacia falta) y `adapt()` ya no toca las
  pantallas con `FLAG_PRESENTATION` (virtuales y simuladas).
- `Screens.kt`: fila "Escritorio virtual en la tablet" en la tarjeta de pantalla externa.
- Manifest: `DexHostActivity` apaisada, `resizeableActivity`, tema de escritorio.

### Prueba en la tablet (2026-12-11, Pad 8 Pro, HyperOS 3 / Android 16)

Verificado de punta a punta con el puente real:

- La pantalla se crea (`SmartDesk-1`, 3200×2136, 316 dpi, 120 Hz) con el tier sin
  `VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS`: más limpio (sin barra de navegación ni
  launcher de HyperOS encima) y la Taskbar igualmente se monta. Con decoraciones también funcionaba.
- Escritorio con fondo, iconos, barra de tareas y ventanas reales (modo 6) con barra de título
  de SmartDeck (minimizar/maximizar/cerrar).
- Toques de la tablet inyectados en la pantalla virtual (abrir apps, pulsar botones, diálogos).
- Cierre limpio: Atrás cierra la app activa; con el escritorio vacío sale del modo, devuelve las
  tareas a la tablet y suelta la pantalla. Sin crashes.
- Si el puente cae (reinstalación), la pantalla muere con él; AutoBridge lo repone y la actividad
  la recrea sola (reintento cada 1,5 s).

Gotchas confirmados en este ROM:

1. **VirtualDisplay necesita un hilo con `Looper`**: el `Handler` interno de `VirtualDisplay` se
   crea con `new Handler()` en el hilo que la crea. El puente usa un hilo "pantallas" con
   `Looper.prepare()` y encola ahí todas las operaciones (timeout de 15 s hacia el binder).
2. **`VIRTUAL_DISPLAY_FLAG_PUBLIC` es obligatorio** para que `Dex.isExternal` la acepte
   (`FLAG_PRIVATE` tiene que quedar a 0) y para que las apps puedan lanzarse en ella.
3. **`SYSTEM_ALERT_WINDOW`**: HyperOS puede dejar el appops en `ignore` tras instalar. Sin él no
   hay Taskbar ni títulos (y `Dex.sync` falla en silencio). Comprobar con
   `appops get com.smartdeck.app SYSTEM_ALERT_WINDOW` y reponer con `puente.sh`.
4. **Ajustes / Opciones para desarrolladores oculta las superposiciones** de otras apps
   (anti-tapjacking del sistema): la barra y los títulos desaparecen mientras esa pantalla está
   delante. Es normal; vuelven al salir.
5. **`am start --display N` desde el shell de adb está denegado** en pantallas virtuales
   (`SafeActivityOptions`); el puente sí puede porque usa `startActivityAsUser` directamente.
   Para pruebas manuales, abrir desde el escritorio o usar `input -d N`.
6. El tirador de tres puntos de HyperOS aparece igual con y sin decoraciones; es suyo, no del
   escritorio.

Pendiente de probar en mano: teclado en pantalla sobre un campo de texto (política de IME
aplicada sin errores), ratón físico enrutado a la virtual, y mosaicos con varias ventanas.

### Teclado: el de la tablet (Gboard), en cualquier pantalla (2026-12-11)

La politica de IME ("fallback display") hace que el teclado en pantalla de la tablet se muestre
alli aunque el campo de texto con el foco este en otra:

- La pantalla virtual ya la recibe al crearse (Daemon.displayCmd, orden "ime ID POLITICA").
- Ahora tambien la reciben los monitores reales y las simuladas: `Taskbar.attach` la aplica
  (`Bridge.displayIme`, orden "ime" del puente) cada vez que se monta un escritorio.
- En el panel tactil, el boton de siempre "Dejar sitio al teclado" reduce la zona del raton para
  que Gboard tenga su sitio al lado.
- Los teclados fisicos (funda, USB, Bluetooth) van aparte: `Dex.routePointer` los asocia al
  mismo destino que el raton, asi escriben donde este el puntero; los atajos globales del puente
  siguen leyendolos por getevent. El raton virtual del panel sigue tambien al raton fisico, asi
  que al volver a la tablet vuelve el tambien.

Aviso: al montarse un escritorio en una pantalla externa nueva (real o simulada; no la virtual)
sale la notificacion "Pantalla externa conectada", y al tocarla se abre el panel tactil
(`TouchpadActivity`, sin interfaz). Android 13+ pide `POST_NOTIFICATIONS` una vez desde la app
(otorgable tambien con `adb shell pm grant com.smartdeck.app android.permission.POST_NOTIFICATIONS`).

### Prueba en la tablet (con el puente repuesto)

```bash
adb install -r SmartDeck.apk          # o actualizar_smartdeck.sh
adb push SmartDeck/app/src/main/assets/puente.sh /data/local/tmp/smartdeck-puente.sh
adb shell sh /data/local/tmp/smartdeck-puente.sh   # copia el APK nuevo al puente y lo arranca

# Abrir el modo: Ajustes > Pantalla externa > "Escritorio virtual en la tablet", o bien:
adb shell am start -n com.smartdeck.app/.dex.DexHostActivity

# Comprobaciones
adb shell dumpsys display | grep -E 'mDisplayId|uniqueId|DisplayDeviceInfo'   # debe salir SmartDesk-N
adb logcat -d -s SmartDeck:I smartdeck_bridge:V | tail -20                    # "pantalla virtual N ..."
adb shell "dumpsys window | grep -m1 mCurrentFocus"                           # foco dentro de la virtual
# entrada directa de prueba sobre el id N (p.ej. 2):
adb shell input -d 2 tap 600 400
```

Puntos a vigilar en la primera prueba: que la `Taskbar` acepte montarse como overlay sobre la
pantalla virtual (si no, subir `VD_DECORATIONS` de nivel o relajar `Dex.isExternal`); que
`setDisplayImePolicy` no lo rechace HyperOS; y el coste a 3200×2136 (si va justo, crear la
pantalla a 2560×1600 y escalar el SurfaceView, con remapeo de coordenadas del input).
