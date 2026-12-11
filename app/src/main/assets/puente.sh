#!/system/bin/sh
# Se ejecuta EN LA TABLET, con el shell de adb: lo lanza la propia app (AutoBridge) o iniciar_puente desde el PC.
# Concede a SmartDeck los permisos que solo puede dar adb y arranca el puente: un proceso
# con uid shell que recoloca ventanas, lee memoria, cierra apps y escucha atajos de teclado.
# El sistema cierra el puente cuando reinicia su servicio de depuracion; la app lo repone sola.
P=com.smartdeck.app
APK=$(pm path $P | sed 's/package://')
if [ -z "$APK" ]; then
  echo "SmartDeck no esta instalada"
  exit 1
fi
APPUID=$(pm list packages -U $P | sed 's/.*uid://')

pm grant $P android.permission.WRITE_SECURE_SETTINGS
appops set $P WRITE_SETTINGS allow
appops set $P SYSTEM_ALERT_WINDOW allow
# Ops propias de HyperOS: inicio automatico, mostrar sobre el bloqueo, abrir ventanas desde segundo plano.
appops set $P 10008 allow
appops set $P 10020 allow
appops set $P 10021 allow
appops set $P RUN_ANY_IN_BACKGROUND allow
dumpsys deviceidle whitelist +$P > /dev/null

# Copia estable del codigo: el puente no depende de la ruta del APK instalado, que cambia al actualizar.
cp "$APK" /data/local/tmp/smartdeck-bridge.apk
OLD=$(pidof smartdeck_bridge)
[ -n "$OLD" ] && kill $OLD && sleep 0.5
# Lectores de eventos que hubieran quedado huerfanos de un puente anterior.
for p in $(ps -A -o PID,PPID,NAME | awk '$2 == 1 && ($3 == "getevent" || $3 == "uinput") { print $1 }'); do
  kill $p 2>/dev/null
done

if [ "$(id -u)" = "0" ]; then
  # Modo root (lo lanza la app con su). Los archivos quedan a nombre del shell, para que la via
  # adb pueda sustituirlos despues, y el puente corre con uid shell (2000): es la identidad con
  # la que habla con el sistema. Si este su no sabe cambiar de usuario, corre como root.
  : > /data/local/tmp/smartdeck-bridge.log
  chown 2000:2000 /data/local/tmp/smartdeck-bridge.apk /data/local/tmp/smartdeck-bridge.log 2>/dev/null
  chcon u:object_r:shell_data_file:s0 /data/local/tmp/smartdeck-bridge.apk /data/local/tmp/smartdeck-bridge.log 2>/dev/null
  RUN="CLASSPATH=/data/local/tmp/smartdeck-bridge.apk exec app_process /system/bin --nice-name=smartdeck_bridge com.smartdeck.app.bridge.Daemon $APPUID"
  if [ "$(su 2000 -c 'id -u' 2>/dev/null)" = "2000" ]; then
    setsid su 2000 -c "$RUN" > /data/local/tmp/smartdeck-bridge.log 2>&1 < /dev/null &
  else
    setsid sh -c "$RUN" > /data/local/tmp/smartdeck-bridge.log 2>&1 < /dev/null &
  fi
else
  CLASSPATH=/data/local/tmp/smartdeck-bridge.apk setsid app_process /system/bin \
    --nice-name=smartdeck_bridge com.smartdeck.app.bridge.Daemon $APPUID \
    > /data/local/tmp/smartdeck-bridge.log 2>&1 < /dev/null &
fi
sleep 2
if pidof smartdeck_bridge > /dev/null; then
  echo "Puente en marcha (pid $(pidof smartdeck_bridge))"
else
  echo "El puente no arranco:"
  cat /data/local/tmp/smartdeck-bridge.log
  exit 1
fi
