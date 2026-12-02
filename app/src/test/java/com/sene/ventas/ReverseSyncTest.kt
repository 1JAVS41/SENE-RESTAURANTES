package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del camino inverso SeneAdmin -> SENE VENTAS (punto 6):
 * interpretar el paquete [SYNC] que baja del servidor y validar los
 * campos del TR. Solo lógica pura (SeneSyncCore): sin teléfono, sin
 * red, sin servidor. La aplicación del TR (applyReverseProfile)
 * necesita el teléfono (SharedPreferences) y no se prueba aquí.
 */
class ReverseSyncTest {

    private fun reversePackage(trLine: String, batch: String = "000001"): String =
        "[SYNC]\nV=1\nFROM=SENEADMIN\nTO=VENTAS\nINST=inst-abc\nBATCH=$batch\nN=1\n$trLine\n[/SYNC]"

    private val tr = SeneSyncCore.buildEvent(
        "E1796000000000-001", SeneSyncCore.T_WORKER_PROFILE,
        listOf(
            "TS" to "1796000000000", "EMP" to "emp-1", "NOM" to "Mónica Morales",
            "TEL" to "3325142147", "SUE" to "2500.00", "DIA" to "7", "HOR" to "9",
            "DLAB" to "2,3,4,5,6", "FCH" to "1796000000000", "PUE" to "Vendedora",
            "HE" to "08:00", "HX" to "17:00", "TOL" to "5",
            "PSL" to "0123456789abcdef0123456789abcdef",
            "PPH" to "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            "VAC" to "2026-12-20/2026-12-27", "PER" to "2026-12-24/2026-12-24"
        )
    )

    @Test
    fun parseReversePackageOk() {
        val pkg = SeneSyncCore.parseSyncPackage(reversePackage(tr))
        assertTrue(pkg != null)
        assertEquals("inst-abc", pkg!!.installationId)
        assertEquals("000001", pkg.batch)
        assertEquals(1, pkg.events.size)
        val fields = pkg.events[0]
        assertEquals("TR", fields["T"])
        assertEquals("emp-1", fields["EMP"])
        assertEquals("2500.00", fields["SUE"])
        assertEquals("08:00", fields["HE"])
        assertEquals("2026-12-20/2026-12-27", fields["VAC"])
        assertEquals("2026-12-24/2026-12-24", fields["PER"])
        assertEquals(64, fields["PPH"]!!.length)
    }

    @Test
    fun parseReversePackageRejectsWrongDirection() {
        // Un paquete de VENTAS no se aplica como si viniera de SeneAdmin.
        val forward = "[SYNC]\nV=1\nFROM=VENTAS\nTO=SENEADMIN\nINST=inst-abc\nBATCH=000001\nN=1\n$tr\n[/SYNC]"
        assertNull(SeneSyncCore.parseSyncPackage(forward))
    }

    @Test
    fun parseReversePackageRejectsBadVersionAndCount() {
        val badVersion = reversePackage(tr).replace("V=1", "V=2")
        assertNull(SeneSyncCore.parseSyncPackage(badVersion))
        val badCount = reversePackage(tr).replace("N=1", "N=2")
        assertNull(SeneSyncCore.parseSyncPackage(badCount))
        assertNull(SeneSyncCore.parseSyncPackage("V=1\nFROM=SENEADMIN\n"))
        assertNull(SeneSyncCore.parseSyncPackage("[SYNC]\nV=1\nFROM=SENEADMIN\nTO=VENTAS\n"))
    }

    @Test
    fun parseEventFieldsOkAndInvalid() {
        val fields = SeneSyncCore.parseEventFields(tr)
        assertTrue(fields != null)
        assertEquals("E1796000000000-001", fields!!["ID"])
        assertEquals("TR", fields["T"])
        assertEquals("emp-1", fields["EMP"])
        assertNull(SeneSyncCore.parseEventFields("basura"))
        assertNull(SeneSyncCore.parseEventFields("[EC] NOM=SinId|T=TR"))
        assertNull(SeneSyncCore.parseEventFields("[EC] ID=E1|SIN_IGUAL"))
    }

    @Test
    fun parseMoneyCentsStrict() {
        assertEquals(480000L, SeneSyncCore.parseMoneyCentsStrict("4800.00"))
        assertEquals(480000L, SeneSyncCore.parseMoneyCentsStrict("4800"))
        assertEquals(4850L, SeneSyncCore.parseMoneyCentsStrict("48.5"))
        assertEquals(4805L, SeneSyncCore.parseMoneyCentsStrict("48.05"))
        assertEquals(0L, SeneSyncCore.parseMoneyCentsStrict("0.00"))
        assertNull(SeneSyncCore.parseMoneyCentsStrict(""))
        assertNull(SeneSyncCore.parseMoneyCentsStrict("48.555"))
        assertNull(SeneSyncCore.parseMoneyCentsStrict("abc"))
        assertNull(SeneSyncCore.parseMoneyCentsStrict("48,00"))
        assertNull(SeneSyncCore.parseMoneyCentsStrict("-100"))
    }

    @Test
    fun parseDaySetOkAndInvalid() {
        assertEquals(setOf(2, 3, 4, 5, 6), SeneSyncCore.parseDaySet("2,3,4,5,6"))
        assertEquals(setOf(1), SeneSyncCore.parseDaySet("1"))
        assertEquals(setOf(7, 2), SeneSyncCore.parseDaySet("7,2"))
        assertNull(SeneSyncCore.parseDaySet(""))
        assertNull(SeneSyncCore.parseDaySet("2,9"))
        assertNull(SeneSyncCore.parseDaySet("0"))
        assertNull(SeneSyncCore.parseDaySet("lunes"))
    }

    @Test
    fun timeOffFieldsSurviveRoundTrip() {
        // Los campos VAC/PER del TR se leen con desdeCamposTr.
        val fields = SeneSyncCore.parseEventFields(tr)!!
        val records = WorkerTimeOffCore.desdeCamposTr(fields)
        assertEquals(2, records.size)
        assertEquals(WorkerTimeOffCore.Tipo.VACACIONES, records[0].tipo)
        assertEquals("2026-12-20", records[0].inicioDia)
        assertEquals(WorkerTimeOffCore.Tipo.PERMISO, records[1].tipo)
        val plain = SeneSyncCore.parseEventFields(
            SeneSyncCore.buildEvent(
                "E1796000000000-002", SeneSyncCore.T_WORKER_PROFILE,
                listOf("TS" to "1796000000000", "EMP" to "emp-1", "NOM" to "Mónica")
            )
        )!!
        assertTrue(WorkerTimeOffCore.desdeCamposTr(plain).isEmpty())
        assertFalse(plain.containsKey("VAC"))
        assertFalse(plain.containsKey("PER"))
    }

    @Test
    fun parseReversePackageAcceptsWorkerRemoval() {
        // BT: baja de trabajador por el camino inverso (2026-12-02).
        val bt = SeneSyncCore.buildEvent(
            "E1796000000000-002", SeneSyncCore.T_WORKER_REMOVED,
            listOf("TS" to "1796000000000", "EMP" to "emp-1")
        )
        val pkg = SeneSyncCore.parseSyncPackage(reversePackage(bt))
        assertTrue(pkg != null)
        assertEquals("BT", pkg!!.events[0]["T"])
        assertEquals("emp-1", pkg.events[0]["EMP"])
    }

    @Test
    fun buildProductDeletedEvent() {
        // PE: producto eliminado, P=código de barras (2026-12-02).
        val pe = SeneSyncCore.buildEvent(
            "E1796000000000-003", SeneSyncCore.T_PRODUCT_DELETED,
            listOf("TS" to "1796000000000", "P" to "7501234567890")
        )
        val fields = SeneSyncCore.parseEventFields(pe)!!
        assertEquals("PE", fields["T"])
        assertEquals("7501234567890", fields["P"])
    }

    @Test
    fun pinPairValidation() {
        assertTrue(
            WorkerProfiles.isPinPairValid(
                "0123456789abcdef0123456789abcdef",
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
            )
        )
        assertFalse(WorkerProfiles.isPinPairValid("corta", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
        assertFalse(WorkerProfiles.isPinPairValid("0123456789abcdef0123456789abcdef", "corto"))
        assertFalse(WorkerProfiles.isPinPairValid("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
        assertFalse(WorkerProfiles.isPinPairValid("", ""))
    }
}
