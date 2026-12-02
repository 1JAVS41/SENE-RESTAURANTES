package com.sene.ventas

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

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
 * Camino inverso (punto 6): después de cada envío, VENTAS también baja
 * los cambios de perfil que el patrón hizo en SeneAdmin (POST
 * /sync/pending-ventas), los aplica con SeneSyncCore.applyReverseProfile
 * y confirma con POST /sync/ack (direction SENEADMIN). Así llegan solos
 * el perfil, el PIN, el horario y las vacaciones/permisos aprobados.
 *
 * Best-effort: todo corre en un hilo de fondo y cualquier fallo (sin
 * internet, servidor caído, licencia no vigente) nunca bloquea la pantalla
 * ni rompe la app: los eventos quedan pendientes y el siguiente paquete
 * los vuelve a incluir con un BATCH nuevo.
 *
 * F-10: si el envío falla (sin internet o el servidor no responde), el
 * MISMO paquete queda guardado y se reintenta solo en segundo plano con
 * WorkManager (SyncRetryWorker), con espera creciente entre intentos,
 * hasta que salga. El reintento manda el mismo texto, no crea otro
 * paquete; el servidor ignora los eventos ya confirmados (INSERT OR
 * IGNORE por event_id), así que reenviar no duplica nada. Los errores
 * que no se arreglan reintentando (licencia no vigente, negocio no
 * encontrado, paquete inválido) no se reintentan: el paquete queda
 * pendiente y el próximo envío lo vuelve a intentar.
 * No hay botones nuevos ni cambios de pantalla.
 */
object SyncTransport {

    /** Respuesta de /sync/status interpretada. */
    data class StatusResult(val acked: List<String>, val pendingCount: Int)

    /** Resultado de un intento de envío (F-10). */
    enum class SendOutcome { SENT, RETRY, GIVE_UP }

    /** Nombre único del trabajo de reintento en segundo plano (F-10). */
    const val RETRY_WORK_NAME = "sene-sync-retry"

    /** Espera inicial entre reintentos; WorkManager la va aumentando sola (F-10). */
    const val RETRY_BACKOFF_SECONDS = 30L

    private const val RETRY_PREFS = "sene_sync_retry"
    private const val KEY_RETRY_PACKAGE = "package"
    private const val KEY_RETRY_INSTALLATION_ID = "installation_id"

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

    /** Extrae los IDs de los eventos [EC] de un paquete [SYNC]. Pura. */
    fun extractEventIds(packageText: String): List<String> {
        val ids = mutableListOf<String>()
        for (raw in packageText.lines()) {
            val line = raw.trim()
            if (line.startsWith("[EC]")) {
                val id = SeneSyncCore.eventIdOf(line)
                if (id.isNotBlank()) ids.add(id)
            }
        }
        return ids
    }

    /** Decisión pura: ¿vale la pena reintentar este paquete? Sí si alguno de sus eventos sigue pendiente. */
    fun hasPendingEvents(packageIds: List<String>, pendingIds: List<String>): Boolean {
        if (packageIds.isEmpty()) return false
        val pending = pendingIds.toSet()
        return packageIds.any { it in pending }
    }

    /**
     * Decisión pura: ¿qué se hace con el resultado de un intento de envío?
     * Sin internet (excepción) o con el servidor sin responder: reintentar.
     * Licencia no vigente, negocio no encontrado o paquete inválido: no
     * reintentar lo mismo, que no se arregla solo. Subida bien y estado
     * preguntado: enviado (aunque SeneAdmin aún no haya confirmado nada,
     * el paquete ya está en el servidor).
     */
    fun outcomeOf(uploadOk: Boolean, uploadError: String, statusOk: Boolean, threw: Boolean): SendOutcome {
        if (threw) return SendOutcome.RETRY
        if (!uploadOk) {
            if (uploadError == "LICENCIA_NO_VIGENTE" || uploadError == "NEGOCIO_NO_ENCONTRADO" ||
                uploadError == "PAQUETE_INVALIDO") return SendOutcome.GIVE_UP
            return SendOutcome.RETRY
        }
        if (!statusOk) return SendOutcome.RETRY
        return SendOutcome.SENT
    }

    /** Construye el texto ACK (diccionario §8) a partir de los IDs confirmados. Pura. */
    fun buildAckText(batch: String, okIds: List<String>, errorIds: List<String> = emptyList()): String {
        return "ACK\nBATCH=" + batch + "\nOK=" + okIds.joinToString(",") + "\nERROR=" + errorIds.joinToString(",")
    }

    /**
     * Envía el paquete una vez, en el hilo que llama (síncrono): sube a
     * /sync/upload y pregunta /sync/status para aplicar el ACK.
     * Nunca lanza excepciones: si algo falla, devuelve el resultado.
     */
    fun sendPackageOutcome(context: Context, packageText: String, installationId: String): SendOutcome {
        return try {
            val upload = ActivationApi.post("/sync/upload", JSONObject()
                .put("installation_id", installationId)
                .put("package", packageText))
            if (upload.optBoolean("ok") != true) {
                return outcomeOf(false, upload.optString("error"), false, false)
            }
            val status = ActivationApi.post("/sync/status", JSONObject()
                .put("installation_id", installationId))
            if (status.optBoolean("ok") != true) {
                return outcomeOf(true, "", false, false)
            }
            val result = parseStatusResponse(status)
            if (result.acked.isNotEmpty()) {
                val batch = extractBatch(packageText)
                SeneSync.applyAck(context.applicationContext, buildAckText(batch, result.acked))
            }
            // Camino inverso (punto 6): después de cada envío, bajar los
            // cambios de perfil de SeneAdmin. Best-effort: nunca bloquea
            // el envío ni rompe la app si algo falla.
            try { pullReverseProfiles(context.applicationContext, installationId) } catch (_: Exception) { }
            SendOutcome.SENT
        } catch (_: Exception) {
            outcomeOf(false, "", false, true)
        }
    }

    /** Resultado de una bajada de cambios de SeneAdmin. */
    data class ReversePull(val applied: Int, val errored: Int, val pulled: Boolean)

    /**
     * Pide los cambios pendientes de SeneAdmin (POST /sync/pending-ventas),
     * aplica cada TR y cada BT (baja de trabajador) y confirma con POST
     * /sync/ack (direction SENEADMIN). Best-effort: nunca lanza
     * excepciones. Los eventos que no son TR ni BT o que no se pudieron
     * aplicar van en ERROR para que el servidor no los vuelva a mandar
     * (el servidor los marca y no los re-entrega).
     */
    fun pullReverseProfiles(context: Context, installationId: String): ReversePull {
        val appContext = context.applicationContext
        return try {
            val resp = ActivationApi.post("/sync/pending-ventas", JSONObject().put("installation_id", installationId))
            if (resp.optBoolean("ok") != true) return ReversePull(0, 0, false)
            val packageText = resp.optString("package", "")
            if (packageText.isBlank()) return ReversePull(0, 0, false)
            val batch = resp.optString("batch", "")
            val pkg = SeneSyncCore.parseSyncPackage(packageText) ?: return ReversePull(0, 0, false)
            val ok = mutableListOf<String>()
            val errors = mutableListOf<String>()
            for (fields in pkg.events) {
                val id = fields["ID"] ?: ""
                if (id.isBlank()) continue
                val type = fields["T"]
                if (type != SeneSyncCore.T_WORKER_PROFILE && type != SeneSyncCore.T_WORKER_REMOVED) {
                    errors.add(id)
                    continue
                }
                val applied = if (type == SeneSyncCore.T_WORKER_REMOVED)
                    SeneSyncCore.applyWorkerRemoval(appContext, fields)
                else SeneSyncCore.applyReverseProfile(appContext, fields)
                if (applied.ok) ok.add(id) else errors.add(id)
            }
            if ((ok.isNotEmpty() || errors.isNotEmpty()) && batch.isNotBlank()) {
                try {
                    ActivationApi.post("/sync/ack", JSONObject()
                        .put("installation_id", installationId)
                        .put("batch", batch)
                        .put("ok", JSONArray(ok))
                        .put("error", JSONArray(errors))
                        .put("direction", "SENEADMIN"))
                } catch (_: Exception) {
                    // El ACK falló: los eventos siguen pendientes en el
                    // servidor y vuelven a bajar. Nada se pierde.
                }
            }
            ReversePull(ok.size, errors.size, true)
        } catch (_: Exception) {
            ReversePull(0, 0, false)
        }
    }

    /** Guarda el paquete que falló para reintentarlo en segundo plano (F-10). */
    fun saveRetryPackage(context: Context, packageText: String, installationId: String) {
        context.getSharedPreferences(RETRY_PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_RETRY_PACKAGE, packageText)
            .putString(KEY_RETRY_INSTALLATION_ID, installationId)
            .apply()
    }

    /** El paquete guardado para reintentar (texto + installationId), o null si no hay. */
    fun retryPackage(context: Context): Pair<String, String>? {
        val p = context.getSharedPreferences(RETRY_PREFS, Context.MODE_PRIVATE)
        val pkg = p.getString(KEY_RETRY_PACKAGE, null)
        val id = p.getString(KEY_RETRY_INSTALLATION_ID, null)
        if (pkg.isNullOrBlank() || id.isNullOrBlank()) return null
        return pkg to id
    }

    /** Borra el paquete guardado, solo si sigue siendo el mismo texto (F-10). */
    fun clearRetryPackage(context: Context, packageText: String) {
        val p = context.getSharedPreferences(RETRY_PREFS, Context.MODE_PRIVATE)
        if (p.getString(KEY_RETRY_PACKAGE, null) == packageText) {
            p.edit().remove(KEY_RETRY_PACKAGE).remove(KEY_RETRY_INSTALLATION_ID).apply()
        }
    }

    /**
     * Programa el reintento en segundo plano (F-10): guarda el MISMO
     * paquete y pide a WorkManager que lo mande cuando haya internet,
     * con espera creciente entre intentos. Si ya había un reintento
     * esperando, se queda ese (leerá el paquete nuevo guardado).
     */
    fun scheduleRetry(context: Context, packageText: String, installationId: String) {
        val appContext = context.applicationContext
        saveRetryPackage(appContext, packageText, installationId)
        val request = OneTimeWorkRequestBuilder<SyncRetryWorker>()
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork(RETRY_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Envía el paquete a /sync/upload y después pregunta /sync/status para
     * aplicar el ACK. Best-effort, en hilo de fondo: nunca lanza excepciones.
     * F-10: si el envío falla, se programa el reintento solo en segundo plano.
     */
    fun sendPackageBestEffort(context: Context, packageText: String, installationId: String) {
        val appContext = context.applicationContext
        Thread {
            if (sendPackageOutcome(appContext, packageText, installationId) == SendOutcome.RETRY) {
                scheduleRetry(appContext, packageText, installationId)
            }
        }.start()
    }
}
