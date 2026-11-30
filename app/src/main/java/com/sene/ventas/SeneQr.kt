package com.sene.ventas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Conexión SENE por código QR (diseño técnico 2026-11-29).
 *
 * Un QR por cliente, en dos capas:
 * - Capa externa (texto plano): la lee el Muse del cliente sin llave.
 * - Capa interna (AES-256-GCM): solo la abre SENE VENTAS en el teléfono
 *   del cliente, con la llave derivada de su propio installationId.
 *
 * Texto del QR: "SENE1." + base64url del JSON externo.
 * Llave: K = SHA-256("SENE-QR-v1|" + installationId).
 * AAD: "SENE-QR-v1:" + installationId. IV de 12 bytes; enc = IV || cifrado || tag.
 *
 * La clave compartida (sharedKey) se transporta tal cual la genera
 * ReportCrypto.newKey: 32 bytes aleatorios en base64url sin relleno (43 caracteres).
 * Aquí no se reinterpreta: se guarda con ReportCrypto.saveKey.
 *
 * Todo lo de este archivo es lógica pura salvo decodeQrImage (galería).
 * Las funciones de cifrado y validación no usan APIs de Android, para que
 * las pruebas unitarias las cubran en la JVM.
 *
 * validateForTransfer: para traspaso a un teléfono nuevo (desde
 * "YA SOY CLIENTE SENE"). No exige el installationId propio — el QR es
 * del teléfono viejo, así que la capa interna se descifra con la llave
 * derivada del installationId DEL QR — y no valida vigencia: por orden
 * del usuario el QR no caduca.
 */
object SeneQr {
    const val PREFIX = "SENE1."
    const val KEY_LABEL = "SENE-QR-v1"
    const val KIND = "sene-connect"

    private val FOLIO_RE = Regex("^SENE-[A-Z0-9-]{8,40}$")
    private val CODE_RE = Regex("^[A-HJ-NP-Z2-9]{10}$")
    private const val MAX_EXP_SECONDS = 4102444800L // año 2100: un exp mayor es inválido.

    class QrException(message: String) : Exception(message)

    data class Outer(
        val business: String,
        val expiresAtSeconds: Long,
        val installationId: String,
        val museReadToken: String,
        val enc: String
    )

    data class Inner(
        val folio: String,
        val code: String,
        val ingestToken: String,
        val sharedKey: String
    )

    data class Connection(
        val business: String,
        val expiresAtSeconds: Long,
        val installationId: String,
        val museReadToken: String,
        val folio: String,
        val code: String,
        val ingestToken: String,
        val sharedKey: String
    )

    // Base64 URL-safe sin relleno, en Kotlin puro (java.util.Base64 exige API 26
    // y android.util.Base64 no existe en las pruebas unitarias de la JVM).
    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun b64urlEncode(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            out.append(B64_ALPHABET[b0 shr 2])
            out.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (b1 shr 4)])
            if (i + 1 < bytes.size) out.append(B64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 shr 6)])
            if (i + 2 < bytes.size) out.append(B64_ALPHABET[b2 and 0x3F])
            i += 3
        }
        return out.toString()
    }

    fun b64urlDecode(s: String): ByteArray {
        val clean = s.trim()
        if (clean.isEmpty()) return ByteArray(0)
        val table = IntArray(128) { -1 }
        B64_ALPHABET.forEachIndexed { index, c -> table[c.code] = index }
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        if (padded.length % 4 != 0) throw IllegalArgumentException("Base64 inválido")
        val out = ByteArray(padded.length / 4 * 3)
        var outPos = 0
        var i = 0
        while (i < padded.length) {
            val c0 = table[padded[i].code]
            val c1 = table[padded[i + 1].code]
            val c2 = if (padded[i + 2] == '=') -1 else table[padded[i + 2].code]
            val c3 = if (padded[i + 3] == '=') -1 else table[padded[i + 3].code]
            if (c0 < 0 || c1 < 0 || (padded[i + 2] != '=' && c2 < 0) || (padded[i + 3] != '=' && c3 < 0)) {
                throw IllegalArgumentException("Base64 inválido")
            }
            out[outPos++] = ((c0 shl 2) or (c1 shr 4)).toByte()
            if (c2 >= 0) out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 shr 2)).toByte()
            if (c3 >= 0) out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
            i += 4
        }
        return out.copyOf(outPos)
    }

    fun deriveKey(installationId: String): ByteArray =
        MessageDigest.getInstance("SHA-256")
            .digest("$KEY_LABEL|$installationId".toByteArray(Charsets.UTF_8))

    /**
     * Descifra la capa interna y devuelve el JSON en texto, sin interpretarlo.
     * Lanza QrException si el QR está dañado o no es para este teléfono.
     */
    fun decryptInnerToString(enc: String, installationId: String): String {
        val blob = try {
            b64urlDecode(enc)
        } catch (_: Exception) {
            throw QrException("QR dañado o inválido.")
        }
        if (blob.size <= 12 + 16) throw QrException("QR dañado o inválido.")
        val iv = blob.copyOfRange(0, 12)
        val cipherText = blob.copyOfRange(12, blob.size)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(deriveKey(installationId), "AES"),
                GCMParameterSpec(128, iv)
            )
            cipher.updateAAD("$KEY_LABEL:$installationId".toByteArray(Charsets.UTF_8))
            cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            throw QrException("QR dañado o inválido.")
        }
    }

    /** Lee la capa externa. No verifica vigencia ni teléfono: eso lo hace validate. */
    fun parseOuter(text: String): Outer {
        val clean = text.trim()
        if (!clean.startsWith(PREFIX)) throw QrException("Este QR no es de SENE.")
        val json = try {
            JSONObject(String(b64urlDecode(clean.removePrefix(PREFIX)), Charsets.UTF_8))
        } catch (_: Exception) {
            throw QrException("QR dañado o inválido.")
        }
        if (json.optInt("v", -1) != 1) throw QrException("Este QR es de otra versión de SENE.")
        if (json.optString("kind") != KIND) throw QrException("Este QR no es de conexión SENE.")
        val business = json.optString("business")
        val exp = json.optLong("exp", 0L)
        val installationId = json.optString("installationId")
        val museReadToken = json.optString("museReadToken")
        val enc = json.optString("enc")
        if (business.isBlank() || exp <= 0L || exp > MAX_EXP_SECONDS || installationId.isBlank() ||
            museReadToken.isBlank() || enc.isBlank()
        ) {
            throw QrException("QR incompleto o inválido.")
        }
        return Outer(business, exp, installationId, museReadToken, enc)
    }

    fun parseInner(jsonText: String): Inner {
        val json = try {
            JSONObject(jsonText)
        } catch (_: Exception) {
            throw QrException("QR dañado o inválido.")
        }
        val folio = json.optString("folio")
        val code = json.optString("code")
        val ingestToken = json.optString("ingestToken")
        val sharedKey = json.optString("sharedKey")
        if (!FOLIO_RE.matches(folio)) throw QrException("QR dañado o inválido.")
        if (!CODE_RE.matches(code)) throw QrException("QR dañado o inválido.")
        if (ingestToken.length < 40) throw QrException("QR dañado o inválido.")
        if (sharedKey.length < 8 || sharedKey.length > 256) throw QrException("QR dañado o inválido.")
        return Inner(folio, code, ingestToken, sharedKey)
    }

    /**
     * Valida un texto de QR completo contra este teléfono y devuelve la conexión.
     * Verifica prefijo, vigencia (exp en segundos Unix) y que el installationId
     * del QR sea el de este teléfono; luego descifra la capa interna.
     */
    fun validate(text: String, myInstallationId: String, nowMillis: Long): Connection {
        val outer = parseOuter(text)
        if (outer.expiresAtSeconds * 1000L <= nowMillis) {
            throw QrException("Este QR ya venció. Pide uno nuevo.")
        }
        if (outer.installationId != myInstallationId) {
            throw QrException("Este QR no es para este teléfono.")
        }
        val inner = parseInner(decryptInnerToString(outer.enc, myInstallationId))
        return Connection(
            outer.business, outer.expiresAtSeconds, outer.installationId,
            outer.museReadToken, inner.folio, inner.code, inner.ingestToken, inner.sharedKey
        )
    }

    /**
     * Valida un QR para traspaso a un teléfono NUEVO (desde "YA SOY CLIENTE SENE").
     * A diferencia de validate():
     * - NO exige que el installationId del QR sea el de este teléfono: el QR
     *   se hizo para el teléfono viejo. La capa interna se descifra con la
     *   llave derivada del installationId DEL QR (que viene en texto plano).
     * - NO valida vigencia: por orden del usuario el QR no caduca.
     * Solo verifica prefijo, versión y tipo, y que la capa interna descifre
     * bien con la llave del QR. El folio y el código los verifica el servidor
     * en /account/device/transfer.
     */
    fun validateForTransfer(text: String): Connection {
        val outer = parseOuter(text)
        val inner = parseInner(decryptInnerToString(outer.enc, outer.installationId))
        return Connection(
            outer.business, outer.expiresAtSeconds, outer.installationId,
            outer.museReadToken, inner.folio, inner.code, inner.ingestToken, inner.sharedKey
        )
    }

    /**
     * Lee un QR de una imagen (galería o compartido por WhatsApp).
     * Devuelve el texto del QR o null si no hay ningún QR legible.
     */
    fun decodeQrImage(context: Context, uri: Uri): String? {
        val original = loadBitmap(context, uri) ?: return null
        try {
            decodeBitmap(original)?.let { return it }
            for (degrees in floatArrayOf(90f, 180f, 270f)) {
                val rotated = rotateBitmap(original, degrees)
                try {
                    decodeBitmap(rotated)?.let { return it }
                } finally {
                    rotated.recycle()
                }
            }
            return null
        } finally {
            original.recycle()
        }
    }

    private fun loadBitmap(context: Context, uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxSide / sample > 1600) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeBitmap(bitmap: Bitmap): String? {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            val result = QRCodeReader().decode(
                BinaryBitmap(HybridBinarizer(source)),
                mapOf(DecodeHintType.TRY_HARDER to true)
            )
            result?.text?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun rotateBitmap(source: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }
}
