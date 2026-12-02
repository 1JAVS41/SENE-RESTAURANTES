package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

/**
 * Un día sin registro no es falta cuando es anterior a la creación del
 * perfil del trabajador. El día de la creación tampoco es falta: el
 * trabajador se registró ese día, quizá después de su horario.
 *
 * Periodo de ejemplo: empieza el sábado 28/11/2026 (día de pago
 * sábado), hoy es viernes 04/12/2026; días laborales de lunes a
 * sábado, domingo descanso.
 */
class AttendanceCreationDateTest {
    private val workDays = setOf(
        Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
        Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int = 10, minute: Int = 0): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private val periodStart = at(2026, Calendar.NOVEMBER, 28, 0, 0)
    private val today = at(2026, Calendar.DECEMBER, 4, 10, 0)

    @Test
    fun creationDayIsNotAbsence() {
        // Creado miércoles 02/12 a las 15:00, sin registros: solo cuenta
        // el jueves 03/12. El miércoles (día de creación) no es falta.
        val created = at(2026, Calendar.DECEMBER, 2, 15, 0)
        assertEquals(1, EmployeePayroll.countAbsences(periodStart, created, today, workDays, emptySet()))
    }

    @Test
    fun daysBeforeCreationAreNotAbsences() {
        // Creado lunes 30/11: el sábado 28/11 (inicio del periodo) y el
        // domingo 29/11 no cuentan. Solo mar, mié y jue sin registro.
        val created = at(2026, Calendar.NOVEMBER, 30, 9, 0)
        assertEquals(3, EmployeePayroll.countAbsences(periodStart, created, today, workDays, emptySet()))
    }

    @Test
    fun creationBeforePeriodCountsWholePeriodExceptRestDay() {
        // Creado viernes 20/11 (antes del periodo): cuentan sáb 28, lun
        // 30, mar 01, mié 02 y jue 03. El domingo 29 es descanso, no falta.
        val created = at(2026, Calendar.NOVEMBER, 20, 9, 0)
        assertEquals(5, EmployeePayroll.countAbsences(periodStart, created, today, workDays, emptySet()))
    }

    @Test
    fun attendedDayIsNotAbsence() {
        val created = at(2026, Calendar.DECEMBER, 2, 15, 0)
        assertEquals(
            0,
            EmployeePayroll.countAbsences(periodStart, created, today, workDays, setOf("2026-12-03"))
        )
    }

    @Test
    fun todayIsNotAbsenceBecauseDayHasNotEnded() {
        // Creado lun 30/11, con entrada mar 01 y mié 02: solo el jue 03
        // es falta. Hoy (vie 04) no se cuenta: el día no ha terminado.
        val created = at(2026, Calendar.NOVEMBER, 30, 9, 0)
        assertEquals(
            1,
            EmployeePayroll.countAbsences(
                periodStart, created, today, workDays, setOf("2026-12-01", "2026-12-02")
            )
        )
    }

    @Test
    fun unknownCreationCountsNoAbsence() {
        // Sin fecha de creación conocida no se inventa ninguna: esos
        // días son "sin registro", no faltas.
        assertEquals(0, EmployeePayroll.countAbsences(periodStart, 0L, today, workDays, emptySet()))
    }

    @Test
    fun resolveCreatedAtPrefersProfileDate() {
        val profile = at(2026, Calendar.DECEMBER, 2, 15, 0)
        val config = at(2026, Calendar.NOVEMBER, 20, 9, 0)
        val evidence = at(2026, Calendar.NOVEMBER, 21, 8, 0)
        assertEquals(profile, EmployeePayroll.resolveCreatedAt(config, profile, evidence))
    }

    @Test
    fun resolveCreatedAtUsesOldestEvidenceWithoutProfileDate() {
        // Perfil viejo sin fecha guardada: gana la evidencia más antigua
        // (primer registro) frente a la fecha de la configuración.
        val config = at(2026, Calendar.NOVEMBER, 25, 9, 0)
        val evidence = at(2026, Calendar.NOVEMBER, 21, 8, 0)
        assertEquals(evidence, EmployeePayroll.resolveCreatedAt(config, 0L, evidence))
    }

    @Test
    fun resolveCreatedAtWithoutAnyDateIsNull() {
        assertNull(EmployeePayroll.resolveCreatedAt(0L, 0L, null))
        assertNull(EmployeePayroll.resolveCreatedAt(0L, 0L, 0L))
    }
}
