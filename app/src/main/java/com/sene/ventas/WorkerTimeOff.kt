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
 * en SeneAdmin y viaja a VENTAS dentro del evento TR (campos nuevos
 * VAC y PER, ver docs/DICCIONARIO-SYNC-v1.md §6 TR): cada TR trae la
 * lista COMPLETA de lo aprobado para ese trabajador; lo que no viene,
 * deja de estar aprobado (así se cancela uno).
 *
 * Solo viajan los APROBADOS. Los pendientes o cancelados no viajan.
 * El PIN nunca viaja aquí, igual que en el resto del TR.
 *
 * Dos partes: WorkerTimeOffCore (lógica pura, sin teléfono: se prueba
 * con JUnit normal) y WorkerTimeOff (guardado local en el teléfono).
 */
object WorkerTimeOffCore {

    enum class Tipo { VACACIONES, PERMISO }

    /** Un periodo aprobado de un trabajador. Fechas en AAAA-MM-DD. */
    data class TimeOff(
        val employeeId: String,
        val tipo: Tipo,
        val inicioDia: String,
        val finDia: String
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
     * Lee un campo VAC o PER: periodos "AAAA-MM-DD/AAAA-MM-DD"
     * separados por coma. Un solo día se escribe dos veces
     * ("2026-12-24/2026-12-24"). Los periodos mal escritos o con el
     * fin antes del inicio se ignoran (nunca rompen la sincronización).
     */
    fun parsePeriodos(valor: String, employeeId: String, tipo: Tipo): List<TimeOff> {
        val out = mutableListOf<TimeOff>()
        for (trozo in valor.split(",")) {
            val partes = trozo.trim().split("/")
            if (partes.size != 2) continue
            val inicio = partes[0].trim()
            val fin = partes[1].trim()
            if (!fechaValida(inicio) || !fechaValida(fin)) continue
            if (fin < inicio) continue
            out.add(TimeOff(employeeId, tipo, inicio, fin))
        }
        return out
    }

    /** Escribe periodos en el formato que viaja en el TR. */
    fun serializePeriodos(periodos: List<TimeOff>): String =
        periodos.joinToString(",") { it.inicioDia + "/" + it.finDia }

    /**
     * Saca las vacaciones y permisos de los campos de un TR.
     * fields: campos del evento (EMP, VAC, PER, ...). Solo VAC y PER.
     */
    fun desdeCamposTr(fields: Map<String, String>): List<TimeOff> {
        val emp = fields["EMP"]?.trim() ?: ""
        if (emp.isBlank()) return emptyList()
        val out = mutableListOf<TimeOff>()
        fields["VAC"]?.let { out.addAll(parsePeriodos(it, emp, Tipo.VACACIONES)) }
        fields["PER"]?.let { out.addAll(parsePeriodos(it, emp, Tipo.PERMISO)) }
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

    /** "Vacaciones del 20/12/2026 al 27/12/2026" o "Permiso el 24/12/2026". */
    fun describe(registro: TimeOff): String {
        val nombre = if (registro.tipo == Tipo.VACACIONES) "Vacaciones" else "Permiso"
        return if (registro.inicioDia == registro.finDia) {
            nombre + " el " + displayFecha(registro.inicioDia)
        } else {
            nombre + " del " + displayFecha(registro.inicioDia) + " al " + displayFecha(registro.finDia)
        }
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
                    if (emp.isNotBlank() && WorkerTimeOffCore.fechaValida(ini) &&
                        WorkerTimeOffCore.fechaValida(fin) && fin >= ini
                    ) add(WorkerTimeOffCore.TimeOff(emp, tipo, ini, fin))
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
            )
        }
        prefs(c).edit().putString(KEY, a.toString()).apply()
    }

    /**
     * Reemplaza TODA la lista aprobada de un trabajador por la que trae
     * el TR nuevo (la lista completa que manda SeneAdmin). Así, un
     * periodo que ya no viene queda cancelado. Idempotente: guardar dos
     * veces lo mismo deja lo mismo.
     */
    @Synchronized
    fun replaceForWorker(c: Context, employeeId: String, nuevos: List<WorkerTimeOffCore.TimeOff>) {
        val resto = all(c).filter { it.employeeId != employeeId }
        val limpios = nuevos.filter { it.employeeId == employeeId }
            .sortedWith(compareBy({ it.inicioDia }, { it.finDia }))
        save(c, resto + limpios)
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
