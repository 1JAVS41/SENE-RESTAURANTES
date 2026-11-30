package com.sene.ventas

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Conexión SENE por código QR (diseño técnico 2026-11-29).
 *
 * El cliente escanea UNA vez el QR que le llegó por WhatsApp y la app:
 * 1. Verifica que el QR sea de SENE, no esté vencido y sea para este teléfono.
 * 2. Descifra la capa interna y activa la licencia con folio + código,
 *    llamando al /redeem que ya existe (sin cambios en el servidor).
 * 3. Guarda la clave de Muse y la clave compartida, sin escribir nada a mano.
 * 4. Ofrece "PASAR A SENEADMIN" para mandarle los datos a SeneAdmin.
 *
 * El QR se puede leer con la cámara o desde una imagen de la galería
 * (también llega por "compartir" desde WhatsApp, porque el QR está en
 * este mismo teléfono). Esta pantalla NO exige licencia activa para
 * abrirse: el QR es justamente lo que activa la licencia.
 *
 * Modo traspaso (EXTRA_MODE = MODE_TRANSFER, desde "YA SOY CLIENTE SENE"):
 * el QR se hizo para el teléfono viejo, así que NO se exige que su
 * installationId coincida con este teléfono y NO se valida vigencia
 * (por orden del usuario el QR no caduca). El folio y el código del QR
 * se usan con el endpoint de traspaso que ya existe. Los tokens del QR
 * viejo pertenecen a la instalación vieja y NO se guardan: después del
 * traspaso la conexión de Muse se recrea con un QR nuevo del dueño.
 */
class QrConnectActivity : Activity() {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun panel() = GradientDrawable().apply {
        setColor(0xFFFFFFFF.toInt())
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), 0xFFDCE3F0.toInt())
    }

    private fun action(label: String, primary: Boolean = true, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        minHeight = dp(54)
        setTextColor(if (primary) -1 else 0xFF24447C.toInt())
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            if (primary) intArrayOf(0xFF315BA5.toInt(), 0xFF173C7B.toInt())
            else intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())
        ).apply {
            cornerRadius = dp(13).toFloat()
            if (!primary) setStroke(dp(1), 0xFFD5DEEF.toInt())
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7); bottomMargin = dp(7) }
        setOnClickListener { click() }
    }

    private fun section(titleText: String) = TextView(this).apply {
        text = titleText
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(0xFF24447C.toInt())
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun body(textValue: String, bold: Boolean = false) = TextView(this).apply {
        text = textValue
        textSize = 15f
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setTextColor(0xFF17213D.toInt())
        setPadding(dp(2), dp(2), dp(2), dp(2))
    }

    private fun note(textValue: String) = TextView(this).apply {
        text = textValue
        textSize = 14f
        setTextColor(0xFF53627E.toInt())
        setPadding(dp(2), dp(6), dp(2), dp(2))
    }

    private lateinit var content: LinearLayout
    private var connection: SeneQr.Connection? = null
    private var isTransfer = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isTransfer = intent?.getStringExtra(EXTRA_MODE) == MODE_TRANSFER
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(26))
            setBackgroundColor(0xFFF3F6FC.toInt())
        }
        content.addView(TextView(this).apply {
            text = if (isTransfer) "INICIAR SESIÓN CON QR" else "CONECTAR CON QR"
            textSize = 25f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(0xFF173C7B.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
        })
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        setContentView(scroll)
        drawMain()
        // Llegada por "compartir" desde WhatsApp con la imagen del QR.
        if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val sharedUri: Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)
            if (sharedUri != null) processImageUri(sharedUri)
        }
    }

    private fun drawMain() {
        while (content.childCount > 1) content.removeViewAt(1)
        if (isTransfer) {
            content.addView(body("Escanea el código QR que te mandó el dueño por WhatsApp. Con ese QR se transfiere tu licencia a este teléfono, sin escribir nada a mano."))
            content.addView(note("El teléfono anterior perderá el acceso. Tu suscripción y fecha de vencimiento se conservan."))
        } else {
            content.addView(body("Escanea el código QR que te llegó por WhatsApp. Con ese QR se activa tu licencia, se conecta tu Muse y se vincula SeneAdmin, sin escribir nada a mano."))
        }
        content.addView(section("1. Lee el QR"))
        content.addView(action("ESCANEAR CON LA CÁMARA") { startCameraScan() })
        content.addView(action("ELEGIR IMAGEN DE LA GALERÍA", false) { pickFromGallery() })
        content.addView(note("Si el QR te llegó por WhatsApp a este mismo teléfono, elige la imagen de la galería o compártela directamente a SENE VENTAS."))
        if (isTransfer) {
            content.addView(section("2. Transfiere"))
            content.addView(body("Al leer el QR verás de qué negocio es y podrás transferir tu licencia a este teléfono."))
        } else {
            content.addView(section("2. Activa y conecta"))
            content.addView(body("Al leer el QR verás de qué negocio es y podrás activar todo de una vez."))
        }
        content.addView(action("VOLVER", false) { finish() })
    }

    private fun showWorking(message: String) {
        while (content.childCount > 1) content.removeViewAt(1)
        content.addView(body(message))
    }

    // La cámara se abre directo con ScanActivity (sin el candado de licencia
    // de openScanner): el QR es justamente lo que activa la licencia.
    private fun startCameraScan() {
        try {
            startActivityForResult(Intent(this, ScanActivity::class.java), CAMERA_QR_REQUEST)
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudo abrir la cámara.", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickFromGallery() {
        try {
            startActivityForResult(
                Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" },
                GALLERY_QR_REQUEST
            )
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudo abrir la galería.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            CAMERA_QR_REQUEST -> {
                val codes = data?.getStringArrayListExtra(SCAN_CODES).orEmpty()
                val qr = codes.firstOrNull { it.trim().startsWith(SeneQr.PREFIX) }
                if (qr == null) {
                    AlertDialog.Builder(this).setTitle("No se encontró el QR")
                        .setMessage("No se detectó ningún código QR de SENE. Enfoca el QR y presiona VOLVER para revisarlo, o elige la imagen de la galería.")
                        .setPositiveButton("ENTENDIDO", null).show()
                } else {
                    processQrText(qr)
                }
            }
            GALLERY_QR_REQUEST -> {
                val uri = data?.data
                if (uri == null) {
                    Toast.makeText(this, "No se eligió ninguna imagen.", Toast.LENGTH_SHORT).show()
                } else {
                    processImageUri(uri)
                }
            }
            SENEADMIN_REQUEST -> {
                Toast.makeText(this, "Datos enviados a SeneAdmin.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun processImageUri(uri: Uri) {
        showWorking("Leyendo la imagen…")
        Thread {
            val text = try {
                SeneQr.decodeQrImage(this, uri)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (text == null) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se encontró el QR")
                        .setMessage("No se pudo leer ningún código QR de esa imagen. Revisa que la imagen sea el QR completo y no esté cortada.")
                        .setPositiveButton("ENTENDIDO", null).show()
                } else {
                    processQrText(text)
                }
            }
        }.start()
    }

    private fun processQrText(text: String) {
        showWorking("Revisando el código QR…")
        Thread {
            val result = try {
                // En traspaso el QR es del teléfono viejo: no se exige su
                // installationId ni se valida vigencia (el QR no caduca).
                val conn = if (isTransfer) SeneQr.validateForTransfer(text) else {
                    val myId = ActivationApi.installationId(this)
                    SeneQr.validate(text, myId, System.currentTimeMillis())
                }
                Result.success(conn)
            } catch (e: SeneQr.QrException) {
                Result.failure<SeneQr.Connection>(e)
            } catch (_: Exception) {
                Result.failure<SeneQr.Connection>(SeneQr.QrException("QR dañado o inválido."))
            }
            runOnUiThread {
                result.fold(
                    onSuccess = { confirmAndActivate(it) },
                    onFailure = { error ->
                        drawMain()
                        AlertDialog.Builder(this).setTitle("No se pudo usar este QR")
                            .setMessage(error.message ?: "QR dañado o inválido.")
                            .setPositiveButton("ENTENDIDO", null).show()
                    }
                )
            }
        }.start()
    }

    private fun confirmAndActivate(conn: SeneQr.Connection) {
        if (isTransfer) {
            AlertDialog.Builder(this)
                .setTitle("QR DE ${conn.business}")
                .setMessage(
                    "Este QR es de tu negocio \"${conn.business}\".\n\n" +
                    "Al continuar, este teléfono sustituirá al anterior: el dispositivo anterior perderá el acceso. Tu suscripción y fecha de vencimiento se conservan.\n\n" +
                    "Tu Muse se conectará después: el dueño te mandará un QR nuevo para tu Muse en este teléfono."
                )
                .setPositiveButton("SÍ, TRANSFERIR") { _, _ -> activate(conn) }
                .setNegativeButton("CANCELAR", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("QR DE ${conn.business}")
                .setMessage("Este QR es de tu negocio \"${conn.business}\".\n\nAl continuar se activa tu licencia, se guarda tu clave de Muse y tu clave compartida, sin escribir nada a mano.")
                .setPositiveButton("ACTIVAR Y CONECTAR") { _, _ -> activate(conn) }
                .setNegativeButton("CANCELAR", null)
                .show()
        }
    }

    private fun activate(conn: SeneQr.Connection) {
        if (isTransfer) {
            transfer(conn)
            return
        }
        showWorking("Activando tu licencia…")
        Thread {
            val result = try {
                ActivationApi.redeem(this, conn.folio, conn.code)
            } catch (_: Exception) {
                org.json.JSONObject().put("ok", false)
                    .put("message", "No se pudo conectar con SERVER-SENE. Revisa tu conexión e inténtalo de nuevo.")
            }
            runOnUiThread {
                if (result.optBoolean("ok")) {
                    ActivationApi.saveActivationCredential(this, conn.folio, conn.code, result.optString("expires_at"))
                    ActivationApi.clearPending(this)
                    finishConnection(conn, result.optString("expires_at"), alreadyActive = false)
                } else if (result.optString("error") == "CODIGO_YA_UTILIZADO" &&
                    ActivationApi.savedActivationFolio(this).equals(conn.folio, ignoreCase = true)
                ) {
                    // El código ya se usó en este teléfono con este folio: la
                    // licencia ya estaba activada aquí; solo falta conectar.
                    finishConnection(conn, ActivationApi.savedLicenseExpiry(this), alreadyActive = true)
                } else {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se pudo activar")
                        .setMessage(redeemErrorMessage(result))
                        .setPositiveButton("ENTENDIDO", null).show()
                }
            }
        }.start()
    }

    // Traspaso a este teléfono nuevo: usa el folio y el código del QR con
    // el endpoint de traspaso que ya existe. Los tokens del QR viejo
    // (museReadToken, ingestToken) pertenecen a la instalación vieja y NO
    // se guardan: la conexión de Muse se recrea con un QR nuevo del dueño.
    private fun transfer(conn: SeneQr.Connection) {
        showWorking("Transfiriendo tu licencia a este teléfono…")
        Thread {
            val result = try {
                ActivationApi.transferAccountDevice(this, conn.folio, conn.code)
            } catch (_: Exception) {
                org.json.JSONObject().put("ok", false)
                    .put("message", "No se pudo conectar con SERVER-SENE. Revisa tu conexión e inténtalo de nuevo.")
            }
            // Después de transferir hay que confirmar con el servidor, igual
            // que en YA SOY CLIENTE SENE.
            val status = if (result.optBoolean("ok")) try {
                ActivationApi.subscriptionStatus(this)
            } catch (_: Exception) {
                null
            } else null
            runOnUiThread {
                if (result.optBoolean("ok") && status?.optBoolean("active") == true) {
                    getSharedPreferences("sene_account_transfer", MODE_PRIVATE).edit()
                        .putBoolean("linked_successfully", true).apply()
                    finishTransfer(status.optString("business_name", conn.business), status.optString("expires_at"))
                } else {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se pudo iniciar sesión")
                        .setMessage(transferErrorMessage(result))
                        .setPositiveButton("ENTENDIDO", null).show()
                }
            }
        }.start()
    }

    private fun finishTransfer(businessName: String, expiresAt: String) {
        while (content.childCount > 1) content.removeViewAt(1)
        content.addView(body("Inicio de sesión correcto.", true))
        content.addView(body("Este dispositivo quedó vinculado a $businessName. El dispositivo anterior perdió el acceso. Tu suscripción y fecha de vencimiento se conservaron."))
        if (expiresAt.isNotBlank()) {
            val dateText = try {
                SimpleDateFormat("dd/MM/yyyy", Locale("es", "MX"))
                    .format(Date(ActivationApi.parseLicenseExpiryMillis(expiresAt)))
            } catch (_: Exception) {
                expiresAt
            }
            content.addView(body("Licencia activa hasta $dateText"))
        }
        content.addView(section("Tu Muse en este teléfono"))
        content.addView(body("La conexión de Muse era del teléfono anterior. El dueño te mandará un QR nuevo para conectar tu Muse en este teléfono."))
        content.addView(action("VOLVER", false) { finish() })
    }

    private fun transferErrorMessage(result: org.json.JSONObject): String {
        val fromServer = result.optString("message")
        if (fromServer.isNotBlank()) return fromServer
        return when (result.optString("error")) {
            "CODIGO_INCORRECTO" -> "El código no coincide. Pide un QR nuevo al dueño."
            "CODIGO_BLOQUEADO" -> "Se agotaron los intentos permitidos. Contacta al responsable."
            "FOLIO_NO_ENCONTRADO" -> "No encontramos ese folio. Pide un QR nuevo al dueño."
            else -> "No se pudo transferir. Revisa tu conexión e inténtalo de nuevo, o pide un QR nuevo al dueño."
        }
    }

    private fun finishConnection(conn: SeneQr.Connection, expiresAt: String, alreadyActive: Boolean) {
        ActivationApi.saveMuseToken(this, conn.museReadToken)
        val keySaved = try {
            ReportCrypto.saveKey(this, conn.sharedKey)
        } catch (_: Exception) {
            false
        }
        connection = conn
        while (content.childCount > 1) content.removeViewAt(1)
        content.addView(body(if (alreadyActive) "Tu licencia ya estaba activada en este teléfono." else "Licencia activada.", true))
        if (expiresAt.isNotBlank()) {
            val dateText = try {
                SimpleDateFormat("dd/MM/yyyy", Locale("es", "MX"))
                    .format(Date(ActivationApi.parseLicenseExpiryMillis(expiresAt)))
            } catch (_: Exception) {
                expiresAt
            }
            content.addView(body("Licencia activa hasta $dateText"))
        }
        content.addView(body("Negocio: ${conn.business}", true))
        content.addView(section("Lo que quedó guardado"))
        content.addView(body("✓ Clave de Muse guardada."))
        if (keySaved) {
            content.addView(body("✓ Clave compartida guardada."))
        } else {
            content.addView(body("La clave compartida no se pudo guardar. Consérvala con el botón de abajo."))
            content.addView(note("Puedes generar otra en CAMBIAR CLAVE DE CIFRADO, en el menú de soy patrón."))
        }
        content.addView(section("Falta SeneAdmin"))
        content.addView(body("Pasa estos datos a SeneAdmin para que también quede conectado. No tienes que escribir nada."))
        content.addView(action("PASAR A SENEADMIN") { passToSeneAdmin() })
        content.addView(action("VOLVER", false) { finish() })
    }

    private fun passToSeneAdmin() {
        val conn = connection ?: return
        val intent = Intent().apply {
            component = ComponentName("com.sene.admin", "com.sene.admin.QrReceiveActivity")
            putExtra("installation_id", conn.installationId)
            putExtra("ingest_token", conn.ingestToken)
            putExtra("shared_key", conn.sharedKey)
        }
        try {
            startActivityForResult(intent, SENEADMIN_REQUEST)
        } catch (_: ActivityNotFoundException) {
            AlertDialog.Builder(this).setTitle("SeneAdmin no está instalado")
                .setMessage("Instala SeneAdmin en este teléfono y vuelve a tocar PASAR A SENEADMIN.")
                .setPositiveButton("ENTENDIDO", null).show()
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudo abrir SeneAdmin.", Toast.LENGTH_LONG).show()
        }
    }

    private fun redeemErrorMessage(result: org.json.JSONObject): String {
        val fromServer = result.optString("message")
        if (fromServer.isNotBlank()) return fromServer
        return when (result.optString("error")) {
            "CODIGO_INCORRECTO" -> "El código no coincide. Pide un QR nuevo."
            "CODIGO_BLOQUEADO" -> "Se agotaron los intentos permitidos. Contacta al responsable."
            "CODIGO_YA_UTILIZADO" -> "Este código ya fue utilizado."
            "CODIGO_INVALIDADO" -> "Este código fue invalidado al generarse una solicitud nueva."
            "DISPOSITIVO_NO_AUTORIZADO" -> "Este código pertenece a otro dispositivo."
            "FOLIO_NO_ENCONTRADO" -> "No encontramos ese folio. Pide un QR nuevo."
            else -> "No se pudo activar. Revisa tu conexión e inténtalo de nuevo."
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_TRANSFER = "transfer"
        private const val CAMERA_QR_REQUEST = 7419
        private const val GALLERY_QR_REQUEST = 7420
        private const val SENEADMIN_REQUEST = 7421
        private const val SCAN_CODES = "scan_codes"
    }
}
