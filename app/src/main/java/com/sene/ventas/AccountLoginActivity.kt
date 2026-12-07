package com.sene.ventas

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.*

class AccountLoginActivity : Activity() {
    companion object {
        fun ensureReportWhatsApp(activity: Activity, onComplete: () -> Unit) {
            val prefs = activity.getSharedPreferences("sene_report_whatsapp", Activity.MODE_PRIVATE)
            if (prefs.getBoolean("registered", false)) {
                ReportKeySetup.ensureConfigured(activity, onComplete)
                return
            }
            val phone = EditText(activity).apply {
                hint = "Número de contacto con lada y código de país"
                textSize = 16f
                inputType = android.text.InputType.TYPE_CLASS_PHONE
                setSingleLine(true)
                setPadding((15 * resources.displayMetrics.density).toInt(), (13 * resources.displayMetrics.density).toInt(), (15 * resources.displayMetrics.density).toInt(), (13 * resources.displayMetrics.density).toInt())
            }
            val content = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((20 * resources.displayMetrics.density).toInt(), (8 * resources.displayMetrics.density).toInt(), (20 * resources.displayMetrics.density).toInt(), (4 * resources.displayMetrics.density).toInt())
                addView(TextView(activity).apply {
                    text = "Registra el número de contacto al que tus trabajadores podrán contactarte."
                    textSize = 15f
                    setTextColor(SENE_TEXT)
                })
                addView(TextView(activity).apply {
                    text = "Recomendación: no utilices tu WhatsApp personal. Es preferible usar un número exclusivo para el negocio."
                    textSize = 13f
                    setTextColor(SENE_MUTED)
                    setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, (8 * resources.displayMetrics.density).toInt())
                })
                addView(phone)
            }
            val dialog = AlertDialog.Builder(activity)
                .setTitle("NÚMERO DE CONTACTO")
                .setView(content)
                .setCancelable(false)
                .setPositiveButton("GUARDAR Y CONTINUAR", null)
                .create()
            dialog.setOnShowListener {
                dialog.setCanceledOnTouchOutside(false)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val digits = phone.text.toString().filter { it.isDigit() }
                    if (digits.length !in 10..15) {
                        phone.error = "Introduce un número válido con lada y código de país"
                        return@setOnClickListener
                    }
                    Store.setPhone(activity, digits)
                    prefs.edit().putBoolean("registered", true).apply()
                    dialog.dismiss()
                    ReportKeySetup.ensureConfigured(activity, onComplete)
                }
            }
            dialog.show()
        }
    }


    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun action(label: String, primary: Boolean = true, click: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f
        typeface = Typeface.create("sans-serif", Typeface.BOLD); minHeight = dp(54)
        setTextColor(if (primary) -1 else GREEN_DARK)
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            if (primary) intArrayOf(GREEN_MAIN, GREEN_MAIN) else intArrayOf(-1, -1)
        ).apply { cornerRadius = dp(13).toFloat(); if (!primary) setStroke(dp(1), SENE_BORDER) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7); bottomMargin = dp(7) }
        setOnClickListener { click() }
    }
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(24), dp(20), dp(28)); setBackgroundColor(SENE_BG)
        }
        root.addView(TextView(this).apply {
            text = "YA SOY CLIENTE SENE"; textSize = 24f; gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(GREEN_DARK); setPadding(0, dp(8), 0, dp(12))
        })
        root.addView(TextView(this).apply {
            text = "Inicia sesión con el código QR que te mandó el dueño por WhatsApp."
            textSize = 14f; gravity = Gravity.CENTER; setTextColor(SENE_MUTED); setPadding(0, 0, 0, dp(16))
        })
        root.addView(action("INICIAR SESIÓN CON CÓDIGO QR") {
            startActivity(android.content.Intent(this, QrConnectActivity::class.java)
                .putExtra(QrConnectActivity.EXTRA_MODE, QrConnectActivity.MODE_TRANSFER))
        })
        root.addView(TextView(this).apply {
            text = "Con el QR no escribes nada: se transfiere tu licencia a este teléfono."
            textSize = 13f; gravity = Gravity.CENTER; setTextColor(SENE_MUTED); setPadding(0, dp(2), 0, dp(6))
        })
        root.addView(action("PAGAR", false) {
            // M46 (auditoria 2026-12-07): sin folio pendiente no se abre
            // el pago; un pago sin folio no se puede emparejar con ninguna
            // solicitud y el QR no se puede entregar solo.
            if (ActivationApi.pendingFolio(this).isBlank()) {
                AlertDialog.Builder(this).setTitle("PRIMERO REGISTRA TU SOLICITUD")
                    .setMessage("Para pagar necesitas primero enviar tu solicitud en VINCULAR SENE VENTAS con el nombre del titular, tu WhatsApp y el nombre del negocio. Así tu pago queda ligado a tu folio y te llega tu QR por WhatsApp.")
                    .setPositiveButton("IR A LA SOLICITUD") { _, _ ->
                        startActivity(android.content.Intent(this, ActivationActivity::class.java))
                    }
                    .setNegativeButton("CANCELAR", null).show()
                return@action
            }
            startActivity(android.content.Intent(this, PaymentInfoActivity::class.java)
                .putExtra("folio", ActivationApi.pendingFolio(this))
                .putExtra("amount_cents", ActivationApi.pendingAmount(this)))
        })
        root.addView(action("VOLVER", false) { finish() })
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
        checkCurrentSession()
    }

    private fun checkCurrentSession() {
        Thread {
            val status = try { ActivationApi.licenseStatus(this) } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (status?.optBoolean("active") == true) {
                    AlertDialog.Builder(this).setTitle("SESIÓN ACTIVA")
                        .setMessage("Este dispositivo ya está autorizado para " + status.optString("business_name", "tu negocio") + ". La suscripción está vigente.")
                        .setPositiveButton("CONTINUAR") { _, _ -> finish() }.show()
                } else {
                    val linked = getSharedPreferences("sene_account_transfer", MODE_PRIVATE)
                        .getBoolean("linked_successfully", false)
                    if (!linked) showTransferWarning()
                }
            }
        }.start()
    }

    private fun showTransferWarning() {
        AlertDialog.Builder(this).setTitle("⚠ AVISO IMPORTANTE")
            .setMessage(
                "Esta licencia permite vincular SENE VENTAS en un solo dispositivo a la vez.\n\n" +
                "Al continuar con el QR, este teléfono sustituirá al anterior: el dispositivo anterior perderá el acceso a SENE VENTAS.\n\n" +
                "PROTEGE TU QR\n" +
                "Cuida tu QR y no lo compartas. Cualquier persona que tenga tu QR podría vincular otro dispositivo y desvincular el tuyo.\n\n" +
                "¿Deseas continuar y transferir tu licencia a este dispositivo?"
            )
            .setPositiveButton("CONTINUAR", null)
            .setNegativeButton("CANCELAR") { _, _ -> finish() }
            .show()
    }

}
