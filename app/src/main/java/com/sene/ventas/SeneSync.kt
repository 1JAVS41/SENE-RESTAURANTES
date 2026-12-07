package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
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
    // AB eliminado (M25): era un tipo huérfano, sin emisor en VENTAS
    // y sin manejo en el camino inverso. El servidor también lo quita.
    const val T_CONSUMPTION = "CO"
    const val T_PAYROLL = "NP"
    const val T_WORKER_PROFILE = "TR"
    const val T_PRODUCT_DELETED = "PE"
    const val T_WORKER_REMOVED = "BT"

    /** Quita |, saltos de línea y espacios sobrantes; recorta a 120 caracteres. */
    fun sanitize(value: String): String =
        value.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').replace(Regex("\\s+"), " ").trim().take(120)

    /** Dinero en pesos con 2 decimales, sin comas ni símbolo ($350.00 -> "350.00"). */
    fun money(value: Double): String =
        String.format(Locale.US, "%.2f", value)

    /** Dinero en centavos a pesos con 2 decimales. */
    fun moneyCents(cents: Long): String = money(cents / 100.0)

    /**
     * Campo CAJ del saldo de caja para un evento [EC] (dueño
     * 2026-12-02 00:56 CST): el saldo en pesos con 2 decimales, en
     * el mismo formato que IMP (moneyCents). Solo con turno abierto:
     * sin turno Store.cashBalance se lee como $0 y ese cero no es
     * el saldo real, así que no viaja nada. Pura.
     */
    fun cashField(shiftOpen: Boolean, cashCents: Long): Pair<String, String>? =
        if (shiftOpen) "CAJ" to moneyCents(cashCents) else null

    /** Hora local HH:mm a partir de epoch millis. */
    fun hourMinute(ts: Long): String =
        SimpleDateFormat("HH:mm", Locale("es", "MX")).format(Date(ts))

    /**
     * ID único del evento: E + epoch millis + - + secuencia de 3 dígitos.
     * El formato es el del diccionario v1 (E<epoch>-<seq>) y no cambia:
     * el servidor valida ese formato. Para que dos teléfonos con la
     * misma instalación (o un teléfono con los datos borrados y el
     * reloj atrás) no repitan un ID, la secuencia lleva sumada una sal
     * aleatoria de 3 dígitos, fija por teléfono (SeneSync la genera
     * una vez al emitir): el ID sigue siendo E<epoch>-<seq> de 3
     * dígitos, pero dos teléfonos casi nunca coinciden en el mismo
     * milisegundo con la misma secuencia.
     */
    fun newEventId(ts: Long, seq: Long, salt: Long = 0L): String =
        "E" + ts + "-" + String.format(Locale.US, "%03d", (seq + salt) % 1000)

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

    // ---------- Camino inverso: paquetes que bajan de SeneAdmin (punto 6) ----------

    /** Paquete [SYNC] inverso interpretado (FROM=SENEADMIN, TO=VENTAS). */
    data class ReversePackage(
        val version: Int,
        val installationId: String,
        val batch: String,
        val events: List<Map<String, String>>
    )

    /**
     * Campos CLAVE=valor de una línea [EC]. Null si no es una línea
     * [EC] válida (sin ID o sin T, o con un campo sin =). Pura.
     */
    fun parseEventFields(line: String): Map<String, String>? {
        val t = line.trim()
        if (!t.startsWith("[EC]")) return null
        val out = mutableMapOf<String, String>()
        for (part in t.removePrefix("[EC]").trim().split("|")) {
            val eq = part.indexOf("=")
            if (eq <= 0) return null
            out[part.substring(0, eq).trim()] = part.substring(eq + 1)
        }
        if (out["ID"].isNullOrBlank() || out["T"].isNullOrBlank()) return null
        return out
    }

    /**
     * Interpreta un paquete [SYNC] que baja de SeneAdmin. Null si no
     * es válido: debe empezar con [SYNC] y terminar con [/SYNC], traer
     * V=1, FROM=SENEADMIN, TO=VENTAS, INST y BATCH, y N debe coincidir
     * con la cantidad de eventos [EC] (cada uno con ID y T). Pura.
     */
    fun parseSyncPackage(text: String): ReversePackage? {
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val first = lines.indexOfFirst { it.trim().isNotEmpty() }
        if (first < 0 || lines[first].trim() != "[SYNC]") return null
        var last = lines.size - 1
        while (last > first && lines[last].trim().isEmpty()) last--
        if (lines[last].trim() != "[/SYNC]") return null
        var version = -1
        var from = ""
        var to = ""
        var inst = ""
        var batch = ""
        var n = -1
        val events = mutableListOf<Map<String, String>>()
        for (i in first + 1 until last) {
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[EC]")) {
                val fields = parseEventFields(line) ?: return null
                events.add(fields)
                continue
            }
            val eq = line.indexOf("=")
            if (eq <= 0) return null
            when (line.substring(0, eq).trim()) {
                "V" -> version = line.substring(eq + 1).trim().toIntOrNull() ?: -1
                "FROM" -> from = line.substring(eq + 1).trim()
                "TO" -> to = line.substring(eq + 1).trim()
                "INST" -> inst = line.substring(eq + 1).trim()
                "BATCH" -> batch = line.substring(eq + 1).trim()
                "N" -> n = line.substring(eq + 1).trim().toIntOrNull() ?: -1
            }
        }
        if (version != DICT_VERSION) return null
        if (from != "SENEADMIN" || to != "VENTAS") return null
        if (inst.isBlank() || batch.isBlank()) return null
        if (n != events.size) return null
        return ReversePackage(version, inst, batch, events)
    }

    /**
     * "4800.00" -> 480000, "4800" -> 480000, "48.5" -> 4850. Null si no
     * es dinero válido (letras, más de 2 decimales, vacío). Pura.
     */
    fun parseMoneyCentsStrict(value: String): Long? {
        val v = value.trim()
        if (!Regex("^\\d+(\\.\\d{1,2})?$").matches(v)) return null
        val parts = v.split(".")
        val pesos = parts[0].toLongOrNull() ?: return null
        if (pesos < 0L || pesos > 100000000L) return null
        val cents = if (parts.size == 2) (parts[1] + "00").substring(0, 2).toLong() else 0L
        return pesos * 100 + cents
    }

    /**
     * "2,3,4,5,6" -> setOf(2,3,4,5,6). Null si hay un número fuera de
     * 1..7 o no numérico. Pura.
     */
    fun parseDaySet(value: String): Set<Int>? {
        if (value.isBlank()) return null
        val out = mutableSetOf<Int>()
        for (part in value.split(",")) {
            val n = part.trim().toIntOrNull() ?: return null
            if (n !in 1..7) return null
            out.add(n)
        }
        return out
    }

    /**
     * Resultado de aplicar un evento inverso (TR o decisión PR).
     * `ok` = se aplicó (va en OK del ACK). `ok=false` con
     * `defer=false` = ERROR (va en ERROR del ACK y el servidor no
     * lo vuelve a mandar). `defer=true` = "todavía no": no se aplicó
     * nada y el evento NO va en ninguna de las dos listas, así el
     * servidor lo vuelve a mandar en el próximo pull (decisión del
     * dueño 2026-12-02 00:56 CST: si la caja no alcanza al autorizar,
     * la autorización espera a que haya caja).
     */
    data class ReverseApply(val ok: Boolean, val reason: String = "", val defer: Boolean = false)

    /**
     * Aplica un TR que llegó de SeneAdmin (camino inverso, punto 6).
     *
     * Reglas (diccionario v1 §6 TR, dirección inversa):
     * - EMP es obligatorio y debe ser un perfil que ya existe en VENTAS:
     *   un TR inverso NUNCA crea perfiles.
     * - Lo que viene omitido se conserva: NOM, TEL, PUE, SUE, DIA, HOR,
     *   DLAB, FCH, HE, HX, TOL, PSL/PPH y VAC/PER solo cambian si vienen.
     * - FCH solo se pone si el perfil no tenía fecha (createdAt<=0):
     *   nunca se reescribe la fecha original.
     * - El PIN solo cambia si vienen PSL y PPH juntos y válidos (sal 32
     *   hex, hash 64 hex): se guarda el par tal cual, sin conocer el PIN
     *   en claro. Uno solo, o inválido, es ERROR.
     * - ACT: "1" = activo, "0" = dado de baja (solo lo manda SeneAdmin).
     *   Con "0" el trabajador ya no puede iniciar turno; con "1" se
     *   reactiva. Otro valor es ERROR. Si no viene, el estado no cambia.
     * - VAC/PER: si viene al menos uno de los dos, la lista aprobada de
     *   ese trabajador se reemplaza por la que trae el TR (lista
     *   completa; lo que no viene deja de estar aprobado). Si no viene
     *   ninguno, se conserva la lista guardada.
     * - La nómina solo se toca si viene SUE, DIA, HOR o DLAB. Si no hay
     *   configuración guardada y falta SUE o DLAB, es ERROR.
     * - Todo se valida antes de aplicar nada; si algo no es válido, no
     *   se aplica nada y el evento va en ERROR (el servidor no lo vuelve
     *   a mandar). Reaplicar el mismo TR deja lo mismo (idempotente).
     */
    fun applyReverseProfile(c: Context, fields: Map<String, String>): ReverseApply {
        val app = c.applicationContext
        val emp = fields["EMP"]?.trim() ?: ""
        if (emp.isBlank()) return ReverseApply(false, "sin EMP")
        val profile = WorkerProfiles.all(app).firstOrNull { it.id == emp }
            ?: return ReverseApply(false, "trabajador no existe en VENTAS")
        // ---- Validar todo antes de aplicar nada ----
        val sue = fields["SUE"]?.let { parseMoneyCentsStrict(it) }
        if (fields.containsKey("SUE") && sue == null) return ReverseApply(false, "SUE inválido")
        val dia = fields["DIA"]?.toIntOrNull()?.takeIf { it in 1..7 }
        if (fields.containsKey("DIA") && dia == null) return ReverseApply(false, "DIA inválido")
        val hor = fields["HOR"]?.toIntOrNull()?.takeIf { it in 1..24 }
        if (fields.containsKey("HOR") && hor == null) return ReverseApply(false, "HOR inválido")
        val dlab = fields["DLAB"]?.let { parseDaySet(it) }
        if (fields.containsKey("DLAB") && (dlab == null || dlab.isEmpty())) return ReverseApply(false, "DLAB inválido")
        val fch = fields["FCH"]?.toLongOrNull()?.takeIf { it > 0 }
        if (fields.containsKey("FCH") && fch == null) return ReverseApply(false, "FCH inválido")
        val he = fields["HE"]?.trim()?.takeIf { it.isNotBlank() }
        val hx = fields["HX"]?.trim()?.takeIf { it.isNotBlank() }
        val tol = fields["TOL"]?.toIntOrNull()
        if (he != null && !WorkerScheduleStore.isHourMinute(he)) return ReverseApply(false, "HE inválida")
        if (hx != null && !WorkerScheduleStore.isHourMinute(hx)) return ReverseApply(false, "HX inválida")
        if (tol != null && tol !in 0..120) return ReverseApply(false, "TOL inválido")
        if (he != null && hx != null && he >= hx) return ReverseApply(false, "HE debe ser antes que HX")
        val act = fields["ACT"]?.trim()
        if (act != null && act != "0" && act != "1") return ReverseApply(false, "ACT inválido")
        val pinSalt = fields["PSL"]?.trim()?.takeIf { it.isNotBlank() }
        val pinHash = fields["PPH"]?.trim()?.takeIf { it.isNotBlank() }
        val hasPin = pinSalt != null || pinHash != null
        if (hasPin && !WorkerProfiles.isPinPairValid(pinSalt ?: "", pinHash ?: "")) {
            return ReverseApply(false, "par PIN inválido")
        }
        // ---- Aplicar ----
        val name = fields["NOM"]?.trim()?.takeIf { it.isNotBlank() }
        val phone = fields["TEL"]?.trim()?.takeIf { it.isNotBlank() }
        val role = fields["PUE"]?.trim()?.takeIf { it.isNotBlank() }
        if (name != null || phone != null || fch != null) {
            if (!WorkerProfiles.updateDetails(app, emp, name, phone, fch)) {
                return ReverseApply(false, "no se pudo guardar el perfil")
            }
        }
        if (role != null && !WorkerProfiles.updateRole(app, emp, role)) {
            return ReverseApply(false, "no se pudo guardar el puesto")
        }
        if (act != null && !WorkerProfiles.setActive(app, emp, act == "1")) {
            return ReverseApply(false, "no se pudo guardar si el trabajador está activo")
        }
        if (hasPin && !WorkerProfiles.applyPinHash(app, emp, pinSalt!!, pinHash!!)) {
            return ReverseApply(false, "no se pudo guardar el PIN")
        }
        if (sue != null || dia != null || hor != null || dlab != null) {
            val oldCfg = EmployeePayroll.config(app, emp)
            val cfg = if (oldCfg != null) {
                oldCfg.copy(
                    employee = name ?: oldCfg.employee,
                    dailyHours = hor ?: oldCfg.dailyHours,
                    weeklySalaryCents = sue ?: oldCfg.weeklySalaryCents,
                    payDay = dia ?: oldCfg.payDay,
                    workDaysOfWeek = dlab ?: oldCfg.workDaysOfWeek
                )
            } else {
                if (sue == null || dlab == null) {
                    return ReverseApply(false, "sin SUE o DLAB para crear la nómina")
                }
                EmployeePayroll.Config(
                    employee = name ?: profile.name,
                    dailyHours = hor ?: 8,
                    weeklySalaryCents = sue,
                    workDays = dlab.size,
                    restDay = EmployeePayroll.restDaysOfWeek(dlab).firstOrNull() ?: java.util.Calendar.SUNDAY,
                    payDay = dia ?: java.util.Calendar.SATURDAY,
                    workDaysOfWeek = dlab,
                    employeeId = emp,
                    createdAt = fch ?: profile.createdAt
                )
            }
            if (!EmployeePayroll.saveConfig(app, cfg)) {
                return ReverseApply(false, "no se pudo guardar la nómina")
            }
        }
        // El horario se guarda y con él se calcula el retardo al iniciar
        // el turno (WorkerScheduleStore.lateMinutes); si viene incompleto
        // y no había nada guardado, se ignora sin fallar el TR: lo
        // importante es el perfil.
        if (he != null || hx != null || tol != null) {
            WorkerScheduleStore.save(app, emp, he, hx, tol)
        }
        if (fields.containsKey("VAC") || fields.containsKey("PER")) {
            WorkerTimeOff.replaceForWorker(app, emp, WorkerTimeOffCore.desdeCamposTr(fields))
        }
        return ReverseApply(true)
    }

    /**
     * Aplica una baja de trabajador (BT) que llegó de SeneAdmin (camino
     * inverso, punto 6). Desactiva el perfil, no lo borra: se conservan
     * su historial, sus asistencias y su nómina, y ya no puede iniciar
     * turno (igual que ACT=0). Idempotente: si el perfil no existe o ya
     * está desactivado, no se rompe nada y se confirma igual.
     */
    fun applyWorkerRemoval(c: Context, fields: Map<String, String>): ReverseApply {
        val app = c.applicationContext
        val emp = fields["EMP"]?.trim() ?: ""
        if (emp.isBlank()) return ReverseApply(false, "sin EMP")
        val profile = WorkerProfiles.all(app).firstOrNull { it.id == emp }
            ?: return ReverseApply(true, "trabajador no existe en VENTAS")
        if (!profile.active) return ReverseApply(true, "ya estaba dado de baja")
        return if (WorkerProfiles.setActive(app, emp, false)) ReverseApply(true)
        else ReverseApply(false, "no se pudo dar de baja al trabajador")
    }

    /**
     * Aplica un pago de nómina (NP) que llegó de SeneAdmin (M14): el
     * dueño pagó esa semana en SeneAdmin y VENTAS debe dejar de
     * mostrarla como "NÓMINA PENDIENTE DE PAGO" y no permitir
     * confirmarla otra vez. El NP trae el mismo formato que emite
     * VENTAS al pagar (EMP, PER=periodo, NET=neto): se anota el
     * periodo en la lista de periodos pagados con
     * EmployeePayroll.markPayrollPaid (idempotente: si ya estaba
     * anotado, queda igual y se confirma). EMP y PER son
     * obligatorios y PER debe ser una fecha yyyy-MM-dd; si el
     * trabajador no existe en VENTAS o el periodo no es válido, no
     * se aplica nada y queda en espera (no ERROR: el servidor lo
     * vuelve a mandar solo).
     */
    fun applyPayrollPayment(c: Context, fields: Map<String, String>): ReverseApply {
        val app = c.applicationContext
        val emp = fields["EMP"]?.trim().orEmpty()
        if (emp.isBlank()) return ReverseApply(false, "NP sin EMP")
        val period = fields["PER"]?.trim().orEmpty()
        if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(period)) return ReverseApply(false, "NP sin periodo válido")
        val known = WorkerProfiles.all(app).any { it.id == emp } || EmployeePayroll.config(app, emp) != null
        if (!known) return ReverseApply(false, "trabajador no existe en VENTAS")
        return if (EmployeePayroll.markPayrollPaid(app, emp, period)) ReverseApply(true)
        else ReverseApply(false, "no se pudo anotar el pago de nómina")
    }

    // ---------- Camino inverso: decisión del patrón sobre un préstamo o un consumo ----------

    /** Decisión del patrón sobre una solicitud, leída de un PR o un CO inverso. */
    data class RequestDecision(val entryId: String, val employeeId: String, val approved: Boolean, val note: String)

    /**
     * Interpreta la decisión del patrón en un evento PR o CO que baja
     * de SeneAdmin (dueño 2026-12-02; consumos desde la decisión del
     * dueño 2026-12-02 11:09 CST, misma regla). Es el MISMO tipo de la
     * solicitud (PR para el préstamo, CO para el consumo), reutilizado
     * para la vuelta (precedente VAC/PER dentro del TR, punto 6: sin
     * tipo nuevo, sin cambio en el servidor): lo que lo distingue de
     * la solicitud es el campo R. Pura. Null si no es una decisión
     * válida: falta D (el id de la solicitud) o R no es S ni N. EMP
     * debe ser el trabajador de la solicitud; M es el motivo que
     * escribió el patrón (opcional, sobre todo al rechazar).
     */
    fun parseDecision(fields: Map<String, String>): RequestDecision? {
        val d = fields["D"]?.trim().orEmpty()
        if (d.isBlank()) return null
        val r = fields["R"]?.trim().orEmpty()
        if (r != "S" && r != "N") return null
        return RequestDecision(d, fields["EMP"]?.trim().orEmpty(), r == "S", fields["M"]?.trim().orEmpty())
    }

    /**
     * Anota en caja la entrega de un préstamo aprobado (movimiento
     * LOAN_DISBURSEMENT, el mismo que se anotaba al autorizar).
     * Devuelve true si quedó anotado, false si no se pudo (entonces
     * quien llama decide qué hacer: reintentar después, nunca darlo
     * por entregado). No toca el estado de la solicitud: eso lo hace
     * quien llama, para no entregar dos veces al reintentarse.
     */
    fun recordLoanDelivery(c: Context, entry: EmployeePayroll.Entry): Boolean {
        return try {
            val app = c.applicationContext
            val amount = entry.amountCents / 100.0
            Store.addMove(app, JSONObject()
                .put("type", "LOAN_DISBURSEMENT")
                .put("ts", System.currentTimeMillis())
                .put("time", SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("es", "MX")).format(Date()))
                .put("amount", amount)
                .put("worker", entry.employee)
                .put("employeeId", entry.employeeId)
                // M14 (auditoría 2026-12-07, M27 residual): el id de la
                // solicitud, para verificar antes de volver a anotar
                // que este préstamo ya se entregó (ver
                // hasLoanDeliveryMove): sin él, una re-aplicación no
                // podía distinguir un movimiento ya anotado de uno nuevo.
                .put("entryId", entry.id)
                .put("text", "PRÉSTAMO ENTREGADO A " + entry.employee + " | " + entry.reason + " | " + Store.money(amount) + " | Autorizado por el patrón | Descuento de nómina"))
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * ¿Ya se anotó en caja la entrega de este préstamo? (M14,
     * auditoría 2026-12-07, M27 residual). Coincidencia exacta por
     * entryId (el que anota [recordLoanDelivery]); para movimientos
     * anotados antes de este cambio (sin entryId), un único
     * LOAN_DISBURSEMENT del mismo trabajador, mismo importe y con
     * fecha igual o posterior a la solicitud. Si hay más de un
     * candidato viejo, no se da nada por hecho y se devuelve false:
     * mejor anotar de más con el resguardo del defer que dejar un
     * préstamo sin entregar por confundirlo con otro igual.
     */
    fun hasLoanDeliveryMove(c: Context, entry: EmployeePayroll.Entry): Boolean {
        return try {
            val app = c.applicationContext
            val moves = Store.moves(app)
            var legacyCandidates = 0
            for (i in 0 until moves.length()) {
                val x = moves.optJSONObject(i) ?: continue
                if (x.optString("type") != "LOAN_DISBURSEMENT") continue
                if (x.optString("entryId").isNotBlank()) {
                    if (x.optString("entryId") == entry.id) return true
                    continue
                }
                if (x.optString("employeeId") == entry.employeeId &&
                    Store.moneyToCents(x.optDouble("amount", 0.0)) == entry.amountCents &&
                    x.optLong("ts", 0L) >= entry.timestamp) {
                    legacyCandidates++
                }
            }
            legacyCandidates == 1
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Aplica la decisión del patrón a un préstamo en espera.
     * La misma lógica vale para un consumo en espera (ver
     * applyConsumptionDecision): lo único distinto es el efectivo,
     * que solo existe en el préstamo.
     *
     * Reglas (iguales para PR y CO, dueño 2026-12-02; consumos desde
     * la decisión del dueño 2026-12-02 11:09 CST):
     * - D debe ser una solicitud que ya existe en VENTAS: una
     *   decisión sobre una solicitud que no está aquí es ERROR (el
     *   servidor no la vuelve a mandar).
     * - EMP, si viene, debe ser el trabajador de esa solicitud.
     * - Solo cambia una solicitud PENDIENTE (ver
     *   EmployeePayroll.updateRequestStatus): volver a aplicar la
     *   misma decisión deja lo mismo (idempotente) y NO vuelve a
     *   sacar dinero; una decisión distinta sobre una solicitud ya
     *   decidida es ERROR.
     * - Una solicitud liquidada ya no cambia.
     * - La decisión es por solicitud, no por trabajador ni por semana.
     *
     * El consumo (CO, dueño 2026-12-02 11:09 CST): el producto YA
     * salió del inventario al pedirlo (PayrollActivities lo descuenta
     * del stock al confirmar; ver NOTAS §10), así que la autorización
     * solo decide si se descuenta de la nómina. Al autorizar (R=S)
     * se marca APROBADO y se registra el descuento en nómina; al
     * rechazar (R=N) queda RECHAZADO y no se descuenta nada. La
     * regla de caja (CAJ) NO aplica al consumo: un consumo es
     * producto, no dinero de caja, así que una decisión CO nunca
     * queda en espera por caja ni se difiere: se aplica siempre.
     * Si se rechaza, el producto VUELVE al inventario (decisión del
     * dueño 2026-12-02 11:22 CST): se devuelve la misma cantidad
     * del mismo producto que salió al pedirlo (ver
     * returnConsumptionStock). Solo se devuelve cuando el consumo
     * pasa de PENDIENTE a RECHAZADO: si la misma decisión baja dos
     * veces, la segunda no devuelve nada (ya no está en espera).
     * Si el producto ya no está en el inventario, no se inventa
     * nada: el rechazo queda guardado igual y no se crea el
     * producto. Un consumo pedido antes de este cambio no guardó
     * el producto, así que tampoco se puede devolver nada.
     *
     * El efectivo (corrección del dueño 2026-12-02 00:48 CST): al
     * pedir el préstamo el dinero NO salió de caja. Sale AHORA, al
     * autorizar (R=S): se marca APROBADO y se anota el mismo
     * movimiento LOAN_DISBURSEMENT de antes, solo que en este
     * momento. Al rechazar (R=N) no sale nada: el préstamo queda
     * RECHAZADO y sin entregar.
     *
     * Caso borde, caja insuficiente al autorizar (decisión del dueño
     * 2026-12-02 00:56 CST, corrige la de las 00:54 CST de aprobado
     * sin entregar): si entre el pedido y la autorización la caja
     * bajó y ya no alcanza para el préstamo, NO se marca APROBADO,
     * NO sale dinero y NO se confirma la decisión: el préstamo sigue
     * PENDIENTE y la decisión vuelve a bajar sola en el próximo pull
     * (ReverseApply.defer: no va en OK ni en ERROR del ACK). Cuando
     * haya caja, la decisión re-entregada se aplica normal (esto ya
     * es idempotente). Sin turno abierto la caja se lee como $0, así
     * que una autorización que llegue sin turno abierto espera igual.
     * La validación de caja al pedir (F-04) sigue igual: solo se
     * movió el momento del desembolso, no el permiso para pedir.
     *
     * Ciclo en el que se descuenta (decisión del dueño 2026-12-02
     * 01:49 CST: "No permite hasta el siguiente ciclo"): si la
     * semana de la solicitud ya se pagó, la autorización no puede
     * caer en esa semana cerrada. La solicitud queda en espera hasta
     * el ciclo siguiente, y cuando llega la autorización se descuenta
     * en la nómina de ESE ciclo, con el tope del 50% de ese ciclo y
     * sin arrastrar nada de la semana cerrada. Por eso al autorizar
     * se mueve la solicitud al ciclo en curso (ver
     * EmployeePayroll.authorizedLoanCycle): su fecha pasa a ser el
     * momento de la autorización y su periodo el ciclo en curso. Si
     * se pidió y se autorizó en la misma semana, no se mueve nada y
     * se queda su fecha de pedido. En MIS SOLICITUDES y en MI
     * NÓMINA la fecha que se ve es la del ciclo en que se
     * descuenta: la del pedido si se autorizó en su semana, la de
     * la autorización si llegó tarde. Sin configuración de nómina
     * no se conoce el día de pago y no se mueve nada (sin nómina
     * no hay descuento que aplicar).
     *
     * El marcador cashDelivered queda solo como dato: un APROBADO
     * con cashDelivered=false ya NO es un flujo diseñado, es solo el
     * resto de que el teléfono se apague justo entre guardar APROBADO
     * y anotar el movimiento (primero se guarda la decisión y luego
     * se anota el movimiento, porque al revés se podría entregar dos
     * veces al reintentarse), o de que el movimiento no se pueda
     * anotar por error. En esos casos el préstamo queda APROBADO sin
     * entregar y así se ve en MIS SOLICITUDES y en MI NÓMINA. Pero
     * no se queda así para siempre: la re-aplicación de la decisión
     * reintenta la entrega (M27) y, si anotarla falla, la decisión
     * queda en espera para que vuelva a bajar (B20).
     */
    fun applyLoanDecision(c: Context, fields: Map<String, String>): ReverseApply =
        applyRequestDecision(c, fields, EmployeePayroll.TYPE_LOAN)

    /**
     * Aplica la decisión del patrón a un consumo en espera
     * (dueño 2026-12-02 11:09 CST, misma regla que el préstamo).
     * La decisión vuelve como evento CO con R=S (autoriza) o R=N
     * (rechaza) y D=<id del consumo>, igual que el PR. Sin tipo
     * nuevo y sin cambio en el servidor (CO ya está en
     * SYNC_EVENT_TYPES). Al autorizar se marca APROBADO y el
     * consumo se descuenta en nómina; al rechazar queda RECHAZADO
     * y no se descuenta nada. Sin caja y sin espera: un consumo es
     * producto, no dinero de caja, así que la decisión CO nunca se
     * difiere. El producto ya salió del inventario al pedirlo: la
     * autorización solo decide el descuento en nómina (ver NOTAS
     * §10) y si se rechaza el producto VUELVE al inventario
     * (decisión del dueño 2026-12-02 11:22 CST, ver
     * returnConsumptionStock).
     */
    fun applyConsumptionDecision(c: Context, fields: Map<String, String>): ReverseApply =
        applyRequestDecision(c, fields, EmployeePayroll.TYPE_CONSUMPTION)

    /**
     * Devuelve al inventario el producto de un consumo rechazado
     * (decisión del dueño 2026-12-02 11:22 CST). Busca el producto
     * por su código en el inventario y le suma exactamente la
     * cantidad que salió al pedir el consumo (la que guardó el
     * registro al pedirlo, ver EmployeePayroll.consumptionReturn:
     * mismo producto, misma cantidad). Devuelve true si el producto
     * volvió, false si no había nada que devolver o el producto ya
     * no está en el inventario: en ese caso no se crea ningún
     * producto ni se toca nada más. El movimiento que se anota es
     * solo un renglón de historial, como el del consumo al pedirlo;
     * no mueve caja ni nómina. Si algo falla al guardar, devuelve
     * false sin romper nada: la decisión ya quedó guardada antes de
     * llamar aquí (ver applyRequestDecision).
     */
    fun returnConsumptionStock(c: Context, entry: EmployeePayroll.Entry): Boolean {
        val ret = EmployeePayroll.consumptionReturn(entry) ?: return false
        val (code, qty) = ret
        return try {
            val app = c.applicationContext
            val products = Store.products(app)
            var found: JSONObject? = null
            for (i in 0 until products.length()) {
                val p = products.optJSONObject(i) ?: continue
                if (p.optString("code") == code) { found = p; break }
            }
            if (found == null) return false
            found.put("stock", found.optInt("stock") + qty)
            Store.saveProducts(app, products)
            try {
                Store.addMove(app, JSONObject()
                    .put("type", "EMPLOYEE_CONSUMPTION_RETURN")
                    .put("ts", System.currentTimeMillis())
                    .put("time", SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("es", "MX")).format(Date()))
                    .put("amount", entry.amountCents / 100.0)
                    .put("worker", entry.employee)
                    .put("employeeId", entry.employeeId)
                    .put("text", "DEVOLUCIÓN DE CONSUMO RECHAZADO: " + entry.employee + " | " + found.optString("name") + " x$qty | " + EmployeePayroll.money(entry.amountCents) + " | El patrón lo rechazó"))
            } catch (_: Exception) {
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Lógica común de la decisión del patrón sobre una solicitud en
     * espera (préstamo o consumo). Solo el préstamo mueve efectivo:
     * en un consumo no hay revisión de caja, no hay movimiento
     * LOAN_DISBURSEMENT y nunca se difiere (defer) la decisión.
     */
    private fun applyRequestDecision(c: Context, fields: Map<String, String>, expectedType: String): ReverseApply {
        val decision = parseDecision(fields)
            ?: return ReverseApply(false, "decisión inválida: falta D o R no es S/N")
        val app = c.applicationContext
        val entry = EmployeePayroll.entries(app).firstOrNull { it.id == decision.entryId }
            ?: return ReverseApply(false, "la solicitud no existe en VENTAS")
        if (entry.type != expectedType) {
            return ReverseApply(false, if (expectedType == EmployeePayroll.TYPE_LOAN) "D no es un préstamo" else "D no es un consumo")
        }
        if (decision.employeeId.isNotBlank() && decision.employeeId != entry.employeeId) {
            return ReverseApply(false, "EMP no coincide con la solicitud")
        }
        if (entry.settled) {
            return ReverseApply(false, "la solicitud ya está liquidada")
        }
        // Ya decidido: la misma decisión deja lo mismo y NO vuelve a
        // sacar dinero; la contraria es ERROR.
        val status = if (decision.approved) EmployeePayroll.STATUS_APPROVED else EmployeePayroll.STATUS_REJECTED
        if (entry.status != EmployeePayroll.STATUS_PENDING) {
            if (entry.status != status) return ReverseApply(false, "la solicitud ya tenía otra decisión")
            // Misma decisión: normalmente no se hace nada (idempotente).
            // Excepción (M27): un préstamo APROBADO sin entregar
            // (cashDelivered=false, resto de un apagado o de un fallo
            // al anotar el movimiento) reintenta la entrega ahora: si
            // la caja alcanza se anota el movimiento y se marca
            // entregado; si no alcanza, queda en espera (defer) para
            // que vuelva a bajar; si no se puede anotar, también
            // queda en espera en vez de darse por bueno.
            if (decision.approved && expectedType == EmployeePayroll.TYPE_LOAN && !entry.cashDelivered) {
                // M14 (auditoría 2026-12-07, M27 residual): antes de
                // volver a anotar, verificar si el movimiento ya quedó
                // anotado (un guardado de cashDelivered=true fallido
                // tras anotar dejaba el préstamo para re-anotarse y la
                // caja restaba el préstamo dos veces). Si ya está
                // anotado, solo falta marcarlo entregado: no se revisa
                // la caja (el dinero ya salió) ni se anota de nuevo.
                val alreadyDelivered = hasLoanDeliveryMove(app, entry)
                if (!alreadyDelivered) {
                    val cashCents = Store.moneyToCents(Store.cashBalance(app))
                    if (!EmployeePayroll.cashCovers(cashCents, entry.amountCents)) {
                        return ReverseApply(false, "la caja no alcanza para entregar el préstamo", defer = true)
                    }
                    if (!recordLoanDelivery(app, entry)) {
                        return ReverseApply(false, "no se pudo anotar la entrega del préstamo", defer = true)
                    }
                }
                // Si el guardado de cashDelivered=true falla, NO se da
                // por buena la aplicación: queda en espera (defer) y
                // el próximo pull verifica el movimiento ya anotado
                // antes de volver a anotarlo (ver arriba).
                if (!EmployeePayroll.updateRequestStatus(app, decision.entryId, EmployeePayroll.STATUS_APPROVED, decision.note, cashDelivered = true)) {
                    return ReverseApply(false, "no se pudo marcar la entrega del préstamo", defer = true)
                }
            }
            return ReverseApply(true)
        }
        if (!decision.approved) {
            // R=N: rechazar no saca nada de caja (préstamo) y no se
            // descuenta nada en nómina. En un consumo, además, el
            // producto VUELVE al inventario (decisión del dueño
            // 2026-12-02 11:22 CST): lo que salió al pedirlo vuelve
            // ahora, con el mismo código y la misma cantidad.
            // Primero se guarda el RECHAZADO y luego se devuelve el
            // producto: si el teléfono se apagara entre los dos, el
            // consumo queda RECHAZADO sin devolver (resto de ese
            // apagado, no un flujo). Al revés sería peor: si se
            // devolviera primero y no se guardara el rechazo, la
            // decisión volvería a bajar y el producto se devolvería
            // dos veces. Solo un PENDIENTE llega aquí (ver arriba:
            // volver a aplicar la misma decisión sale antes y la
            // contraria es ERROR), así que la devolución pasa una
            // sola vez aunque la decisión baje dos veces.
            if (!EmployeePayroll.updateRequestStatus(app, decision.entryId, EmployeePayroll.STATUS_REJECTED, decision.note)) {
                return ReverseApply(false, "no se pudo guardar la decisión")
            }
            if (expectedType == EmployeePayroll.TYPE_CONSUMPTION) {
                // Si el producto ya no está en el inventario (se
                // borró después de pedir el consumo) no se inventa
                // nada: no se crea el producto ni se rompe el resto.
                // El rechazo queda guardado y la decisión se
                // confirma igual; el stock queda como estaba. Lo
                // mismo pasa con un consumo pedido antes de este
                // cambio, que no guardó el producto: no se sabe qué
                // devolver y no se devuelve nada.
                returnConsumptionStock(app, entry)
            }
            return ReverseApply(true)
        }
        // R=S: autorizar. Solo el préstamo revisa la caja: si no
        // alcanza, NO se marca nada y la decisión queda en espera
        // (defer): el préstamo sigue PENDIENTE y vuelve a bajar solo
        // en el próximo pull, cuando haya caja se aplica normal. La
        // caja nunca queda en negativo. El consumo no revisa caja.
        if (expectedType == EmployeePayroll.TYPE_LOAN) {
            val cashCents = Store.moneyToCents(Store.cashBalance(app))
            if (!EmployeePayroll.cashCovers(cashCents, entry.amountCents)) {
                // M22: el patrón ya autorizó, pero el dinero no sale
                // todavía. Se anota el aviso para que MIS SOLICITUDES
                // lo muestre; se borra solo al aplicar la decisión.
                EmployeePayroll.markDecisionDeferred(app, decision.entryId, "El patrón ya autorizó este préstamo, pero el dinero aún no se entrega porque la caja no alcanza. Se entrega en cuanto haya efectivo.")
                return ReverseApply(false, "la caja no alcanza para entregar el préstamo", defer = true)
            }
        }
        // Ciclo en curso (decisión del dueño 2026-12-02 01:49 CST):
        // si la solicitud se pidió en un ciclo anterior y su semana
        // ya se pagó, la autorización se descuenta en ESTE ciclo,
        // con el tope del 50% de este ciclo y sin arrastrar nada de
        // la semana cerrada. La solicitud se mueve al ciclo en curso
        // junto con el cambio de estado, en la misma escritura. Si
        // se pidió en esta misma semana, no se mueve nada.
        val now = System.currentTimeMillis()
        val cfg = EmployeePayroll.config(app, entry.employeeId)
        val move = cfg?.let { EmployeePayroll.authorizedLoanCycle(app, entry.employeeId, entry.timestamp, it.payDay, now) }
        // Primero se guarda la decisión y luego, solo en el préstamo,
        // se anota el movimiento: si el teléfono se apagara justo
        // entre los dos, el préstamo queda APROBADO sin entregar
        // (resto de ese apagado, no un flujo: ver arriba).
        if (!EmployeePayroll.updateRequestStatus(app, decision.entryId, EmployeePayroll.STATUS_APPROVED, decision.note, cashDelivered = if (expectedType == EmployeePayroll.TYPE_LOAN) true else null, newTimestamp = move?.first, newPeriodKey = move?.second)) {
            return ReverseApply(false, "no se pudo guardar la decisión")
        }
        if (expectedType != EmployeePayroll.TYPE_LOAN) return ReverseApply(true)
        // B20: si no se puede anotar la entrega, NO se da por bueno:
        // se marca sin entregar y la decisión queda en espera (defer)
        // para que vuelva a bajar y la re-aplicación reintente la
        // entrega (M27). Confirmar OK aquí dejaría el préstamo
        // aprobado sin entregar para siempre, con la caja sin restar.
        if (!recordLoanDelivery(app, entry)) {
            EmployeePayroll.updateRequestStatus(app, decision.entryId, EmployeePayroll.STATUS_APPROVED, decision.note, cashDelivered = false)
            return ReverseApply(false, "no se pudo anotar la entrega del préstamo", defer = true)
        }
        return ReverseApply(true)
    }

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
    private const val KEY_ID_SALT = "id_salt"
    private const val KEY_LAST_PACKAGE_TS = "last_package_ts"
    private const val KEY_LAST_PACKAGE_BATCH = "last_package_batch"
    private const val KEY_LAST_ACK_TS = "last_ack_ts"
    private const val KEY_LAST_ACK_BATCH = "last_ack_batch"
    // M16/M17/M22 (auditoría 2026-12-07): eventos que el servidor
    // rechazó para siempre (en error terminal, inválidos o en
    // conflicto): se apartan de la cola para no reenviarlos y sus IDs
    // quedan guardados para mostrarlos en lastSyncText.
    private const val KEY_REJECTED_IDS = "rejected_ids"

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
        // Sal aleatoria fija por teléfono (B21): se genera una sola vez
        // y se suma a la secuencia del ID, para que dos teléfonos con
        // la misma instalación no repitan un ID en el mismo milisegundo.
        var salt = p.getLong(KEY_ID_SALT, -1L)
        val edit = p.edit().putLong(KEY_SEQ, seq)
        if (salt < 0L) {
            salt = kotlin.random.Random.nextLong(0L, 1000L)
            edit.putLong(KEY_ID_SALT, salt)
        }
        edit.apply()
        // CAJ: el saldo de caja viaja en CADA evento (dueño 2026-12-02
        // 00:56 CST), para que SeneAdmin sepa si la caja alcanza antes
        // de autorizar un préstamo. Solo con turno abierto: sin turno
        // la caja se lee como $0 y ese cero ensuciaría el dato en
        // SeneAdmin, así que se omite el campo. No va en el encabezado
        // [SYNC]: el servidor reconstruye el encabezado y un campo ahí
        // se perdería.
        val cash = Store.shift(c)?.let {
            SeneSyncCore.cashField(true, Store.moneyToCents(Store.cashBalance(c)))
        }
        val line = SeneSyncCore.buildEvent(
            SeneSyncCore.newEventId(ts, seq, salt), type,
            listOf("TS" to ts.toString()) + fields + listOfNotNull(cash)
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
        if (ack.ok.isEmpty()) return ack
        savePending(c, SeneSyncCore.applyAckToList(pending(c), ack.ok))
        // La hora de última sincronización solo avanza cuando algo se
        // confirmó de verdad (M28): con un ACK vacío, "Último envío"
        // mentiría diciendo que SeneAdmin confirmó algo.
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
        val rejected = rejectedIds(c).size
        return "Último envío: " + ackText + " · Pendientes: " + pendingCount(c) +
            if (rejected > 0) " · $rejected evento(s) rechazados por el servidor" else ""
    }

    /** IDs apartados por rechazo del servidor (M16/M17/M22). */
    fun rejectedIds(c: Context): List<String> = try {
        val a = JSONArray(prefs(c).getString(KEY_REJECTED_IDS, "[]") ?: "[]")
        List(a.length()) { a.optString(it) }.filter { it.isNotBlank() }
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Aparta eventos de la cola local porque el servidor los rechazó
     * para siempre (M16: en error terminal; M17: inválidos; M22: en
     * conflicto con otro contenido). Sin esto se re-subían en cada
     * paquete y "Pendientes" nunca llegaba a 0. Los IDs quedan
     * guardados y se muestran en [lastSyncText]: el rechazo deja de
     * ser silencioso. Devuelve cuántos se apartaron.
     */
    @Synchronized
    fun dropServerRejectedEvents(c: Context, ids: List<String>): Int {
        val drop = ids.filter { it.isNotBlank() }.toSet()
        if (drop.isEmpty()) return 0
        val remaining = pending(c).filter { SeneSyncCore.eventIdOf(it) !in drop }
        val dropped = pending(c).size - remaining.size
        if (dropped > 0) savePending(c, remaining)
        val kept = (rejectedIds(c) + drop).distinct().takeLast(50)
        val a = JSONArray()
        kept.forEach { a.put(it) }
        prefs(c).edit().putString(KEY_REJECTED_IDS, a.toString()).apply()
        return dropped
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
     * precioViejo. No es un tipo nuevo: el servidor solo ve una V. Lleva
     * la marca COR=1 (M30) para distinguirla de una venta normal: sin
     * ella solo el signo la delataba y SeneAdmin tenía que netear por
     * ticket para no contarla como venta. */
    fun emitSaleCorrection(c: Context, ticketId: String, items: List<Pair<String, Int>>, total: Double, employeeId: String, shiftId: String, ts: Long): String? {
        val p = items.filter { it.second != 0 }.joinToString(",") { it.first + ":" + it.second }
        return emit(c, SeneSyncCore.T_SALE, ts, listOf(
            "D" to ticketId, "P" to p, "TOT" to SeneSyncCore.money(total),
            "EMP" to employeeId, "TUR" to shiftId, "COR" to "1"))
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

    /** Producto eliminado por el patrón: P=código del producto. SeneAdmin
     * lo quita de su inventario (las ventas ya hechas no se borran). */
    fun emitProductDeleted(c: Context, code: String): String? {
        val now = System.currentTimeMillis()
        return emit(c, SeneSyncCore.T_PRODUCT_DELETED, now, listOf("P" to code))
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

    /** Apertura de caja: TUR=turno, INI=efectivo inicial contado.
     * TAR=minutos de retardo al iniciar el turno (solo si llegó tarde:
     * lo que la hora real pasa de la hora de entrada más la tolerancia). */
    fun emitCashOpen(c: Context, shiftId: String, initial: Double, ts: Long, lateMinutes: Int = 0): String? =
        emit(c, SeneSyncCore.T_CASH_OPEN, ts, listOfNotNull(
            "TUR" to shiftId, "INI" to SeneSyncCore.money(initial),
            if (lateMinutes > 0) "TAR" to lateMinutes.toString() else null))

    /** Cierre de caja: TUR=turno, ESP=efectivo esperado, CON=efectivo contado (si se capturó). */
    fun emitCashClose(c: Context, shiftId: String, expected: Double, ts: Long, counted: Double? = null): String? =
        emit(c, SeneSyncCore.T_CASH_CLOSE, ts, listOfNotNull(
            "TUR" to shiftId, "ESP" to SeneSyncCore.money(expected),
            counted?.let { "CON" to SeneSyncCore.money(it) }))

    /** Entrada de asistencia: EMP, H=HH:mm, TUR=turno.
     * TAR=minutos de retardo al iniciar el turno (solo si llegó tarde:
     * lo que la hora real pasa de la hora de entrada más la tolerancia). */
    fun emitAttendanceIn(c: Context, employeeId: String, shiftId: String, ts: Long, lateMinutes: Int = 0): String? =
        emit(c, SeneSyncCore.T_ATTENDANCE_IN, ts, listOfNotNull(
            "EMP" to employeeId, "H" to SeneSyncCore.hourMinute(ts), "TUR" to shiftId,
            if (lateMinutes > 0) "TAR" to lateMinutes.toString() else null))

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
