# Página de descarga — SENE

Página pública donde los clientes descargan las dos apps (**SENE VENTAS** y
**SeneAdmin**) y ven el video de cómo funciona. Vive en
https://sene-ventas.pages.dev (Cloudflare Pages, plan gratis). Desplegada
2026-12-03; SeneAdmin agregada 2026-12-03 (cada cliente lleva las dos APK
para trabajar: VENTAS en la caja y SeneAdmin para el patrón).

## Archivos

- `index.html` — la página (diseño C "Llamativa", elegido por el dueño).
- `build.sh` — el build de Cloudflare Pages descarga las dos APK y el video
  desde los enlaces públicos de Muse, verifica que sean los archivos
  correctos por tamaño y los deja junto con la página en `public/`. Eso es lo
  único que se publica; el código de la app NO sale en el sitio.
- `SENE-VENTAS.apk`, `SENE-ADMIN.apk` y `sene-como-funciona-v4.mp4` — NO están
  en el repo (son binarios). El build los descarga y los publica junto con la
  página, así los botones de descarga y el video salen del mismo sitio.

## Notas

- Los enlaces de Muse de `build.sh` caducan el 2026-12-05 ~23:55 UTC. Si hay
  que volver a desplegar después de esa fecha, hay que subir las APK y el
  video a enlaces públicos nuevos y actualizar `build.sh`.
- SENE VENTAS es el build fb744258 (pago con tarjeta por Stripe).
- SeneAdmin es el build #550 (rama guardian 0e0dd4f4: caja por fecha,
  FIN DE SEMANA y flechas).
- La página no tiene ningún texto de WhatsApp (orden del dueño 2026-12-03).
- Esta rama (`sene-ventas-web`) solo lleva la página; no toca el código de la app.
