#!/usr/bin/env bash
# Açık bir sanal cihazda (adb root) güncelleme zinciri dener: ilk APK kurulur, veri yazılır, sıradakiler üstüne kurulur.
# Kullanım: tools/guncelleme_dene.sh paket.adi ilk.apk sonraki.apk [...]
set -euo pipefail
P="$1"; shift
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
adb root >/dev/null; sleep 3; adb wait-for-device
adb uninstall "$P" >/dev/null 2>&1 || true
hata() { echo "::error::API $API: $*"; exit 1; }
ac() { adb logcat -c || true; adb shell monkey -p "$P" -c android.intent.category.LAUNCHER -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || true; sleep "${BEKLE:-12}"
  ! adb logcat -d -b crash | grep -q "Process: $P" || { adb logcat -d -b crash | head -30; hata "$1 açılınca kapandı"; }; }
IZ=""; I=0; ZINCIR=""
for APK in "$@"; do
  S=$(adb install -r "$APK" 2>&1) || hata "$(basename "$APK") kurulmadı: $S"
  UID2=$(adb shell stat -c %u "/data/data/$P" | tr -d '\r')
  if [ $I = 0 ]; then
    UID1=$UID2; ac "$(basename "$APK")"
    adb shell "echo veri-duruyor > /data/data/$P/files/deneme.txt; chown $UID1:$UID1 /data/data/$P/files/deneme.txt" 
    adb shell am force-stop "$P"
    # Uygulamanın kendi yazdığı kalıcı dosyaların listesi
    ILK=$(adb shell "cd /data/data/$P && find shared_prefs databases files -type f 2>/dev/null | sort" | tr -d '\r')
  else
    [ "$UID1" = "$UID2" ] || hata "kullanıcı numarası değişti"
    [ "$(adb shell cat "/data/data/$P/files/deneme.txt" | tr -d '\r')" = veri-duruyor ] || hata "veri kayboldu"
    SON=$(adb shell "cd /data/data/$P && find shared_prefs databases files -type f 2>/dev/null | sort" | tr -d '\r')
    KAYIP=$(comm -23 <(echo "$ILK") <(echo "$SON")); [ -z "$KAYIP" ] || hata "dosya kayboldu: $KAYIP"
    ac "$(basename "$APK")"; adb shell am force-stop "$P"
  fi
  V=$(adb shell dumpsys package "$P" | grep -m1 -o 'versionName=[^ ]*' | tr -d '\r'); ZINCIR="$ZINCIR > ${V#versionName=}"; I=$((I+1))
done
echo "::notice::API $API TAMAM:${ZINCIR#" >"} ($(echo "$ILK" | wc -l) dosya duruyor)"
