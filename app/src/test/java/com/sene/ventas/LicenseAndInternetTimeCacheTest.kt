package com.sene.ventas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Pruebas de la lógica pura de ahorro de solicitudes (sin teléfono ni red).
// No hay pruebas unitarias previas en el repo: este es el primer archivo de pruebas.
class LicenseAndInternetTimeCacheTest {

    private val day = 24L * 60L * 60L * 1000L
    private val hour = 60L * 60L * 1000L

    @Test
    fun license_sinFechaGuardada_preguntaAlServidor() {
        assertTrue(ActivationApi.shouldRefreshLicenseStatus(0L, 0L, 1_000L))
    }

    @Test
    fun license_fechaLejanaYConsultaReciente_noPregunta() {
        val now = 1_700_000_000_000L
        val expiry = now + 30 * day
        assertFalse(ActivationApi.shouldRefreshLicenseStatus(expiry, now - hour, now))
    }

    @Test
    fun license_consultaDeHaceMasDe24Horas_pregunta() {
        val now = 1_700_000_000_000L
        val expiry = now + 30 * day
        assertTrue(ActivationApi.shouldRefreshLicenseStatus(expiry, now - 25 * hour, now))
    }

    @Test
    fun license_venceEnMenosDe2Dias_preguntaAunqueLaConsultaSeaReciente() {
        val now = 1_700_000_000_000L
        val expiry = now + day
        assertTrue(ActivationApi.shouldRefreshLicenseStatus(expiry, now - hour, now))
    }

    @Test
    fun license_yaVencida_pregunta() {
        val now = 1_700_000_000_000L
        assertTrue(ActivationApi.shouldRefreshLicenseStatus(now - hour, now - hour, now))
    }

    @Test
    fun license_relojDelTelefonoRetrocedio_pregunta() {
        val now = 1_700_000_000_000L
        val expiry = now + 30 * day
        assertTrue(ActivationApi.shouldRefreshLicenseStatus(expiry, now + hour, now))
    }

    @Test
    fun license_fechaDelServidorSeEntiende() {
        val millis = ActivationApi.parseLicenseExpiryMillis("2026-12-16T00:00:00.000Z")
        assertTrue(millis > 0L)
        assertEquals(0L, ActivationApi.parseLicenseExpiryMillis(""))
        assertEquals(0L, ActivationApi.parseLicenseExpiryMillis("no-es-una-fecha"))
    }

    @Test
    fun internetTime_baseReciente_calculaConRelojDelTelefono() {
        val base = 1_700_000_000_000L
        val cached = InternetTimeCache.cachedNowMillis(base, 10_000L, base, 70_000L, base + 60_000L)
        assertEquals(base + 60_000L, cached)
    }

    @Test
    fun internetTime_masDe12Horas_vuelveAPedir() {
        val base = 1_700_000_000_000L
        assertNull(InternetTimeCache.cachedNowMillis(base, 10_000L, base, 10_000L + 13 * hour, base + 13 * hour))
    }

    @Test
    fun internetTime_cambioLaHoraDelTelefono_vuelveAPedir() {
        val base = 1_700_000_000_000L
        // El teléfono avanzó 10 minutos de golpe: no fiarse de la base guardada.
        assertNull(InternetTimeCache.cachedNowMillis(base, 10_000L, base, 70_000L, base + 10 * 60_000L))
    }

    @Test
    fun internetTime_reinicioDelTelefono_vuelveAPedir() {
        val base = 1_700_000_000_000L
        assertNull(InternetTimeCache.cachedNowMillis(base, 9_000_000L, base, 5_000L, base + 60_000L))
    }

    // F-08: la hora verificada envejece con el reloj que no se puede atrasar.

    @Test
    fun trustedTime_baseReciente_envejeceConRelojQueNoSeAtrasa() {
        val base = 1_700_000_000_000L
        assertEquals(base + 60_000L, ActivationApi.trustedNowMillis(base, 10_000L, 70_000L))
    }

    @Test
    fun trustedTime_masDe24Horas_noVale() {
        val base = 1_700_000_000_000L
        assertNull(ActivationApi.trustedNowMillis(base, 10_000L, 10_000L + 25 * hour))
    }

    @Test
    fun trustedTime_reinicioDelTelefono_noVale() {
        val base = 1_700_000_000_000L
        assertNull(ActivationApi.trustedNowMillis(base, 9_000_000L, 5_000L))
    }

    @Test
    fun trustedTime_sinBase_noVale() {
        assertNull(ActivationApi.trustedNowMillis(0L, 10_000L, 70_000L))
    }

    // F-08 / M43: la puerta se abre con el último estado verificado de licencia vigente.
    // Con hora confiable, la fecha además debe ser posterior a esa hora; sin hora
    // confiable no se bloquea solo por eso. La función pura no recibe el reloj del
    // teléfono: atrasarlo no cambia nada.

    private fun licenseJson(active: Boolean, expired: Boolean, expiresAt: String) = JSONObject()
        .put("ok", true).put("active", active).put("expired", expired).put("expires_at", expiresAt)

    @Test
    fun puerta_conInternetYLicenciaVigente_entra() {
        val now = 1_700_000_000_000L
        assertTrue(ActivationApi.gateAllowsLicense(now, licenseJson(true, false, "2026-12-16T00:00:00.000Z")))
    }

    @Test
    fun puerta_conInternetYLicenciaVencida_noEntra() {
        val now = 1_700_000_000_000L
        assertFalse(ActivationApi.gateAllowsLicense(now, licenseJson(false, true, "2023-01-01T00:00:00.000Z")))
    }

    @Test
    fun puerta_sinInternetConVerificacionGuardadaVigente_entra() {
        // La hora confiable es la última verificada (sin internet en este momento).
        val verifiedNow = 1_700_000_000_000L
        assertTrue(ActivationApi.gateAllowsLicense(verifiedNow, licenseJson(true, false, "2026-12-16T00:00:00.000Z")))
    }

    @Test
    fun puerta_sinInternetSinVerificacionGuardada_entraSiElUltimoEstadoDiceActiva() {
        // M43: sin hora verificada ya no se bloquea solo por eso: manda el último
        // estado verificado (activo y no vencido). Sin estado, sigue sin entrar.
        val status = licenseJson(true, false, "2026-12-16T00:00:00.000Z")
        assertTrue(ActivationApi.gateAllowsLicense(null, status))
        assertFalse(ActivationApi.gateAllowsLicense(null, licenseJson(false, true, "2023-01-01T00:00:00.000Z")))
        assertFalse(ActivationApi.gateAllowsLicense(1_700_000_000_000L, null))
        assertFalse(ActivationApi.gateAllowsLicense(null, null))
    }

    @Test
    fun puerta_servidorDiceNoActiva_noEntraAunqueLaFechaNoHayaVencido() {
        val now = 1_700_000_000_000L
        assertFalse(ActivationApi.gateAllowsLicense(now, licenseJson(false, false, "2026-12-16T00:00:00.000Z")))
    }

    @Test
    fun puerta_fechaYaPasadaSegunHoraConfiable_noEntraAunqueDigaActiva() {
        val now = 1_700_000_000_000L
        assertFalse(ActivationApi.gateAllowsLicense(now, licenseJson(true, false, "2023-01-01T00:00:00.000Z")))
    }

    @Test
    fun puerta_relojAtrasadoConLicenciaVencida_noEntra() {
        // Reloj atrasado 1 mes: la hora que manda es la de internet (o la última
        // verificada), no el reloj. Con la licencia ya vencida a esa hora, no entra.
        val trustedNow = 1_700_000_000_000L
        assertFalse(ActivationApi.gateAllowsLicense(trustedNow, licenseJson(false, true, "2023-01-01T00:00:00.000Z")))
    }
}
