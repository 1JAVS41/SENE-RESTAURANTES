package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/**
 * Tope de préstamos y consumos según tiempo trabajado (dueño 2026-12-01):
 * solo se puede pedir hasta el 50% de lo devengado hasta ahora, menos lo
 * ya tomado en préstamos y consumos del periodo. Sin nada generado, no
 * se puede pedir nada.
 *
 * Números derivados del cálculo real de nómina del código, no inventados:
 * sueldo semanal $2,500.00 (250000 centavos), 6 días laborables, 8 horas
 * por día. Un día completo vale 250000/6 = $416.67 (41667 centavos, el
 * mismo valor del descuento por falta de un día). Periodo de ejemplo:
 * empieza el sábado 28/11/2026 (día de pago sábado), hoy es viernes
 * 04/12/2026 a las 10:00; días laborales de lunes a sábado.
 *
 * Lógica pura, sin teléfono: se corre con el flujo manual de pruebas
 * antes de la APK final (ventas-tests.yml solo corre en PR o manual,
 * no en cada subida directa a main).
 */
class EarnedSoFarTest {
    private val weeklySalaryCents = 250000L
    private val workDays = 6
    private val dailyHours = 8
    private val employeeId = "emp1"

    private fun at(year: Int, month: Int, day: Int, hour: Int = 10, minute: Int = 0): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private val periodStart = at(2026, Calendar.NOVEMBER, 28, 0, 0)
    private val today = at(2026, Calendar.DECEMBER, 4, 10, 0)

    private fun record(date: String, start: Long, end: Long, id: String = employeeId) =
        EmployeePayroll.Attendance(id, date, start, end)

    private fun earned(attendance: List<EmployeePayroll.Attendance>, now: Long = today): Long =
        EmployeePayroll.earnedSoFarCents(weeklySalaryCents, workDays, dailyHours, employeeId, attendance, periodStart, now)

    @Test
    fun noAttendanceEarnsNothing() {
        // Sin trabajar nada no hay nada generado: disponible 0, no se
        // puede pedir prestado ni consumir.
        assertEquals(0L, earned(emptyList()))
        assertEquals(0L, EmployeePayroll.availableCents(0L, 0L))
    }

    @Test
    fun oneFullDayEarnsOneDailyWage() {
        // Lunes 30/11, turno completo de 8:00 a 16:00: un día = $416.67.
        val attendance = listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 16, 0)))
        assertEquals(41667L, earned(attendance))
    }

    @Test
    fun oneFullDayAvailableIsHalfOfThatDay() {
        // Con un día completo trabajado, disponible = 50% de ese día:
        // $416.67 / 2 = $208.33, no la mitad del sueldo semanal.
        assertEquals(20833L, EmployeePayroll.availableCents(41667L, 0L))
    }

    @Test
    fun partialDayInProgressCountsMinutesSoFar() {
        // Hoy viernes 04/12, turno abierto desde las 8:00 y son las
        // 10:00: 2 horas trabajadas = $104.17; disponible $52.08.
        val attendance = listOf(record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 8, 0), 0L))
        assertEquals(10417L, earned(attendance))
        assertEquals(5208L, EmployeePayroll.availableCents(10417L, 0L))
    }

    @Test
    fun shortClosedDayEarnsLess() {
        // Lunes 30/11, salió antes: 6 de 8 horas = $312.50, no el día
        // completo. La salida anticipada ya viene descontada aquí.
        val attendance = listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 14, 0)))
        assertEquals(31250L, earned(attendance))
    }

    @Test
    fun alreadyTakenReducesAvailable() {
        // Con un día ganado ($416.67) y $100.00 ya tomados, quedan
        // $208.33 - $100.00 = $108.33. Si ya tomó la mitad o más,
        // disponible 0, nunca negativo.
        assertEquals(10833L, EmployeePayroll.availableCents(41667L, 10000L))
        assertEquals(0L, EmployeePayroll.availableCents(41667L, 20833L))
        assertEquals(0L, EmployeePayroll.availableCents(41667L, 30000L))
    }

    @Test
    fun doubleShiftSameDayCappedAtOneDay() {
        // Doble turno el mismo lunes (4 h + 6 h = 10 h): el día vale
        // $416.67, las horas de más no suman otro día.
        val attendance = listOf(
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 12, 0)),
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 13, 0), at(2026, Calendar.NOVEMBER, 30, 19, 0))
        )
        assertEquals(41667L, earned(attendance))
    }

    @Test
    fun otherEmployeeRecordsDoNotCount() {
        // El registro de otro trabajador no genera nada para este.
        val attendance = listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 16, 0), id = "emp2"))
        assertEquals(0L, earned(attendance))
    }

    @Test
    fun recordBeforePeriodDoesNotCount() {
        // Un turno del periodo anterior (sábado 21/11) no genera nada
        // en este periodo.
        val attendance = listOf(record("2026-11-21", at(2026, Calendar.NOVEMBER, 21, 8, 0), at(2026, Calendar.NOVEMBER, 21, 16, 0)))
        assertEquals(0L, earned(attendance))
    }

    @Test
    fun earnedNeverExceedsWeeklySalary() {
        // 7 días con registro en el periodo (incluido el domingo de
        // descanso) sumarían $2,916.69, pero lo devengado nunca pasa
        // del sueldo semanal: $2,500.00.
        val days = listOf(28 to Calendar.NOVEMBER, 29 to Calendar.NOVEMBER, 30 to Calendar.NOVEMBER, 1 to Calendar.DECEMBER, 2 to Calendar.DECEMBER, 3 to Calendar.DECEMBER)
        val attendance = days.map { (day, month) ->
            record("2026-${if (month == Calendar.NOVEMBER) "11" else "12"}-${"%02d".format(day)}", at(2026, month, day, 8, 0), at(2026, month, day, 16, 0))
        } + record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 8, 0), at(2026, Calendar.DECEMBER, 4, 10, 0))
        assertEquals(250000L, earned(attendance))
    }

    @Test
    fun closeOnlyRecordEarnsNothing() {
        // Registro solo con cierre y sin entrada: no se sabe cuánto se
        // trabajó, no genera nada.
        val attendance = listOf(record("2026-11-30", 0L, at(2026, Calendar.NOVEMBER, 30, 16, 0)))
        assertEquals(0L, earned(attendance))
    }
}
