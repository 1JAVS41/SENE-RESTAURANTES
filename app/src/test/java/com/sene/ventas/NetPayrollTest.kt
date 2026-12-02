package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/**
 * Neto al pagar alineado con SeneAdmin (dueño 2026-12-01): devengado
 * por minutos realmente trabajados menos descuentos, en orden faltas
 * → cierre anticipado → préstamo → consumo, con el total de
 * descuentos topado al 50% del devengado. Lo que no cupo de préstamo
 * o consumo NO se descuenta y NO pasa a la siguiente semana (dueño
 * 2026-12-01): al pagar el sábado el ciclo queda cerrado y el
 * siguiente empieza en cero. El arrastre (carry-over F-14) se quitó
 * 2026-12-01. El cierre anticipado se calcula POR DÍA: se suman
 * todos los turnos del día y solo los días con todos los turnos
 * cerrados descuentan; lo que falta de menos de 1 minuto se ignora.
 *
 * El devengado es [EmployeePayroll.earnedSoFarCents], la misma base
 * que SeneAdmin: un día sin registro vale $0, un día corto vale
 * menos, el turno abierto vale los minutos que lleva hasta ahora,
 * y cada día vale como mucho un día de sueldo. La base vieja por
 * días transcurridos (que contaba cada día laboral como día
 * completo aunque no hubiera registro, sumaba horas extra y el
 * turno abierto valía $0) se quitó 2026-12-01.
 *
 * Números derivados del cálculo real del código, no inventados:
 * sueldo semanal $2,500.00 (250000 centavos), 6 días laborables
 * (lunes a sábado), 8 horas por día, día de pago sábado. Semana de
 * ejemplo: sábado 28/11/2026 a sábado 05/12/2026. Un día completo
 * vale 250000/6 = $416.67 (41667 centavos). Perfil creado el
 * martes 01/12/2026 (la hora exacta no cambia los casos: las
 * faltas se cuentan desde lo más tarde entre la creación y el
 * primer inicio de turno, decisión del dueño 2026-12-02).
 *
 * Pruebas SIN correr aquí (sin SDK/Java en el entorno): se corren con
 * el flujo manual antes de la APK final.
 */
class NetPayrollTest {
    private val weeklySalaryCents = 250000L
    private val workDays = 6
    private val dailyHours = 8
    private val employeeId = "emp1"
    private val payDay = Calendar.SATURDAY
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
    private val weekEnd = at(2026, Calendar.DECEMBER, 5, 0, 0)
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
        now: Long = fridayNoon,
        timeOffDates: Set<String> = emptySet()
    ): EmployeePayroll.NetBreakdown =
        EmployeePayroll.payrollNetCents(
            weeklySalaryCents, workDays, dailyHours, workDaysMonToSat,
            employeeId, createdAt, attendance, entries, weekStart, weekEnd, now, timeOffDates
        )

    private fun earned(attendance: List<EmployeePayroll.Attendance>, now: Long): Long =
        EmployeePayroll.earnedSoFarCents(
            weeklySalaryCents, workDays, dailyHours, employeeId,
            attendance, weekStart, now
        )

    @Test
    fun casoA_soloLunesCompleto_neto20834() {
        // CASO A (Mónica, fixture compartido con SeneAdmin): perfil
        // creado el martes 01/12, solo el lunes 30/11 completo
        // (9:00-17:00), nómina el viernes 04/12 al mediodía, sin
        // préstamos ni consumos.
        // Devengado: solo el lunes trabajado = $416.67 (los días sin
        // registro valen $0, no se cuentan como días completos).
        // Faltas (desde lo más tarde entre la creación, mar 01/12, y
        // el primer turno, lun 30/11, hasta ayer): mar 01, mié 02 y
        // jue 03 = 3 x $416.67 = $1,250.01. Tope: 50% de $416.67 =
        // $208.33. Neto: $416.67 - $208.33 = $208.34. SeneAdmin da lo
        // mismo (mismo devengado, mismo tope, mismas 3 faltas).
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val attendance = listOf(fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30))
        val result = net(attendance, createdAt = created)
        assertEquals(41667L, result.grossCents)
        assertEquals(3, result.absenceCount)
        assertEquals(125001L, EmployeePayroll.absenceDeductionCents(weeklySalaryCents, workDays, 3))
        assertEquals(20833L, result.absenceCents)
        assertEquals(0L, result.earlyExitCents)
        assertEquals(20834L, result.netCents)
    }

    @Test
    fun devengadoDelNetoEsEarnedSoFar() {
        // El devengado del neto es exactamente earnedSoFarCents con
        // inicio de semana: es la base que se cambió en esta ronda.
        // Caso A: solo el lunes completo = $416.67. Caso B: lunes
        // completo + 40 minutos del martes con turno abierto =
        // $416.67 + $34.72 = $451.39.
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val attendanceA = listOf(fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30))
        assertEquals(41667L, earned(attendanceA, fridayNoon))
        assertEquals(41667L, net(attendanceA, createdAt = created).grossCents)
        val nowB = at(2026, Calendar.DECEMBER, 1, 19, 21)
        val attendanceB = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            record("2026-12-01", at(2026, Calendar.DECEMBER, 1, 18, 41), 0L)
        )
        assertEquals(45139L, earned(attendanceB, nowB))
        assertEquals(45139L, net(attendanceB, createdAt = created, now = nowB).grossCents)
    }

    @Test
    fun turnoPartido4y4NoDescuentaCierreAnticipado() {
        // Mismo caso A, pero el lunes en dos turnos de 4 h (9:00-13:00
        // y 14:00-18:00): el día suma 8 h, así que el descuento por
        // cierre anticipado es $0. Antes VENTAS descontaba 8 h por
        // turno partido (240 + 240 minutos).
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val attendance = listOf(
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 9, 0), at(2026, Calendar.NOVEMBER, 30, 13, 0)),
            record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 14, 0), at(2026, Calendar.NOVEMBER, 30, 18, 0))
        )
        val result = net(attendance, createdAt = created)
        assertEquals(41667L, result.grossCents)
        assertEquals(0L, result.earlyExitMinutes)
        assertEquals(0L, result.earlyExitCents)
        assertEquals(20834L, result.netCents)
    }

    @Test
    fun diaCorto4hDescuentoPorDia() {
        // Lunes a miércoles completos, jueves 03/12 solo 4 h
        // (9:00-13:00) y cerrado. El jueves vale 4 h = $208.33 y
        // faltan 240 minutos = $208.33 de cierre anticipado
        // (redondeo por día). Sin faltas. Devengado 3 x $416.67 +
        // $208.33 = $1,458.34. Neto $1,458.34 - $208.33 = $1,250.01.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1),
            fullDay("2026-12-02", 2026, Calendar.DECEMBER, 2),
            record("2026-12-03", at(2026, Calendar.DECEMBER, 3, 9, 0), at(2026, Calendar.DECEMBER, 3, 13, 0))
        )
        val result = net(attendance, createdAt = created)
        assertEquals(145834L, result.grossCents)
        assertEquals(0, result.absenceCount)
        assertEquals(240L, result.earlyExitMinutes)
        assertEquals(20833L, result.earlyExitCents)
        assertEquals(125001L, result.netCents)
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
            "2026-11-28", "2026-12-05", at(2026, Calendar.NOVEMBER, 30, 12, 0)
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
            "2026-11-28", "2026-12-05", fridayNoon
        )
        assertEquals(emptyList<EmployeePayroll.EarlyExitDay>(), days)
    }

    @Test
    fun casoB_prestamo500ConTurnoAbierto_neto22570SinArrastre() {
        // CASO B (Mónica, fixture compartido con SeneAdmin, captura
        // del dueño): perfil creado el martes 01/12; lunes 30/11
        // completo (9:00-17:00) y martes 01/12 turno abierto desde
        // las 18:41, sigue abierto a las 19:21 = 40 minutos.
        // Préstamo de $500.00 pendiente pedido a las 18:53. Sin
        // consumos, sin faltas, sin cierres anticipados (turno
        // abierto = $0 de cierre anticipado).
        // Devengado: lunes $416.67 + martes 40 min (40 x 41667/480
        // = $34.72 por redondeo por día) = $451.39. Tope 50%:
        // $225.69. Préstamo aplicado $225.69, resto $274.31. Neto
        // $451.39 - $225.69 = $225.70. Este $225.70 es el número
        // final que reemplaza al $2,000.00 que el dueño ya vio en
        // VENTAS ($2,500.00 - $500.00, sin tope y con el sueldo
        // completo). El resto de $274.31 ya NO pasa a la siguiente
        // semana: queda fuera de la nómina, sin deuda pendiente.
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 1, 19, 21)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            record("2026-12-01", at(2026, Calendar.DECEMBER, 1, 18, 41), 0L)
        )
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(45139L, result.grossCents)
        assertEquals(0, result.absenceCount)
        assertEquals(0L, result.earlyExitCents)
        assertEquals(50000L, result.loanRawCents)
        assertEquals(22569L, result.loanCents)
        assertEquals(22570L, result.netCents)
        // El resto que no cupo ($274.31) no se descuenta ni pasa a
        // la siguiente semana: queda fuera de la nómina.
        assertEquals(27431L, result.loanRawCents - result.loanCents)
        assertEquals(0L, result.consumptionRawCents)
    }

    @Test
    fun prestamo500ConDosDiasSeRecortaAlTope() {
        // Lunes y martes completos, préstamo de $500.00, nómina el
        // miércoles 02/12 al mediodía. Devengado: 2 días trabajados
        // = $833.34 (los días sin registro valen $0, ya no se
        // cuentan los días transcurridos). Tope $416.67: del
        // préstamo solo caben $416.67. Neto $833.34 - $416.67 =
        // $416.67, y los $83.33 restantes no se descuentan ni pasan
        // a la siguiente semana.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 2, 12, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1)
        )
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 12, 0)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(83334L, result.grossCents)
        assertEquals(41667L, result.loanCents)
        assertEquals(41667L, result.netCents)
        assertEquals(8333L, result.loanRawCents - result.loanCents)
    }

    @Test
    fun prestamoMayorQueElTopeSeRecortaSinArrastre() {
        // Igual que el caso anterior, pero el préstamo es de
        // $1,000.00 y el tope es $416.67: se descuentan $416.67, el
        // neto queda en $416.67 y los $583.33 restantes no se
        // descuentan ni pasan a la siguiente semana.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 2, 12, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1)
        )
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 100000L, at(2026, Calendar.DECEMBER, 1, 12, 0)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(83334L, result.grossCents)
        assertEquals(100000L, result.loanRawCents)
        assertEquals(41667L, result.loanCents)
        assertEquals(41667L, result.netCents)
        assertEquals(58333L, result.loanRawCents - result.loanCents)
    }

    @Test
    fun ordenDeDescuentosFaltasCierrePrestamoConsumo() {
        // Lunes y martes completos, miércoles 02/12 corto (4 h),
        // préstamo de $500.00 y consumo de $300.00, nómina el jueves
        // 03/12 al mediodía. Devengado: 2 días completos + 4 h =
        // $1,041.67. Tope $520.83. Orden: cierre $208.33, préstamo
        // solo $312.50 (lo que queda del tope), consumo $0. Neto
        // $520.84. El préstamo deja $187.50 sin descontar y el
        // consumo $300.00: nada de eso pasa a la siguiente semana.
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
        assertEquals(104167L, result.grossCents)
        assertEquals(20833L, result.earlyExitCents)
        assertEquals(31250L, result.loanCents)
        assertEquals(0L, result.consumptionCents)
        assertEquals(52084L, result.netCents)
        assertEquals(18750L, result.loanRawCents - result.loanCents)
        assertEquals(30000L, result.consumptionRawCents - result.consumptionCents)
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
    fun horasExtraNoSumanMasQueUnDia() {
        // Caso A, pero el lunes trabajó 10 h (9:00-19:00): las 2 h
        // de más no se pagan aparte; el día vale como mucho un día
        // de sueldo, $416.67. Las faltas (mar, mié, jue = 3) se
        // topan en el 50%: neto $208.34, igual que el caso A. Con la
        // base vieja por días transcurridos el devengado era
        // $2,187.50 y el neto $1,093.75.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(record("2026-11-30", at(2026, Calendar.NOVEMBER, 30, 9, 0), at(2026, Calendar.NOVEMBER, 30, 19, 0)))
        val result = net(attendance, createdAt = created)
        assertEquals(41667L, result.grossCents)
        assertEquals(3, result.absenceCount)
        assertEquals(20834L, result.netCents)
    }

    @Test
    fun parcialDelDiaEnCursoCuentaMinutosHastaAhora() {
        // Caso A, y el viernes 04/12 ya cerró un turno de 2 h
        // (8:00-10:00) y abrió otro a las 11:00; son las 12:00. El
        // viernes vale sus 3 h trabajadas hasta ahora = $156.25
        // (redondeo por día sobre las 3 h juntas). Devengado
        // $416.67 + $156.25 = $572.92. Faltas mar, mié, jue = 3,
        // topadas en el 50% ($286.46). Neto $286.46. El turno
        // abierto del viernes no genera cierre anticipado.
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 8, 0), at(2026, Calendar.DECEMBER, 4, 10, 0)),
            record("2026-12-04", at(2026, Calendar.DECEMBER, 4, 11, 0), 0L)
        )
        val result = net(attendance, createdAt = created)
        assertEquals(57292L, result.grossCents)
        assertEquals(3, result.absenceCount)
        assertEquals(0L, result.earlyExitMinutes)
        assertEquals(28646L, result.netCents)
    }

    @Test
    fun semanaDePagoTerminaElSabado() {
        // La semana que se paga termina el próximo sábado: el jueves
        // 03/12 y el viernes 04/12 cierran el 05/12; el domingo
        // 06/12 ya cierra el sábado 12/12.
        assertEquals("2026-12-05", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 3, 12, 0), payDay))
        assertEquals("2026-12-05", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 4, 12, 0), payDay))
        assertEquals("2026-12-05", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 5, 12, 0), payDay))
        assertEquals("2026-12-12", EmployeePayroll.payrollWeekEndKey(at(2026, Calendar.DECEMBER, 6, 12, 0), payDay))
    }

    @Test
    fun semanaCompleta_prestamo500CabeEntero_neto200000() {
        // Mónica, semana 28/11–05/12 completa (lunes a sábado,
        // 9:00-17:00 cada día), perfil creado el martes 01/12,
        // préstamo de $500.00 pedido el 01/12 a las 18:53, nómina
        // el sábado 05/12 a las 18:00, después del cierre.
        // Devengado: 6 días x $416.67 = $2,500.02, topado en el
        // sueldo semanal = $2,500.00. Tope 50% = $1,250.00: el
        // préstamo de $500.00 cabe entero. Sin faltas (todos los
        // días con registro). Neto $2,500.00 - $500.00 = $2,000.00.
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 5, 18, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1),
            fullDay("2026-12-02", 2026, Calendar.DECEMBER, 2),
            fullDay("2026-12-03", 2026, Calendar.DECEMBER, 3),
            fullDay("2026-12-04", 2026, Calendar.DECEMBER, 4),
            fullDay("2026-12-05", 2026, Calendar.DECEMBER, 5)
        )
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(250000L, result.grossCents)
        assertEquals(0, result.absenceCount)
        assertEquals(50000L, result.loanCents)
        assertEquals(200000L, result.netCents)
        assertEquals(0L, result.loanRawCents - result.loanCents)
    }

    @Test
    fun soloLunesSabado_prestamo500NoCabe_neto20834SinArrastre() {
        // Mismo fixture, pero solo el lunes 30/11 completo; nómina
        // el sábado 05/12 a las 18:00, después del cierre.
        // Devengado $416.67. Faltas según la regla nueva (desde lo
        // más tarde entre la creación, mar 01/12, y el primer turno,
        // lun 30/11, hasta ayer): mar 01, mié 02, jue 03 y vie 04 =
        // 4 faltas x $416.67 = $1,666.68. Antes eran 3 (se empezaba
        // al día siguiente de la creación); SeneAdmin ya contaba
        // desde el día de creación, y ahora las dos dicen 4.
        // El sábado 05/12 es hoy y no se cuenta como falta (igual
        // que antes, regla sin tocar); si se evaluara el domingo
        // 06/12, el sábado sí contaría y serían 5 faltas, pero el
        // neto no cambia: el tope ya limita.
        // Tope 50% de $416.67 = $208.33: las faltas se comen todo
        // el tope y el préstamo se descuenta $0. Neto $416.67 -
        // $208.33 = $208.34. Los $500.00 del préstamo NO pasan a la
        // siguiente semana: quedan fuera de la nómina, sin deuda
        // pendiente, y el ciclo siguiente empieza en cero.
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 5, 18, 0)
        val attendance = listOf(fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30))
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53)))
        val result = net(attendance, entries, createdAt = created, now = now)
        assertEquals(41667L, result.grossCents)
        assertEquals(4, result.absenceCount)
        assertEquals(20833L, result.absenceCents)
        assertEquals(50000L, result.loanRawCents)
        assertEquals(0L, result.loanCents)
        assertEquals(20834L, result.netCents)
        assertEquals(50000L, result.loanRawCents - result.loanCents)
    }

    @Test
    fun cicloSiguienteEmpiezaEnCero() {
        // Semana siguiente (06/12–12/12): el préstamo de $500.00 de
        // la semana anterior ya está liquidado (settled) y un resto
        // "carry-*" viejo, si existiera guardado de antes del
        // cambio, NO se cuenta en el neto: el ciclo empieza en cero.
        // Sin asistencia ni movimientos nuevos: devengado $0,
        // préstamo $0, neto $0. Las faltas de la semana nueva no se
        // descuentan de nada porque no hay devengado.
        val created = at(2026, Calendar.DECEMBER, 1, 10, 0)
        val now = at(2026, Calendar.DECEMBER, 12, 12, 0)
        val weekStartNext = at(2026, Calendar.DECEMBER, 6, 0, 0)
        val weekEndNext = at(2026, Calendar.DECEMBER, 12, 0, 0)
        val settledLoan = entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53)).copy(settled = true)
        val leftoverCarry = EmployeePayroll.Entry(
            "carry-emp1-2026-12-05-LOAN", "Mónica", EmployeePayroll.TYPE_LOAN, 50000L,
            "Resto pendiente", "Resto pendiente de préstamo de la semana del 2026-12-05",
            at(2026, Calendar.DECEMBER, 12, 0, 0), "2026-12-12", false, employeeId
        )
        val result = EmployeePayroll.payrollNetCents(
            weeklySalaryCents, workDays, dailyHours, workDaysMonToSat,
            employeeId, created, emptyList(), listOf(settledLoan, leftoverCarry),
            weekStartNext, weekEndNext, now
        )
        assertEquals(0L, result.grossCents)
        assertEquals(0L, result.loanRawCents)
        assertEquals(0L, result.loanCents)
        assertEquals(0L, result.consumptionRawCents)
        assertEquals(0L, result.netCents)
    }

    @Test
    fun diaDeVacacionesOPermisoNoEsFalta() {
        // Perfil creado el sábado 28/11; trabaja lun 30/11, mar 01/12 y
        // mié 02/12 completos; el jueves 03/12 no trabaja. Nómina el
        // viernes 04/12 al mediodía. Sin tiempo libre: 1 falta (jueves)
        // = $416.67 de descuento; neto $1,250.01 - $416.67 = $833.34.
        // Con el jueves aprobado (vacaciones o permiso): NO es falta
        // (decisión del dueño 2026-12-01) y no se descuenta nada por
        // ese día: el día simplemente no se paga (no devenga nada).
        val created = at(2026, Calendar.NOVEMBER, 28, 10, 0)
        val attendance = listOf(
            fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
            fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1),
            fullDay("2026-12-02", 2026, Calendar.DECEMBER, 2)
        )
        val sinTiempoLibre = net(attendance, createdAt = created)
        assertEquals(3 * 41667L, sinTiempoLibre.grossCents)
        assertEquals(1, sinTiempoLibre.absenceCount)
        assertEquals(41667L, sinTiempoLibre.absenceCents)
        assertEquals(83334L, sinTiempoLibre.netCents)
        val conPermiso = net(attendance, createdAt = created, timeOffDates = setOf("2026-12-03"))
        assertEquals(3 * 41667L, conPermiso.grossCents)
        assertEquals(0, conPermiso.absenceCount)
        assertEquals(0L, conPermiso.absenceCents)
        assertEquals(125001L, conPermiso.netCents)
    }
}
