# Página de descarga — SENE (por separado y juntas)

Página pública donde los clientes descargan las dos apps (**SENE VENTAS** y
**SeneAdmin**) y ven el video de cómo funciona. Vive en
https://sene-ventas.pages.dev (Cloudflare Pages, plan gratis). Desplegada
2026-12-03; SeneAdmin agregada 2026-12-03 (cada cliente lleva las dos APK
para trabajar: VENTAS en la caja y SeneAdmin para el patrón).

## Descarga por separado y juntas (orden del dueño 2026-12-04 23:35 CST: "Separado y ambas juntas")

La página ofrece las dos formas: el botón principal descarga **un solo
archivo `SENE.zip`** que trae las dos APK adentro (`SENE-VENTAS.apk` y
`SENE-ADMIN.apk`), y además hay botones por separado para bajar solo
**SENE VENTAS** (`SENE-VENTAS.apk`) o solo **SeneAdmin** (`SENE-ADMIN.apk`).
El cliente elige: las dos juntas en el ZIP, o cada app por su lado.

## Archivos

- `index.html` — la página (diseño C "Llamativa", elegido por el dueño).
- `build.sh` — el build de Cloudflare Pages descarga las dos APK y el video
  desde los enlaces públicos de Muse, verifica que sean los archivos
  correctos por tamaño y por hash, crea `SENE.zip` con las dos APK y deja
  las dos APK sueltas junto con la página en `public/`. Eso es lo único que
  se publica; el código de la app NO sale en el sitio.
- `SENE.zip`, `SENE-VENTAS.apk`, `SENE-ADMIN.apk` y
  `sene-como-funciona-v4.mp4` — NO están en el repo (son binarios). El build
  los descarga/crea y los publica junto con la página, así los botones de
  descarga y el video salen del mismo sitio.

## Notas

- Los enlaces de Muse de `build.sh` caducan (los de las APK nuevas se
  anotan en NOTAS.md al subirlas). Si hay que volver a desplegar después de
  esa fecha, hay que subir las APK y el video a enlaces públicos nuevos y
  actualizar `build.sh`.
- SENE VENTAS con avisos: main `9ec088a0` (SeneNotifications.kt + alarma de
  cierre de turno).
- SeneAdmin con avisos: rama guardian `183143cc` (SeneNotifier.kt).
- La página no tiene ningún texto de WhatsApp (orden del dueño 2026-12-03).
- Esta rama (`sene-ventas-web`) solo lleva la página; no toca el código de la app.
