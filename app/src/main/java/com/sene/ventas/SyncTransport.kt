package com.sene.ventas

import android.content.Context
import org.json.JSONObject

/**
 * Transporte [SYNC] (diccionario v1, docs/DICCIONARIO-SYNC-v1.md).
 *
 * Después de construir el paquete [SYNC] cada 3 horas (SeneSync), este
 * transporte lo envía al servidor con POST /sync/upload y después pregunta
 * POST /sync/status para saber qué eventos confirmó SeneAdmin; los
 * confirmados se quitan de la cola con SeneSync.applyAck.
 *
 * Flujo completo: VENTAS sube el paquete → el servidor lo guarda pendiente
 * → SeneAdmin lo pide con /sync/pending y confirma con /sync/ack →
 * VENTAS lo ve en /sync/status y aplica el ACK local. Solo los eventos
 * confirmados dejan de reenviarse; sin duplicados (idempotente por ID).
 *
 * Best-effort: todo corre en un hilo de fondo y cualquier fallo (sin
 * internet, servidor caído, licencia no vigente) se traga en silencio.
 * Nunca bloquea la pantalla ni rompe la app: los eventos quedan pendientes
 * y el siguiente paquete los vuelve a incluir con un BATCH nuevo.
 * No hay botones nuevos ni cambios de pantalla.
 */
object SyncTransport {

    /** Respuesta de /sync/status interpretada. */
    data class StatusResult(val acked: List<String>, val pendingCount: Int)

    /** Interpreta el JSON de /sync/status. Sin teléfono ni red: pura. */
    fun parseStatusResponse(body: JSONObject): StatusResult {
        val acked = mutableListOf<String>()
        val arr = body.optJSONArray("acked")
        if (arr != null) for (i in 0 until arr.length()) {
            val id = arr.optString(i)
            if (id.isNotBlank()) acked.add(id)
        }
        return StatusResult(acked, body.optInt("pending_count", 0))
    }

    /** Extrae el BATCH=NNNNNN de un paquete [SYNC] (o "" si no viene). Pura. */
    fun extractBatch(packageText: String): String {
        for (raw in packageText.lines()) {
            val line = raw.trim()
            if (line.startsWith("BATCH=")) return line.removePrefix("BATCH=").trim()
        }
        return ""
    }

    /** Construye el texto ACK (diccionario §8) a partir de los IDs confirmados. Pura. */
    fun buildAckText(batch: String, okIds: List<String>, errorIds: List<String> = emptyList()): String {
        return "ACK\nBATCH=" + batch + "\nOK=" + okIds.joinToString(",") + "\nERROR=" + errorIds.joinToString(",")
    }

    /**
     * Envía el paquete a /sync/upload y después pregunta /sync/status para
     * aplicar el ACK. Best-effort, en hilo de fondo: nunca lanza excepciones.
     */
    fun sendPackageBestEffort(context: Context, packageText: String, installationId: String) {
        val appContext = context.applicationContext
        Thread {
            try {
                val upload = ActivationApi.post("/sync/upload", JSONObject()
                    .put("installation_id", installationId)
                    .put("package", packageText))
                if (upload.optBoolean("ok") != true) return@Thread
                val status = ActivationApi.post("/sync/status", JSONObject()
                    .put("installation_id", installationId))
                if (status.optBoolean("ok") != true) return@Thread
                val result = parseStatusResponse(status)
                if (result.acked.isEmpty()) return@Thread
                val batch = extractBatch(packageText)
                SeneSync.applyAck(appContext, buildAckText(batch, result.acked))
            } catch (_: Exception) {
                // Best-effort: sin internet o con el servidor caído no pasa
                // nada; los eventos siguen pendientes para el próximo ciclo.
            }
        }.start()
    }
}
