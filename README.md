# Página de descarga — SENE VENTAS

Página pública donde los clientes descargan la app **SENE VENTAS** y ven el video
de cómo funciona. Vive en https://sene-ventas.pages.dev (Cloudflare Pages, plan gratis).
Desplegada 2026-12-03.

## Archivos

- `index.html` — la página (diseño C "Llamativa", elegido por el dueño).
- `build.sh` — el build de Cloudflare Pages descarga el APK y el video desde los
  enlaces públicos de Muse, verifica que sean los archivos correctos por tamaño
  y los deja junto con la página en `public/`. Eso es lo único que se publica;
  el código de la app NO sale en el sitio.
- `SENE-VENTAS.apk` y `sene-como-funciona-v4.mp4` — NO están en el repo (son
  binarios). El build los descarga y los publica junto con la página, así el botón
  de descarga y el video salen del mismo sitio.

## Notas

- Los enlaces de Muse de `build.sh` caducan el 2026-12-05 ~23:18 UTC. Si hay que
  volver a desplegar después de esa fecha, hay que subir el APK y el video a un
  enlace público nuevo y actualizar `build.sh`.
- El APK es el build fb744258 de SENE VENTAS (pago con tarjeta por Stripe).
- Esta rama (`sene-ventas-web`) solo lleva la página; no toca el código de la app.
