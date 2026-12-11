#!/usr/bin/env bash
# Deshace debloat.sh: reinstala los paquetes de sistema para el usuario 0
# y devuelve los ajustes a como estaban.
# Uso: ./restore.sh            (todo)
#      ./restore.sh com.qti.qcc (solo un paquete)
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-adb}"

PKGS=(
  com.qti.qcc
  com.google.mainline.telemetry
  com.google.mainline.adservices
  com.google.android.ondevicepersonalization.services
  com.google.android.federatedcompute
  com.xiaomi.barrage
  com.tencent.soter.soterserver
  org.ifaa.aidl.manager
  com.wdstechnology.android.kryten
  com.xiaomi.entitlement.o2
  com.miui.vsimcore
  com.android.providers.partnerbookmarks
  com.android.bookmarkprovider
  com.qti.ltebc
  com.microsoftsdk.crossdeviceservicebroker
)
[ $# -gt 0 ] && PKGS=("$@")

for pkg in "${PKGS[@]}"; do
  echo "$pkg: $("$ADB" shell "cmd package install-existing --user 0 $pkg" 2>&1 | tr -d '\r')"
done

if [ $# -eq 0 ]; then
  "$ADB" shell "settings put global upload_apk_enable 1"
  "$ADB" shell "settings put system MiuiMultiWindowRecommendSwitch 1"
  echo "Ajustes restaurados (upload_apk_enable=1, MiuiMultiWindowRecommendSwitch=1)."
fi
