package com.sene.ventas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Pruebas del transporte [SYNC] (diccionario v1).
// Solo lógica pura (SyncTransport): sin teléfono, sin red, sin servidor.
// Criterio: interpretar /sync/status y construir el texto ACK desde los
// IDs confirmados, sin tocar la cola (eso lo hace SeneSync.applyAck).
class SyncTransportTest {

    @Test
    fun parseStatusResponseReadsAckedAndPending() {
        val result = SyncTransport.parseStatusResponse(
            JSONObject("{\"ok\":true,\"acked\":[\"E1-001\",\"E1-002\"],\"pending_count\":3}")
        )
        assertEquals(listOf("E1-001", "E1-002"), result.acked)
        assertEquals(3, result.pendingCount)
    }

    @Test
    fun parseStatusResponseWithoutAckedIsEmpty() {
        val result = SyncTransport.parseStatusResponse(
            JSONObject("{\"ok\":true,\"pending_count\":0}")
        )
        assertTrue(result.acked.isEmpty())
        assertEquals(0, result.pendingCount)
    }

    @Test
    fun parseStatusResponseIgnoresBlankIds() {
        val result = SyncTransport.parseStatusResponse(
            JSONObject("{\"ok\":true,\"acked\":[\"E1-001\",\"\",\"E1-002\"],\"pending_count\":1}")
        )
        assertEquals(listOf("E1-001", "E1-002"), result.acked)
    }

    @Test
    fun buildAckTextHasExactFormat() {
        val text = SyncTransport.buildAckText("000125", listOf("E1-001", "E1-002"), listOf("E1-003"))
        assertEquals("ACK\nBATCH=000125\nOK=E1-001,E1-002\nERROR=E1-003", text)
    }

    @Test
    fun buildAckTextWithoutErrorsLeavesErrorEmpty() {
        val text = SyncTransport.buildAckText("000125", listOf("E1-001"))
        assertEquals("ACK\nBATCH=000125\nOK=E1-001\nERROR=", text)
    }

    @Test
    fun buildAckTextFeedsSeneSyncParser() {
        // El texto que construye el transporte lo entiende SeneSyncCore.parseAck.
        val ack = SeneSyncCore.parseAck(
            SyncTransport.buildAckText("000125", listOf("E1-001", "E1-002"), listOf("E1-003"))
        )
        assertEquals("000125", ack.batch)
        assertEquals(listOf("E1-001", "E1-002"), ack.ok)
        assertEquals(listOf("E1-003"), ack.errors)
    }

    @Test
    fun extractBatchReadsPackageBatch() {
        val pkg = "[SYNC]\nV=1\nFROM=VENTAS\nTO=SENEADMIN\nBATCH=000125\nN=1\n" +
            "[EC] ID=E1-001|T=V|TS=1000|TOT=10.00\n[/SYNC]"
        assertEquals("000125", SyncTransport.extractBatch(pkg))
    }

    @Test
    fun extractBatchWithoutBatchIsEmpty() {
        assertEquals("", SyncTransport.extractBatch("[SYNC]\nV=1\n[/SYNC]"))
    }

    // F-10: el reintento manda el mismo paquete (sus IDs), no crea otro.

    @Test
    fun extractEventIdsReadsPackageEvents() {
        val pkg = "[SYNC]\nV=1\nFROM=VENTAS\nTO=SENEADMIN\nBATCH=000125\nN=2\n" +
            "[EC] ID=E1700000000000-001|T=CA|TS=1700000000000|TUR=T1\n" +
            "[EC] ID=E1700000000001-002|T=PR|TS=1700000000001|EMP=E1\n[/SYNC]"
        assertEquals(
            listOf("E1700000000000-001", "E1700000000001-002"),
            SyncTransport.extractEventIds(pkg)
        )
    }

    @Test
    fun extractEventIdsWithoutEventsIsEmpty() {
        assertTrue(SyncTransport.extractEventIds("[SYNC]\nV=1\nBATCH=000125\nN=0\n[/SYNC]").isEmpty())
    }

    @Test
    fun extractEventIdsSkipsMalformedLines() {
        val pkg = "[SYNC]\nBATCH=000125\n[EC] ID=E1-001|T=V\n[EC] SIN-ID|T=V\n[/SYNC]"
        assertEquals(listOf("E1-001"), SyncTransport.extractEventIds(pkg))
    }

    @Test
    fun hasPendingEventsTrueWhenOneStillPending() {
        assertTrue(
            SyncTransport.hasPendingEvents(
                listOf("E1-001", "E1-002"), listOf("E1-002", "E1-003")
            )
        )
    }

    @Test
    fun hasPendingEventsFalseWhenAllConfirmed() {
        assertTrue(
            !SyncTransport.hasPendingEvents(
                listOf("E1-001", "E1-002"), listOf("E1-003")
            )
        )
    }

    @Test
    fun hasPendingEventsFalseWhenPackageIsEmpty() {
        assertTrue(!SyncTransport.hasPendingEvents(emptyList(), listOf("E1-001")))
    }

    // F-10: qué se hace con el resultado de un intento de envío.

    @Test
    fun outcomeOfExceptionRetries() {
        assertEquals(
            SyncTransport.SendOutcome.RETRY,
            SyncTransport.outcomeOf(false, "", false, true)
        )
    }

    @Test
    fun outcomeOfLicenseErrorGivesUp() {
        assertEquals(
            SyncTransport.SendOutcome.GIVE_UP,
            SyncTransport.outcomeOf(false, "LICENCIA_NO_VIGENTE", false, false)
        )
    }

    @Test
    fun outcomeOfUnknownBusinessGivesUp() {
        assertEquals(
            SyncTransport.SendOutcome.GIVE_UP,
            SyncTransport.outcomeOf(false, "NEGOCIO_NO_ENCONTRADO", false, false)
        )
    }

    @Test
    fun outcomeOfInvalidPackageGivesUp() {
        assertEquals(
            SyncTransport.SendOutcome.GIVE_UP,
            SyncTransport.outcomeOf(false, "PAQUETE_INVALIDO", false, false)
        )
    }

    @Test
    fun outcomeOfServerErrorRetries() {
        assertEquals(
            SyncTransport.SendOutcome.RETRY,
            SyncTransport.outcomeOf(false, "ERROR_INTERNO", false, false)
        )
    }

    @Test
    fun outcomeOfUploadWithoutErrorRetries() {
        assertEquals(
            SyncTransport.SendOutcome.RETRY,
            SyncTransport.outcomeOf(false, "", false, false)
        )
    }

    @Test
    fun outcomeOfStatusFailureRetries() {
        assertEquals(
            SyncTransport.SendOutcome.RETRY,
            SyncTransport.outcomeOf(true, "", false, false)
        )
    }

    @Test
    fun outcomeOfUploadAndStatusOkIsSent() {
        assertEquals(
            SyncTransport.SendOutcome.SENT,
            SyncTransport.outcomeOf(true, "", true, false)
        )
    }
}
