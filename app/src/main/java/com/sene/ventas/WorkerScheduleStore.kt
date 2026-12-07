package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Horario de trabajo por trabajador (llegó con el TR inverso de SeneAdmin,
 * campos HE/HX/TOL del diccionario v1 §6). Al iniciar el turno VENTAS
 * calcula con él los minutos de retardo (ver lateMinutes) y los manda en
 * el marcaje de entrada (AE) y en la apertura de caja (CA), para que
 * SeneAdmin los muestre en el aviso de inicio de turno. Sin horario no
 * hay retardo que calcular: el turno se inicia igual que antes.
 */
object WorkerScheduleStore {
    private const val PREFS = "sene_worker_schedule_v1"
    private const val KEY = "schedules"

    data class Schedule(val employeeId: String, val entryHour: String, val exitHour: String, val toleranceMin: Int)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** ¿Es una hora HH:mm válida (00:00 a 23:59)? Pura. */
    fun isHourMinute(value: String): Boolean {
        if (!Regex("^\\d{2}:\\d{2}$").matches(value)) return false
        val h = value.substring(0, 2).toInt()
        val m = value.substring(3, 5).toInt()
        return h in 0..23 && m in 0..59
    }

    /** Minutos del día (0..1439) de un instante, en la hora local del teléfono. Pura. */
    fun minutesOfDay(ts: Long): Int {
        val c = java.util.Calendar.getInstance()
        c.timeInMillis = ts
        return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
    }

    /**
     * Minutos de retardo al iniciar el turno: lo que la hora real pasa de
     * la hora de entrada más la tolerancia. 0 = a tiempo (dentro de
     * tolerancia) o antes. Pura.
     */
    fun lateMinutes(schedule: Schedule, nowTs: Long): Int {
        val entry = schedule.entryHour.substring(0, 2).toInt() * 60 + schedule.entryHour.substring(3, 5).toInt()
        val exit = schedule.exitHour.substring(0, 2).toInt() * 60 + schedule.exitHour.substring(3, 5).toInt()
        var delta = minutesOfDay(nowTs) - entry
        if (exit <= entry) {
            // Turno nocturno (auditoría 2026-12-07 M8): la entrada de
            // después de medianoche pertenece al turno que empezó el día
            // anterior; entrar a las 00:30 a un turno de 22:00 son
            // ~150 min tarde, no 0.
            if (delta > 720) delta -= 1440
            if (delta <= -720) delta += 1440
        }
        val late = delta - schedule.toleranceMin.coerceAtLeast(0)
        return late.coerceAtLeast(0)
    }

    /** Horario guardado de un trabajador, o null si no hay. */
    @Synchronized
    fun get(c: Context, employeeId: String): Schedule? =
        all(c).firstOrNull { it.employeeId == employeeId }

    /** Todos los horarios guardados. */
    @Synchronized
    fun all(c: Context): List<Schedule> {
        val raw = prefs(c).getString(KEY, "[]") ?: "[]"
        return try {
            val a = JSONArray(raw)
            buildList {
                for (i in 0 until a.length()) {
                    val x = a.optJSONObject(i) ?: continue
                    val emp = x.optString("emp")
                    val entry = x.optString("he")
                    val exit = x.optString("hx")
                    val tol = x.optInt("tol", -1)
                    if (emp.isNotBlank() && isHourMinute(entry) && isHourMinute(exit) && tol in 0..120) {
                        add(Schedule(emp, entry, exit, tol))
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Guarda (o reemplaza) el horario de un trabajador. False si algún
     * dato no es válido. Null en algún campo = conservar lo guardado
     * (si no había nada guardado, hacen falta los tres).
     */
    @Synchronized
    fun save(c: Context, employeeId: String, entryHour: String?, exitHour: String?, toleranceMin: Int?): Boolean {
        if (employeeId.isBlank()) return false
        val old = get(c, employeeId)
        val entry = entryHour?.trim() ?: old?.entryHour ?: return false
        val exit = exitHour?.trim() ?: old?.exitHour ?: return false
        val tol = toleranceMin ?: old?.toleranceMin ?: return false
        if (!isHourMinute(entry) || !isHourMinute(exit) || tol !in 0..120) return false
        // Un horario puede cruzar la medianoche (por ejemplo 22:00 a
        // 06:00): la salida menor que la entrada es un turno nocturno,
        // no un error. Solo se rechaza que entrada y salida sean la
        // misma hora (un horario de cero horas).
        if (entry == exit) return false
        val resto = all(c).filter { it.employeeId != employeeId }
        val a = JSONArray()
        (resto + Schedule(employeeId, entry, exit, tol)).forEach {
            a.put(JSONObject().put("emp", it.employeeId).put("he", it.entryHour).put("hx", it.exitHour).put("tol", it.toleranceMin))
        }
        return prefs(c).edit().putString(KEY, a.toString()).commit()
    }
}
