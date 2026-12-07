package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Vacaciones y permisos aprobados (orden del dueño 2026-12-01).
 *
 * Si un trabajador tiene vacaciones o un permiso APROBADO, no puede
 * iniciar turno durante esos días. La información la aprueba el patrón
 * en SeneAdmin y viaja a VENTAS dentro del evento TR (campos VAC y
 * PER, ver docs/DICCIONARIO-SYNC-v1.md §6 TR): cada TR trae la
 * lista COMPLETA de lo aprobado vigente o futuro para ese trabajador;
 * lo que ya no viene de lo vigente o futuro deja de estar aprobado
 * (así se cancela uno). Los periodos ya pasados no viajan en el TR y
 * VENTAS no los borra al reemplazar la lista (M2, auditoría
 * 2026-12-07): su goce y su bloqueo ya contaron en semanas cerradas.
 * Los campos VAG y PEG
 * traen solo lo aprobado CON GOCE DE SUELDO (orden del dueño
 * 2026-12-06): VAC/PER bloquean el turno, VAG/PEG deciden si ese día
 * se paga en la nómina.
 *
 * Solo viajan los APROBADOS. Los pendientes o cancelados no viajan.
 * El PIN nunca viaja aquí, igual que en el resto del TR.
 *
 * Dos partes: WorkerTimeOffCore (lógica pura, sin teléfono: se prueba
 * con JUnit normal) y WorkerTimeOff (guardado local en el teléfono).
 */
object WorkerTimeOffCore {

    enum class Tipo { VACACIONES, PERMISO }

    /** Un periodo aprobado de un trabajador. Fechas en AAAA-MM-DD.
     * [conGoce] es si ese periodo se paga en la nómina (orden del
     * dueño 2026-12-06: el patrón lo elige al aprobar cada permiso o
     * vacación). Sin el dato (SeneAdmin viejo), las vacaciones se
     * pagan y los permisos no, como antes. */
    data class TimeOff(
        val employeeId: String,
        val tipo: Tipo,
        val inicioDia: String,
        val finDia: String,
        val conGoce: Boolean = true
    )

    private val FECHA = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    /** ¿Es una fecha real (mes 1-12, día válido, años bisiestos)? */
    fun fechaValida(fecha: String): Boolean {
        if (!FECHA.matches(fecha)) return false
        val ano = fecha.substring(0, 4).toInt()
        val mes = fecha.substring(5, 7).toInt()
        val dia = fecha.substring(8, 10).toInt()
        if (mes < 1 || mes > 12 || dia < 1) return false
        val bisiesto = (ano % 4 == 0 && ano % 100 != 0) || ano % 400 == 0
        val diasMes = intArrayOf(31, if (bisiesto) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[mes - 1]
        return dia <= diasMes
    }

    /**
     * Lee un campo VAC, PER, VAG o PEG: periodos
     * "AAAA-MM-DD/AAAA-MM-DD" separados por coma. Un solo día se
     * escribe dos veces ("2026-12-24/2026-12-24"). Los periodos mal
     * escritos o con el fin antes del inicio se ignoran (nunca rompen
     * la sincronización).
     */
    fun parsePeriodos(valor: String, employeeId: String, tipo: Tipo, conGoce: Boolean = true): List<TimeOff> {
        val out = mutableListOf<TimeOff>()
        for (trozo in valor.split(",")) {
            val partes = trozo.trim().split("/")
            if (partes.size != 2) continue
            val inicio = partes[0].trim()
            val fin = partes[1].trim()
            if (!fechaValida(inicio) || !fechaValida(fin)) continue
            if (fin < inicio) continue
            out.add(TimeOff(employeeId, tipo, inicio, fin, conGoce))
        }
        return out
    }

    /** Agrupa días sueltos (AAAA-MM-DD) en periodos consecutivos. Pura. */
    fun mergeDias(dias: Set<String>): List<Pair<String, String>> {
        val ordenados = dias.filter { fechaValida(it) }.sorted()
        if (ordenados.isEmpty()) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        var inicio = ordenados.first()
        var previo = inicio
        for (d in ordenados.drop(1)) {
            if (d == siguienteDia(previo)) {
                previo = d
            } else {
                out.add(inicio to previo)
                inicio = d
                previo = d
            }
        }
        out.add(inicio to previo)
        return out
    }

    /** Periodos de un conjunto de días, todos con el mismo goce. Pura. */
    private fun periodosDesdeDias(employeeId: String, tipo: Tipo, dias: Set<String>, conGoce: Boolean): List<TimeOff> =
        mergeDias(dias).map { TimeOff(employeeId, tipo, it.first, it.second, conGoce) }

    /** Escribe periodos en el formato que viaja en el TR. */
    fun serializePeriodos(periodos: List<TimeOff>): String =
        periodos.joinToString(",") { it.inicioDia + "/" + it.finDia }

    /**
     * Saca las vacaciones y permisos de los campos de un TR.
     * fields: campos del evento (EMP, VAC, PER, VAG, PEG, ...).
     * VAC y PER llevan todo lo aprobado (para bloquear el turno);
     * VAG y PEG llevan solo lo que va con goce de sueldo (para la
     * nómina). Sin VAG (SeneAdmin viejo), todas las vacaciones se
     * pagan, como antes; sin PEG, ningún permiso se paga, como antes.
     * Un periodo a medias (parte con goce y parte sin goce) se parte
     * en dos periodos, uno con goce y otro sin goce.
     */
    fun desdeCamposTr(fields: Map<String, String>): List<TimeOff> {
        val emp = fields["EMP"]?.trim() ?: ""
        if (emp.isBlank()) return emptyList()
        val out = mutableListOf<TimeOff>()
        val vacDias = diasCubiertos(parsePeriodos(fields["VAC"] ?: "-", emp, Tipo.VACACIONES))
        val vagDias = if (fields.containsKey("VAG")) {
            diasCubiertos(parsePeriodos(fields["VAG"] ?: "-", emp, Tipo.VACACIONES))
        } else {
            vacDias
        }
        out.addAll(periodosDesdeDias(emp, Tipo.VACACIONES, vacDias.intersect(vagDias), true))
        out.addAll(periodosDesdeDias(emp, Tipo.VACACIONES, vacDias - vagDias, false))
        val perDias = diasCubiertos(parsePeriodos(fields["PER"] ?: "-", emp, Tipo.PERMISO))
        val pegDias = if (fields.containsKey("PEG")) {
            diasCubiertos(parsePeriodos(fields["PEG"] ?: "-", emp, Tipo.PERMISO))
        } else {
            emptySet()
        }
        out.addAll(periodosDesdeDias(emp, Tipo.PERMISO, perDias.intersect(pegDias), true))
        out.addAll(periodosDesdeDias(emp, Tipo.PERMISO, perDias - pegDias, false))
        return out.sortedWith(compareBy({ it.inicioDia }, { it.finDia }))
    }

    /** Día de hoy en AAAA-MM-DD, hora del teléfono. */
    fun hoyString(ahoraMillis: Long): String {
        val c = Calendar.getInstance()
        c.timeInMillis = ahoraMillis
        return String.format(
            "%04d-%02d-%02d",
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** ¿El día (AAAA-MM-DD) cae dentro del periodo? Ambos extremos cuentan. */
    fun cubre(registro: TimeOff, dia: String): Boolean =
        dia >= registro.inicioDia && dia <= registro.finDia

    /** Día siguiente en AAAA-MM-DD. Pura. */
    fun siguienteDia(fecha: String): String {
        if (!fechaValida(fecha)) return fecha
        val c = Calendar.getInstance()
        c.set(fecha.substring(0, 4).toInt(), fecha.substring(5, 7).toInt() - 1, fecha.substring(8, 10).toInt())
        c.add(Calendar.DAY_OF_YEAR, 1)
        return String.format(
            "%04d-%02d-%02d",
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** Todos los días (AAAA-MM-DD) cubiertos por los periodos. Pura. */
    fun diasCubiertos(periodos: List<TimeOff>): Set<String> {
        val out = mutableSetOf<String>()
        for (periodo in periodos) {
            var dia = periodo.inicioDia
            var guard = 0
            while (dia <= periodo.finDia && guard++ < 366) {
                out.add(dia)
                dia = siguienteDia(dia)
            }
        }
        return out
    }

    /** El periodo aprobado que cubre el día, o null si ninguno lo cubre. */
    fun bloqueoDelDia(registros: List<TimeOff>, dia: String): TimeOff? =
        registros.sortedWith(compareBy({ it.inicioDia }, { it.finDia })).firstOrNull { cubre(it, dia) }

    /** "20/12/2026" para mostrar una fecha. */
    fun displayFecha(fecha: String): String {
        if (!fechaValida(fecha)) return fecha
        return fecha.substring(8, 10) + "/" + fecha.substring(5, 7) + "/" + fecha.substring(0, 4)
    }

    /** "Vacaciones del 20/12/2026 al 27/12/2026 · con goce de sueldo" o "Permiso el 24/12/2026 · sin goce de sueldo". */
    fun describe(registro: TimeOff): String {
        val nombre = if (registro.tipo == Tipo.VACACIONES) "Vacaciones" else "Permiso"
        val base = if (registro.inicioDia == registro.finDia) {
            nombre + " el " + displayFecha(registro.inicioDia)
        } else {
            nombre + " del " + displayFecha(registro.inicioDia) + " al " + displayFecha(registro.finDia)
        }
        return base + if (registro.conGoce) " · con goce de sueldo" else " · sin goce de sueldo"
    }

    /** Mensaje simple que se muestra cuando el turno está bloqueado. */
    fun mensajeBloqueo(registro: TimeOff): String {
        return if (registro.tipo == Tipo.VACACIONES) {
            if (registro.inicioDia == registro.finDia) {
                "No puedes iniciar turno: tienes vacaciones aprobadas el " + displayFecha(registro.inicioDia) + "."
            } else {
                "No puedes iniciar turno: tienes vacaciones aprobadas del " + displayFecha(registro.inicioDia) + " al " + displayFecha(registro.finDia) + "."
            }
        } else {
            if (registro.inicioDia == registro.finDia) {
                "No puedes iniciar turno: tienes un permiso aprobado el " + displayFecha(registro.inicioDia) + "."
            } else {
                "No puedes iniciar turno: tienes un permiso aprobado del " + displayFecha(registro.inicioDia) + " al " + displayFecha(registro.finDia) + "."
            }
        }
    }
}

/** Guardado local de vacaciones y permisos aprobados, por trabajador. */
object WorkerTimeOff {
    private const val PREFS = "sene_worker_timeoff_v1"
    private const val KEY = "records"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Todos los periodos aprobados guardados en el teléfono. */
    @Synchronized
    fun all(c: Context): List<WorkerTimeOffCore.TimeOff> {
        val raw = prefs(c).getString(KEY, "[]") ?: "[]"
        return try {
            val a = JSONArray(raw)
            buildList {
                for (i in 0 until a.length()) {
                    val x = a.optJSONObject(i) ?: continue
                    val emp = x.optString("emp")
                    val ini = x.optString("ini")
                    val fin = x.optString("fin")
                    val tipo = if (x.optString("tip") == "PERMISO") WorkerTimeOffCore.Tipo.PERMISO
                    else WorkerTimeOffCore.Tipo.VACACIONES
                    // Sin el dato guardado (registros viejos): las
                    // vacaciones se pagan y los permisos no, como antes.
                    val conGoce = if (x.has("goc")) x.optBoolean("goc") else tipo == WorkerTimeOffCore.Tipo.VACACIONES
                    if (emp.isNotBlank() && WorkerTimeOffCore.fechaValida(ini) &&
                        WorkerTimeOffCore.fechaValida(fin) && fin >= ini
                    ) add(WorkerTimeOffCore.TimeOff(emp, tipo, ini, fin, conGoce))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Periodos aprobados de un trabajador, ordenados por fecha. */
    fun forWorker(c: Context, employeeId: String): List<WorkerTimeOffCore.TimeOff> =
        all(c).filter { it.employeeId == employeeId }
            .sortedWith(compareBy({ it.inicioDia }, { it.finDia }))

    private fun save(c: Context, items: List<WorkerTimeOffCore.TimeOff>) {
        val a = JSONArray()
        items.forEach {
            a.put(
                JSONObject().put("emp", it.employeeId)
                    .put("tip", if (it.tipo == WorkerTimeOffCore.Tipo.PERMISO) "PERMISO" else "VACACIONES")
                    .put("ini", it.inicioDia).put("fin", it.finDia)
                    .put("goc", it.conGoce)
            )
        }
        prefs(c).edit().putString(KEY, a.toString()).apply()
    }

    /**
     * Reemplaza la lista aprobada vigente o futura de un trabajador por
     * la que trae el TR nuevo (la lista completa que manda SeneAdmin).
     * Así, un periodo vigente o futuro que ya no viene queda cancelado.
     * Los periodos ya pasados (terminaron antes de hoy) NO se borran
     * (M2, auditoría 2026-12-07): el TR nuevo ya no los trae (SeneAdmin
     * solo manda lo vigente o futuro) y borrarlos haría perder el
     * crédito de goce de semanas cerradas y contaría ese día como
     * falta. Si un periodo pasado se solapa con uno nuevo (por ejemplo,
     * SeneAdmin lo alargó), manda el nuevo y el viejo no se conserva.
     * Idempotente: guardar dos veces lo mismo deja lo mismo.
     */
    @Synchronized
    fun replaceForWorker(c: Context, employeeId: String, nuevos: List<WorkerTimeOffCore.TimeOff>) {
        val hoy = WorkerTimeOffCore.hoyString(System.currentTimeMillis())
        val resto = all(c).filter { it.employeeId != employeeId }
        val limpios = nuevos.filter { it.employeeId == employeeId }
            .sortedWith(compareBy({ it.inicioDia }, { it.finDia }))
        val pasados = all(c).filter { it.employeeId == employeeId && it.finDia < hoy }
            .filter { viejo -> limpios.none { nuevo -> viejo.finDia >= nuevo.inicioDia && viejo.inicioDia <= nuevo.finDia } }
            .sortedWith(compareBy({ it.inicioDia }, { it.finDia }))
        save(c, resto + pasados + limpios)
    }

    /** Días con vacaciones/permiso aprobado de un trabajador (AAAA-MM-DD). */
    fun diasCubiertos(c: Context, employeeId: String): Set<String> =
        WorkerTimeOffCore.diasCubiertos(forWorker(c, employeeId))

    /**
     * El periodo aprobado que hoy le impide iniciar turno a este
     * trabajador, o null si hoy puede trabajar.
     */
    fun bloqueo(c: Context, employeeId: String, ahoraMillis: Long = System.currentTimeMillis()): WorkerTimeOffCore.TimeOff? {
        val hoy = WorkerTimeOffCore.hoyString(ahoraMillis)
        return WorkerTimeOffCore.bloqueoDelDia(forWorker(c, employeeId), hoy)
    }
}
