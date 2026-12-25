#!/usr/bin/env bash
# APK'yı iki anahtarla imzalar: Android 12 ve altı eski anahtarı, Android 13 ve üstü yeni anahtarı görür.
# Kullanım: IMZA_PAKETI=<base64> tools/imzala.sh imzasiz.apk cikti.apk parmakizi.txt
# IMZA_PAKETI: eski.jks, yeni.p12, bilgi.env içeren tar.gz (GitHub Actions gizli değeri).
# Sonuç beklenen iki anahtarı taşımıyorsa hata verir; böyle bir APK yayınlanmaz.
set -euo pipefail
GIRDI="$1"; CIKTI="$2"; IZ="$3"
[ -n "${IMZA_PAKETI:-}" ] || { echo "::error::IMZA_PAKETI gizli değeri yok, imzalanamaz"; exit 1; }
AS="${APKSIGNER:-$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)}"
D="$(mktemp -d)"; trap 'rm -rf "$D"' EXIT; chmod 700 "$D"
printf '%s' "$IMZA_PAKETI" | tr -d ' \r\n' | base64 -d | tar -xzf - -C "$D"
deger() { sed -n "s/^$1=//p" "$D/bilgi.env" | tr -d '\r'; }
export ESKI_PAROLA="$(deger ESKI_PAROLA)" ESKI_ANAHTAR_PAROLA="$(deger ESKI_ANAHTAR_PAROLA)" YENI_PAROLA="$(deger YENI_PAROLA)"
# Geçiş onayı (eski anahtar yenisini onaylar) her seferinde iki anahtardan aynı biçimde üretilir
"$AS" rotate --out "$D/gecis.bin" \
  --old-signer --ks "$D/eski.jks" --ks-key-alias "$(deger ESKI_AD)" --ks-pass env:ESKI_PAROLA --key-pass env:ESKI_ANAHTAR_PAROLA \
  --new-signer --ks "$D/yeni.p12" --ks-key-alias "$(deger YENI_AD)" --ks-pass env:YENI_PAROLA --key-pass env:YENI_PAROLA
"$AS" sign --lineage "$D/gecis.bin" \
  --ks "$D/eski.jks" --ks-key-alias "$(deger ESKI_AD)" --ks-pass env:ESKI_PAROLA --key-pass env:ESKI_ANAHTAR_PAROLA \
  --next-signer --ks "$D/yeni.p12" --ks-key-alias "$(deger YENI_AD)" --ks-pass env:YENI_PAROLA --key-pass env:YENI_PAROLA \
  --out "$CIKTI" "$GIRDI"
unset ESKI_PAROLA ESKI_ANAHTAR_PAROLA YENI_PAROLA
TUM=$("$AS" verify --print-certs "$CIKTI" | grep 'certificate SHA-256 digest')
E=$(sed -n 's/^eski=//p' "$IZ"); Y=$(sed -n 's/^yeni=//p' "$IZ")
A12=$("$AS" verify --print-certs --max-sdk-version 32 "$CIKTI" | sed -n 's/.*certificate SHA-256 digest: //p' | sort -u)
A13=$(echo "$TUM" | grep 'minSdkVersion=33,' | sed 's/.*digest: //' | sort -u)
[ -n "$E" ] && [ -n "$Y" ] && [ "$E" != "$Y" ] && [ "$A12" = "$E" ] && [ "$A13" = "$Y" ] || {
  echo "::error::İmza beklenen gibi değil, yayınlanmaz. Android 12-: $A12 / Android 13+: $A13"; exit 1; }
echo "İmza doğru: Android 12 ve altı eski anahtar, Android 13 ve üstü yeni anahtar."
