package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/**
 * Neto al pagar alineado con SeneAdmin (dueño 2026-12-01): devengado
 * de la semana menos descuentos, en orden faltas → cierre anticipado
 * → préstamo → consumo, con el total de descuentos topado al 50% del
 * devengado; el resto de préstamo o consumo que no cupo pasa a la
 * siguiente semana. El cierre anticipado se calcula POR DÍA: se suman
 * todos los turnos del día y solo los días con todos los turnos
 * cerrados descuentan; lo que falta de menos de 1 minuto se ignora.
 *
 * Números derivados del cálculo real del código, no inventados:
 * sueldo semanal $2,500.00 (250000 centavos), 6 días laborables
 * (lunes a sábado), 8 horas por día, día de pago viernes. Semana de
 * ejemplo: sábado 28/11/2026 a viernes 04/12/2026. Un día completo
 * vale 250000/6 = $416.67 (41667 centavos).
 *
 * Pruebas SIN correr aquí (sin SDK/Java en el entorno): se corren con
 * el flujo manual antes de la APK final.
 */
class NetPayrollTest {
    private val weeklySalaryCents = 250000L
    private val workDays = 6
    private val dailyHours = 8
    private val employeeId = "emp1"
    private val payDay = Calendar.FRIDAY
    private val workDaysMonToSat = setOf(
        Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
        Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int = 10, minute: Int = 0, second: Int = 0): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private val weekStart = at(2026, Calendar.NOVEMBER, 28, 0, 0)
    private val weekEnd = at(2026, Calendar.DECEMBER, 4, 0, 0)
    private val fridayNoon = at(2026, Calendar.DECEMBER, 4, 12, 0)

    private fun record(date: String, start: Long, end: Long, id: String = employeeId) =
        EmployeePayroll.Attendance(id, date, start, end)

    private fun fullDay(date: String, year: Int, month: Int, day: Int) =
        record(date, at(year, month, day, 9, 0), at(year, month, day, 17, 0))

    private fun entry(type: String, amountCents: Long, timestamp: Long, id: String = "e-" + timestamp) =
        EmployeePayroll.Entry(id, "Mónica", type, amountCents, "", "", timestamp, "", false, employeeId)

    private fun net(
        attendance: List<EmployeePayroll.Attendance>,
        entries: List<EmployeePayroll.Entry> = emptyList(),
        createdAt: Long,
        now: Long = fridayNoon
    ): EmployeePayroll.NetBreakdown =
        EmployeePayroll.payrollNetCents(
            weeklySalaryCents, workDays, dailyHours, workDaysMonToSat,
            employeeId, createdAt, attendance, entries, weekStart, weekEnd, now
        )

    @Test
    fun casoA_soloLunesCompleto_neto104167() {
        // CASO A (Mónica): perfil creado el sábado 28/11, solo el lunes
        // 30/11 completo (9:00-17:00), nómina el viernes 04/12 al
        // mediodía, sin préstamos ni consumos.
        // Devengado: 5 días laborales transcurridos (sáb 28, lun 30,
        // mar 1, mié 2, jue 3) x $416.67 = $2,083.33. Faltas (VENTAS,
        // desde el día después de la creación): mar, mié y jue = 3 x
        // $416.67 = $1,250.01. Tope: 50% de $2,083.33 = $1,041.66.
        // Neto: $2,083.33 - $1,041.66 = $1,041.67. SeneAdmin da lo
        // mismo: sus 4 faltas (incluye el sábado de creación,
        // $1,666.67) también se topan en $1,041.66.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30))
        val result = net(attendance, createdAt = created)
        assertEquals(208333L, result.grossCents)
        assertEquals(3, result.absenceCount)
        assertEquals(104166L, result.absenceCents)
        assertEquals(0L, result.earlyExitCents)
        assertEquals(104167L, result.netCents)
        assertEquals(0L, result.carryLoanCents)
        assertEquals(0L, result.carryConsumptionCents)
    }

    @Test
    fun turnoPartido4y4NoDescuentaCierreAnticipado() {
        // Mismo caso A, pero el lunes en dos turnos de 4 h (9:00-13:00
        // y 14:00-18:00): el día suma 8 h, así que el descuento por
        // cierre anticipado es $0. Antes VENTAS descontaba 8 h por
        // turno partido (240 + 240 minutos).
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 9, 0), at(2026, Calendar.NOVEMBER, 30, 13, 0)),
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 14, 0), at(2026, Calendar.NOVEMBER, 30, 18, 0))
        )
        val result = net(attendance, createdAt = created)
        assertEquals(0L, result.earlyExitMinutes)
        assertEquals(0L, result.earlyExitCents)
        assertEquals(104167L, result.netCents)
    }

    @Test
    fun diaCorto4hDescuentoPorDia() {
        // Lunes a miércoles completos, jueves 03/12 solo 4 h
        // (9:00-13:00) y cerrado. Faltan 240 minutos = $208.33
        // (redondeo por día). Sin faltas. Devengado $2,083.33, neto
        // $2,083.33 - $208.33 = $1,875.00.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1),
            fullDay("2026-12-02", 2026, Calendar.DECEMBER, 2),
            record("2026-12-03", at(2026, Calendar.DECEMBER, 3, 9, 0), at(2026, Calendar.DECEMBER, 3, 13, 0))
        )
        val result = net(attendance, createdAt = created)
        assertEquals(208333L, result.grossCents)
        assertEquals(0, result.absenceCount)
        assertEquals(240L, result.earlyExitMinutes)
        assertEquals(20833L, result.earlyExitCents)
        assertEquals(187500L, result.netCents)
    }

    @Test
    fun diaConTurnoAbiertoNoGeneraCierreAnticipado() {
        // Lunes 30/11, turno abierto desde las 9:00 y son las 12:00:
        // el día tiene un turno todavía abierto, así que NO genera
        // descuento por cierre anticipado (sus minutos ya cuentan
        // como parcial del día en lo devengado).
        val days = EmployeePayroll.earlyExitByDay(
            weeklySalaryCents, workDays, dailyHours, employeeId,
            listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 9, 0), 0L)),
            "2026-11-28", "2026-12-04", at(2026, Calendar.NOVEMBER, 30, 12, 0)
        )
        assertEquals(emptyList<EmployeePayroll.EarlyExitDay>(), days)
    }

    @Test
    fun faltanteDeMenosDeUnMinutoSeIgnora() {
        // Lunes 30/11, salió a las 16:59:30 (faltan 30 segundos para
        // las 8 h): se trunca, no se redondea hacia arriba. Antes
        // VENTAS redondeaba hacia arriba por turno y descontaba
        // 1 minuto.
        val days = EmployeePayroll.earlyExitByDay(
            weeklySalaryCents, workDays, dailyHours, employeeId,
            listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 9, 0, 0), at(2026, Calendar.NOVEMBER, 30, 16, 59, 30))),
            "2026-11-28", "2026-12-04", fridayNoon
        )
        assertEquals(emptyList<EmployeePayroll.EarlyExitDay>(), days)
    }

    @Test
    fun casoB_prestamo500SinDevengado_neto0YArrastra500() {
        // CASO B (Mónica): perfil creado el martes 01/12, turno
        // abierto desde las 18:41 (12 minutos a las 18:53), préstamo
        // de $500.00 pendiente pedido a las 18:53, sin faltas.
        // Devengado $0.00: ningún día laboral transcurrido desde la
        // creación y el turno sigue abierto sin turnos cerrados hoy.
        // Tope 50% de $0 = $0: del préstamo no cabe nada y los
        // $500.00 completos pasan a la siguiente semana. Neto $0.00.
        // Antes VENTAS mostraba $2,000.00 ($2,500.00 - $500.00).
        val created = at(2026, Calendar.DECEMBER, 1, 18, 0)
        val now = at(2026, Calendar.DECEMBER, 1, 19, 0)
        val attendance = listOf(record("2026-12-01", at(2026, Calendar.DECEMBER, 1, 18, 41), 0L))
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(0L, result.grossCents)
        assertEquals(0, result.absenceCount)
        assertEquals(0L, result.netCents)
        assertEquals(50000L, result.loanRawCents)
        assertEquals(0L, result.loanCents)
        assertEquals(50000L, result.carryLoanCents)
        assertEquals(0L, result.carryConsumptionCents)
    }

    @Test
    fun prestamoQueCabeEnParteSeDescuentaCompleto() {
        // Lunes y martes completos, préstamo de $500.00, nómina el
        // miércoles 02/12 al mediodía. Devengado: 3 días
        // transcurridos (sáb 28, lun 30, mar 1) = $1,250.00. Tope
        // $625.00: el préstamo de $500.00 cabe completo. Neto
        // $1,250.00 - $500.00 = $750.00, sin resto.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 2, 12, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1)
        )
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 12, 0)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(125000L, result.grossCents)
        assertEquals(50000L, result.loanCents)
        assertEquals(75000L, result.netCents)
        assertEquals(0L, result.carryLoanCents)
    }

    @Test
    fun prestamoMayorQueElTopeSeRecortaYArrastraElResto() {
        // Igual que el caso anterior, pero el préstamo es de
        // $1,000.00 y el tope es $625.00: se descuentan $625.00, el
        // neto queda en $625.00 y los $375.00 restantes pasan a la
        // siguiente semana.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 2, 12, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1)
        )
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 100000L, at(2026, Calendar.DECEMBER, 1, 12, 0)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(125000L, result.grossCents)
        assertEquals(100000L, result.loanRawCents)
        assertEquals(62500L, result.loanCents)
        assertEquals(62500L, result.netCents)
        assertEquals(37500L, result.carryLoanCents)
    }

    @Test
    fun ordenDeDescuentosFaltasCierrePrestamoConsumo() {
        // Lunes y martes completos, miércoles 03/12 corto (4 h),
        // préstamo de $500.00 y consumo de $300.00, nómina el jueves
        // 03/12 al mediodía. Devengado: 4 días = $1,666.67. Tope
        // $833.33. Orden: cierre $208.33, préstamo $500.00, consumo
        // solo $125.00 (lo que queda del tope). Neto $833.34 y el
        // consumo arrastra $175.00 a la siguiente semana.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 3, 12, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1),
            record("2026-12-02", at(2026, Calendar.DECEMBER, 2, 9, 0), at(2026, Calendar.DECEMBER, 2, 13, 0))
        )
        val entries = listOf(
            entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 2, 12, 0), id = "loan-1"),
            entry(EmployeePayroll.TYPE_CONSUMPTION, 30000L, at(2026, Calendar.DECEMBER, 2, 13, 0), id = "cons-1")
        )
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(166667L, result.grossCents)
        assertEquals(20833L, result.earlyExitCents)
        assertEquals(50000L, result.loanCents)
        assertEquals(12500L, result.consumptionCents)
        assertEquals(83334L, result.netCents)
        assertEquals(0L, result.carryLoanCents)
        assertEquals(17500L, result.carryConsumptionCents)
    }

    @Test
    fun redondeoPorDiaDosFaltasSon83334() {
        // Descuento por falta redondeado POR DÍA: 2 faltas x $416.67
        // = $833.34 (83334 centavos). SeneAdmin redondea una sola vez
        // sobre el total y da $833.33, un centavo menos.
        assertEquals(41667L, EmployeePayroll.dailyCents(weeklySalaryCents, workDays))
        assertEquals(83334L, EmployeePayroll.absenceDeductionCents(weeklySalaryCents, workDays, 2))
    }

    @Test
    fun horasExtraSumanAlDevengado() {
        // Caso A, pero el lunes trabajó 10 h (9:00-19:00): 2 h extra
        // se pagan al mismo valor por hora, $104.17. Devengado
        // $2,083.33 + $104.17 = $2,187.50. Tope $1,093.75, neto
        // $2,187.50 - $1,093.75 = $1,093.75.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 9, 0), at(2026, Calendar.NOVEMBER, 30, 19, 0)))
        val result = net(attendance, createdAt = created)
        assertEquals(218750L, result.grossCents)
        assertEquals(109375L, result.netCents)
    }

    @Test
    fun parcialDelDiaEnCursoConTurnoAbierto() {
        // Caso A, y el viernes 04/12 ya cerró un turno de 2 h
        // (8:00-10:00) y abrió otro a las 11:00; son las 12:00. El
        // día sigue abierto, así que el devengado llega hasta el
        // jueves, más el parcial de hoy: 2 h = $104.17. Devengado
        // $2,187.50, neto $1,093.75 (igual que con horas extra).
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 8, 0), at(2026, Calendar.DECEMBER, 4, 10, 0)),
            record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 11, 0), 0L)
        )
        val result = net(attendance, createdAt = created)
        assertEquals(218750L, result.grossCents)
        assertEquals(0L, result.earlyExitMinutes)
        assertEquals(109375L, result.netCents)
    }

    @Test
    fun semanaDePagoTerminaElViernes() {
        // La semana que se paga termina el próximo viernes: el jueves
        // 03/12 y el viernes 04/12 cierran el 04/12; el sábado 05/12
        // ya cierra el viernes 11/12.
        assertEquals("2026-12-04", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 3, 12, 0), payDay))
        assertEquals("2026-12-04", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 4, 12, 0), payDay))
        assertEquals("2026-12-11", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 5, 12, 0), payDay))
    }
}
