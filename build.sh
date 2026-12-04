#!/bin/bash
# Build de la página de descarga de SENE (Cloudflare Pages).
# Descarga las dos APK NUEVAS (con avisos) y el video desde los enlaces
# públicos de Muse, verifica que sean los archivos correctos por tamaño y
# por hash, crea UN solo ZIP con las dos APK y lo deja junto con la página
# en public/ (eso es lo único que se publica; el código de la app NO sale).
# Los botones de la página descargan el ZIP, no las APK por separado
# (orden del dueño 2026-12-03 20:55 CST).
set -euo pipefail

# --- RELLENAR TRAS LAS COMPILACIONES (ver NOTAS.md) ---
VENTAS_URL="https://muse.ai/files/1284051021449502/1175644301530757/os2xzk2hpgl26lk5gvl7ywyx/SENE-VENTAS-firmada.apk"
ADMIN_URL="https://muse.ai/files/1284051021449502/2194941101908575/jtuhc98gha8y9c8pmxvhpm1h/SENE-ADMIN-firmada.apk"
VIDEO_URL="https://muse.ai/files/1284051021449502/1194792562968987/tmms5n3q6xhkccnqsq56rq6r/sene-como-funciona-v5.mp4"
VENTAS_SIZE_EXPECTED=4523969
ADMIN_SIZE_EXPECTED=5317415
VIDEO_SIZE_EXPECTED=13279456
VENTAS_SHA256_EXPECTED="2f157e0b720a9f170acd5aeb550566862200624708dd188538d41f98646b4b86"
ADMIN_SHA256_EXPECTED="b87b9812deed28f4ca4dbb61e6418d7e8d186de4a2ad3c68f382ef395c6503a5"
VIDEO_SHA256_EXPECTED="bc782935ba6101807b15d1eca082985f52c279d5cd3383e6a5bcb36273c11d4b"

mkdir -p public
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-VENTAS.apk "$VENTAS_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-ADMIN.apk "$ADMIN_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/sene-como-funciona-v5.mp4 "$VIDEO_URL"
cp index.html public/index.html

VENTAS_SIZE=$(stat -c%s public/SENE-VENTAS.apk)
ADMIN_SIZE=$(stat -c%s public/SENE-ADMIN.apk)
VIDEO_SIZE=$(stat -c%s public/sene-como-funciona-v5.mp4)
echo "VENTAS: $VENTAS_SIZE bytes (esperado $VENTAS_SIZE_EXPECTED)"
echo "ADMIN: $ADMIN_SIZE bytes (esperado $ADMIN_SIZE_EXPECTED)"
echo "Video: $VIDEO_SIZE bytes (esperado $VIDEO_SIZE_EXPECTED)"
[ "$VENTAS_SIZE" = "$VENTAS_SIZE_EXPECTED" ] || { echo "ERROR: tamaño de SENE-VENTAS.apk no coincide"; exit 1; }
[ "$ADMIN_SIZE" = "$ADMIN_SIZE_EXPECTED" ] || { echo "ERROR: tamaño de SENE-ADMIN.apk no coincide"; exit 1; }
[ "$VIDEO_SIZE" = "$VIDEO_SIZE_EXPECTED" ] || { echo "ERROR: tamaño del video no coincide"; exit 1; }

VENTAS_SHA256=$(sha256sum public/SENE-VENTAS.apk | cut -d' ' -f1)
ADMIN_SHA256=$(sha256sum public/SENE-ADMIN.apk | cut -d' ' -f1)
VIDEO_SHA256=$(sha256sum public/sene-como-funciona-v5.mp4 | cut -d' ' -f1)
echo "VENTAS sha256: $VENTAS_SHA256 (esperado $VENTAS_SHA256_EXPECTED)"
echo "ADMIN sha256: $ADMIN_SHA256 (esperado $ADMIN_SHA256_EXPECTED)"
echo "Video sha256: $VIDEO_SHA256 (esperado $VIDEO_SHA256_EXPECTED)"
[ "$VENTAS_SHA256" = "$VENTAS_SHA256_EXPECTED" ] || { echo "ERROR: sha256 de SENE-VENTAS.apk no coincide"; exit 1; }
[ "$ADMIN_SHA256" = "$ADMIN_SHA256_EXPECTED" ] || { echo "ERROR: sha256 de SENE-ADMIN.apk no coincide"; exit 1; }
[ "$VIDEO_SHA256" = "$VIDEO_SHA256_EXPECTED" ] || { echo "ERROR: sha256 del video no coincide"; exit 1; }

python3 -c "import zipfile; zipfile.ZipFile('public/SENE-VENTAS.apk').testzip(); print('SENE-VENTAS.apk es un ZIP válido')"
python3 -c "import zipfile; zipfile.ZipFile('public/SENE-ADMIN.apk').testzip(); print('SENE-ADMIN.apk es un ZIP válido')"

# UN solo archivo con las dos APK (los botones descargan este ZIP).
python3 -c "
import zipfile
z = zipfile.ZipFile('public/SENE.zip', 'w', zipfile.ZIP_DEFLATED)
z.write('public/SENE-VENTAS.apk', 'SENE-VENTAS.apk')
z.write('public/SENE-ADMIN.apk', 'SENE-ADMIN.apk')
z.close()
names = zipfile.ZipFile('public/SENE.zip').namelist()
assert names == ['SENE-VENTAS.apk', 'SENE-ADMIN.apk'], names
print('SENE.zip creado con:', names)
"
file public/SENE.zip public/SENE-VENTAS.apk public/SENE-ADMIN.apk public/sene-como-funciona-v5.mp4
ls -l public/
