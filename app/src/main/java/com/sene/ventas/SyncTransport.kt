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
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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
 * Autorización de préstamos y consumos (dueño 2026-12-02; consumos
 * desde la decisión del dueño 2026-12-02 11:09 CST): por ese mismo
 * camino baja también la decisión del patrón sobre cada préstamo (un
 * evento PR con R=S autorizado o R=N rechazado, que se aplica con
 * SeneSyncCore.applyLoanDecision) y sobre cada consumo (un evento CO
 * con R=S/R=N, que se aplica con SeneSyncCore.applyConsumptionDecision).
 * Sin ruta nueva y sin tipo nuevo: el servidor ya acepta PR y CO y el
 * paquete inverso ya existe.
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
 *
 * A13: cada llamada /sync/... se firma con HMAC-SHA-256 (postSigned):
 * la clave es el SHA-256 del código de activación guardado cifrado al
 * activar (ActivationApi.savedActivationCode, la misma clave que el
 * servidor guarda como activation_codes.code_hash). Sin código guardado
 * la llamada sale sin firma y el servidor la acepta (modo transición);
 * con firma inválida o caducada el servidor responde 401
 * FIRMA_INVALIDA. La sharedKey del QR NO se usa aquí: es la clave de
 * los reportes para Muse y el servidor nunca la ve.
 */
object SyncTransport {

    /** Respuesta de /sync/status interpretada. `hasMore` con
     * `nextSince`/`nextSinceId` es la paginación por marca de agua
     * (A11): mientras haya más confirmados, se sigue con esos valores.
     * `errored` (M16, auditoría 2026-12-07) son los eventos en error
     * terminal en el servidor: nunca se van a confirmar y hay que
     * apartarlos de la cola local en vez de reenviarlos para siempre. */
    data class StatusResult(
        val acked: List<String>,
        val pendingCount: Int,
        val hasMore: Boolean = false,
        val nextSince: String? = null,
        val nextSinceId: String? = null,
        val ackedTotal: Int = 0,
        val errored: List<String> = emptyList()
    )

    /** Resultado de un intento de envío (F-10). */
    enum class SendOutcome { SENT, RETRY, GIVE_UP }

    /** Nombre único del trabajo de reintento en segundo plano (F-10). */
    const val RETRY_WORK_NAME = "sene-sync-retry"

    /** Espera inicial entre reintentos; WorkManager la va aumentando sola (F-10). */
    const val RETRY_BACKOFF_SECONDS = 30L

    private const val RETRY_PREFS = "sene_sync_retry"
    private const val KEY_RETRY_PACKAGE = "package"
    private const val KEY_RETRY_INSTALLATION_ID = "installation_id"

    // L15 (auditoría 2026-12-07, A11): marca de agua de /sync/status —
    // (acked_at, event_id) del último confirmado que este teléfono ya
    // vio. Con ella cada ciclo pide solo los confirmados nuevos, en vez
    // de barrer todos los confirmados históricos desde 1970 cada vez
    // que el negocio acumula más de 500.
    private const val STATUS_PREFS = "sene_sync_status"
    private const val KEY_STATUS_SINCE = "status_since"
    private const val KEY_STATUS_SINCE_ID = "status_since_id"

    /** Interpreta el JSON de /sync/status. Sin teléfono ni red: pura. */
    fun parseStatusResponse(body: JSONObject): StatusResult {
        val acked = mutableListOf<String>()
        val arr = body.optJSONArray("acked")
        if (arr != null) for (i in 0 until arr.length()) {
            val id = arr.optString(i)
            if (id.isNotBlank()) acked.add(id)
        }
        val errored = mutableListOf<String>()
        val errArr = body.optJSONArray("errored")
        if (errArr != null) for (i in 0 until errArr.length()) {
            val id = errArr.optString(i)
            if (id.isNotBlank()) errored.add(id)
        }
        return StatusResult(
            acked,
            body.optInt("pending_count", 0),
            body.optBoolean("has_more", false),
            body.optString("next_since", "").takeIf { it.isNotBlank() },
            body.optString("next_since_id", "").takeIf { it.isNotBlank() },
            body.optInt("acked_total", 0),
            errored
        )
    }

    // ---------- Firma HMAC-SHA-256 de las llamadas /sync/* (A13) ----------

    /** Bytes en hex minúsculo. Pura. */
    fun bytesToHexLower(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) out.append(String.format("%02x", b.toInt() and 0xFF))
        return out.toString()
    }

    /** SHA-256 de un texto (UTF-8). Pura. */
    fun sha256Bytes(value: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))

    /** HMAC-SHA-256 en hex minúsculo. Pura. */
    fun hmacSha256Hex(keyBytes: ByteArray, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        return bytesToHexLower(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
    }

    /**
     * Mensaje exacto que se firma (A13, igual que el servidor):
     * "<timestamp>\n<METHOD>\n<path>\n<body>". El timestamp es el mismo
     * del encabezado, el método es POST en mayúsculas, el camino es solo
     * el camino (por ejemplo /sync/upload, sin host ni query) y el cuerpo
     * es el JSON tal cual se envía, byte por byte. Pura.
     */
    fun signatureMessage(timestampSeconds: Long, method: String, path: String, body: String): String =
        "$timestampSeconds\n$method\n$path\n$body"

    /**
     * POST firmado a /sync/... (A13). Igual que ActivationApi.post (mismos
     * tiempos de espera, mismo _http_status y misma _server_time en la
     * respuesta), pero con los encabezados X-Sene-Signature y
     * X-Sene-Timestamp.
     *
     * La clave es el SHA-256 del código de activación guardado cifrado
     * al activar (ActivationApi.savedActivationCode): esos 32 bytes son
     * los que el servidor guarda como activation_codes.code_hash, así
     * que la firma verifica aunque el código se haya renovado (el
     * servidor prueba hasta los 10 códigos más recientes del negocio).
     * El cuerpo firmado es exactamente el que sale por el cable: se
     * serializa una sola vez y ese mismo texto se firma y se envía.
     *
     * La hora del encabezado es la hora verificada del servidor cuando
     * hay una vigente (F-08, nunca el reloj del teléfono para alargar
     * nada); si no hay, el reloj del teléfono. El servidor acepta
     * ±300 s de diferencia.
     *
     * Sin código guardado (teléfono aún no activado) la llamada sale
     * SIN firma y el servidor la acepta (modo transición). Si HAY
     * código guardado y no se puede firmar por cualquier motivo, la
     * llamada FALLA en vez de salir sin firma (M18, auditoría
     * 2026-12-07): salir sin firma en silencio dejaba el sync sin
     * autenticar sin que nadie lo notara. Nunca lanza excepciones por
     * la firma misma cuando no hay código: si el envío falla, lo hace
     * como cualquier fallo de red.
     *
     * Pública para que el registro del token FCM (/sync/register-push,
     * SeneFcmTokenRegistrar) pueda usarla con el mismo esquema cuando
     * se le autorice el cambio de una línea.
     */
    fun postSigned(context: Context, path: String, payload: JSONObject): JSONObject {
        val appContext = context.applicationContext
        val body = payload.toString()
        val timestampSeconds = ((ActivationApi.trustedNowMillis(appContext) ?: System.currentTimeMillis()) / 1000L)
        val code = try { ActivationApi.savedActivationCode(appContext) } catch (_: Exception) { "" }
        val connection = (URL(ActivationApi.BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 12000
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (code.isNotBlank()) {
                try {
                    val key = sha256Bytes(code)
                    val message = signatureMessage(timestampSeconds, "POST", path, body)
                    setRequestProperty("X-Sene-Signature", hmacSha256Hex(key, message))
                    setRequestProperty("X-Sene-Timestamp", timestampSeconds.toString())
                } catch (e: Exception) {
                    // M18: con código guardado, fallar en vez de salir
                    // sin firma en silencio.
                    throw IllegalStateException("No se pudo firmar la llamada $path", e)
                }
            }
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val respBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = if (respBody.isBlank()) JSONObject() else JSONObject(respBody)
            result.put("_http_status", status)
            // F-08: la respuesta trae la hora del servidor (cabecera Date).
            val serverTime = connection.getHeaderFieldDate("Date", 0L)
            if (serverTime > 0L) result.put("_server_time", serverTime)
            return result
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Pregunta /sync/status hasta vaciar los confirmados (A11).
     * Devuelve (todoBien, todosLosIdsConfirmados, idsEnErrorTerminal).
     *
     * Primera llamada sin marca de agua: los 500 confirmados más
     * recientes, como antes. Si el servidor dice has_more, se sigue
     * con la marca de agua (since/next_since + since_id/next_since_id)
     * desde el inicio, en páginas de hasta 5000, hasta has_more=false.
     * Así la cola local se vacía aunque SeneAdmin haya confirmado más
     * de 500 eventos entre dos consultas. Si una página falla a mitad
     * del barrido, se devuelve lo ya recogido con todoBien=false: lo
     * recogido sí se aplica y el próximo envío sigue donde quedó.
     * Con tope de seguridad de 20 páginas por envío.
     * Los eventos en error terminal (M16) se recogen en todas las
     * páginas: el servidor los informa en cada respuesta.
     */
    // L15 (auditoría 2026-12-07, A11): /sync/status con marca de agua
    // guardada. Sin marca (primera vez con este arreglo) se hace una
    // sola llamada vieja — los 500 confirmados más recientes — y se
    // siembra la marca con su confirmado más viejo; los ciclos
    // siguientes ya solo piden los confirmados posteriores a esa marca,
    // en páginas de 5000 hasta has_more=false. Así ya no se barre el
    // historial completo desde 1970 en cada envío cuando el negocio
    // acumula más de 500 confirmados. La marca avanza solo con el
    // cursor que devuelve el servidor (next_since/next_since_id del
    // último confirmado de cada página); sin avance del cursor se para
    // para no repetir lo mismo para siempre. Los confirmados anteriores
    // a la marca que siguieran en la cola local ya los barrió el código
    // viejo en cada ciclo, así que no se pierde ninguno nuevo.
    fun queryStatusAcked(context: Context, installationId: String): Triple<Boolean, List<String>, List<String>> {
        val appContext = context.applicationContext
        val allAcked = mutableListOf<String>()
        // El servidor informa TODOS los eventos en error en cada
        // página (M16): el conjunto evita repetirlos entre páginas.
        val allErrored = linkedSetOf<String>()
        val statusPrefs = appContext.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        val storedSince = statusPrefs.getString(KEY_STATUS_SINCE, null).orEmpty()
        val storedSinceId = statusPrefs.getString(KEY_STATUS_SINCE_ID, null).orEmpty()
        if (storedSince.isBlank()) {
            val first = try {
                postSigned(appContext, "/sync/status", JSONObject().put("installation_id", installationId))
            } catch (_: Exception) {
                return Triple(false, emptyList(), emptyList())
            }
            if (first.optBoolean("ok") != true) return Triple(false, emptyList(), emptyList())
            val result = parseStatusResponse(first)
            allAcked.addAll(result.acked)
            allErrored.addAll(result.errored)
            // Semilla con since_id vacío: si varios confirmados comparten
            // la misma marca de tiempo, el siguiente ciclo los vuelve a
            // pedir y no se pierde ninguno (los repetidos no hacen daño:
            // applyAck solo quita de la cola lo que sigue ahí).
            val seedSince = result.nextSince
            if (!seedSince.isNullOrBlank()) {
                statusPrefs.edit().putString(KEY_STATUS_SINCE, seedSince)
                    .putString(KEY_STATUS_SINCE_ID, "").apply()
            }
            return Triple(true, allAcked, allErrored.toList())
        }
        var since = storedSince
        var sinceId = storedSinceId
        for (page in 0 until 20) {
            val prevSince = since
            val prevSinceId = sinceId
            val resp = try {
                postSigned(appContext, "/sync/status", JSONObject()
                    .put("installation_id", installationId)
                    .put("since", since)
                    .put("since_id", sinceId)
                    .put("limit", 5000))
            } catch (_: Exception) {
                return Triple(false, allAcked, allErrored.toList())
            }
            if (resp.optBoolean("ok") != true) return Triple(false, allAcked, allErrored.toList())
            val result = parseStatusResponse(resp)
            allAcked.addAll(result.acked)
            allErrored.addAll(result.errored)
            val nextSince = result.nextSince
            val nextSinceId = result.nextSinceId
            if (!nextSince.isNullOrBlank() && !nextSinceId.isNullOrBlank()) {
                since = nextSince
                sinceId = nextSinceId
                statusPrefs.edit().putString(KEY_STATUS_SINCE, since)
                    .putString(KEY_STATUS_SINCE_ID, sinceId).apply()
            }
            if (!result.hasMore) return Triple(true, allAcked, allErrored.toList())
            if (nextSince.isNullOrBlank() || nextSinceId.isNullOrBlank()) return Triple(false, allAcked, allErrored.toList())
            // Sin avance del cursor: no repetir lo mismo para siempre.
            if (nextSince == prevSince && nextSinceId == prevSinceId) return Triple(false, allAcked, allErrored.toList())
        }
        // Tope de seguridad: quedan confirmados sin leer; la marca ya
        // avanzó hasta lo leído, así que el próximo envío sigue desde ahí.
        return Triple(false, allAcked, allErrored.toList())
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
            val upload = postSigned(context.applicationContext, "/sync/upload", JSONObject()
                .put("installation_id", installationId)
                .put("package", packageText))
            if (upload.optBoolean("ok") != true) {
                // L16 (auditoría 2026-12-07, B25 parcial): aunque la
                // subida falle, este ciclo sí hace el pull inverso: las
                // decisiones y los perfiles de SeneAdmin no deben
                // esperar al próximo envío exitoso. Best-effort, igual
                // que el pull tras una subida bien.
                try { pullReverseProfiles(context.applicationContext, installationId) } catch (_: Exception) { }
                return outcomeOf(false, upload.optString("error"), false, false)
            }
            // M17/M22 (auditoría 2026-12-07): el servidor guarda los
            // válidos y reporta los inválidos por ID y los conflictos
            // (mismo ID, otro contenido). Esos eventos nunca se van a
            // guardar: se apartan de la cola local para no re-subirlos
            // en cada ciclo detrás del resto del paquete.
            val rejected = mutableListOf<String>()
            val conflictsArr = upload.optJSONArray("conflicts")
            if (conflictsArr != null) for (i in 0 until conflictsArr.length()) {
                val id = conflictsArr.optString(i)
                if (id.isNotBlank()) rejected.add(id)
            }
            val invalidArr = upload.optJSONArray("invalid")
            if (invalidArr != null) for (i in 0 until invalidArr.length()) {
                val item = invalidArr.optJSONObject(i)
                val id = if (item != null) item.optString("id") else invalidArr.optString(i)
                if (id.isNotBlank()) rejected.add(id)
            }
            if (rejected.isNotEmpty()) {
                try { SeneSync.dropServerRejectedEvents(context.applicationContext, rejected) } catch (_: Exception) { }
            }
            // A11: se pregunta /sync/status hasta vaciar los confirmados
            // (queryStatusAcked), no una sola vez: con más de 500
            // confirmados entre dos consultas, una sola llamada dejaba
            // la cola sin vaciarse nunca.
            val (statusOk, ackedIds, erroredIds) = queryStatusAcked(context.applicationContext, installationId)
            if (ackedIds.isNotEmpty()) {
                val batch = extractBatch(packageText)
                SeneSync.applyAck(context.applicationContext, buildAckText(batch, ackedIds))
            }
            // M16: los eventos en error terminal tampoco se reenvían:
            // se apartan y quedan visibles en lastSyncText.
            if (erroredIds.isNotEmpty()) {
                try { SeneSync.dropServerRejectedEvents(context.applicationContext, erroredIds) } catch (_: Exception) { }
            }
            // Camino inverso (punto 6): después de cada envío, bajar los
            // cambios de perfil de SeneAdmin. Best-effort: nunca bloquea
            // el envío ni rompe la app si algo falla. Se hace SIEMPRE
            // en este ciclo, aunque /sync/status haya fallado (B25):
            // si no, un fallo de estado retrasaría también las
            // decisiones y los perfiles que ya esperan abajo.
            try { pullReverseProfiles(context.applicationContext, installationId) } catch (_: Exception) { }
            if (!statusOk) return outcomeOf(true, "", false, false)
            SendOutcome.SENT
        } catch (_: Exception) {
            // L16: también cuando la subida lanzó excepción (sin red o
            // sin respuesta del servidor), se intenta el pull inverso
            // antes de dar el ciclo por fallido; si tampoco hay red, el
            // pull falla solo y no rompe nada.
            try { pullReverseProfiles(context.applicationContext, installationId) } catch (_: Exception) { }
            outcomeOf(false, "", false, true)
        }
    }

    /** Resultado de una bajada de cambios de SeneAdmin. `deferred` son
     * los eventos que quedaron en espera ("todavía no", por ejemplo
     * una autorización que llegó sin caja suficiente) y `pending` los
     * inválidos o de tipo no esperado: ninguno va en OK ni en ERROR
     * y el servidor los vuelve a mandar solos. `errored` ya no se
     * usa (A12: nada se marca ERROR en el camino inverso) y se
     * conserva en 0 por compatibilidad. */
    data class ReversePull(
        val applied: Int,
        val errored: Int,
        val pulled: Boolean,
        val deferred: Int = 0,
        val pending: Int = 0,
        /** M26: el servidor dice si queda otra página (after_seq). */
        val hasMore: Boolean = false,
        val nextAfterSeq: Long? = null
    )

    /**
     * Pide los cambios pendientes de SeneAdmin (POST /sync/pending-ventas),
     * aplica cada TR, cada BT (baja de trabajador), cada NP (pago de
     * nómina hecho en SeneAdmin) y cada decisión PR o CO y confirma con
     * POST /sync/ack (direction SENEADMIN).
     * Best-effort: nunca lanza excepciones.
     *
     * ERROR ya NO es terminal (A12): un tipo no esperado, o un TR/PR/CO/NP
     * inválido, NO va en ERROR y NO se confirma: queda pendiente y el
     * servidor lo vuelve a mandar solo en el próximo pull (o cuando este
     * teléfono ya tenga la versión que lo entiende). Una decisión de
     * préstamo/consumo que llegue antes de tiempo ya no se pierde. Un CO
     * sin R no es una decisión: es la solicitud, que nunca debe bajar por
     * este camino, y también queda pendiente, no en ERROR.
     *
     * Tercera salida, "todavía no" (decisión del dueño 2026-12-02
     * 00:56 CST): si al autorizar un préstamo la caja no alcanza, la
     * decisión NO va en OK ni en ERROR: no se confirma nada y el
     * servidor la vuelve a mandar sola en el próximo pull, hasta que
     * haya caja. El préstamo sigue en espera en VENTAS. Si en el
     * paquete solo hay eventos en espera, no se manda ACK: todo sigue
     * pendiente y vuelve a bajar. Solo vale para préstamos: un
     * consumo es producto, no dinero de caja, y su decisión nunca
     * queda en espera por caja.
     *
     * Bucle hasta vaciar (M26): se repite el pull con el cursor
     * after_seq del servidor (hasta 1000 eventos por página) mientras
     * has_more=true, hasta 20 páginas por ciclo, para que más de 1000
     * eventos inversos pendientes bajen en este mismo ciclo en vez de
     * tardar un ciclo de envío por cada tanda. A diferencia del bucle
     * viejo (que repetía el mismo pull y paraba cuando una pasada no
     * aplicaba nada), el cursor avanza aunque una página no aplique
     * nada nuevo: lo que queda en espera o es desconocido sigue
     * pendiente en el servidor y vuelve a bajar en el próximo ciclo,
     * pero las páginas siguientes no se quedan sin leer por su culpa.
     * Cada página se confirma con su propio batch.
     *
     * El paquete inverso se rechaza entero si su installationId no es
     * el de este teléfono (B23): nada se aplica y nada se confirma.
     */
    fun pullReverseProfiles(context: Context, installationId: String): ReversePull {
        val appContext = context.applicationContext
        var totalApplied = 0
        var totalDeferred = 0
        var totalPending = 0
        var pulled = false
        var afterSeq: Long? = null
        // M26: bucle de pulls con cursor after_seq hasta vaciar.
        for (pass in 0 until 20) {
            val one = try {
                pullReverseOnce(appContext, installationId, afterSeq)
            } catch (_: Exception) {
                break
            }
            if (!one.pulled) break
            pulled = true
            totalApplied += one.applied
            totalDeferred += one.deferred
            totalPending += one.pending
            // Sin más páginas, se acabó el barrido de este ciclo.
            if (!one.hasMore) break
            val next = one.nextAfterSeq ?: break
            // Sin avance del cursor: no repetir lo mismo para siempre.
            if (next == afterSeq) break
            afterSeq = next
        }
        return ReversePull(totalApplied, 0, pulled, totalDeferred, totalPending)
    }

    /** Una sola bajada de cambios de SeneAdmin (una pasada del bucle).
     * Con after_seq se pide la página siguiente a esa secuencia; sin él,
     * la primera página. El límite es 1000, el máximo del servidor. */
    private fun pullReverseOnce(context: Context, installationId: String, afterSeq: Long? = null): ReversePull {
        val appContext = context.applicationContext
        return try {
            val request = JSONObject().put("installation_id", installationId).put("limit", 1000)
            if (afterSeq != null) request.put("after_seq", afterSeq)
            val resp = postSigned(appContext, "/sync/pending-ventas", request)
            if (resp.optBoolean("ok") != true) return ReversePull(0, 0, false)
            val packageText = resp.optString("package", "")
            if (packageText.isBlank()) return ReversePull(0, 0, false)
            val batch = resp.optString("batch", "")
            val hasMore = resp.optBoolean("has_more", false)
            val nextAfterSeq = if (resp.has("next_after_seq") && !resp.isNull("next_after_seq")) {
                resp.optLong("next_after_seq")
            } else {
                null
            }
            val pkg = SeneSyncCore.parseSyncPackage(packageText) ?: return ReversePull(0, 0, false)
            // B23: el paquete es para otra instalación: rechazarlo
            // entero, sin aplicar nada ni confirmar nada.
            if (pkg.installationId != installationId) return ReversePull(0, 0, true)
            val ok = mutableListOf<String>()
            val pending = mutableListOf<String>()
            val deferred = mutableListOf<String>()
            for (fields in pkg.events) {
                val id = fields["ID"] ?: ""
                if (id.isBlank()) continue
                // TR: cambio de perfil. BT: baja de trabajador. NP:
                // pago de nómina hecho en SeneAdmin. PR con R:
                // decisión del patrón sobre un préstamo. CO con R:
                // decisión del patrón sobre un consumo. Cualquier otro
                // tipo, o uno inválido, queda PENDIENTE (A12): no va
                // en OK ni en ERROR y el servidor lo vuelve a mandar.
                val applied = when (fields["T"]) {
                    SeneSyncCore.T_WORKER_PROFILE -> SeneSyncCore.applyReverseProfile(appContext, fields)
                    SeneSyncCore.T_WORKER_REMOVED -> SeneSyncCore.applyWorkerRemoval(appContext, fields)
                    SeneSyncCore.T_PAYROLL -> SeneSyncCore.applyPayrollPayment(appContext, fields)
                    SeneSyncCore.T_LOAN -> SeneSyncCore.applyLoanDecision(appContext, fields)
                    SeneSyncCore.T_CONSUMPTION -> SeneSyncCore.applyConsumptionDecision(appContext, fields)
                    else -> SeneSyncCore.ReverseApply(false, "tipo no esperado en el camino inverso")
                }
                // Avisos (dueño 2026-12-03): si el patrón acaba de decidir
                // sobre un préstamo o un consumo, avisarle al trabajador
                // una sola vez. Sale cuando VENTAS se entera por este
                // camino (al mandar un reporte o al abrir MIS SOLICITUDES);
                // también llega por FCM con la app cerrada. Si la decisión
                // llega en espera por caja (defer), no se avisa: sigue pendiente.
                if (applied.ok) {
                    val decisionType = fields["T"]
                    if (decisionType == SeneSyncCore.T_LOAN || decisionType == SeneSyncCore.T_CONSUMPTION) {
                        try {
                            SeneSyncCore.parseDecision(fields)?.let { decision ->
                                SeneNotifications.notifyDecision(appContext, decision.entryId, decisionType == SeneSyncCore.T_LOAN, decision.approved)
                            }
                        } catch (_: Exception) { }
                    }
                }
                // Tres salidas: aplicado (OK), "todavía no" (en ninguna
                // lista: el servidor lo vuelve a mandar solo en el
                // próximo pull) o pendiente (tampoco en ninguna lista:
                // inválido o desconocido, se reintenta después).
                if (applied.ok) ok.add(id) else if (applied.defer) deferred.add(id) else pending.add(id)
            }
            if (ok.isNotEmpty() && batch.isNotBlank()) {
                try {
                    postSigned(appContext, "/sync/ack", JSONObject()
                        .put("installation_id", installationId)
                        .put("batch", batch)
                        .put("ok", JSONArray(ok))
                        .put("error", JSONArray())
                        .put("direction", "SENEADMIN"))
                } catch (_: Exception) {
                    // El ACK falló: los eventos siguen pendientes en el
                    // servidor y vuelven a bajar. Nada se pierde.
                }
            }
            ReversePull(ok.size, 0, true, deferred.size, pending.size, hasMore, nextAfterSeq)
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
