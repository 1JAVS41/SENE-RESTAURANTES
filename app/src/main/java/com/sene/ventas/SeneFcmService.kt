package com.sene.ventas

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Recepción push FCM — VENTAS recibe al instante la decisión del patrón.
 *
 * Orden del dueño (2026-12-04): cuando el patrón aprueba o rechaza un
 * préstamo o un consumo en SeneAdmin, el trabajador debe enterarse aunque
 * VENTAS esté cerrada. El servidor avisa con un mensaje FCM de datos
 * (type="sync") y este servicio, al recibirlo, corre el mismo camino
 * inverso que ya existe: bajar los pendientes de SeneAdmin y aplicar
 * cada decisión (ver SyncTransport.pullReverseProfiles). El aviso visible
 * ("Tu préstamo fue aprobado.") lo muestra SeneNotifications, como siempre.
 *
 * No hay UI nueva y no se muestra ninguna notificación aquí: el push solo
 * despierta el camino inverso. El reporte de 3 horas y la alarma de fin
 * de turno no se tocan.
 *
 * Todo es best-effort y con try/catch: si algo falla, la app nunca se
 * cierra por culpa de un push.
 */
class SeneFcmService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        try {
            // Solo nos interesan los avisos de novedades [SYNC]. Cualquier
            // otro mensaje (si lo hubiera) se ignora sin hacer nada.
            if (message.data["type"] != "sync") return
            Thread {
                try {
                    // pullReverseProfiles es síncrono: nunca en el hilo
                    // principal. Best-effort: si no hay red o el servidor
                    // no responde, la decisión queda pendiente y llega por
                    // los caminos que ya existen (al mandar un reporte o
                    // al abrir MIS SOLICITUDES).
                    SyncTransport.pullReverseProfiles(
                        applicationContext,
                        ActivationApi.installationId(applicationContext)
                    )
                } catch (_: Exception) {
                }
            }.start()
        } catch (_: Exception) {
            // Nunca cerrar la app por un push.
        }
    }

    override fun onNewToken(token: String) {
        try {
            // El token cambió (reinstalación, limpieza de datos...): se
            // registra de nuevo para que el servidor sepa a qué teléfono
            // avisar. Si aún no hay vínculo por QR, no hay nada que
            // registrar y se intentará de nuevo al abrir la app.
            SeneFcmTokenRegistrar.register(applicationContext, token)
        } catch (_: Exception) {
        }
    }
}
