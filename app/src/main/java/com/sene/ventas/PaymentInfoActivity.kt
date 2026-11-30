package com.sene.ventas

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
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

class PaymentInfoActivity : Activity() {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int, stroke: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(24))
            setBackgroundColor(SENE_BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(18), dp(16), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(GREEN_DARK, GREEN_MID)
            ).apply { cornerRadius = dp(18).toFloat() }
        }
        header.addView(TextView(this).apply {
            text = "SENE VENTAS"
            textSize = 27f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        header.addView(TextView(this).apply {
            text = "Instrucciones de pago"
            textSize = 19f
            setTextColor(Color.WHITE)
            setPadding(0, dp(5), 0, 0)
        })
        root.addView(header)
        root.addView(TextView(this).apply {
            text = "Realiza tu pago mediante transferencia bancaria o depósito con los siguientes datos:"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(GREEN_DARK)
            setPadding(dp(8), dp(18), dp(8), dp(14))
        })

        fun copyRow(label: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(10), dp(10))
                background = rounded(Color.WHITE, 14, SENE_BORDER)
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = label
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(GREEN_DARK)
            })
            texts.addView(TextView(this).apply {
                text = value
                textSize = 16f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(SENE_TEXT)
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                text = "COPIAR"
                isAllCaps = false
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                background = rounded(GREEN_MAIN, 12)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                setOnClickListener {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
                    Toast.makeText(this@PaymentInfoActivity, "$label copiado", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(dp(104), dp(48)))
            val params = LinearLayout.LayoutParams(-1, -2)
            params.bottomMargin = dp(10)
            root.addView(row, params)
        }

        val folio = intent.getStringExtra("folio") ?: ActivationApi.pendingFolio(this)
        val amountCents = intent.getIntExtra("amount_cents", ActivationApi.pendingAmount(this))
        if (folio.isNotBlank()) {
            root.addView(TextView(this).apply {
                text = "FOLIO: $folio\nIMPORTE: $" + String.format(java.util.Locale.US, "%.2f", amountCents / 100.0) + " MXN"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(GREEN_DARK)
                setPadding(dp(12), dp(13), dp(12), dp(13))
                background = rounded(Color.WHITE, 14, SENE_BORDER)
            })
        }

        copyRow("Titular", "JUAN ANTONIO VAZQUEZ")
        copyRow("Banco", "BBVA")
        copyRow("CLABE", "012180015267857481")
        copyRow("WhatsApp para comprobante", "3325142147")

        root.addView(TextView(this).apply {
            text = "Envía tu comprobante de pago por WhatsApp al número indicado."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(SENE_TEXT)
            setPadding(dp(8), dp(6), dp(8), dp(12))
        })
        val sendReceipt = Button(this).apply {
            text = "ENVIAR COMPROBANTE POR WHATSAPP"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(0xFF168B45.toInt(), 14)
            setOnClickListener {
                val message = if (folio.isBlank()) {
                    "Hola, envío mi comprobante de pago de SENE VENTAS."
                } else {
                    "Hola, envío mi comprobante de pago de SENE VENTAS. Folio: " + folio +
                        ". Importe: $" + String.format(java.util.Locale.US, "%.2f", amountCents / 100.0) + " MXN."
                }
                val url = "https://wa.me/523325142147?text=" + Uri.encode(message)
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                catch (_: Exception) { Toast.makeText(this@PaymentInfoActivity, "No se pudo abrir WhatsApp", Toast.LENGTH_LONG).show() }
            }
        }
        root.addView(sendReceipt, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(8) })

        root.addView(TextView(this).apply {
            text = "Cuando verifiquemos tu pago, te llegará tu QR por WhatsApp. Con ese QR activas tu licencia, sin escribir nada."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(SENE_MUTED)
            setPadding(dp(8), dp(10), dp(8), dp(4))
        })

        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        setContentView(scroll)
    }
}
