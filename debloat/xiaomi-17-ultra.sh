#!/usr/bin/env bash
# Debloat para Xiaomi 17 Ultra (nezha_eea_global, HyperOS 4 / Android 17).
# Lo mismo hace la pestana Debloat de SmartDeck ("Quitar todo lo recomendado").
#
# HyperOS 4 no deja quitar apps de sistema sin root ("only root can delete system app for a
# particular user") ni desactivarlas. Lo que si deja es congelarlas ("pm suspend"): no se abren,
# no avisan y quedan en gris. Ademas se cierran y se les niega el segundo plano (MiSight, Bug
# report y COTA ni se dejan congelar: les queda solo esto). Las preinstaladas de terceros si se desinstalan.
# Todo es reversible: ./xiaomi-17-ultra.sh --restore
#
# Requisito: adb con el movil conectado (USB o depuracion inalambrica).
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-adb}"

PKGS=(
  # Preinstaladas de terceros
  cn.wps.moffice_eng cn.wps.xiaomi.abroad.lite com.alibaba.aliexpresshd com.amazon.appmanager
  com.amazon.mShop.android.shopping com.amazon.mp3 com.facebook.katana com.instagram.android
  com.king.candycrushsaga com.linkedin.android com.netflix.mediaclient com.opera.app.news
  com.spotify.music com.zhiliaoapp.musically com.booking
  # Servicios de Facebook
  com.facebook.appmanager com.facebook.services com.facebook.system
  # Anuncios y analiticas de Xiaomi
  com.miui.msa.global com.miui.analytics com.miui.misightservice com.miui.bugreport
  # Apps de Xiaomi promocionales o duplicadas
  com.miui.android.fashiongallery com.mi.global.bbs com.mi.global.shop com.xiaomi.mipicks
  com.xiaomi.discover com.miui.yellowpage com.miui.miservice
  com.mi.globalbrowser com.miui.player com.miui.videoplayer com.miui.huanji com.xiaomi.barrage
  com.miui.compass com.xiaomi.calendar com.xiaomi.smarthome
  # Google prescindible (Google News, Google TV, Google One, Meet, informes)
  com.google.android.apps.magazines com.google.android.videos com.google.android.apps.subscriptions.red
  com.google.android.apps.tachyon com.google.android.feedback
  # Telemetria y anuncios
  com.google.mainline.telemetry com.google.mainline.adservices
  com.google.android.ondevicepersonalization.services com.google.android.federatedcompute
  # Enlace a Windows
  com.microsoft.appmanager com.microsoft.deviceintegrationservice com.microsoftsdk.crossdeviceservicebroker
  # Operadora, pagos chinos, SIM virtual
  com.miui.cotaservice com.orange.update com.wdstechnology.android.kryten com.xiaomi.entitlement.o2
  com.tencent.soter.soterserver org.ifaa.aidl.manager com.miui.vsimcore com.android.bookmarkprovider
)

if [ "${1:-}" = "--restore" ]; then
  for p in "${PKGS[@]}"; do
    a=$("$ADB" shell "cmd package install-existing --user 0 $p" 2>&1 | tr -d '\r' | tail -1)
    b=$("$ADB" shell "pm unsuspend --user 0 $p; for o in RUN_ANY_IN_BACKGROUND RUN_IN_BACKGROUND WAKE_LOCK; do cmd appops set $p \$o default; done" 2>&1 | tr -d '\r' | head -1)
    echo "$p: $a / $b"
  done
  exit 0
fi

for p in "${PKGS[@]}"; do
  if ! "$ADB" shell "pm list packages $p" | tr -d '\r' | grep -qx "package:$p"; then
    echo "$p: no instalado"; continue
  fi
  r=$("$ADB" shell "pm uninstall --user 0 $p" 2>&1 | tr -d '\r' | tail -1)
  case "$r" in
    Success) echo "$p: quitado" ;;
    # Sistema: congelar (si se deja), cerrar y negar segundo plano y bloqueos de suspension.
    *) echo "$p: $("$ADB" shell "pm suspend --user 0 $p; am force-stop $p; for o in RUN_ANY_IN_BACKGROUND RUN_IN_BACKGROUND WAKE_LOCK; do cmd appops set $p \$o ignore; done" 2>&1 | tr -d '\r' | head -1)" ;;
  esac
done
