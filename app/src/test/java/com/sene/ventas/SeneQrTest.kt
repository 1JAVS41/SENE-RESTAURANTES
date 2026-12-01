package com.sene.ventas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Pruebas del QR de conexión SENE (lógica pura, sin teléfono ni red).
// El vector principal es un QR REAL generado por el prototipo de Python
// (datos de ejemplo, nada real): prueba que lo que cifra el generador
// lo descifra la app, con la misma llave, AAD e IV.
class SeneQrTest {

    private val installationId = "11111111-2222-3333-4444-555555555555"
    private val otherInstallationId = "99999999-8888-7777-6666-555555555555"

    // QR completo generado por el prototipo (630 caracteres).
    private val qrText = "SENE1.eyJ2IjoxLCJraW5kIjoic2VuZS1jb25uZWN0IiwiYnVzaW5lc3MiOiJUSUVOREEgRUpFTVBMTyIsImV4cCI6MTc5NjA4MzIwMCwiaW5zdGFsbGF0aW9uSWQiOiIxMTExMTExMS0yMjIyLTMzMzMtNDQ0NC01NTU1NTU1NTU1NTUiLCJtdXNlUmVhZFRva2VuIjoiVEVTVFRFU1RURVNUVEVTVFRFU1RURVNUVEVTVFRFU1RURVNUVEVTVFRFUyIsImVuYyI6IlVrV3l4Ul9yZWlyaUd4ZjN3d3ROWktGZUpnM1U1NERDMUt1bklJY1QteGdCUlQ3ZFhIWnduUkoyWksyNlUwdkNrZDFWNWU3R0pGc1dPTkxFMVJJSTJ6UDhsVkJIVU1WMEJ0WWVWbGx1SVVXcVQ1R1lLbHlBUTJUREdFcGIzWktIUWlUcm9tM2NEaDhlanVWeV9qSjFrLURoVVM4by1tSmIzUlAwcW5oNGZjZ2tDWERRZDI5RVBwYzBUWXJldW9xUkVUdF9sWXV5V0t2cTN4LW5GUUdwdW5kTUFvV0lHUi04ay1YTlNkeExNd083TWZLWWZGSEZyVGxHNVJ2M1I5UndFN2xEYzJfYi1oYyJ9"

    // Capa interna cifrada del mismo QR (base64url de IV || cifrado || tag).
    private val enc = "UkWyxR_reiriGxf3wwtNZKFeJg3U54DC1KunIIcT-xgBRT7dXHZwnRJ2ZK26U0vCkd1V5e7GJFsWONLE1RII2zP8lVBHUMV0BtYeVlluIUWqT5GYKlyAQ2TDGEpb3ZKHQiTrom3cDh8ejuVy_jJ1k-DhUS8o-mJb3RP0qnh4fcgkCXDQd29EPpc0TYreuoqRETt_lYuyWKvq3x-nFQGpundMAoWIGR-8k-XNSdxLMwO7MfKYfFHFrTlG5Rv3R9RwE7lDc2_b-hc"

    // Texto plano de la capa interna del mismo QR.
    private val innerJson =
        "{\"folio\":\"SENE-20261129-EJEMPLO\",\"code\":\"AB23CD45EF\"," +
            "\"ingestToken\":\"FAKEFAKEFAKEFAKEFAKEFAKEFAKEFAKEFAKEFAKEFAK\"," +
            "\"sharedKey\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}"

    // Reconstruye el QR del prototipo sin el campo exp en la capa externa:
    // el QR no caduca, así que la capa externa ya no lo necesita.
    private fun qrSinExp(): String {
        val outer = JSONObject(String(SeneQr.b64urlDecode(qrText.removePrefix(SeneQr.PREFIX)), Charsets.UTF_8))
        outer.remove("exp")
        return SeneQr.PREFIX + SeneQr.b64urlEncode(outer.toString().toByteArray(Charsets.UTF_8))
    }

    @Test
    fun qrDelPrototipo_seValidaYDescifra() {
        val conn = SeneQr.validate(qrText)
        assertEquals("TIENDA EJEMPLO", conn.business)
        assertEquals("SENE-20261129-EJEMPLO", conn.folio)
        assertEquals("AB23CD45EF", conn.code)
        assertEquals(installationId, conn.installationId)
        assertEquals(43, conn.museReadToken.length)
        assertEquals(43, conn.ingestToken.length)
        assertEquals(44, conn.sharedKey.length)
    }

    @Test
    fun capaInternaDelPrototipo_seDescifraExacta() {
        assertEquals(innerJson, SeneQr.decryptInnerToString(enc, installationId))
    }

    @Test
    fun qrSinCampoExp_seValida() {
        // El QR no caduca: un QR sin campo exp en la capa externa se acepta.
        val conn = SeneQr.validate(qrSinExp())
        assertEquals("TIENDA EJEMPLO", conn.business)
        assertEquals("SENE-20261129-EJEMPLO", conn.folio)
        assertEquals("AB23CD45EF", conn.code)
    }

    // Un solo QR sirve para todo (orden del dueño, 2026-11-30): la app ya
    // no rechaza el QR porque su installationId no sea el de este teléfono.
    // El QR se lee igual; el que decide si todo es correcto es el servidor.
    @Test
    fun qrDeOtroTelefono_seLeeElServidorDecide() {
        val conn = SeneQr.validate(qrText)
        assertEquals("TIENDA EJEMPLO", conn.business)
        assertEquals("SENE-20261129-EJEMPLO", conn.folio)
        assertEquals("AB23CD45EF", conn.code)
        assertEquals(installationId, conn.installationId)
    }

    // Modo traspaso (teléfono nuevo): el QR es del teléfono viejo, así que
    // no se exige que su installationId coincida con este teléfono.
    @Test
    fun qrDeTraspaso_seValidaEnTelefonoNuevo() {
        val conn = SeneQr.validateForTransfer(qrText)
        assertEquals("TIENDA EJEMPLO", conn.business)
        assertEquals("SENE-20261129-EJEMPLO", conn.folio)
        assertEquals("AB23CD45EF", conn.code)
        assertEquals(installationId, conn.installationId)
    }

    @Test
    fun qrDeTraspaso_sinCampoExp_seValida() {
        // El QR no caduca: sin campo exp en la capa externa también se acepta en traspaso.
        val conn = SeneQr.validateForTransfer(qrSinExp())
        assertEquals("SENE-20261129-EJEMPLO", conn.folio)
    }

    @Test
    fun qrDeTraspaso_sinPrefijo_seRechaza() {
        assertThrows(SeneQr.QrException::class.java) {
            SeneQr.validateForTransfer("Hola, esto no es un QR de SENE.")
        }
    }

    @Test
    fun qrDeTraspaso_conCapaInternaAlterada_seRechaza() {
        val tamperedEnc = enc.substring(0, 50) +
            (if (enc[50] == 'A') 'B' else 'A') + enc.substring(51)
        val outer = JSONObject(String(SeneQr.b64urlDecode(qrText.removePrefix(SeneQr.PREFIX)), Charsets.UTF_8))
        outer.put("enc", tamperedEnc)
        val tamperedQr = SeneQr.PREFIX + SeneQr.b64urlEncode(outer.toString().toByteArray(Charsets.UTF_8))
        assertThrows(SeneQr.QrException::class.java) {
            SeneQr.validateForTransfer(tamperedQr)
        }
    }

    @Test
    fun qrSinPrefijo_seRechaza() {
        assertThrows(SeneQr.QrException::class.java) {
            SeneQr.validate("Hola, esto no es un QR de SENE.")
        }
    }

    @Test
    fun qrConCapaInternaAlterada_seRechaza() {
        // Cambia un solo carácter de la capa cifrada y rearma el QR.
        val tamperedEnc = enc.substring(0, 50) +
            (if (enc[50] == 'A') 'B' else 'A') + enc.substring(51)
        val outer = JSONObject(String(SeneQr.b64urlDecode(qrText.removePrefix(SeneQr.PREFIX)), Charsets.UTF_8))
        outer.put("enc", tamperedEnc)
        val tamperedQr = SeneQr.PREFIX + SeneQr.b64urlEncode(outer.toString().toByteArray(Charsets.UTF_8))
        assertThrows(SeneQr.QrException::class.java) {
            SeneQr.validate(tamperedQr)
        }
    }

    @Test
    fun base64url_idaYVuelta() {
        val cases = listOf(
            ByteArray(0),
            byteArrayOf(0),
            byteArrayOf(1, 2),
            byteArrayOf(1, 2, 3),
            ByteArray(32) { (it * 7 + 3).toByte() },
            ByteArray(200) { (it * 13 + 1).toByte() }
        )
        for (bytes in cases) {
            val encoded = SeneQr.b64urlEncode(bytes)
            assertTrue(!encoded.contains("=") && !encoded.contains("+") && !encoded.contains("/"))
            val decoded = SeneQr.b64urlDecode(encoded)
            assertEquals(bytes.size, decoded.size)
            for (i in bytes.indices) assertEquals(bytes[i], decoded[i])
        }
    }

    @Test
    fun llaveDerivada_esSha256DeLaEtiquetaMasInstalacion() {
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest("SENE-QR-v1|$installationId".toByteArray(Charsets.UTF_8))
        val actual = SeneQr.deriveKey(installationId)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i])
    }

    @Test
    fun cifradoConLaMismaLlave_loDescifraSeneQr() {
        val plain = "{\"folio\":\"SENE-20261129-XXXXXX\",\"code\":\"AB23CD45EF\",\"ingestToken\":\"TOKENDEPRUEBADE43CARACTERES1234567890ABC\",\"sharedKey\":\"CLAVEDEPRUEBA\"}"
        val key = SeneQr.deriveKey(installationId)
        val iv = ByteArray(12) { (it + 5).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, iv)
        )
        cipher.updateAAD("SENE-QR-v1:$installationId".toByteArray(Charsets.UTF_8))
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val encoded = SeneQr.b64urlEncode(iv + cipherText)
        assertEquals(plain, SeneQr.decryptInnerToString(encoded, installationId))
    }

    @Test
    fun cifradoConOtraLlave_noLoDescifraSeneQr() {
        val plain = "{\"folio\":\"SENE-20261129-XXXXXX\",\"code\":\"AB23CD45EF\"}"
        val key = SeneQr.deriveKey(otherInstallationId)
        val iv = ByteArray(12) { (it + 5).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, iv)
        )
        cipher.updateAAD("SENE-QR-v1:$otherInstallationId".toByteArray(Charsets.UTF_8))
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val encoded = SeneQr.b64urlEncode(iv + cipherText)
        assertThrows(SeneQr.QrException::class.java) {
            SeneQr.decryptInnerToString(encoded, installationId)
        }
    }
}
