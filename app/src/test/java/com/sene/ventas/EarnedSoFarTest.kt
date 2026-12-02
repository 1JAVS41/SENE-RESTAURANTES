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
 *
 * Verificación 2026-12-01 (tarea 2, lado VENTAS): earnedSoFarCents y la
 * validación en addRequest se comprobaron a mano contra la regla, caso
 * por caso, con los números de Mónica ($2,500.00/semana, 6 días, 8 h/día).
 * El caso real del préstamo del 01/12 a las 18:53 (entrada 18:41, solo
 * 12 minutos trabajados en el periodo) da devengado $10.42 (1042
 * centavos) y disponible $5.21 (521 centavos): el préstamo de $500.00
 * no cabe ahí. Las pruebas nuevas de abajo fijan esos números.
 * Pruebas SIN correr aquí (sin SDK/Java en el entorno): se corren con
 * el flujo manual antes de la APK final.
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

    @Test
    fun monicaTwelveMinutesOnDec1() {
        // Caso (a), real del 01/12: Mónica entró a las 18:41 y a las
        // 18:53 llevaba 12 minutos, turno abierto, sin más registros
        // en el periodo (que empieza el sábado 28/11). 12 minutos =
        // 250000 x 720000 ms / 172800000 ms = $10.42 (1042 centavos,
        // redondeo al centavo más cercano); disponible = 1042 / 2 =
        // $5.21 (521 centavos). El préstamo de $500.00 ($50,000) que
        // pidió esa noche no cabe en $5.21: addRequest lo rechaza.
        val now = at(2026, Calendar.DECEMBER, 1, 18, 53)
        val attendance = listOf(record("2026-12-01", at(2026, Calendar.DECEMBER, 1, 18, 41), 0L))
        assertEquals(1042L, earned(attendance, now))
        assertEquals(521L, EmployeePayroll.availableCents(1042L, 0L))
        assertEquals(21L, EmployeePayroll.availableCents(1042L, 500L))
        assertEquals(0L, EmployeePayroll.availableCents(1042L, 521L))
    }

    @Test
    fun twoFullDaysEarnTwoDailyWages() {
        // Sábado 28/11 y lunes 30/11 completos: 2 x $416.67 = $833.34
        // (83334 centavos). El redondeo es por día: SeneAdmin redondea
        // una sola vez sobre el total y da $833.33, un centavo menos;
        // aquí se fija el valor de VENTAS, que coincide con el
        // descuento por falta de 2 días (2 x 41667).
        val attendance = listOf(
            record("2026-11-28", at(2026, Calendar.NOVEMBER, 28, 8, 0), at(2026, Calendar.NOVEMBER, 28, 16, 0)),
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 16, 0))
        )
        assertEquals(83334L, earned(attendance))
        assertEquals(41667L, EmployeePayroll.availableCents(83334L, 0L))
    }

    @Test
    fun sixFullDaysCappedAtWeeklySalary() {
        // 6 días completos sumarían 6 x 41667 = 250002 centavos, pero
        // lo devengado nunca pasa del sueldo semanal: $2,500.00.
        // El "hoy" de la prueba es viernes 04/12 a las 10:00, así que
        // el turno de ese día solo contaría 2 horas por el recorte de
        // cierre futuro; se evalúa a las 18:00, ya con el último turno
        // cerrado, para que los 6 días sean completos.
        val attendance = listOf(
            record("2026-11-28", at(2026, Calendar.NOVEMBER, 28, 8, 0), at(2026, Calendar.NOVEMBER, 28, 16, 0)),
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 16, 0)),
            record("2026-12-01", at(2026, Calendar.DECEMBER, 1, 8, 0), at(2026, Calendar.DECEMBER, 1, 16, 0)),
            record("2026-12-02", at(2026, Calendar.DECEMBER, 2, 8, 0), at(2026, Calendar.DECEMBER, 2, 16, 0)),
            record("2026-12-03", at(2026, Calendar.DECEMBER, 3, 8, 0), at(2026, Calendar.DECEMBER, 3, 16, 0)),
            record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 8, 0), at(2026, Calendar.DECEMBER, 4, 16, 0))
        )
        assertEquals(250000L, earned(attendance, at(2026, Calendar.DECEMBER, 4, 18, 0)))
    }

    @Test
    fun futureCloseClampedToNow() {
        // Cierre con hora futura (reloj mal puesto): lunes 30/11, entró
        // a las 8:00, el cierre dice 16:00 pero son las 10:00. Solo
        // cuentan las 2 horas hasta ahora: $104.17, no el día completo.
        val now = at(2026, Calendar.NOVEMBER, 30, 10, 0)
        val attendance = listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 16, 0)))
        assertEquals(10417L, earned(attendance, now))
    }

    @Test
    fun closedPlusOpenShiftSameDay() {
        // Mismo lunes: un turno cerrado de 4 h (8:00-12:00) y otro
        // abierto desde las 13:00, son las 15:00. Total 6 h = $312.50,
        // igual que un día corto cerrado de 6 h.
        val now = at(2026, Calendar.NOVEMBER, 30, 15, 0)
        val attendance = listOf(
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 8, 0), at(2026, Calendar.NOVEMBER, 30, 12, 0)),
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 13, 0), 0L)
        )
        assertEquals(31250L, earned(attendance, now))
    }

    private val workDaysMonToSat = setOf(
        Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
        Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY
    )

    private fun absences(createdAt: Long, today: Long, attended: Set<String>): Int =
        EmployeePayroll.countAbsences(periodStart, createdAt, today, workDaysMonToSat, attended)

    @Test
    fun creationDayCountsAsAbsenceWhenNoRecord() {
        // Perfil creado el sábado 28/11 a las 10:00, sin registro ese
        // día; hoy es lunes 30/11. El sábado de la creación SÍ es
        // falta si no tiene registro (decisión del dueño 2026-12-02,
        // igual que SeneAdmin; antes no contaba) y el domingo es
        // descanso: 1 falta.
        assertEquals(1, absences(at(2026, Calendar.NOVEMBER, 28, 10, 0), at(2026, Calendar.NOVEMBER, 30, 10, 0), emptySet()))
    }

    @Test
    fun missingWorkdaysCountAsAbsences() {
        // Perfil creado el viernes 27/11; hoy es martes 01/12, sin
        // ningún registro. Faltan el sábado 28/11 y el lunes 30/11
        // (el domingo es descanso): 2 faltas. Si el lunes sí tiene
        // registro de entrada, solo falta el sábado: 1 falta.
        val created = at(2026, Calendar.NOVEMBER, 27, 10, 0)
        val today = at(2026, Calendar.DECEMBER, 1, 10, 0)
        assertEquals(2, absences(created, today, emptySet()))
        assertEquals(1, absences(created, today, setOf("2026-11-30")))
        assertEquals(0, absences(created, today, setOf("2026-11-28", "2026-11-30")))
    }

    @Test
    fun noCreatedDateCountsNoAbsences() {
        // Sin fecha de creación conocida no se cuenta ninguna falta:
        // esos días son "sin registro", no faltas.
        assertEquals(0, absences(0L, at(2026, Calendar.DECEMBER, 1, 10, 0), emptySet()))
    }
}
