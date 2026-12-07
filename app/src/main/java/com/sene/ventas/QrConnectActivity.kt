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
 * 1. Verifica que el QR sea de SENE y sea para este teléfono (el QR no caduca).
 * 2. Descifra la capa interna y activa la licencia con folio + código,
 *    llamando al /redeem que ya existe (sin cambios en el servidor).
 * 3. Guarda la clave de Muse y la clave compartida, sin escribir nada a mano.
 * 4. Le pasa los datos a SeneAdmin solo, sin tocar nada.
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
 * viejo: el QR son las llaves. Una vez que el servidor confirma el
 * traspaso, se guardan la clave compartida y la clave de Muse, para que
 * este mismo QR siga sirviendo en este teléfono. El teléfono anterior
 * pierde el acceso.
 *
 * Modo recuperar clave (EXTRA_MODE = MODE_RECOVER_KEY, desde el diálogo
 * "FALTA TU CLAVE DE CIFRADO"): la licencia ya está en este teléfono
 * pero faltan las claves. El QR viejo se lee como en traspaso (sin exigir
 * su installationId) y las claves se guardan solo si el servidor confirma
 * que la licencia está activa en este teléfono (/subscription/status).
 * No se activa nada y no se traspasa nada.
 *
 * Un solo QR sirve para todo (orden del dueño, 2026-11-30): la app nunca
 * rechaza el QR por su installationId; el servidor decide si todo es
 * correcto. El QR son las llaves: las claves se guardan siempre que el
 * servidor confirme (activación, traspaso o ya vinculado).
 */
class QrConnectActivity : Activity() {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun panel() = GradientDrawable().apply {
        setColor(0xFFFFFFFF.toInt())
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), SENE_BORDER)
    }

    private fun action(label: String, primary: Boolean = true, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        minHeight = dp(54)
        setTextColor(if (primary) -1 else GREEN_DARK)
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            if (primary) intArrayOf(GREEN_MAIN, GREEN_MAIN)
            else intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())
        ).apply {
            cornerRadius = dp(13).toFloat()
            if (!primary) setStroke(dp(1), SENE_BORDER)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7); bottomMargin = dp(7) }
        setOnClickListener { click() }
    }

    private fun section(titleText: String) = TextView(this).apply {
        text = titleText
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(GREEN_DARK)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun body(textValue: String, bold: Boolean = false) = TextView(this).apply {
        text = textValue
        textSize = 15f
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setTextColor(SENE_TEXT)
        setPadding(dp(2), dp(2), dp(2), dp(2))
    }

    private fun note(textValue: String) = TextView(this).apply {
        text = textValue
        textSize = 14f
        setTextColor(SENE_MUTED)
        setPadding(dp(2), dp(6), dp(2), dp(2))
    }

    private lateinit var content: LinearLayout
    private var connection: SeneQr.Connection? = null
    private var isTransfer = false
    private var isRecoverKey = false
    private var isLinkSeneAdmin = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isTransfer = intent?.getStringExtra(EXTRA_MODE) == MODE_TRANSFER
        isRecoverKey = intent?.getStringExtra(EXTRA_MODE) == MODE_RECOVER_KEY
        isLinkSeneAdmin = intent?.getStringExtra(EXTRA_MODE) == MODE_LINK_SENEADMIN
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(26))
            setBackgroundColor(SENE_BG)
        }
        content.addView(TextView(this).apply {
            text = when {
                isLinkSeneAdmin -> "VINCULAR SENEADMIN"
                isRecoverKey -> "RECUPERAR TU CLAVE"
                isTransfer -> "INICIAR SESIÓN CON QR"
                else -> "CONECTAR CON QR"
            }
            textSize = 25f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(GREEN_DARK)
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
        if (isLinkSeneAdmin) {
            content.addView(body("Escanea el código QR que te mandó el dueño por WhatsApp. Con ese QR se vincula SeneAdmin a este teléfono, sin escribir nada a mano."))
            content.addView(note("Tu licencia no cambia. SeneAdmin quedará vinculado a tu negocio y empezará a recibir los datos."))
        } else if (isRecoverKey) {
            content.addView(body("Escanea el código QR que te mandó el dueño por WhatsApp. Con ese QR se guardan tus claves, sin escribir nada a mano. Tu licencia no cambia."))
            content.addView(note("Si el QR es de otro negocio, las claves no se guardarán."))
        } else if (isTransfer) {
            content.addView(body("Escanea el código QR que te mandó el dueño por WhatsApp. Con ese QR se transfiere tu licencia a este teléfono, sin escribir nada a mano."))
            content.addView(note("El teléfono anterior perderá el acceso. Tu suscripción y fecha de vencimiento se conservan."))
        } else {
            content.addView(body("Escanea el código QR que te llegó por WhatsApp. Con ese QR se activa tu licencia, se conecta tu Muse y se vincula SeneAdmin, sin escribir nada a mano."))
        }
        content.addView(section("1. Lee el QR"))
        content.addView(action("ESCANEAR CON LA CÁMARA") { startCameraScan() })
        content.addView(action("ELEGIR IMAGEN DE LA GALERÍA", false) { pickFromGallery() })
        content.addView(note("Si el QR te llegó por WhatsApp a este mismo teléfono, elige la imagen de la galería o compártela directamente a SENE VENTAS."))
        if (isLinkSeneAdmin) {
            content.addView(section("2. Vincula SeneAdmin"))
            content.addView(body("Al leer el QR verás de qué negocio es y podrás pasarle los datos a SeneAdmin."))
        } else if (isRecoverKey) {
            content.addView(section("2. Guarda tu clave"))
            content.addView(body("Al leer el QR verás de qué negocio es y podrás guardar tus claves."))
        } else if (isTransfer) {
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
        // L51 (auditoría 2026-12-07): el pase a SeneAdmin no se da por
        // bueno sin mirar el resultado: QrReceiveActivity devuelve
        // RESULT_CANCELED cuando la clave compartida no se guardó, y
        // ese caso se avisa como fallo, no como éxito. Esta rama se
        // atiende antes del retorno general por RESULT_OK, porque si
        // no, un resultado cancelado saldría en silencio.
        if (requestCode == SENEADMIN_REQUEST) {
            if (resultCode == RESULT_OK) {
                Toast.makeText(this, "Datos enviados a SeneAdmin.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "No se pudieron pasar los datos a SeneAdmin. Vuelve a escanear el QR para pasarlos.", Toast.LENGTH_LONG).show()
            }
            return
        }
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
                // Un solo QR sirve para todo: la app ya no rechaza el QR por
                // su installationId. En traspaso y al recuperar la clave el
                // QR es del teléfono viejo; en activación el servidor decide.
                // El QR no caduca: validate ya no recibe fecha.
                val conn = if (isTransfer || isRecoverKey || isLinkSeneAdmin) SeneQr.validateForTransfer(text)
                else SeneQr.validate(text)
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
        if (isLinkSeneAdmin) {
            AlertDialog.Builder(this)
                .setTitle("QR DE ${conn.business}")
                .setMessage(
                    "Este QR es de tu negocio \"${conn.business}\".\n\n" +
                    "Al continuar se le pasarán los datos a SeneAdmin en este teléfono: quedará vinculado a tu negocio y empezará a recibir los turnos, préstamos y consumos. Tu licencia no cambia."
                )
                .setPositiveButton("VINCULAR SENEADMIN") { _, _ -> activate(conn) }
                .setNegativeButton("CANCELAR", null)
                .show()
        } else if (isRecoverKey) {
            AlertDialog.Builder(this)
                .setTitle("QR DE ${conn.business}")
                .setMessage(
                    "Este QR es de tu negocio \"${conn.business}\".\n\n" +
                    "Al continuar se guardarán tus claves para preparar reportes y para tu asistente Muse. Tu licencia no cambia."
                )
                .setPositiveButton("GUARDAR MI CLAVE") { _, _ -> activate(conn) }
                .setNegativeButton("CANCELAR", null)
                .show()
        } else if (isTransfer) {
            AlertDialog.Builder(this)
                .setTitle("QR DE ${conn.business}")
                .setMessage(
                    "Este QR es de tu negocio \"${conn.business}\".\n\n" +
                    "Al continuar, si ya tenías vinculado un equipo, este QR sustituirá al anterior: el dispositivo anterior perderá el acceso. Tu suscripción y fecha de vencimiento se conservan. También se guardará tu clave para preparar reportes.\n\n" +
                    "También se guardará tu clave de Muse, para que tu asistente se conecte con este mismo QR."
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
        if (isLinkSeneAdmin) {
            linkSeneAdmin(conn)
            return
        }
        if (isRecoverKey) {
            recoverKey(conn)
            return
        }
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
            // Si el código ya se usó, el servidor confirma si la licencia
            // está activa en este teléfono y para qué negocio: el traspaso
            // no deja el folio guardado, así que sin esta revisión el
            // escaneo fallaba aunque la licencia ya estuviera aquí.
            val status = if (result.optString("error") == "CODIGO_YA_UTILIZADO") try {
                ActivationApi.subscriptionStatus(this)
            } catch (_: Exception) {
                null
            } else null
            runOnUiThread {
                if (result.optBoolean("ok")) {
                    ActivationApi.saveActivationCredential(this, conn.folio, conn.code, result.optString("expires_at"))
                    ActivationApi.clearPending(this)
                    finishConnection(conn, result.optString("expires_at"), alreadyActive = false)
                } else if (result.optString("error") == "CODIGO_YA_UTILIZADO" &&
                    (ActivationApi.savedActivationFolio(this).equals(conn.folio, ignoreCase = true) ||
                        (status?.optBoolean("active") == true &&
                            status.optString("business_name").equals(conn.business, ignoreCase = true)))
                ) {
                    // El código ya se usó y la licencia ya estaba activada
                    // aquí (mismo folio guardado) o está activa en este
                    // teléfono para este negocio; solo falta conectar y
                    // pasar los datos a SeneAdmin.
                    // M45 (auditoria 2026-12-07): guardar folio y código
                    // también en este camino, igual que en el camino ok y
                    // en finishTransfer; sin esto el teléfono quedaba sin
                    // savedActivationCode y el sync salía sin firmar.
                    val alreadyActiveExpiry = ActivationApi.savedLicenseExpiry(this)
                        .ifBlank { status?.optString("expires_at").orEmpty() }
                    ActivationApi.saveActivationCredential(this, conn.folio, conn.code, alreadyActiveExpiry)
                    finishConnection(conn, alreadyActiveExpiry, alreadyActive = true)
                } else {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se pudo activar")
                        .setMessage(redeemErrorMessage(result))
                        .setPositiveButton("ENTENDIDO", null).show()
                }
            }
        }.start()
    }

    // Vincular SeneAdmin en este teléfono: la licencia ya está aquí, solo
    // faltan los datos en SeneAdmin. El servidor confirma que la licencia
    // está activa aquí y que el QR es de este negocio; luego se le pasan
    // los datos a SeneAdmin solos, sin escribir nada a mano.
    private fun linkSeneAdmin(conn: SeneQr.Connection) {
        showWorking("Revisando tu licencia…")
        Thread {
            val status = try {
                ActivationApi.subscriptionStatus(this)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (status == null) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se pudo revisar")
                        .setMessage("No se pudo conectar con SERVER-SENE. Revisa tu conexión e inténtalo de nuevo.")
                        .setPositiveButton("ENTENDIDO", null).show()
                    return@runOnUiThread
                }
                val serverBusiness = status.optString("business_name")
                if (status.optBoolean("active") != true) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("Tu licencia no está activa en este teléfono")
                        .setMessage("Si cambiaste de teléfono, usa YA SOY CLIENTE SENE para transferir tu licencia a este teléfono.")
                        .setPositiveButton("ENTENDIDO", null).show()
                    return@runOnUiThread
                }
                if (serverBusiness.isNotBlank() && !serverBusiness.equals(conn.business, ignoreCase = true)) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("Este QR es de otro negocio")
                        .setMessage("Este QR es de \"${conn.business}\" y este teléfono está vinculado a \"$serverBusiness\". Escanea el QR de tu negocio.")
                        .setPositiveButton("ENTENDIDO", null).show()
                    return@runOnUiThread
                }
                connection = conn
                while (content.childCount > 1) content.removeViewAt(1)
                content.addView(body("Pasando tus datos a SeneAdmin…"))
                content.addView(action("VOLVER", false) { finish() })
                passToSeneAdmin()
            }
        }.start()
    }

    // Traspaso a este teléfono nuevo: usa el folio y el código del QR con
    // el endpoint de traspaso que ya existe. El QR son las llaves: en
    // finishTransfer se guardan la clave compartida y la clave de Muse,
    // porque el servidor ya confirmó el traspaso. El ingestToken no se
    // guarda aquí.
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
                    finishTransfer(conn, status.optString("business_name", conn.business), status.optString("expires_at"))
                } else {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se pudo iniciar sesión")
                        .setMessage(transferErrorMessage(result))
                        .setPositiveButton("ENTENDIDO", null).show()
                }
            }
        }.start()
    }

    // Recuperar las claves con el QR viejo: la licencia ya está en este
    // teléfono, solo faltan las claves. El servidor confirma que la
    // licencia está activa aquí (/subscription/status); si el negocio del
    // QR no es el de esta licencia, nada se guarda. No se activa nada, no
    // se traspasa nada, y el folio y el código del QR no se mandan al
    // servidor. El QR son las llaves: también se guarda la clave de Muse.
    private fun recoverKey(conn: SeneQr.Connection) {
        showWorking("Revisando tu licencia…")
        Thread {
            val status = try {
                ActivationApi.subscriptionStatus(this)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (status == null) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("No se pudo revisar")
                        .setMessage("No se pudo conectar con SERVER-SENE. Revisa tu conexión e inténtalo de nuevo.")
                        .setPositiveButton("ENTENDIDO", null).show()
                    return@runOnUiThread
                }
                val serverBusiness = status.optString("business_name")
                if (status.optBoolean("active") != true) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("Tu licencia no está activa en este teléfono")
                        .setMessage("Si cambiaste de teléfono, usa YA SOY CLIENTE SENE para transferir tu licencia a este teléfono.")
                        .setPositiveButton("ENTENDIDO", null).show()
                    return@runOnUiThread
                }
                if (serverBusiness.isNotBlank() && !serverBusiness.equals(conn.business, ignoreCase = true)) {
                    drawMain()
                    AlertDialog.Builder(this).setTitle("Este QR es de otro negocio")
                        .setMessage("Este QR es de \"${conn.business}\" y este teléfono está vinculado a \"$serverBusiness\". Escanea el QR de tu negocio.")
                        .setPositiveButton("ENTENDIDO", null).show()
                    return@runOnUiThread
                }
                val keySaved = try {
                    ReportCrypto.saveKey(this, conn.sharedKey)
                } catch (_: Exception) {
                    false
                }
                val museSaved = try {
                    ActivationApi.saveMuseToken(this, conn.museReadToken)
                    true
                } catch (_: Exception) {
                    false
                }
                while (content.childCount > 1) content.removeViewAt(1)
                if (keySaved && museSaved) {
                    content.addView(body("Tus claves quedaron guardadas.", true))
                    content.addView(body("Ya puedes preparar reportes. Tu clave de Muse también quedó guardada."))
                } else if (keySaved) {
                    content.addView(body("Tu clave para reportes quedó guardada.", true))
                    content.addView(body("La clave de Muse no se pudo guardar. Escanea el QR de nuevo."))
                } else {
                    content.addView(body("Las claves no se pudieron guardar.", true))
                    content.addView(body("Escanea el QR de nuevo."))
                }
                content.addView(action("VOLVER", false) { finish() })
            }
        }.start()
    }

    // El traspaso ya lo confirmó el servidor: se guardan las llaves del QR,
    // que son las llaves del negocio. En el teléfono nuevo SeneAdmin no
    // tiene nada guardado, así que también se le pasan los datos solos,
    // igual que en la activación. El QR es el mismo para todo: con él
    // se conecta Muse en este teléfono, sin pedir un QR nuevo.
    private fun finishTransfer(conn: SeneQr.Connection, businessName: String, expiresAt: String) {
        connection = conn
        // El folio queda guardado en este teléfono para que un escaneo
        // posterior reconozca la licencia ya activada aquí.
        ActivationApi.saveActivationCredential(this, conn.folio, conn.code, expiresAt)
        val keySaved = try {
            ReportCrypto.saveKey(this, conn.sharedKey)
        } catch (_: Exception) {
            false
        }
        val museSaved = try {
            ActivationApi.saveMuseToken(this, conn.museReadToken)
            true
        } catch (_: Exception) {
            false
        }
        while (content.childCount > 1) content.removeViewAt(1)
        content.addView(body("Inicio de sesión correcto.", true))
        content.addView(body("Este dispositivo quedó vinculado a $businessName. El dispositivo anterior perdió el acceso. Tu suscripción y fecha de vencimiento se conservaron."))
        if (keySaved) {
            content.addView(body("✓ Clave compartida guardada."))
        } else {
            content.addView(body("La clave compartida no se pudo guardar. Vuelve a escanear el QR para guardarla."))
        }
        if (museSaved) {
            content.addView(body("✓ Clave de Muse guardada."))
        } else {
            content.addView(body("La clave de Muse no se pudo guardar. Vuelve a escanear el QR para guardarla."))
        }
        if (expiresAt.isNotBlank()) {
            val dateText = try {
                SimpleDateFormat("dd/MM/yyyy", Locale("es", "MX"))
                    .format(Date(ActivationApi.parseLicenseExpiryMillis(expiresAt)))
            } catch (_: Exception) {
                expiresAt
            }
            content.addView(body("Licencia activa hasta $dateText"))
        }
        content.addView(body("Pasando tus datos a SeneAdmin…"))
        content.addView(action("VOLVER", false) { finish() })
        passToSeneAdmin()
    }

    private fun transferErrorMessage(result: org.json.JSONObject): String {
        val fromServer = result.optString("message")
        if (fromServer.isNotBlank()) return fromServer
        return when (result.optString("error")) {
            "CODIGO_INCORRECTO" -> "El código no coincide. Pide un QR nuevo al dueño."
            "CODIGO_BLOQUEADO" -> "Se agotaron los intentos permitidos. Pide un QR nuevo al dueño."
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
            content.addView(body("La clave compartida no se pudo guardar. Escanea el QR de nuevo."))
        }
        // L55 (auditoría 2026-12-07): si la clave compartida no se
        // guardó en VENTAS, no se le pasa nada a SeneAdmin: SeneAdmin
        // recibiría la clave y VENTAS no la tendría. Se avisa y el
        // usuario vuelve a escanear el QR para guardar la clave y
        // pasar los datos.
        if (keySaved) {
            content.addView(body("Pasando tus datos a SeneAdmin…"))
            content.addView(action("VOLVER", false) { finish() })
            passToSeneAdmin()
        } else {
            content.addView(body("No se pasaron los datos a SeneAdmin porque la clave compartida no se pudo guardar. Vuelve a escanear el QR."))
            content.addView(action("VOLVER", false) { finish() })
        }
    }

    private fun passToSeneAdmin() {
        val conn = connection ?: return
        val intent = Intent().apply {
            component = ComponentName("com.sene.admin", "com.sene.admin.QrReceiveActivity")
            putExtra("installation_id", conn.installationId)
            putExtra("ingest_token", conn.ingestToken)
            putExtra("shared_key", conn.sharedKey)
            putExtra("businessName", conn.business)
            putExtra("activation_code", conn.code)
        }
        try {
            startActivityForResult(intent, SENEADMIN_REQUEST)
        } catch (_: ActivityNotFoundException) {
            AlertDialog.Builder(this).setTitle("SeneAdmin no está instalado")
                .setMessage("Instala SeneAdmin en este teléfono y vuelve a escanear el QR para pasarle los datos.")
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
            "CODIGO_BLOQUEADO" -> "Se agotaron los intentos permitidos. Pide un QR nuevo al dueño."
            "CODIGO_YA_UTILIZADO" -> "Este código ya fue utilizado."
            "CODIGO_INVALIDADO" -> "Este código fue invalidado al generarse una solicitud nueva."
            "DISPOSITIVO_NO_AUTORIZADO" -> "Este código pertenece a otro dispositivo. Si cambiaste de teléfono, usa YA SOY CLIENTE SENE."
            "SOLICITUD_NO_DISPONIBLE" -> "Esta licencia ya está activa. Si cambiaste de teléfono, usa YA SOY CLIENTE SENE."
            "FOLIO_NO_ENCONTRADO" -> "No encontramos ese folio. Pide un QR nuevo."
            else -> "No se pudo activar. Revisa tu conexión e inténtalo de nuevo."
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_TRANSFER = "transfer"
        const val MODE_RECOVER_KEY = "recover_key"
        const val MODE_LINK_SENEADMIN = "link_seneadmin"
        private const val CAMERA_QR_REQUEST = 7419
        private const val GALLERY_QR_REQUEST = 7420
        private const val SENEADMIN_REQUEST = 7421
        private const val SCAN_CODES = "scan_codes"
    }
}
