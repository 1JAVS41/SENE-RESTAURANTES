package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Pruebas del protocolo de códigos compactos SENE (diccionario v1).
// Solo lógica pura (SeneSyncCore): sin teléfono, sin red, sin servidor.
// Criterio del protocolo §11, lado VENTAS: construir eventos, armar el
// paquete [SYNC], interpretar el ACK, no duplicar y no perder lo fallido.
class SeneSyncTest {

    @Test
    fun eventLineHasExactFormat() {
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-001", "V",
            listOf("TS" to "1732958400000", "D" to "SENE-TICKET:abc", "P" to "12:2,18:1", "TOT" to "350.00")
        )
        assertEquals(
            "[EC] ID=E1732958400000-001|T=V|TS=1732958400000|D=SENE-TICKET:abc|P=12:2,18:1|TOT=350.00",
            line
        )
    }

    // Corrección de venta (F-06): mismo tipo V, cantidades negativas en P
    // y TOT negativo o cero. Mismo formato que emite emitSaleCorrection.
    @Test
    fun correctionSaleLineFormat() {
        val ret = SeneSyncCore.buildEvent(
            "E1732958400000-001", "V",
            listOf("TS" to "1732958400000", "D" to "SENE-TICKET:abc", "P" to "12:-1", "TOT" to SeneSyncCore.money(-100.0))
        )
        assertEquals(
            "[EC] ID=E1732958400000-001|T=V|TS=1732958400000|D=SENE-TICKET:abc|P=12:-1|TOT=-100.00",
            ret
        )
        val exch = SeneSyncCore.buildEvent(
            "E1732958400000-002", "V",
            listOf("TS" to "1732958400000", "D" to "SENE-TICKET:abc", "P" to "12:-1,18:1", "TOT" to SeneSyncCore.money(25.0))
        )
        assertEquals(
            "[EC] ID=E1732958400000-002|T=V|TS=1732958400000|D=SENE-TICKET:abc|P=12:-1,18:1|TOT=25.00",
            exch
        )
    }

    @Test
    fun blankFieldsAreOmitted() {
        val line = SeneSyncCore.buildEvent(
            "E1-001", "IE",
            listOf("TS" to "1000", "P" to "12", "Q" to "20", "EMP" to "")
        )
        assertEquals("[EC] ID=E1-001|T=IE|TS=1000|P=12|Q=20", line)
    }

    // Préstamo (PR) y consumo (CO): el formato exacto que viaja a SeneAdmin
    // cuando se mandan luego luego (regla del dueño 2026-11-30). Mismos campos
    // y orden que emiten SeneSync.emitLoan / emitConsumption.
    @Test
    fun loanEventLineFormat() {
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-001", "PR",
            listOf("TS" to "1732958400000", "D" to "abc-123", "EMP" to "emp-1", "IMP" to SeneSyncCore.moneyCents(50000L), "M" to "adelanto")
        )
        assertEquals(
            "[EC] ID=E1732958400000-001|T=PR|TS=1732958400000|D=abc-123|EMP=emp-1|IMP=500.00|M=adelanto",
            line
        )
    }

    @Test
    fun consumptionEventLineFormat() {
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-002", "CO",
            listOf("TS" to "1732958400000", "D" to "abc-124", "EMP" to "emp-1", "P" to "12", "Q" to "2", "IMP" to SeneSyncCore.moneyCents(7000L))
        )
        assertEquals(
            "[EC] ID=E1732958400000-002|T=CO|TS=1732958400000|D=abc-124|EMP=emp-1|P=12|Q=2|IMP=70.00",
            line
        )
    }

    // Entrada con pago a proveedor (F-29): el IE lleva PAG solo cuando se
    // pagó; es el mismo orden de campos que emite emitInventoryIn.
    @Test
    fun inventoryInWithProviderPaymentLineFormat() {
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-001", "IE",
            listOf("TS" to "1732958400000", "P" to "12", "Q" to "10", "EMP" to "emp-1", "PAG" to SeneSyncCore.money(500.0))
        )
        assertEquals(
            "[EC] ID=E1732958400000-001|T=IE|TS=1732958400000|P=12|Q=10|EMP=emp-1|PAG=500.00",
            line
        )
    }

    @Test
    fun sanitizeRemovesPipesAndNewlines() {
        assertEquals("roto por golpe", SeneSyncCore.sanitize("roto | por\ngolpe"))
        assertEquals("Coca Cola 600ml", SeneSyncCore.sanitize("  Coca Cola 600ml  "))
    }

    @Test
    fun moneyFormatsTwoDecimals() {
        assertEquals("350.00", SeneSyncCore.money(350.0))
        assertEquals("35.50", SeneSyncCore.money(35.5))
        assertEquals("0.00", SeneSyncCore.money(0.0))
        assertEquals("4200.00", SeneSyncCore.moneyCents(420000L))
        assertEquals("100.00", SeneSyncCore.moneyCents(10000L))
    }

    @Test
    fun newEventIdFormat() {
        assertEquals("E1732958400000-001", SeneSyncCore.newEventId(1732958400000L, 1L))
        assertEquals("E1732958400000-042", SeneSyncCore.newEventId(1732958400000L, 1042L))
    }

    @Test
    fun eventIdExtraction() {
        assertEquals(
            "E1732958400000-001",
            SeneSyncCore.eventIdOf("[EC] ID=E1732958400000-001|T=V|TS=1|TOT=350.00")
        )
        assertEquals("", SeneSyncCore.eventIdOf("basura sin formato"))
        assertEquals("", SeneSyncCore.eventIdOf(""))
    }

    @Test
    fun buildPackageHasExactFormat() {
        val events = listOf(
            "[EC] ID=E1-001|T=V|TS=1000|D=T1|P=12:2|TOT=50.00",
            "[EC] ID=E1-002|T=IE|TS=1001|P=12|Q=20"
        )
        val pkg = SeneSyncCore.buildPackage(events, 125L, "976e2d2b-1a9e-4a1b-99c9-f63eed15dbed")
        assertEquals(
            "[SYNC]\nV=1\nFROM=VENTAS\nTO=SENEADMIN\nINST=976e2d2b-1a9e-4a1b-99c9-f63eed15dbed\n" +
                "BATCH=000125\nN=2\n" +
                "[EC] ID=E1-001|T=V|TS=1000|D=T1|P=12:2|TOT=50.00\n" +
                "[EC] ID=E1-002|T=IE|TS=1001|P=12|Q=20\n" +
                "[/SYNC]",
            pkg
        )
    }

    @Test
    fun buildPackageWithoutEventsIsNull() {
        assertNull(SeneSyncCore.buildPackage(emptyList(), 1L, "instalacion"))
    }

    @Test
    fun buildPackageWithoutInstallationOmitsInst() {
        val pkg = SeneSyncCore.buildPackage(
            listOf("[EC] ID=E1-001|T=V|TS=1000|TOT=10.00"), 1L, ""
        )
        assertTrue(pkg!!.contains("BATCH=000001"))
        assertFalse(pkg.contains("INST="))
    }

    @Test
    fun parseAckFull() {
        val ack = SeneSyncCore.parseAck("ACK\nBATCH=000125\nOK=E1-001,E1-002,E1-003\nERROR=\n")
        assertEquals("000125", ack.batch)
        assertEquals(listOf("E1-001", "E1-002", "E1-003"), ack.ok)
        assertTrue(ack.errors.isEmpty())
    }

    @Test
    fun parseAckPartialKeepsErrors() {
        val ack = SeneSyncCore.parseAck("ACK\nBATCH=000125\nOK=E1-001,E1-002\nERROR=E1-003\n")
        assertEquals(listOf("E1-001", "E1-002"), ack.ok)
        assertEquals(listOf("E1-003"), ack.errors)
    }

    @Test
    fun applyAckRemovesOnlyConfirmed() {
        val events = listOf(
            "[EC] ID=E1-001|T=V|TS=1000|TOT=10.00",
            "[EC] ID=E1-002|T=IE|TS=1001|P=12|Q=20",
            "[EC] ID=E1-003|T=PD|TS=1002|P=18|Q=2"
        )
        // Solo E1-001 y E1-002 confirmados: E1-003 (fallido) queda pendiente.
        val remaining = SeneSyncCore.applyAckToList(events, listOf("E1-001", "E1-002"))
        assertEquals(1, remaining.size)
        assertEquals("E1-003", SeneSyncCore.eventIdOf(remaining[0]))
    }

    @Test
    fun applyAckWithNoOkKeepsEverything() {
        val events = listOf("[EC] ID=E1-001|T=V|TS=1000|TOT=10.00")
        assertEquals(events, SeneSyncCore.applyAckToList(events, emptyList()))
    }

    @Test
    fun receivingSameEventTwiceDoesNotDuplicate() {
        val line = "[EC] ID=E1-001|T=V|TS=1000|D=T1|P=12:2|TOT=50.00"
        val once = SeneSyncCore.dedupeAdd(emptyList(), line)
        val twice = SeneSyncCore.dedupeAdd(once, line)
        assertEquals(1, twice.size)
        assertEquals(line, twice[0])
    }

    @Test
    fun packageIsSnapshotOfQueueAtBuildTime() {
        // El paquete es una foto de la cola al construirlo: un evento emitido
        // DESPUÉS no viaja en ese paquete. Por eso el cierre de caja (CC) se
        // emite ANTES de construir el paquete al finalizar el turno, y la
        // apertura (CA) se envía luego luego al iniciar el turno.
        val before = listOf(
            "[EC] ID=E1-001|T=V|TS=1000|D=T1|P=12:2|TOT=50.00"
        )
        val pkg = SeneSyncCore.buildPackage(before, 7L, "instalacion")
        val after = before + "[EC] ID=E1-002|T=CC|TS=1001|TUR=T1|ESP=120.00"
        assertFalse(pkg!!.contains("T=CC"))
        assertTrue(pkg.contains("N=1"))
        val pkg2 = SeneSyncCore.buildPackage(after, 8L, "instalacion")
        assertTrue(pkg2!!.contains("T=CC"))
        assertTrue(pkg2.contains("N=2"))
    }

    @Test
    fun workerProfileEventHasExactFormat() {
        // Evento TR: el perfil del trabajador viaja por [SYNC] con los
        // campos del diccionario §6, en orden. SUE en pesos con 2
        // decimales (480000 centavos -> 4800.00); DIA y DLAB son números
        // de la semana (1=domingo … 7=sábado); FCH en milisegundos epoch.
        val fields = listOf("TS" to "1000") + SeneSyncCore.workerProfileFields(
            "emp-1", "María Torres", "3312345678", 480000L, 7, 8,
            setOf(2, 3, 4, 5, 6, 7), 1732958400000L, "Auxiliar de Tienda"
        )
        val line = SeneSyncCore.buildEvent("E1-001", "TR", fields)
        assertEquals(
            "[EC] ID=E1-001|T=TR|TS=1000|EMP=emp-1|NOM=María Torres|TEL=3312345678" +
                "|SUE=4800.00|DIA=7|HOR=8|DLAB=2,3,4,5,6,7|FCH=1732958400000|PUE=Auxiliar de Tienda",
            line
        )
    }

    @Test
    fun workerProfileOmitsOptionalFields() {
        // TEL y PUE son opcionales: si están vacíos no se escriben.
        val fields = listOf("TS" to "1000") + SeneSyncCore.workerProfileFields(
            "emp-2", "Juan Pérez", "", 350000L, 6, 8,
            setOf(2, 3, 4, 5, 6), 1732958400000L, ""
        )
        val line = SeneSyncCore.buildEvent("E1-002", "TR", fields)
        assertEquals(
            "[EC] ID=E1-002|T=TR|TS=1000|EMP=emp-2|NOM=Juan Pérez" +
                "|SUE=3500.00|DIA=6|HOR=8|DLAB=2,3,4,5,6|FCH=1732958400000",
            line
        )
        assertFalse(line.contains("TEL="))
        assertFalse(line.contains("PUE="))
    }

    @Test
    fun workerProfileDaysAreSorted() {
        // DLAB siempre ordenado, aunque el conjunto venga desordenado.
        val fields = SeneSyncCore.workerProfileFields(
            "emp-3", "Ana Ruiz", "3311112222", 400000L, 7, 8,
            setOf(7, 2, 6), 1732958400000L, "Cajera"
        )
        val line = SeneSyncCore.buildEvent("E1-003", "TR", listOf("TS" to "1000") + fields)
        assertTrue(line.contains("|DLAB=2,6,7|"))
        assertFalse(line.contains("DLAB=7,2,6"))
    }

    @Test
    fun differentEventsAreBothKept() {
        val a = "[EC] ID=E1-001|T=V|TS=1000|TOT=10.00"
        val b = "[EC] ID=E1-002|T=V|TS=1001|TOT=20.00"
        val both = SeneSyncCore.dedupeAdd(SeneSyncCore.dedupeAdd(emptyList(), a), b)
        assertEquals(2, both.size)
    }
}
