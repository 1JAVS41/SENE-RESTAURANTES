package com.sene.ventas

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MuseConnectActivity : Activity() {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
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
        ).apply { cornerRadius = dp(13).toFloat(); if (!primary) setStroke(dp(1), SENE_BORDER) }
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(26))
            setBackgroundColor(SENE_BG)
        }
        content.addView(TextView(this).apply {
            text = "CONECTAR MI MUSE"
            textSize = 25f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(GREEN_DARK)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
        })
        content.addView(body("Consultando tu licencia…"))
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        setContentView(scroll)
        checkLicense()
    }

    // M42 (auditoria 2026-12-07): esta pantalla decidia con el reloj del
    // telefono (System.currentTimeMillis). Ahora usa la misma puerta que el
    // resto de la app: ActivationApi.licenseStatus (pregunta al servidor
    // cuando toca y guarda la hora verificada) y gateAllowsLicense con la
    // hora verificada. Atrasar el reloj ya no muestra como activa una
    // licencia vencida. Sin hora verificada ni respuesta del servidor la
    // puerta no abre, igual que runLicenseGate en App.kt.
    private fun checkLicense() {
        Thread {
            val status = try {
                ActivationApi.licenseStatus(this)
            } catch (_: Exception) {
                null
            }
            val trustedNow = ActivationApi.trustedNowMillis(this)
            val active = ActivationApi.gateAllowsLicense(trustedNow, status)
            val serverExpiry = ActivationApi.parseLicenseExpiryMillis(status?.optString("expires_at").orEmpty())
            val expiryMillis = if (serverExpiry > 0L) serverExpiry
            else ActivationApi.parseLicenseExpiryMillis(ActivationApi.savedLicenseExpiry(this))
            val serverBusiness = status?.optString("business_name").orEmpty()
            val business = if (serverBusiness.isNotBlank()) serverBusiness
            else ActivationApi.savedLicenseBusiness(this)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) draw(active, expiryMillis, business)
            }
        }.start()
    }

    private fun draw(active: Boolean, expiryMillis: Long, business: String) {
        // Keep only the title (first child); rebuild the rest.
        while (content.childCount > 1) content.removeViewAt(1)
        if (!active) {
            content.addView(body("tu licencia esta vencida realiza el pago para seguir usando los servicios de SENE-VENTAS"))
            content.addView(action("PAGAR MENSUALIDAD") {
                startActivity(Intent(this, ActivationActivity::class.java).putExtra("force_renewal", true))
            })
            return
        }
        if (business.isNotBlank()) {
            content.addView(body(business, true))
        }
        if (expiryMillis > 0L) {
            val dateText = SimpleDateFormat("dd/MM/yyyy", Locale("es", "MX")).format(Date(expiryMillis))
            content.addView(body("Licencia activa hasta $dateText"))
        }
        content.addView(section("Tu clave de Muse"))
        val savedToken = ActivationApi.savedMuseToken(this)
        if (savedToken.isBlank()) {
            content.addView(body("Todavía no hay clave guardada. Usa el QR que te mandó el dueño por WhatsApp para activar."))
        } else {
            content.addView(body("Guardada"))
        }
        content.addView(section("Conectar tu Muse"))
        content.addView(body("Mándale a tu Muse en el chat el QR que te mandó el dueño por WhatsApp: lo lee y se conecta solo."))
        content.addView(note("Para vincular SeneAdmin usa el botón VINCULAR SENEADMIN en SOY PATRÓN."))
        content.addView(note("Si tu licencia vence, tu Muse solo te pedirá el pago y no responderá nada del negocio."))
        content.addView(action("VOLVER", false) { finish() })
    }

}
