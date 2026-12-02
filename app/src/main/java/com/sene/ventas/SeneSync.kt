package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Protocolo de códigos compactos SENE (diccionario v1).
 *
 * Cada operación de SENE VENTAS se convierte en un evento compacto [EC]
 * con ID único. Los eventos pendientes se guardan en cola local y se
 * agrupan cada 3 horas en un paquete [SYNC] para SeneAdmin. Solo los
 * eventos confirmados por ACK dejan de reenviarse; sin duplicados
 * (idempotente por ID); el cursor no avanza si no se guardó.
 *
 * Diccionario común versionado: docs/DICCIONARIO-SYNC-v1.md. La misma
 * versión (V=1) debe usarse en SENE VENTAS y en SeneAdmin.
 *
 * TRANSPORTE AL SERVIDOR: SyncTransport (SyncTransport.kt) envía el
 * paquete a POST /sync/upload y pregunta POST /sync/status para aplicar
 * el ACK. El paquete también se guarda en SYNC-PENDIENTES/ en el
 * teléfono; los eventos quedan pendientes hasta que llegue un ACK.
 * SeneAdmin consulta siempre su base local; el servidor solo comunica
 * novedades (ver el diccionario, reglas 1-14).
 */
object SeneSyncCore {
    const val DICT_VERSION = 1

    /** Tipos de evento (diccionario v1). */
    const val T_SALE = "V"
    const val T_INVENTORY_IN = "IE"
    const val T_INVENTORY_OUT = "IS"
    const val T_STOCK_INITIAL = "SI"
    const val T_CATALOG = "MC"
    const val T_DAMAGED = "PD"
    const val T_CASH_OPEN = "CA"
    const val T_CASH_CLOSE = "CC"
    const val T_ATTENDANCE_IN = "AE"
    const val T_ATTENDANCE_OUT = "AS"
    const val T_LOAN = "PR"
    const val T_LOAN_PAYMENT = "AB"
    const val T_CONSUMPTION = "CO"
    const val T_PAYROLL = "NP"
    const val T_WORKER_PROFILE = "TR"

    /** Quita |, saltos de línea y espacios sobrantes; recorta a 120 caracteres. */
    fun sanitize(value: String): String =
        value.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').replace(Regex("\\s+"), " ").trim().take(120)

    /** Dinero en pesos con 2 decimales, sin comas ni símbolo ($350.00 -> "350.00"). */
    fun money(value: Double): String =
        String.format(Locale.US, "%.2f", value)

    /** Dinero en centavos a pesos con 2 decimales. */
    fun moneyCents(cents: Long): String = money(cents / 100.0)

    /** Hora local HH:mm a partir de epoch millis. */
    fun hourMinute(ts: Long): String =
        SimpleDateFormat("HH:mm", Locale("es", "MX")).format(Date(ts))

    /** ID único del evento: E + epoch millis + - + secuencia de 3 dígitos. */
    fun newEventId(ts: Long, seq: Long): String =
        "E" + ts + "-" + String.format(Locale.US, "%03d", seq % 1000)

    /** Construye una línea [EC] con un ID ya generado. Los campos vacíos se omiten. */
    fun buildEvent(id: String, type: String, fields: List<Pair<String, String>>): String {
        val sb = StringBuilder("[EC] ID=").append(id).append("|T=").append(type)
        for ((k, v) in fields) if (v.isNotBlank()) sb.append("|").append(k).append("=").append(sanitize(v))
        return sb.toString()
    }

    /** Extrae el ID de una línea [EC] (o "" si no tiene formato). */
    fun eventIdOf(line: String): String {
        val s = line.substringAfter("[EC] ID=", "")
        if (s.isEmpty()) return ""
        return s.substringBefore('|').trim()
    }

    /** Agrega la línea si su ID no está ya en la lista (sin duplicados). */
    fun dedupeAdd(events: List<String>, line: String): List<String> {
        val id = eventIdOf(line)
        if (id.isNotEmpty() && events.any { eventIdOf(it) == id }) return events
        return events + line
    }

    /** Construye el paquete [SYNC] o null si no hay eventos pendientes. */
    fun buildPackage(events: List<String>, batch: Long, installationId: String): String? {
        if (events.isEmpty()) return null
        val sb = StringBuilder("[SYNC]\nV=").append(DICT_VERSION)
            .append("\nFROM=VENTAS\nTO=SENEADMIN")
        if (installationId.isNotBlank()) sb.append("\nINST=").append(sanitize(installationId))
        sb.append("\nBATCH=").append(String.format(Locale.US, "%06d", batch))
            .append("\nN=").append(events.size)
        for (e in events) sb.append("\n").append(e)
        sb.append("\n[/SYNC]")
        return sb.toString()
    }

    /** Resultado de interpretar un ACK. */
    data class Ack(val batch: String, val ok: List<String>, val errors: List<String>)

    /** Interpreta un ACK del servidor/SeneAdmin (formato del diccionario §8). */
    fun parseAck(text: String): Ack {
        var batch = ""
        var ok = emptyList<String>()
        var errors = emptyList<String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.startsWith("BATCH=") -> batch = line.removePrefix("BATCH=").trim()
                line.startsWith("OK=") -> ok = line.removePrefix("OK=").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                line.startsWith("ERROR=") -> errors = line.removePrefix("ERROR=").split(",").map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        return Ack(batch, ok, errors)
    }

    /** Quita de la lista los eventos confirmados por ACK; los fallidos quedan. */
    fun applyAckToList(events: List<String>, okIds: List<String>): List<String> {
        if (okIds.isEmpty()) return events
        val ok = okIds.toSet()
        return events.filter { eventIdOf(it) !in ok }
    }

    /**
     * Campos del evento TR (perfil de trabajador) en el orden del
     * diccionario §6. DIA y DLAB son números de la semana (1=domingo …
     * 7=sábado, como Calendar); SUE es el sueldo semanal en pesos con
     * 2 decimales (en el teléfono se guarda en centavos); FCH es la
     * fecha de creación en milisegundos epoch. TEL y PUE se omiten
     * si están vacíos (buildEvent no escribe campos vacíos).
     */
    fun workerProfileFields(
        employeeId: String, name: String, phone: String, salaryCents: Long,
        payDay: Int, dailyHours: Int, workDaysOfWeek: Set<Int>, createdAt: Long, role: String
    ): List<Pair<String, String>> {
        val days = workDaysOfWeek.sorted().joinToString(",") { it.toString() }
        return listOf(
            "EMP" to employeeId,
            "NOM" to name,
            "TEL" to phone,
            "SUE" to moneyCents(salaryCents),
            "DIA" to payDay.toString(),
            "HOR" to dailyHours.toString(),
            "DLAB" to days,
            "FCH" to createdAt.toString(),
            "PUE" to role
        )
    }
}

/** Cola local de eventos, paquetes [SYNC] y emisores por operación. */
object SeneSync {
    private const val PREFS = "sene_sync_queue"
    private const val KEY_EVENTS = "events"
    private const val KEY_BATCH = "batch"
    private const val KEY_SEQ = "seq"
    private const val KEY_LAST_PACKAGE_TS = "last_package_ts"
    private const val KEY_LAST_PACKAGE_BATCH = "last_package_batch"
    private const val KEY_LAST_ACK_TS = "last_ack_ts"
    private const val KEY_LAST_ACK_BATCH = "last_ack_batch"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Eventos pendientes (sin confirmar por ACK). */
    fun pending(c: Context): List<String> = try {
        val a = JSONArray(prefs(c).getString(KEY_EVENTS, "[]") ?: "[]")
        List(a.length()) { a.optString(it) }.filter { it.isNotBlank() }
    } catch (_: Exception) {
        emptyList()
    }

    fun pendingCount(c: Context): Int = pending(c).size

    private fun savePending(c: Context, events: List<String>) {
        val a = JSONArray()
        events.forEach { a.put(it) }
        prefs(c).edit().putString(KEY_EVENTS, a.toString()).apply()
    }

    /** Encola un evento ya construido (sin duplicar su ID). Devuelve true si se agregó. */
    @Synchronized
    fun enqueue(c: Context, line: String): Boolean {
        val current = pending(c)
        val added = SeneSyncCore.dedupeAdd(current, line)
        if (added.size == current.size) return false
        savePending(c, added)
        return true
    }

    /** Genera un ID único, construye el evento (con TS) y lo encola. Devuelve la línea o null. */
    @Synchronized
    fun emit(c: Context, type: String, ts: Long, fields: List<Pair<String, String>>): String? {
        val p = prefs(c)
        val seq = p.getLong(KEY_SEQ, 0L) + 1
        p.edit().putLong(KEY_SEQ, seq).apply()
        val line = SeneSyncCore.buildEvent(
            SeneSyncCore.newEventId(ts, seq), type,
            listOf("TS" to ts.toString()) + fields
        )
        return if (enqueue(c, line)) line else null
    }

    /** Siguiente número de paquete (persistente, 1, 2, 3...). */
    @Synchronized
    fun nextBatch(c: Context): Long {
        val p = prefs(c)
        val n = p.getLong(KEY_BATCH, 0L) + 1
        p.edit().putLong(KEY_BATCH, n).apply()
        return n
    }

    /**
     * Construye el paquete [SYNC] con los eventos pendientes y lo guarda
     * en SYNC-PENDIENTES/batch-NNNNNN.txt. Devuelve el texto o null si
     * no hay eventos pendientes. Los eventos quedan en cola hasta que
     * llegue un ACK; SyncTransport los envía al servidor con
     * POST /sync/upload y aplica el ACK con POST /sync/status.
     */
    fun buildAndSavePackage(c: Context, installationId: String): String? {
        val events = pending(c)
        if (events.isEmpty()) return null
        val batch = nextBatch(c)
        val text = SeneSyncCore.buildPackage(events, batch, installationId) ?: return null
        try {
            val folder = java.io.File(c.getExternalFilesDir(null) ?: c.filesDir, "SYNC-PENDIENTES")
            if (!folder.exists()) folder.mkdirs()
            val file = java.io.File(folder, "batch-" + String.format(Locale.US, "%06d", batch) + ".txt")
            file.writeText(text, Charsets.UTF_8)
            prefs(c).edit().putLong(KEY_LAST_PACKAGE_TS, System.currentTimeMillis())
                .putLong(KEY_LAST_PACKAGE_BATCH, batch).apply()
        } catch (_: Exception) {
            // El paquete no se pudo guardar en archivo, pero el texto se
            // construyó y los eventos siguen pendientes para el próximo ciclo.
        }
        return text
    }

    /** Aplica un ACK: quita los eventos confirmados; los fallidos quedan pendientes. */
    @Synchronized
    fun applyAck(c: Context, ackText: String): SeneSyncCore.Ack {
        val ack = SeneSyncCore.parseAck(ackText)
        if (ack.ok.isNotEmpty()) savePending(c, SeneSyncCore.applyAckToList(pending(c), ack.ok))
        prefs(c).edit().putLong(KEY_LAST_ACK_TS, System.currentTimeMillis())
            .putString(KEY_LAST_ACK_BATCH, ack.batch).apply()
        return ack
    }

    /** Texto de última sincronización (regla 11 del protocolo). */
    fun lastSyncText(c: Context): String {
        val p = prefs(c)
        val ack = p.getLong(KEY_LAST_ACK_TS, 0L)
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("es", "MX"))
        val ackText = if (ack > 0) fmt.format(Date(ack)) else "sin confirmación aún"
        return "Último envío: " + ackText + " · Pendientes: " + pendingCount(c)
    }

    // ---------- Emisores por operación ----------

    /** Venta: D=ticket, P=código:cantidad,... TOT=total, EMP, TUR. */
    fun emitSale(c: Context, ticketId: String, items: List<Pair<String, Int>>, total: Double, employeeId: String, shiftId: String, ts: Long): String? {
        val p = items.filter { it.second > 0 }.joinToString(",") { it.first + ":" + it.second }
        return emit(c, SeneSyncCore.T_SALE, ts, listOf(
            "D" to ticketId, "P" to p, "TOT" to SeneSyncCore.money(total),
            "EMP" to employeeId, "TUR" to shiftId))
    }

    /** Corrección de venta (F-06): devolución o cambio de producto. Es un
     * evento V con el mismo D del ticket original, cantidades negativas en
     * P y total negativo o cero: devuelve unidades al inventario y corrige
     * el total vendido en SeneAdmin. Devolución: [(código, -1)], total =
     * -precio. Cambio: [(viejo, -1), (nuevo, +1)], total = precioNuevo -
     * precioViejo. No es un tipo nuevo: el servidor solo ve una V. */
    fun emitSaleCorrection(c: Context, ticketId: String, items: List<Pair<String, Int>>, total: Double, employeeId: String, shiftId: String, ts: Long): String? {
        val p = items.filter { it.second != 0 }.joinToString(",") { it.first + ":" + it.second }
        return emit(c, SeneSyncCore.T_SALE, ts, listOf(
            "D" to ticketId, "P" to p, "TOT" to SeneSyncCore.money(total),
            "EMP" to employeeId, "TUR" to shiftId))
    }

    /**
     * Entrada de inventario: P=código, Q=cantidad, EMP (quien lo registró).
     * PAG (F-29): pago al proveedor en pesos, solo cuando se pagó algo al
     * recibir la mercancía; sin pago no viaja PAG y SeneAdmin no inventa
     * ninguno. No es un tipo nuevo: el servidor solo ve una IE.
     */
    fun emitInventoryIn(c: Context, code: String, qty: Int, employeeId: String = "", payment: Double = 0.0): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_INVENTORY_IN, now, listOfNotNull(
            "P" to code, "Q" to qty.toString(), "EMP" to employeeId,
            if (payment > 0.0) "PAG" to SeneSyncCore.money(payment) else null))
    }

    /** Salida de inventario: P=código, Q=cantidad, EMP. */
    fun emitInventoryOut(c: Context, code: String, qty: Int, employeeId: String = ""): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_INVENTORY_OUT, now, listOf(
            "P" to code, "Q" to qty.toString(), "EMP" to employeeId))
    }

    /** Stock inicial (primer inventario): fija la existencia en SeneAdmin (no suma). */
    fun emitStockInitial(c: Context, code: String, name: String, price: Double, category: String, stock: Int): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_STOCK_INITIAL, now, listOf(
            "P" to code, "NOM" to name, "PRC" to SeneSyncCore.money(price),
            "CAT" to category, "STOCK" to stock.toString()))
    }

    /** Cambio en el catálogo (precio y/o categoría actuales del producto). */
    fun emitCatalog(c: Context, code: String, price: Double, category: String): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_CATALOG, now, listOf(
            "P" to code, "PRC" to SeneSyncCore.money(price), "CAT" to category))
    }

    /** Producto dañado: P=código, Q, M=motivo, D=ticket relacionado, EMP. */
    fun emitDamaged(c: Context, code: String, qty: Int, reason: String, ticketId: String, employeeId: String = ""): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_DAMAGED, now, listOf(
            "P" to code, "Q" to qty.toString(), "M" to reason,
            "D" to ticketId, "EMP" to employeeId))
    }

    /** Apertura de caja: TUR=turno, INI=efectivo inicial contado. */
    fun emitCashOpen(c: Context, shiftId: String, initial: Double, ts: Long): String? =
        emit(c, SeneSyncCore.T_CASH_OPEN, ts, listOf(
            "TUR" to shiftId, "INI" to SeneSyncCore.money(initial)))

    /** Cierre de caja: TUR=turno, ESP=efectivo esperado, CON=efectivo contado (si se capturó). */
    fun emitCashClose(c: Context, shiftId: String, expected: Double, ts: Long, counted: Double? = null): String? =
        emit(c, SeneSyncCore.T_CASH_CLOSE, ts, listOfNotNull(
            "TUR" to shiftId, "ESP" to SeneSyncCore.money(expected),
            counted?.let { "CON" to SeneSyncCore.money(it) }))

    /** Entrada de asistencia: EMP, H=HH:mm, TUR=turno. */
    fun emitAttendanceIn(c: Context, employeeId: String, shiftId: String, ts: Long): String? =
        emit(c, SeneSyncCore.T_ATTENDANCE_IN, ts, listOf(
            "EMP" to employeeId, "H" to SeneSyncCore.hourMinute(ts), "TUR" to shiftId))

    /** Salida de asistencia: EMP, H=HH:mm, TUR=turno, MOT=motivo de cierre. */
    fun emitAttendanceOut(c: Context, employeeId: String, shiftId: String, ts: Long, reason: String = ""): String? =
        emit(c, SeneSyncCore.T_ATTENDANCE_OUT, ts, listOf(
            "EMP" to employeeId, "H" to SeneSyncCore.hourMinute(ts),
            "TUR" to shiftId, "MOT" to reason))

    /** Préstamo a trabajador: D=id del registro, EMP, IMP, M=motivo. */
    fun emitLoan(c: Context, entryId: String, employeeId: String, amountCents: Long, reason: String): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_LOAN, now, listOf(
            "D" to entryId, "EMP" to employeeId,
            "IMP" to SeneSyncCore.moneyCents(amountCents), "M" to reason))
    }

    /** Consumo de trabajador: D=id del registro, EMP, P=código, Q, IMP. */
    fun emitConsumption(c: Context, entryId: String, employeeId: String, code: String, qty: Int, amountCents: Long): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_CONSUMPTION, now, listOf(
            "D" to entryId, "EMP" to employeeId, "P" to code,
            "Q" to qty.toString(), "IMP" to SeneSyncCore.moneyCents(amountCents)))
    }

    /** Pago de nómina: EMP, PER=periodo, NET=neto pagado. */
    fun emitPayroll(c: Context, employeeId: String, period: String, netCents: Long): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_PAYROLL, now, listOf(
            "EMP" to employeeId, "PER" to period, "NET" to SeneSyncCore.moneyCents(netCents)))
    }

    /**
     * Perfil de trabajador (registro o edición): EMP, NOM, TEL, SUE, DIA,
     * HOR, DLAB, FCH, PUE. El PIN nunca viaja. SeneAdmin crea el perfil
     * si no existe o lo actualiza si ya existe (mismo EMP).
     */
    fun emitWorkerProfile(c: Context, profile: WorkerProfiles.Profile, cfg: EmployeePayroll.Config): String? {
        val now = System.currentTimeMillis()
        // FCH es la fecha de creación del perfil (no la de la nómina):
        // la fecha guardada en el perfil, o la evidencia más antigua.
        // Si no se conoce ninguna, hoy (como antes): nunca se manda 0,
        // que SeneAdmin leería como 1970 y contaría todo como falta.
        val created = EmployeePayroll.effectiveCreatedAt(c, cfg)
            ?: cfg.createdAt.takeIf { it > 0L } ?: now
        return emit(c, SeneSyncCore.T_WORKER_PROFILE, now, SeneSyncCore.workerProfileFields(
            profile.id, profile.name, profile.phone, cfg.weeklySalaryCents, cfg.payDay,
            cfg.dailyHours, cfg.workDaysOfWeek, created, profile.role))
    }
}
