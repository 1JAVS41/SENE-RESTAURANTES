#!/bin/bash
# Build de la página de descarga de SENE (Cloudflare Pages).
# Los archivos (las dos APK y el video) viven EN ESTA RAMA, junto con
# index.html — ya no se descargan de enlaces temporales de Muse, así que
# nada vence (arreglo 2026-12-05: el enlace del video venció y atoró la
# página). Al subir una APK nueva: reemplazar el archivo aquí y subir su
# variable de versión.
# La página ofrece las APK por separado Y juntas en un ZIP
# (orden del dueño 2026-12-04 23:35 CST: "Separado y ambas juntas").
set -euo pipefail

# --- VERSIONES (subir en 1 con cada actualización: 3.0.1, 3.0.2...) ---
VENTAS_VERSION="3.0.7"
ADMIN_VERSION="3.0.8"

# --- TAMAÑOS Y HASHES ESPERADOS (verificar tras cada actualización) ---
VENTAS_SIZE_EXPECTED=5333132
ADMIN_SIZE_EXPECTED=5362471
VIDEO_SIZE_EXPECTED=13263820
VENTAS_SHA256_EXPECTED="051efe86e2bcfe71a1da322f1ba87ef510ae82b43468fdbe63d19ff9dcdac7c5"
ADMIN_SHA256_EXPECTED="292c68789a0be3c18ca2987380082c8e4b42f3dd25afd0969afe5ac66f68ac92"
VIDEO_SHA256_EXPECTED="316ace15b2c131ffe87144a79d853c7fa9d57811589973abadf3ab4273cc329f"

mkdir -p public
cp SENE-VENTAS.apk public/SENE-VENTAS.apk
cp SENE-ADMIN.apk public/SENE-ADMIN.apk
cp sene-como-funciona-v6.mp4 public/sene-como-funciona-v6.mp4
cp index.html public/index.html
sed -i "s/__VENTAS_VERSION__/$VENTAS_VERSION/g; s/__ADMIN_VERSION__/$ADMIN_VERSION/g" public/index.html

VENTAS_SIZE=$(stat -c%s public/SENE-VENTAS.apk)
ADMIN_SIZE=$(stat -c%s public/SENE-ADMIN.apk)
VIDEO_SIZE=$(stat -c%s public/sene-como-funciona-v6.mp4)
echo "VENTAS: $VENTAS_SIZE bytes (esperado $VENTAS_SIZE_EXPECTED)"
echo "ADMIN: $ADMIN_SIZE bytes (esperado $ADMIN_SIZE_EXPECTED)"
echo "Video: $VIDEO_SIZE bytes (esperado $VIDEO_SIZE_EXPECTED)"
[ "$VENTAS_SIZE" = "$VENTAS_SIZE_EXPECTED" ] || { echo "ERROR: tamaño de SENE-VENTAS.apk no coincide"; exit 1; }
[ "$ADMIN_SIZE" = "$ADMIN_SIZE_EXPECTED" ] || { echo "ERROR: tamaño de SENE-ADMIN.apk no coincide"; exit 1; }
[ "$VIDEO_SIZE" = "$VIDEO_SIZE_EXPECTED" ] || { echo "ERROR: tamaño del video no coincide"; exit 1; }

VENTAS_SHA256=$(sha256sum public/SENE-VENTAS.apk | cut -d' ' -f1)
ADMIN_SHA256=$(sha256sum public/SENE-ADMIN.apk | cut -d' ' -f1)
VIDEO_SHA256=$(sha256sum public/sene-como-funciona-v6.mp4 | cut -d' ' -f1)
echo "VENTAS sha256: $VENTAS_SHA256 (esperado $VENTAS_SHA256_EXPECTED)"
echo "ADMIN sha256: $ADMIN_SHA256 (esperado $ADMIN_SHA256_EXPECTED)"
echo "Video sha256: $VIDEO_SHA256 (esperado $VIDEO_SHA256_EXPECTED)"
[ "$VENTAS_SHA256" = "$VENTAS_SHA256_EXPECTED" ] || { echo "ERROR: sha256 de SENE-VENTAS.apk no coincide"; exit 1; }
[ "$ADMIN_SHA256" = "$ADMIN_SHA256_EXPECTED" ] || { echo "ERROR: sha256 de SENE-ADMIN.apk no coincide"; exit 1; }
[ "$VIDEO_SHA256" = "$VIDEO_SHA256_EXPECTED" ] || { echo "ERROR: sha256 del video no coincide"; exit 1; }

python3 -c "import zipfile; zipfile.ZipFile('public/SENE-VENTAS.apk').testzip(); print('SENE-VENTAS.apk es un ZIP válido')"
python3 -c "import zipfile; zipfile.ZipFile('public/SENE-ADMIN.apk').testzip(); print('SENE-ADMIN.apk es un ZIP válido')"

# UN archivo con las dos APK (el botón "DESCARGAR LAS DOS APK").
# Las APK sueltas (SENE-VENTAS.apk y SENE-ADMIN.apk) ya quedaron en
# public/ arriba, para los botones de descarga por separado.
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
file public/SENE.zip public/SENE-VENTAS.apk public/SENE-ADMIN.apk public/sene-como-funciona-v6.mp4
ls -l public/
