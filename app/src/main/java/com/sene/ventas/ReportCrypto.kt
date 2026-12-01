package com.sene.ventas

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Protocolo compartido SENE VENTAS <-> SENE ADMIN, versión 1.
 * Formato: SENE-ADMIN-REPORT|1 + ID, WORKER, DATE, TIME, NUMBER, TYPE y KEY_ID,
 * seguidos por SALT, IV y DATA en Base64 URL-safe. Los metadatos forman parte
 * del AAD de AES-256-GCM; cualquier cambio invalida la autenticación.
 * DATA contiene el reporte completo en UTF-8. La clave se deriva con PBKDF2-HMAC-SHA256.
 */
object ReportCrypto {
    private const val PREFS = "sene_report_crypto_v1"
    private const val KEY_BLOB = "current_key_wrapped"
    private const val WRAP_ALIAS = "SENE_REPORT_KEY_WRAP_V1"
    private const val ITERATIONS = 210000
    private const val IV_SIZE = 12

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(WRAP_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun wrap(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP or Base64.URL_SAFE)
    }

    private fun unwrap(value: String): String {
        val packed = Base64.decode(value, Base64.NO_WRAP or Base64.URL_SAFE)
        require(packed.size > IV_SIZE + 16) { "La clave guardada está dañada" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, packed.copyOfRange(0, IV_SIZE)))
        return cipher.doFinal(packed.copyOfRange(IV_SIZE, packed.size)).toString(Charsets.UTF_8)
    }

    fun hasKey(c: Context): Boolean = !prefs(c).getString(KEY_BLOB, null).isNullOrBlank()

    @Synchronized fun saveKey(c: Context, value: String): Boolean {
        val clean = value.trim()
        if (clean.length < 8 || clean.length > 256) return false
        return try {
            val p = prefs(c)
            val oldBlob = p.getString(KEY_BLOB, null)
            val history = p.getStringSet("historical_keys_wrapped", emptySet())?.toMutableSet() ?: mutableSetOf()
            if (!oldBlob.isNullOrBlank() && unwrap(oldBlob) != clean) history.add(oldBlob)
            p.edit().putString(KEY_BLOB, wrap(clean))
                .putStringSet("historical_keys_wrapped", history).putBoolean("configured", true).commit()
        } catch (_: Exception) { false }
    }

    fun newKey(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun currentKey(c: Context): String {
        val blob = prefs(c).getString(KEY_BLOB, null) ?: throw IllegalStateException("Falta configurar la clave de cifrado")
        return unwrap(blob)
    }

    private fun derive(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }

    private fun b64(bytes: ByteArray) =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun keyId(passphrase: String): String =
        MessageDigest.getInstance("SHA-256").digest(passphrase.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }

    /** Reutiliza el mismo ID, número y mensaje cifrado cuando se reintenta el mismo evento. */
    @Synchronized fun prepare(c: Context, workerId: String, type: String, body: String, eventKey: String): String {
        val p = prefs(c)
        val cacheKey = "pending_" + eventKey
        p.getString(cacheKey, null)?.let { return it }

        val passphrase = currentKey(c)
        val reportId = UUID.randomUUID().toString()
        // El consecutivo se conserva por trabajador en el dispositivo; el UUID evita colisiones incluso entre dispositivos.
        val sequenceKey = "sequence_" + workerId
        val reportNumber = p.getLong(sequenceKey, 0L) + 1L
        if (!p.edit().putLong(sequenceKey, reportNumber).commit())
            throw IllegalStateException("No se pudo reservar el número del reporte")

        val now = Date()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(now)
        val safeWorker = b64(workerId.toByteArray(Charsets.UTF_8))
        val header = listOf("SENE-ADMIN-REPORT|1", "ID=$reportId", "WORKER=$safeWorker",
            "DATE=$date", "TIME=$time", "NUMBER=$reportNumber", "TYPE=$type",
            "KEY_ID=" + keyId(passphrase)).joinToString("\n")

        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(passphrase, salt))
        cipher.updateAAD(header.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(body.toByteArray(Charsets.UTF_8))
        val message = header + "\nSALT=" + b64(salt) + "\nIV=" + b64(cipher.iv) + "\nDATA=" + b64(encrypted)
        if (!p.edit().putString(cacheKey, message).commit())
            throw IllegalStateException("No se pudo guardar el identificador del reporte")
        return message
    }

    @Synchronized fun markSent(c: Context, eventKey: String) {
        prefs(c).edit().remove("pending_" + eventKey).commit()
    }
}

/** La clave de cifrado llega con el QR, nunca se escribe a mano.
 * Si falta la clave, se manda al usuario a escanear el QR en modo
 * recuperar clave: el QR viejo se lee sin exigir su installationId y la
 * clave se guarda solo si el servidor confirma la licencia en este
 * teléfono. */
object ReportKeySetup {
    fun ensureConfigured(activity: Activity, onComplete: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (ReportCrypto.hasKey(activity)) { onComplete(); return }
        AlertDialog.Builder(activity).setTitle("FALTA TU CLAVE DE CIFRADO")
            .setMessage("Para preparar reportes necesitas tu clave. Escanea el QR que te mandó el dueño: con ese QR se guarda tu clave, sin escribir nada.")
            .setPositiveButton("ESCANEAR QR") { _, _ -> activity.startActivity(Intent(activity, QrConnectActivity::class.java).putExtra(QrConnectActivity.EXTRA_MODE, QrConnectActivity.MODE_RECOVER_KEY)) }
            .setNegativeButton("CANCELAR", null).show()
    }
}
