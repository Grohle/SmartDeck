#!/usr/bin/env bash
# Debloat + telemetria para Xiaomi Pad 8 Pro (piano_global, HyperOS 3).
# Todo es reversible: se usa "pm uninstall --user 0" (el APK sigue en /system).
# Para deshacer: ./restore.sh
# Requisito: adb (en PATH, o define ADB=/ruta/adb) con la tablet conectada y la
# depuracion USB activa. Ajusta la lista antes de ejecutarlo en otro modelo.
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-adb}"
HERE="$(cd "$(dirname "$0")" && pwd)"
LOG="$HERE/debloat.log"

# paquete | motivo
PKGS=(
  "com.qti.qcc|Telemetria de Qualcomm (QCC)"
  "com.google.mainline.telemetry|Modulo de telemetria de Google"
  "com.google.mainline.adservices|Modulo de servicios de anuncios de Google"
  "com.google.android.ondevicepersonalization.services|Personalizacion de anuncios en el dispositivo"
  "com.google.android.federatedcompute|Computo federado para anuncios/personalizacion"
  "com.xiaomi.barrage|Notificaciones flotantes para juegos"
  "com.tencent.soter.soterserver|Biometria de Tencent para WeChat Pay"
  "org.ifaa.aidl.manager|Biometria IFAA para Alipay"
  "com.wdstechnology.android.kryten|Aprovisionamiento de operadora"
  "com.xiaomi.entitlement.o2|Servicio de operadora O2"
  "com.miui.vsimcore|SIM virtual de Xiaomi"
  "com.android.providers.partnerbookmarks|Marcadores de socios"
  "com.android.bookmarkprovider|Proveedor de marcadores antiguo"
  "com.qti.ltebc|Difusion LTE de Qualcomm"
  "com.microsoftsdk.crossdeviceservicebroker|Broker de Enlace a Windows"
)

: > "$LOG"
for entry in "${PKGS[@]}"; do
  pkg="${entry%%|*}"; why="${entry#*|}"
  if "$ADB" shell "pm list packages $pkg" | tr -d '\r' | grep -qx "package:$pkg"; then
    out=$("$ADB" shell "pm uninstall --user 0 $pkg" 2>&1 | tr -d '\r')
    echo "$pkg | $why | $out" | tee -a "$LOG"
  else
    echo "$pkg | $why | no instalado (omitido)" | tee -a "$LOG"
  fi
done

# Ajustes de telemetria / anuncios (valor anterior guardado en el log)
put() { # tabla clave valor
  old=$("$ADB" shell "settings get $1 $2" | tr -d '\r')
  "$ADB" shell "settings put $1 $2 $3"
  echo "setting $1/$2: $old -> $3" | tee -a "$LOG"
}
put global upload_apk_enable 0
put secure upload_log_pref 0
put secure upload_debug_log_pref 0
put global personalized_ad_enabled 0
put global passport_ad_status OFF
put system MiuiMultiWindowRecommendSwitch 0
