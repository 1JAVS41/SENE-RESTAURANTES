#!/bin/bash
# Build de la página de descarga de SENE (Cloudflare Pages).
# Descarga las dos APK y el video desde los enlaces públicos de Muse, verifica
# que sean los archivos correctos por tamaño y los deja junto con la página
# en public/ (eso es lo único que se publica; el código de la app NO sale).
set -euo pipefail

VENTAS_URL="https://muse.ai/files/1284051021449502/1885777972428553/5ml59gey3sn3y97eb0rib6u8/SENE-VENTAS-firmada.apk"
ADMIN_URL="https://muse.ai/files/1284051021449502/1463938125721323/591ejxp3jskatv3zpdvg0ffu/SENE-ADMIN-firmada.apk"
VIDEO_URL="https://muse.ai/files/1284051021449502/29240341422289405/hvoz18m9bc408yos2fznjwh4/sene-como-funciona-v4.mp4"
VENTAS_SIZE_EXPECTED=4519873
ADMIN_SIZE_EXPECTED=5309223
VIDEO_SIZE_EXPECTED=11619921

mkdir -p public
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-VENTAS.apk "$VENTAS_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-ADMIN.apk "$ADMIN_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/sene-como-funciona-v4.mp4 "$VIDEO_URL"
cp index.html public/index.html

VENTAS_SIZE=$(stat -c%s public/SENE-VENTAS.apk)
ADMIN_SIZE=$(stat -c%s public/SENE-ADMIN.apk)
VIDEO_SIZE=$(stat -c%s public/sene-como-funciona-v4.mp4)
echo "VENTAS: $VENTAS_SIZE bytes (esperado $VENTAS_SIZE_EXPECTED)"
echo "ADMIN: $ADMIN_SIZE bytes (esperado $ADMIN_SIZE_EXPECTED)"
echo "Video: $VIDEO_SIZE bytes (esperado $VIDEO_SIZE_EXPECTED)"
[ "$VENTAS_SIZE" = "$VENTAS_SIZE_EXPECTED" ] || { echo "ERROR: tamaño de SENE-VENTAS.apk no coincide"; exit 1; }
[ "$ADMIN_SIZE" = "$ADMIN_SIZE_EXPECTED" ] || { echo "ERROR: tamaño de SENE-ADMIN.apk no coincide"; exit 1; }
[ "$VIDEO_SIZE" = "$VIDEO_SIZE_EXPECTED" ] || { echo "ERROR: tamaño del video no coincide"; exit 1; }

python3 -c "import zipfile; zipfile.ZipFile('public/SENE-VENTAS.apk').testzip(); print('SENE-VENTAS.apk es un ZIP válido')"
python3 -c "import zipfile; zipfile.ZipFile('public/SENE-ADMIN.apk').testzip(); print('SENE-ADMIN.apk es un ZIP válido')"
file public/SENE-VENTAS.apk public/SENE-ADMIN.apk public/sene-como-funciona-v4.mp4
ls -l public/
