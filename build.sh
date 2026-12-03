#!/bin/bash
# Build de la página de descarga de SENE VENTAS (Cloudflare Pages).
# Descarga el APK y el video desde los enlaces públicos de Muse, verifica
# que sean los archivos correctos por tamaño y los deja junto con la página
# en public/ (eso es lo único que se publica; el código de la app NO sale).
set -euo pipefail

APK_URL="https://muse.ai/files/1284051021449502/1741269400849184/oee4le0biiup0ovj84ks3uyh/SENE-VENTAS.apk"
VIDEO_URL="https://muse.ai/files/1284051021449502/2718668345317196/fnskdkivwy3olh5sloe0qpu9/sene-como-funciona-v4.mp4"
APK_SIZE_EXPECTED=4519873
VIDEO_SIZE_EXPECTED=11619921

mkdir -p public
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-VENTAS.apk "$APK_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/sene-como-funciona-v4.mp4 "$VIDEO_URL"
cp index.html public/index.html

APK_SIZE=$(stat -c%s public/SENE-VENTAS.apk)
VIDEO_SIZE=$(stat -c%s public/sene-como-funciona-v4.mp4)
echo "APK: $APK_SIZE bytes (esperado $APK_SIZE_EXPECTED)"
echo "Video: $VIDEO_SIZE bytes (esperado $VIDEO_SIZE_EXPECTED)"
[ "$APK_SIZE" = "$APK_SIZE_EXPECTED" ] || { echo "ERROR: tamaño del APK no coincide"; exit 1; }
[ "$VIDEO_SIZE" = "$VIDEO_SIZE_EXPECTED" ] || { echo "ERROR: tamaño del video no coincide"; exit 1; }

python3 -c "import zipfile; zipfile.ZipFile('public/SENE-VENTAS.apk').testzip(); print('APK es un ZIP válido')"
file public/SENE-VENTAS.apk public/sene-como-funciona-v4.mp4
ls -l public/
