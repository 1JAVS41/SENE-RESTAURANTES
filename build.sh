#!/bin/bash
# Build de la página de descarga de SENE (Cloudflare Pages).
# Descarga las dos APK y el video desde los enlaces públicos de Muse,
# verifica que sean los archivos correctos por tamaño y por hash, crea
# UN ZIP con las dos APK y deja las dos APK sueltas junto con la página
# en public/ (eso es lo único que se publica; el código de la app NO sale).
# La página ofrece las APK por separado Y juntas en un ZIP
# (orden del dueño 2026-12-04 23:35 CST: "Separado y ambas juntas").
set -euo pipefail

# --- RELLENAR TRAS LAS COMPILACIONES (ver NOTAS.md) ---
# re-deploy 2026-12-05 11:00 CST (la pagina no actualizo tras el push anterior)
VENTAS_URL="https://muse.ai/files/1284051021449502/2230510664490339/7pq9parw997dgna1fifkancw/SENE-VENTAS-nueva-2026-12-05-oscura.apk"
ADMIN_URL="https://muse.ai/files/1284051021449502/1176504628154577/6u44yida2s4e2ve59tbvt1kn/SENE-ADMIN-nueva-2026-12-05.apk"
VIDEO_URL="https://muse.ai/files/1284051021449502/1999353668110208/phmyygdkfi7mxrnp5i5s8q01/sene-como-funciona-v6.mp4"
VENTAS_SIZE_EXPECTED=5300364
ADMIN_SIZE_EXPECTED=5321511
VIDEO_SIZE_EXPECTED=13263820
VENTAS_SHA256_EXPECTED="4e909c239cc68bfaf49140c639ef94eeb8a314ce40f5048ed18121321f68a88b"
ADMIN_SHA256_EXPECTED="bba77567cccbf60322f150909ee8eaef03b6169eb1d4e47eaabff760758446cb"
VIDEO_SHA256_EXPECTED="316ace15b2c131ffe87144a79d853c7fa9d57811589973abadf3ab4273cc329f"

mkdir -p public
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-VENTAS.apk "$VENTAS_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/SENE-ADMIN.apk "$ADMIN_URL"
curl -sSL -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36" -o public/sene-como-funciona-v6.mp4 "$VIDEO_URL"
cp index.html public/index.html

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
