package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Pruebas de vacaciones y permisos aprobados (orden del dueño 2026-12-01).
// Solo lógica pura (WorkerTimeOffCore y SeneSyncCore.parseSyncPackage):
// sin teléfono, sin red, sin servidor. El guardado local (SharedPreferences)
// y la bajada (SyncTransport.pullReverseProfiles) no se prueban aquí:
// necesitan el teléfono.
class WorkerTimeOffTest {

    private val emp = "emp-1"

    @Test
    fun parseVacacionesVarias() {
        val list = WorkerTimeOffCore.parsePeriodos(
            "2026-12-20/2026-12-27,2027-01-05/2027-01-09", emp, WorkerTimeOffCore.Tipo.VACACIONES
        )
        assertEquals(2, list.size)
        assertEquals("2026-12-20", list[0].inicioDia)
        assertEquals("2026-12-27", list[0].finDia)
        assertEquals("2027-01-05", list[1].inicioDia)
        assertEquals("2027-01-09", list[1].finDia)
    }

    @Test
    fun parseUnSoloDia() {
        val list = WorkerTimeOffCore.parsePeriodos(
            "2026-12-24/2026-12-24", emp, WorkerTimeOffCore.Tipo.PERMISO
        )
        assertEquals(1, list.size)
        assertEquals(WorkerTimeOffCore.Tipo.PERMISO, list[0].tipo)
    }

    @Test
    fun parseIgnoraPeriodosMalos() {
        // Fecha imposible, fin antes del inicio y texto roto: se ignoran,
        // el periodo bueno queda. Nada rompe la sincronización.
        val list = WorkerTimeOffCore.parsePeriodos(
            "2026-02-30/2026-03-01,2026-12-27/2026-12-20,basura,2026-12-20/2026-12-21",
            emp, WorkerTimeOffCore.Tipo.VACACIONES
        )
        assertEquals(1, list.size)
        assertEquals("2026-12-20", list[0].inicioDia)
    }

    @Test
    fun cubreIncluyeLosDosExtremos() {
        val reg = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.VACACIONES, "2026-12-20", "2026-12-27")
        assertTrue(WorkerTimeOffCore.cubre(reg, "2026-12-20"))
        assertTrue(WorkerTimeOffCore.cubre(reg, "2026-12-27"))
        assertTrue(WorkerTimeOffCore.cubre(reg, "2026-12-23"))
        assertFalse(WorkerTimeOffCore.cubre(reg, "2026-12-19"))
        assertFalse(WorkerTimeOffCore.cubre(reg, "2026-12-28"))
    }

    @Test
    fun bloqueoSoloEnLosDiasAprobados() {
        val regs = listOf(
            WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.VACACIONES, "2026-12-20", "2026-12-27"),
            WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.PERMISO, "2027-01-05", "2027-01-05")
        )
        assertEquals(regs[0], WorkerTimeOffCore.bloqueoDelDia(regs, "2026-12-22"))
        assertEquals(regs[1], WorkerTimeOffCore.bloqueoDelDia(regs, "2027-01-05"))
        assertNull(WorkerTimeOffCore.bloqueoDelDia(regs, "2026-12-28"))
        assertNull(WorkerTimeOffCore.bloqueoDelDia(regs, "2026-12-19"))
    }

    @Test
    fun mensajeBloqueoVacacionesVariosDias() {
        val reg = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.VACACIONES, "2026-12-20", "2026-12-27")
        assertEquals(
            "No puedes iniciar turno: tienes vacaciones aprobadas del 20/12/2026 al 27/12/2026.",
            WorkerTimeOffCore.mensajeBloqueo(reg)
        )
    }

    @Test
    fun mensajeBloqueoPermisoUnDia() {
        val reg = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.PERMISO, "2026-12-24", "2026-12-24")
        assertEquals(
            "No puedes iniciar turno: tienes un permiso aprobado el 24/12/2026.",
            WorkerTimeOffCore.mensajeBloqueo(reg)
        )
    }

    @Test
    fun describeUnDiaYVariosDias() {
        val uno = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.VACACIONES, "2026-12-24", "2026-12-24")
        assertEquals("Vacaciones el 24/12/2026 · con goce de sueldo", WorkerTimeOffCore.describe(uno))
        val varios = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.PERMISO, "2026-12-20", "2026-12-22")
        assertEquals("Permiso del 20/12/2026 al 22/12/2026 · con goce de sueldo", WorkerTimeOffCore.describe(varios))
    }

    @Test
    fun describeSinGoce() {
        // Orden del dueño 2026-12-06: al mostrar los días se dice si
        // van con goce de sueldo o no.
        val vacSinGoce = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.VACACIONES, "2026-12-24", "2026-12-24", false)
        assertEquals("Vacaciones el 24/12/2026 · sin goce de sueldo", WorkerTimeOffCore.describe(vacSinGoce))
        val perSinGoce = WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.PERMISO, "2026-12-20", "2026-12-22", false)
        assertEquals("Permiso del 20/12/2026 al 22/12/2026 · sin goce de sueldo", WorkerTimeOffCore.describe(perSinGoce))
    }

    @Test
    fun trConGoceVagPeg() {
        // TR con VAG y PEG: solo lo que va con goce se paga; el resto
        // sigue bloqueando el turno pero vale $0. El permiso del
        // 24 con goce y el del 25 sin goce se parten en dos periodos.
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-015", SeneSyncCore.T_WORKER_PROFILE,
            listOf(
                "TS" to "1732958400000", "EMP" to emp, "NOM" to "María Torres",
                "VAC" to "2026-12-20/2026-12-21", "VAG" to "2026-12-20/2026-12-21",
                "PER" to "2026-12-24/2026-12-25", "PEG" to "2026-12-24/2026-12-24"
            )
        )
        val fields = SeneSyncCore.parseEventFields(line)!!
        val records = WorkerTimeOffCore.desdeCamposTr(fields)
        assertEquals(3, records.size)
        val vac = records.filter { it.tipo == WorkerTimeOffCore.Tipo.VACACIONES }
        assertEquals(1, vac.size)
        assertTrue(vac[0].conGoce)
        val per = records.filter { it.tipo == WorkerTimeOffCore.Tipo.PERMISO }.sortedBy { it.inicioDia }
        assertEquals(2, per.size)
        assertEquals("2026-12-24", per[0].inicioDia)
        assertTrue(per[0].conGoce)
        assertEquals("2026-12-25", per[1].inicioDia)
        assertFalse(per[1].conGoce)
    }

    @Test
    fun trSinVagPegUsaLoDeAntes() {
        // Sin VAG ni PEG (SeneAdmin viejo): las vacaciones se pagan
        // y los permisos no, como antes.
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-015", SeneSyncCore.T_WORKER_PROFILE,
            listOf(
                "TS" to "1732958400000", "EMP" to emp, "NOM" to "María Torres",
                "VAC" to "2026-12-20/2026-12-21", "PER" to "2026-12-24/2026-12-24"
            )
        )
        val fields = SeneSyncCore.parseEventFields(line)!!
        val records = WorkerTimeOffCore.desdeCamposTr(fields)
        assertEquals(2, records.size)
        assertTrue(records.first { it.tipo == WorkerTimeOffCore.Tipo.VACACIONES }.conGoce)
        assertFalse(records.first { it.tipo == WorkerTimeOffCore.Tipo.PERMISO }.conGoce)
    }

    @Test
    fun serializeRoundTrip() {
        val regs = WorkerTimeOffCore.parsePeriodos("2026-12-20/2026-12-27,2027-01-05/2027-01-09", emp, WorkerTimeOffCore.Tipo.VACACIONES)
        assertEquals("2026-12-20/2026-12-27,2027-01-05/2027-01-09", WorkerTimeOffCore.serializePeriodos(regs))
    }

    @Test
    fun fechaValidaRechazaImposibles() {
        assertTrue(WorkerTimeOffCore.fechaValida("2024-02-29"))
        assertFalse(WorkerTimeOffCore.fechaValida("2026-02-29"))
        assertFalse(WorkerTimeOffCore.fechaValida("2026-13-01"))
        assertFalse(WorkerTimeOffCore.fechaValida("2026-12-32"))
        assertFalse(WorkerTimeOffCore.fechaValida("20/12/2026"))
    }

    // El TR trae VAC y PER: se sacan los dos, con su tipo cada uno.
    @Test
    fun trFieldsToRecords() {
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-015", SeneSyncCore.T_WORKER_PROFILE,
            listOf(
                "TS" to "1732958400000", "EMP" to emp, "NOM" to "María Torres",
                "VAC" to "2026-12-20/2026-12-27", "PER" to "2026-12-24/2026-12-24"
            )
        )
        val fields = SeneSyncCore.parseEventFields(line)!!
        val records = WorkerTimeOffCore.desdeCamposTr(fields)
        assertEquals(2, records.size)
        assertEquals(WorkerTimeOffCore.Tipo.VACACIONES, records[0].tipo)
        assertEquals(WorkerTimeOffCore.Tipo.PERMISO, records[1].tipo)
    }

    @Test
    fun trSinVacacionesDaListaVacia() {
        val line = SeneSyncCore.buildEvent(
            "E1732958400000-015", SeneSyncCore.T_WORKER_PROFILE,
            listOf("TS" to "1732958400000", "EMP" to emp, "NOM" to "María Torres")
        )
        val fields = SeneSyncCore.parseEventFields(line)!!
        assertTrue(WorkerTimeOffCore.desdeCamposTr(fields).isEmpty())
    }

    // Paquete que baja de SeneAdmin: se interpreta y se saca el TR.
    @Test
    fun inboundPackageParsesTr() {
        val tr = SeneSyncCore.buildEvent(
            "E1732958400000-015", SeneSyncCore.T_WORKER_PROFILE,
            listOf("TS" to "1732958400000", "EMP" to emp, "VAC" to "2026-12-20/2026-12-27")
        )
        val pkg = "[SYNC]\nV=1\nFROM=SENEADMIN\nTO=VENTAS\nINST=inst-1\nBATCH=000001\nN=1\n" + tr + "\n[/SYNC]"
        val parsed = SeneSyncCore.parseSyncPackage(pkg)
        assertEquals("000001", parsed?.batch)
        assertEquals(1, parsed?.events?.size)
        assertEquals(SeneSyncCore.T_WORKER_PROFILE, parsed?.events?.get(0)?.get("T"))
        assertEquals("2026-12-20/2026-12-27", parsed?.events?.get(0)?.get("VAC"))
    }

    @Test
    fun inboundPackageRejectsWrongDirection() {
        // Un paquete de VENTAS no se aplica como si viniera de SeneAdmin.
        val tr = SeneSyncCore.buildEvent(
            "E1732958400000-015", SeneSyncCore.T_WORKER_PROFILE,
            listOf("TS" to "1732958400000", "EMP" to emp, "VAC" to "2026-12-20/2026-12-27")
        )
        val pkg = "[SYNC]\nV=1\nFROM=VENTAS\nTO=SENEADMIN\nINST=inst-1\nBATCH=000001\nN=1\n" + tr + "\n[/SYNC]"
        assertNull(SeneSyncCore.parseSyncPackage(pkg))
    }

    @Test
    fun diasCubiertosExpandePeriodos() {
        val regs = listOf(
            WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.VACACIONES, "2026-12-20", "2026-12-22"),
            WorkerTimeOffCore.TimeOff(emp, WorkerTimeOffCore.Tipo.PERMISO, "2026-12-24", "2026-12-24")
        )
        val dias = WorkerTimeOffCore.diasCubiertos(regs)
        assertEquals(setOf("2026-12-20", "2026-12-21", "2026-12-22", "2026-12-24"), dias)
        assertEquals(emptySet<String>(), WorkerTimeOffCore.diasCubiertos(emptyList()))
    }

    @Test
    fun siguienteDiaCruzaMesYAnio() {
        assertEquals("2026-12-21", WorkerTimeOffCore.siguienteDia("2026-12-20"))
        assertEquals("2027-01-01", WorkerTimeOffCore.siguienteDia("2026-12-31"))
        assertEquals("2024-03-01", WorkerTimeOffCore.siguienteDia("2024-02-29"))
    }

    @Test
    fun inboundPackageRejectsBrokenFraming() {
        assertNull(SeneSyncCore.parseSyncPackage("V=1\nFROM=SENEADMIN\n"))
        assertNull(SeneSyncCore.parseSyncPackage("[SYNC]\nV=1\nFROM=SENEADMIN\nTO=VENTAS\n"))
    }
}
