package com.sene.ventas

import android.app.Activity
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

    // Enlaces de pago con tarjeta (Stripe): licencia nueva $299 y renovación $100.
    private fun stripeLinkFor(amountCents: Int): String? = when (amountCents) {
        29900 -> "https://buy.stripe.com/7sY14m23Rdl5abweJt0VO00"
        10000 -> "https://buy.stripe.com/fZu7sK37VgxhcjE1WH0VO01"
        else -> null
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
            text = "Paga con tarjeta"
            textSize = 19f
            setTextColor(Color.WHITE)
            setPadding(0, dp(5), 0, 0)
        })
        root.addView(header)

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
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
            })
        }

        // M46 (auditoria 2026-12-07): sin folio no se abre el pago; el
        // pago por Stripe sin folio no se puede emparejar con ninguna
        // solicitud y el QR no se puede entregar solo.
        if (folio.isBlank()) {
            root.addView(TextView(this).apply {
                text = "Todavía no tienes una solicitud registrada. Primero envía tu solicitud en VINCULAR SENE VENTAS: así tu pago queda ligado a tu folio y te llega tu QR por WhatsApp."
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(GREEN_DARK)
                setPadding(dp(12), dp(13), dp(12), dp(13))
                background = rounded(Color.WHITE, 14, SENE_BORDER)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
            })
        }

        val payButton = Button(this).apply {
            text = "PAGAR CON TARJETA"
            isEnabled = folio.isNotBlank()
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(0xFF168B45.toInt(), 14)
            setOnClickListener {
                if (folio.isBlank()) {
                    Toast.makeText(this@PaymentInfoActivity, "Primero registra tu solicitud en VINCULAR SENE VENTAS para que tu pago quede ligado a tu folio.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val url = stripeLinkFor(amountCents)
                if (url == null) {
                    Toast.makeText(this@PaymentInfoActivity, "Importe no reconocido", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                catch (_: Exception) { Toast.makeText(this@PaymentInfoActivity, "No se pudo abrir el pago", Toast.LENGTH_LONG).show() }
            }
        }
        root.addView(payButton, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(16); bottomMargin = dp(8) })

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
