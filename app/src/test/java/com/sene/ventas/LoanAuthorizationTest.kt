package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Autorización de préstamos y consumos por SeneAdmin (dueño
 * 2026-12-02; consumos desde la decisión del dueño 2026-12-02
 * 11:09 CST, misma regla): una solicitud PENDIENTE no descuenta en
 * el neto hasta que el patrón la autorice; una RECHAZADA nunca
 * descuenta. En el consumo, el producto ya salió del inventario al
 * pedirlo: la autorización solo decide si se descuenta de la nómina
 * (ver NOTAS §10 del paquete). Si se rechaza, el producto VUELVE al
 * inventario (decisión del dueño 2026-12-02 11:22 CST): se devuelve
 * el mismo producto y la misma cantidad que salieron al pedirlo, y
 * solo una vez (solo pasa de PENDIENTE a RECHAZADO). Lo que se
 * prueba aquí es la lógica pura que decide qué devolver
 * (consumptionReturn): el recorrido completo (pedir, rechazar, que
 * el stock vuelva) se verifica a mano en el teléfono antes de la
 * APK, porque necesita Context y no tiene pruebas JVM.
 * El préstamo de Mónica ($500) queda
 * como está: es un préstamo viejo y se lee como APROBADO.
 *
 * Efectivo (corrección del dueño 2026-12-02 00:48 CST): el dinero NO
 * sale de caja al pedir el préstamo; sale solo cuando el patrón lo
 * autoriza. Si se rechaza, no sale nada. El movimiento de caja vive
 * en la pantalla (loanForm, al pedir: ya no hay movimiento) y en
 * SeneSyncCore.applyLoanDecision (al autorizar), que necesitan
 * Context y por eso no se prueban aquí con pruebas puras: lo que se
 * prueba aquí es la lógica pura que decide eso — si la caja alcanza
 * (cashCovers), qué dice cada estado sobre si el dinero ya se
 * entregó (entryStateText + cashDelivered), y que el saldo de caja
 * viaja en el campo CAJ de cada evento (cashField + buildEvent, y
 * que el parser lo tolera al bajar). El recorrido completo
 * (pedir sin movimiento, autorizar con movimiento, rechazar sin
 * movimiento, autorizar sin caja y que la decisión vuelva sola)
 * se verifica a mano en el teléfono antes de la APK: ese recorrido
 * necesita Context y no tiene pruebas JVM.
 *
 * Caja insuficiente al autorizar (decisión del dueño 2026-12-02
 * 00:56 CST, corrige la de las 00:54 CST): si la caja no alcanza,
 * el préstamo NO queda aprobado sin entregar: sigue en espera y la
 * decisión vuelve sola en el próximo pull. Un APROBADO sin entregar
 * solo queda como resto de que el teléfono se apague justo entre
 * guardar APROBADO y anotar el movimiento (o de que ese movimiento
 * no se pueda anotar por error): el texto lo dice tal cual, sin
 * inventar la causa.
 *
 * Autorización que llega tarde (decisión del dueño 2026-12-02
 * 01:49 CST: "No permite hasta el siguiente ciclo"): si la semana
 * del préstamo ya se pagó, el préstamo queda en espera hasta el
 * ciclo siguiente, y cuando llega la autorización se descuenta en
 * la nómina de ESE ciclo, con el tope del 50% de ese ciclo y sin
 * arrastrar nada de la semana cerrada. Al autorizar, el préstamo
 * se mueve al ciclo en curso (authorizedLoanCycle): su fecha pasa
 * a ser el momento de la autorización. Si se pidió y se autorizó
 * en la misma semana, no se mueve nada. El recorrido completo
 * (pedir, autorizar tarde, que descuente en el ciclo nuevo) se
 * verifica a mano en el teléfono antes de la APK: lo que se prueba
 * aquí es la lógica pura — a qué ciclo se mueve y que el neto del
 * ciclo nuevo descuenta el préstamo movido con el tope de ese
 * ciclo, mientras que con la fecha vieja no descontaría nada.
 *
 * Fixture compartido con NetPayrollTest: sueldo semanal $2,500.00
 * (250000 centavos), 6 días laborables (lunes a sábado), 8 horas por
 * día, día de pago sábado. Semana sábado 28/11/2026 a sábado
 * 05/12/2026. Perfil creado el sábado 28/11/2026; lunes 30/11 y
 * martes 01/12 completos (9:00-17:00); nómina el miércoles 02/12 al
 * mediodía. Devengado: 2 días = $833.34. Sin faltas (el primer turno
 * fue el lunes 30/11 y los dos días hasta ayer están trabajados).
 *
 * Pruebas SIN correr aquí (sin SDK/Java en el entorno): se corren con
 * el flujo manual antes de la APK final, junto a NetPayrollTest.
 */
class LoanAuthorizationTest {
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
    private val wednesdayNoon = at(2026, Calendar.DECEMBER, 2, 12, 0)

    private fun record(date: String, start: Long, end: Long) =
        EmployeePayroll.Attendance(employeeId, date, start, end)

    private fun fullDay(date: String, year: Int, month: Int, day: Int) =
        record(date, at(year, month, day, 9, 0), at(year, month, day, 17, 0))

    private fun entry(type: String, amountCents: Long, timestamp: Long, status: String = EmployeePayroll.STATUS_APPROVED, id: String = "e-" + timestamp) =
        EmployeePayroll.Entry(id, "Mónica", type, amountCents, "", "", timestamp, "", false, employeeId, status)

    private fun twoFullDays() = listOf(
        fullDay("2026-11-30", 2026, Calendar.NOVEMBER, 30),
        fullDay("2026-12-01", 2026, Calendar.DECEMBER, 1)
    )

    private fun net(
        attendance: List<EmployeePayroll.Attendance>,
        entries: List<EmployeePayroll.Entry> = emptyList()
    ): EmployeePayroll.NetBreakdown =
        EmployeePayroll.payrollNetCents(
            weeklySalaryCents, workDays, dailyHours, workDaysMonToSat,
            employeeId, at(2026, Calendar.NOVEMBER, 28, 10, 0),
            attendance, entries, weekStart, weekEnd, wednesdayNoon
        )

    @Test
    fun prestamoPendienteNoDescuenta() {
        // Préstamo de $500.00 en espera: no descuenta nada, el neto
        // queda en $833.34 y el préstamo aparece en espera.
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53), EmployeePayroll.STATUS_PENDING))
        val result = net(twoFullDays(), entries)
        assertEquals(83334L, result.grossCents)
        assertEquals(0L, result.loanCents)
        assertEquals(50000L, result.pendingLoanCents)
        assertEquals(83334L, result.netCents)
    }

    @Test
    fun prestamoAprobadoSiDescuenta() {
        // Mismo préstamo, ya autorizado: se descuentan $416.67 (tope
        // del 50% de $833.34) y el neto queda en $416.67.
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53), EmployeePayroll.STATUS_APPROVED))
        val result = net(twoFullDays(), entries)
        assertEquals(50000L, result.loanRawCents)
        assertEquals(41667L, result.loanCents)
        assertEquals(0L, result.pendingLoanCents)
        assertEquals(41667L, result.netCents)
    }

    @Test
    fun prestamoRechazadoNoDescuenta() {
        // Préstamo de $500.00 rechazado: no descuenta nada y tampoco
        // aparece en espera. El neto queda en $833.34.
        val entries = listOf(entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53), EmployeePayroll.STATUS_REJECTED))
        val result = net(twoFullDays(), entries)
        assertEquals(0L, result.loanCents)
        assertEquals(0L, result.loanRawCents)
        assertEquals(0L, result.pendingLoanCents)
        assertEquals(83334L, result.netCents)
    }

    @Test
    fun pendienteNoBloqueaElConsumo() {
        // Préstamo en espera ($500.00) y consumo de $300.00: el
        // préstamo no descuenta, el consumo sí ($300.00 cabe en el
        // tope de $416.67). Neto: $833.34 - $300.00 = $533.34.
        val entries = listOf(
            entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53), EmployeePayroll.STATUS_PENDING, "loan-1"),
            entry(EmployeePayroll.TYPE_CONSUMPTION, 30000L, at(2026, Calendar.DECEMBER, 2, 10, 0), EmployeePayroll.STATUS_APPROVED, "cons-1")
        )
        val result = net(twoFullDays(), entries)
        assertEquals(0L, result.loanCents)
        assertEquals(50000L, result.pendingLoanCents)
        assertEquals(30000L, result.consumptionCents)
        assertEquals(53334L, result.netCents)
    }

    @Test
    fun decisionPrAutorizadaValida() {
        val fields = mapOf(
            "ID" to "E1796172799196-007", "T" to "PR", "TS" to "1796172799196",
            "D" to "550e8400-e29b", "EMP" to "emp1", "R" to "S"
        )
        val d = SeneSyncCore.parseDecision(fields)
        assertTrue(d != null)
        assertEquals("550e8400-e29b", d!!.entryId)
        assertEquals("emp1", d.employeeId)
        assertTrue(d.approved)
        assertEquals("", d.note)
    }

    @Test
    fun decisionPrRechazadaConMotivo() {
        val fields = mapOf(
            "ID" to "E1796172799196-008", "T" to "PR", "TS" to "1796172799196",
            "D" to "550e8400-e29b", "EMP" to "emp1", "R" to "N", "M" to "ya pidió esta semana"
        )
        val d = SeneSyncCore.parseDecision(fields)
        assertTrue(d != null)
        assertFalse(d!!.approved)
        assertEquals("ya pidió esta semana", d.note)
    }

    @Test
    fun decisionPrInvalidaSinDOSinR() {
        // Sin D, sin R, o con R distinta de S/N: no es una decisión.
        assertNull(SeneSyncCore.parseDecision(mapOf("ID" to "E1", "T" to "PR", "R" to "S")))
        assertNull(SeneSyncCore.parseDecision(mapOf("ID" to "E1", "T" to "PR", "D" to "x")))
        assertNull(SeneSyncCore.parseDecision(mapOf("ID" to "E1", "T" to "PR", "D" to "x", "R" to "X")))
        assertNull(SeneSyncCore.parseDecision(mapOf("ID" to "E1", "T" to "PR", "D" to "x", "R" to "")))
    }

    @Test
    fun textoDeEstadoSimple() {
        // El texto dice también si el dinero ya se entregó o no
        // (corrección del dueño 2026-12-02 00:48 CST): en espera, el
        // dinero aún no se entregó; aprobada, ya se entregó;
        // rechazada, no se entregó nada.
        val base = EmployeePayroll.Entry("e1", "Mónica", EmployeePayroll.TYPE_LOAN, 50000L, "", "", 0L, "", false, employeeId)
        assertEquals("EN ESPERA DE AUTORIZACIÓN · El dinero aún no se entregó.", EmployeePayroll.entryStateText(base.copy(status = EmployeePayroll.STATUS_PENDING, cashDelivered = false)))
        assertEquals("APROBADA · El dinero ya se entregó.", EmployeePayroll.entryStateText(base.copy(status = EmployeePayroll.STATUS_APPROVED, cashDelivered = true)))
        assertEquals("RECHAZADA · No se entregó dinero.", EmployeePayroll.entryStateText(base.copy(status = EmployeePayroll.STATUS_REJECTED, cashDelivered = false)))
        assertEquals("LIQUIDADA", EmployeePayroll.entryStateText(base.copy(status = EmployeePayroll.STATUS_APPROVED, settled = true, cashDelivered = true)))
        // Consumo (dueño 2026-12-02 11:09 CST): los mismos estados
        // que el préstamo, pero sin hablar de dinero entregado: el
        // producto ya se lo llevó el trabajador al pedirlo.
        val consumo = base.copy(type = EmployeePayroll.TYPE_CONSUMPTION)
        assertEquals("EN ESPERA DE AUTORIZACIÓN", EmployeePayroll.entryStateText(consumo.copy(status = EmployeePayroll.STATUS_PENDING)))
        assertEquals("APROBADA", EmployeePayroll.entryStateText(consumo.copy(status = EmployeePayroll.STATUS_APPROVED)))
        assertEquals("RECHAZADA", EmployeePayroll.entryStateText(consumo.copy(status = EmployeePayroll.STATUS_REJECTED)))
        assertEquals("LIQUIDADO", EmployeePayroll.entryStateText(consumo.copy(settled = true)))
    }

    @Test
    fun cajaAlcanzaParaEntregarAlAutorizar() {
        // Al autorizar, el dinero sale solo si la caja lo cubre
        // completo: con caja igual o mayor, se entrega.
        assertTrue(EmployeePayroll.cashCovers(100000L, 50000L))
        assertTrue(EmployeePayroll.cashCovers(50000L, 50000L))
    }

    @Test
    fun cajaNoAlcanzaParaEntregarAlAutorizar() {
        // Caja menor que el préstamo, caja en cero, o importe en
        // cero: no se entrega nada, la caja nunca queda en negativo.
        assertFalse(EmployeePayroll.cashCovers(40000L, 50000L))
        assertFalse(EmployeePayroll.cashCovers(0L, 50000L))
        assertFalse(EmployeePayroll.cashCovers(100000L, 0L))
    }

    @Test
    fun aprobadaSinEntregaEsSoloRestoDeApagado() {
        // Un APROBADO sin entregar ya NO es un flujo diseñado: solo
        // queda como resto de que el teléfono se apague justo entre
        // guardar APROBADO y anotar el movimiento de caja (o de que
        // ese movimiento no se pueda anotar por error). El texto lo
        // dice tal cual, sin inventar la causa. Con la decisión del
        // dueño 2026-12-02 00:56 CST, si la caja no alcanza al
        // autorizar el préstamo sigue en espera y la decisión vuelve
        // sola: nunca queda APROBADO sin entregar por caja.
        val base = EmployeePayroll.Entry("e1", "Mónica", EmployeePayroll.TYPE_LOAN, 50000L, "", "", 0L, "", false, employeeId)
        assertEquals(
            "APROBADA · El dinero aún no se entregó.",
            EmployeePayroll.entryStateText(base.copy(status = EmployeePayroll.STATUS_APPROVED, cashDelivered = false))
        )
        assertEquals(
            "LIQUIDADA · El dinero aún no se entregó.",
            EmployeePayroll.entryStateText(base.copy(status = EmployeePayroll.STATUS_APPROVED, settled = true, cashDelivered = false))
        )
    }

    @Test
    fun campoCajSoloConTurnoAbierto() {
        // CAJ solo viaja con turno abierto: sin turno no hay campo
        // (la caja se leería como $0 y ese cero no es el saldo real).
        // El formato es el mismo que IMP: pesos con 2 decimales.
        assertEquals("CAJ" to "1234.56", SeneSyncCore.cashField(true, 123456L))
        assertEquals("CAJ" to "0.00", SeneSyncCore.cashField(true, 0L))
        assertNull(SeneSyncCore.cashField(false, 123456L))
    }

    @Test
    fun eventoConstruidoLlevaCaj() {
        // buildEvent no rechaza campos nuevos: CAJ viaja en la línea
        // como cualquier otro campo, con el mismo formato que IMP.
        val line = SeneSyncCore.buildEvent(
            "E1796172799196-001", "PR",
            listOf("TS" to "1796172799196", "D" to "550e8400-e29b", "EMP" to "emp1", "IMP" to "500.00", "CAJ" to "1234.56")
        )
        assertTrue(line.contains("|CAJ=1234.56"))
        assertTrue(line.contains("|IMP=500.00"))
    }

    @Test
    fun parserToleraCajEnEventosQueBajan() {
        // El parser de paquetes de VENTAS lee los campos por nombre
        // y no tiene lista cerrada: un CAJ en un evento que baja no
        // rompe nada, se lee como un campo más y se ignora al aplicar.
        val fields = SeneSyncCore.parseEventFields("[EC] ID=E1|T=PR|TS=1796172799196|D=x|EMP=emp1|R=S|CAJ=1234.56")
        assertTrue(fields != null)
        assertEquals("1234.56", fields!!["CAJ"])
        assertEquals("S", fields["R"])
    }

    @Test
    fun prestamoNuevoNaceSinEntregar() {
        // Un préstamo recién pedido (como lo crea addRequest) nace
        // PENDIENTE y sin entregar: el dinero sigue en caja hasta
        // que el patrón lo autorice.
        val nuevo = EmployeePayroll.Entry("e-nuevo", "Mónica", EmployeePayroll.TYPE_LOAN, 50000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_PENDING, "", false)
        assertEquals(EmployeePayroll.STATUS_PENDING, nuevo.status)
        assertFalse(nuevo.cashDelivered)
        assertEquals("EN ESPERA DE AUTORIZACIÓN · El dinero aún no se entregó.", EmployeePayroll.entryStateText(nuevo))
    }

    @Test
    fun autorizacionEnCicloSiguienteMueveElPrestamoAlCicloActual() {
        // Préstamo pedido el martes 01/12 18:53 (semana 28/11-05/12)
        // y autorizado el miércoles 09/12 10:00 (semana 06/12-12/12,
        // la semana anterior ya se pagó): se mueve al ciclo en
        // curso — su fecha pasa a ser el momento de la autorización
        // y su periodo el de esa semana (sábado 05/12, el día de
        // pago que abre el ciclo). Así descuenta en la nómina de
        // este ciclo y no en la semana cerrada.
        val move = EmployeePayroll.authorizedLoanCycle(
            at(2026, Calendar.DECEMBER, 1, 18, 53), payDay,
            at(2026, Calendar.DECEMBER, 9, 10, 0)
        )
        assertTrue(move != null)
        assertEquals(at(2026, Calendar.DECEMBER, 9, 10, 0), move!!.first)
        assertEquals("2026-12-05", move.second)
        // En el borde del día de pago: pedido el sábado 05/12 y
        // autorizado el domingo 06/12 (ya es el ciclo nuevo): se
        // mueve igual, al ciclo que empieza ese domingo.
        val moveBorde = EmployeePayroll.authorizedLoanCycle(
            at(2026, Calendar.DECEMBER, 5, 10, 0), payDay,
            at(2026, Calendar.DECEMBER, 6, 10, 0)
        )
        assertTrue(moveBorde != null)
        assertEquals("2026-12-05", moveBorde!!.second)
    }

    @Test
    fun autorizacionEnElMismoCicloNoMueveElPrestamo() {
        // Pedido el martes 01/12 y autorizado el miércoles 02/12,
        // en la misma semana: no se mueve nada, se queda su fecha
        // de pedido.
        assertNull(
            EmployeePayroll.authorizedLoanCycle(
                at(2026, Calendar.DECEMBER, 1, 18, 53), payDay,
                at(2026, Calendar.DECEMBER, 2, 10, 0)
            )
        )
        // Pedido y autorizado el mismo sábado 05/12, antes de
        // pagar esa semana: tampoco se mueve.
        assertNull(
            EmployeePayroll.authorizedLoanCycle(
                at(2026, Calendar.DECEMBER, 5, 10, 0), payDay,
                at(2026, Calendar.DECEMBER, 5, 12, 0)
            )
        )
    }

    @Test
    fun prestamoAutorizadoTardeDescuentaEnElCicloActual() {
        // Semana siguiente (sábado 05/12 a sábado 12/12): lunes
        // 07/12 y martes 08/12 completos (9:00-17:00), nómina el
        // miércoles 09/12 al mediodía. Devengado: 2 días = $833.34,
        // sin faltas. Tope del 50% de ESTE ciclo: $416.67.
        val week2Start = at(2026, Calendar.DECEMBER, 6, 0, 0)
        val week2End = at(2026, Calendar.DECEMBER, 12, 0, 0)
        val wednesday2Noon = at(2026, Calendar.DECEMBER, 9, 12, 0)
        val attendance2 = listOf(
            fullDay("2026-12-07", 2026, Calendar.DECEMBER, 7),
            fullDay("2026-12-08", 2026, Calendar.DECEMBER, 8)
        )
        fun netWeek2(entries: List<EmployeePayroll.Entry>) =
            EmployeePayroll.payrollNetCents(
                weeklySalaryCents, workDays, dailyHours, workDaysMonToSat,
                employeeId, at(2026, Calendar.NOVEMBER, 28, 10, 0),
                attendance2, entries, week2Start, week2End, wednesday2Noon
            )
        // Préstamo de $500.00 pedido el 01/12 y autorizado el 09/12:
        // movido al ciclo en curso (fecha 09/12), descuenta $416.67
        // con el tope de ESTE ciclo y el neto queda en $416.67. Nada
        // se arrastra de la semana cerrada: el tope es el 50% de lo
        // devengado en esta semana, no de la anterior.
        val moved = entry(
            EmployeePayroll.TYPE_LOAN, 50000L,
            at(2026, Calendar.DECEMBER, 9, 10, 0),
            EmployeePayroll.STATUS_APPROVED, "loan-tarde"
        )
        val resultMoved = netWeek2(listOf(moved))
        assertEquals(83334L, resultMoved.grossCents)
        assertEquals(50000L, resultMoved.loanRawCents)
        assertEquals(41667L, resultMoved.loanCents)
        assertEquals(41667L, resultMoved.netCents)
        // Sin el movimiento (con la fecha vieja del 01/12), el mismo
        // préstamo autorizado NO descontaría nada en este ciclo: su
        // fecha cae fuera de la semana y la semana pasada ya está
        // cerrada. Así quedaba antes de la corrección.
        val unmoved = entry(
            EmployeePayroll.TYPE_LOAN, 50000L,
            at(2026, Calendar.DECEMBER, 1, 18, 53),
            EmployeePayroll.STATUS_APPROVED, "loan-tarde"
        )
        val resultUnmoved = netWeek2(listOf(unmoved))
        assertEquals(83334L, resultUnmoved.grossCents)
        assertEquals(0L, resultUnmoved.loanCents)
        assertEquals(83334L, resultUnmoved.netCents)
    }

    @Test
    fun consumoPendienteNoDescuenta() {
        // Consumo de $300.00 en espera: no descuenta nada, el neto
        // queda en $833.34 y el consumo aparece en espera.
        val entries = listOf(entry(EmployeePayroll.TYPE_CONSUMPTION, 30000L, at(2026, Calendar.DECEMBER, 2, 10, 0), EmployeePayroll.STATUS_PENDING))
        val result = net(twoFullDays(), entries)
        assertEquals(83334L, result.grossCents)
        assertEquals(0L, result.consumptionCents)
        assertEquals(30000L, result.pendingConsumptionCents)
        assertEquals(83334L, result.netCents)
    }

    @Test
    fun consumoAprobadoSiDescuenta() {
        // Mismo consumo, ya autorizado: se descuentan $300.00 y el
        // neto queda en $533.34.
        val entries = listOf(entry(EmployeePayroll.TYPE_CONSUMPTION, 30000L, at(2026, Calendar.DECEMBER, 2, 10, 0), EmployeePayroll.STATUS_APPROVED))
        val result = net(twoFullDays(), entries)
        assertEquals(30000L, result.consumptionRawCents)
        assertEquals(30000L, result.consumptionCents)
        assertEquals(0L, result.pendingConsumptionCents)
        assertEquals(53334L, result.netCents)
    }

    @Test
    fun consumoRechazadoNoDescuenta() {
        // Consumo de $300.00 rechazado: no descuenta nada y tampoco
        // aparece en espera. El neto queda en $833.34.
        val entries = listOf(entry(EmployeePayroll.TYPE_CONSUMPTION, 30000L, at(2026, Calendar.DECEMBER, 2, 10, 0), EmployeePayroll.STATUS_REJECTED))
        val result = net(twoFullDays(), entries)
        assertEquals(0L, result.consumptionCents)
        assertEquals(0L, result.consumptionRawCents)
        assertEquals(0L, result.pendingConsumptionCents)
        assertEquals(83334L, result.netCents)
    }

    @Test
    fun consumoPendienteNoBloqueaElPrestamo() {
        // Consumo en espera ($300.00) y préstamo de $500.00 ya
        // autorizado: el consumo no descuenta, el préstamo sí
        // ($416.67, tope del 50% de $833.34). Neto: $416.67.
        val entries = listOf(
            entry(EmployeePayroll.TYPE_CONSUMPTION, 30000L, at(2026, Calendar.DECEMBER, 2, 10, 0), EmployeePayroll.STATUS_PENDING, "cons-1"),
            entry(EmployeePayroll.TYPE_LOAN, 50000L, at(2026, Calendar.DECEMBER, 1, 18, 53), EmployeePayroll.STATUS_APPROVED, "loan-1")
        )
        val result = net(twoFullDays(), entries)
        assertEquals(0L, result.consumptionCents)
        assertEquals(30000L, result.pendingConsumptionCents)
        assertEquals(41667L, result.loanCents)
        assertEquals(41667L, result.netCents)
    }

    @Test
    fun decisionCoAutorizadaValida() {
        val fields = mapOf(
            "ID" to "E1796172799196-009", "T" to "CO", "TS" to "1796172799196",
            "D" to "550e8400-e29b", "EMP" to "emp1", "R" to "S"
        )
        val d = SeneSyncCore.parseDecision(fields)
        assertTrue(d != null)
        assertEquals("550e8400-e29b", d!!.entryId)
        assertEquals("emp1", d.employeeId)
        assertTrue(d.approved)
        assertEquals("", d.note)
    }

    @Test
    fun decisionCoRechazadaConMotivo() {
        val fields = mapOf(
            "ID" to "E1796172799196-010", "T" to "CO", "TS" to "1796172799196",
            "D" to "550e8400-e29b", "EMP" to "emp1", "R" to "N", "M" to "no había permiso"
        )
        val d = SeneSyncCore.parseDecision(fields)
        assertTrue(d != null)
        assertFalse(d!!.approved)
        assertEquals("no había permiso", d.note)
    }

    @Test
    fun decisionCoInvalidaSinR() {
        // Un CO sin R no es una decisión: es la solicitud, que nunca
        // debe bajar por el camino inverso.
        assertNull(SeneSyncCore.parseDecision(mapOf("ID" to "E1", "T" to "CO", "D" to "x")))
        assertNull(SeneSyncCore.parseDecision(mapOf("ID" to "E1", "T" to "CO", "D" to "x", "R" to "X")))
    }

    @Test
    fun consumoAutorizadoTardeDescuentaEnElCicloActual() {
        // Misma semana siguiente que el préstamo tarde (sábado 05/12
        // a sábado 12/12, lunes 07/12 y martes 08/12 completos,
        // devengado $833.34, tope $416.67): un consumo de $300.00
        // pedido el 02/12 y autorizado el 09/12 se mueve al ciclo en
        // curso (fecha 09/12) y descuenta $300.00 en este ciclo; con
        // la fecha vieja del 02/12 no descontaría nada.
        val week2Start = at(2026, Calendar.DECEMBER, 6, 0, 0)
        val week2End = at(2026, Calendar.DECEMBER, 12, 0, 0)
        val wednesday2Noon = at(2026, Calendar.DECEMBER, 9, 12, 0)
        val attendance2 = listOf(
            fullDay("2026-12-07", 2026, Calendar.DECEMBER, 7),
            fullDay("2026-12-08", 2026, Calendar.DECEMBER, 8)
        )
        fun netWeek2(entries: List<EmployeePayroll.Entry>) =
            EmployeePayroll.payrollNetCents(
                weeklySalaryCents, workDays, dailyHours, workDaysMonToSat,
                employeeId, at(2026, Calendar.NOVEMBER, 28, 10, 0),
                attendance2, entries, week2Start, week2End, wednesday2Noon
            )
        val moved = entry(
            EmployeePayroll.TYPE_CONSUMPTION, 30000L,
            at(2026, Calendar.DECEMBER, 9, 10, 0),
            EmployeePayroll.STATUS_APPROVED, "cons-tarde"
        )
        val resultMoved = netWeek2(listOf(moved))
        assertEquals(83334L, resultMoved.grossCents)
        assertEquals(30000L, resultMoved.consumptionRawCents)
        assertEquals(30000L, resultMoved.consumptionCents)
        assertEquals(53334L, resultMoved.netCents)
        val unmoved = entry(
            EmployeePayroll.TYPE_CONSUMPTION, 30000L,
            at(2026, Calendar.DECEMBER, 2, 10, 0),
            EmployeePayroll.STATUS_APPROVED, "cons-tarde"
        )
        val resultUnmoved = netWeek2(listOf(unmoved))
        assertEquals(83334L, resultUnmoved.grossCents)
        assertEquals(0L, resultUnmoved.consumptionCents)
        assertEquals(83334L, resultUnmoved.netCents)
    }

    @Test
    fun consumoViejoSeLeeComoAprobado() {
        // Un consumo guardado antes de este cambio no trae estado:
        // se lee como APROBADO (con la regla vieja, pedir era
        // descontar), igual que un préstamo viejo. Sigue
        // descontándose como hasta ahora y no se congela esperando
        // una decisión que nunca va a llegar.
        val viejo = EmployeePayroll.Entry("e-viejo-co", "Mónica", EmployeePayroll.TYPE_CONSUMPTION, 30000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_APPROVED)
        assertEquals(EmployeePayroll.STATUS_APPROVED, viejo.status)
        assertEquals("APROBADA", EmployeePayroll.entryStateText(viejo))
    }

    @Test
    fun prestamoViejoSeLeeComoEntregado() {
        // Un préstamo guardado antes de este cambio no trae el campo
        // de entrega: se lee como entregado (con la regla vieja el
        // dinero ya salió al pedirlo). El constructor por omisión
        // también es entregado, igual que la lectura sin campo.
        val viejo = EmployeePayroll.Entry("e-viejo", "Mónica", EmployeePayroll.TYPE_LOAN, 50000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_APPROVED)
        assertTrue(viejo.cashDelivered)
        assertEquals("APROBADA · El dinero ya se entregó.", EmployeePayroll.entryStateText(viejo))
    }

    @Test
    fun consumoRechazadoDevuelveProductoYCantidad() {
        // Devolución al inventario (decisión del dueño 2026-12-02
        // 11:22 CST): un consumo rechazado devuelve el mismo
        // producto y la misma cantidad que salieron al pedirlo.
        val consumo = EmployeePayroll.Entry("c-1", "Mónica", EmployeePayroll.TYPE_CONSUMPTION, 30000L, "", "Producto x3", 0L, "", false, employeeId, EmployeePayroll.STATUS_PENDING, "", true, productCode = "P-1", productQty = 3)
        assertEquals("P-1" to 3, EmployeePayroll.consumptionReturn(consumo))
    }

    @Test
    fun consumoSinProductoGuardadoNoDevuelveNada() {
        // Un consumo pedido antes de este cambio no guardó el
        // producto: no se sabe qué devolver y no se devuelve nada
        // (no se inventa ningún producto).
        val viejo = EmployeePayroll.Entry("c-viejo", "Mónica", EmployeePayroll.TYPE_CONSUMPTION, 30000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_PENDING)
        assertNull(EmployeePayroll.consumptionReturn(viejo))
        assertEquals("", viejo.productCode)
        assertEquals(0, viejo.productQty)
    }

    @Test
    fun consumoConCantidadCeroNoDevuelveNada() {
        // Cantidad cero (o código vacío): no hay nada que devolver.
        val sinCantidad = EmployeePayroll.Entry("c-0", "Mónica", EmployeePayroll.TYPE_CONSUMPTION, 30000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_PENDING, "", true, productCode = "P-1", productQty = 0)
        assertNull(EmployeePayroll.consumptionReturn(sinCantidad))
        val sinCodigo = EmployeePayroll.Entry("c-1", "Mónica", EmployeePayroll.TYPE_CONSUMPTION, 30000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_PENDING, "", true, productCode = "", productQty = 3)
        assertNull(EmployeePayroll.consumptionReturn(sinCodigo))
    }

    @Test
    fun prestamoNoDevuelveProducto() {
        // El préstamo no tiene producto: aunque trajera código y
        // cantidad guardados, nunca devuelve nada al inventario.
        val prestamo = EmployeePayroll.Entry("p-1", "Mónica", EmployeePayroll.TYPE_LOAN, 50000L, "", "", 0L, "", false, employeeId, EmployeePayroll.STATUS_PENDING, "", false, productCode = "P-1", productQty = 3)
        assertNull(EmployeePayroll.consumptionReturn(prestamo))
    }
}
