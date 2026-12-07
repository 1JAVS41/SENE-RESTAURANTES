package com.sene.ventas

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.util.Linkify
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal fun Activity.showSeneChat() {
    val density = resources.displayMetrics.density
    fun d(n: Int) = (n * density).toInt()
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(d(14), d(14), d(14), d(12))
        setBackgroundColor(SENE_BG)
    }
    root.addView(TextView(this).apply {
        text = "SENE IA · CHAT"; textSize = 21f; letterSpacing = .06f
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        setTextColor(GREEN_DARK); gravity = Gravity.CENTER
        setPadding(0, d(4), 0, d(5))
    })
    root.addView(TextView(this).apply {
        text = "Pregúntame por ventas, fechas, movimientos, caja e inventario. Si mencionas Internet, web, nube o red, buscaré información y mostraré un resumen con enlaces para abrir las fuentes. SENE no guarda las consultas ni los resultados web. La consulta se envía a DuckDuckGo, que aplica sus propias políticas de privacidad. Tus datos de ventas e inventario no se envían al buscador. No escribas tu PIN ni códigos en la búsqueda: se quitan antes de enviar la consulta."
        textSize = 13f; setTextColor(SENE_MUTED); setPadding(d(5), d(5), d(5), d(10))
    })
    val conversation = SeneConversation()
    val transcript = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val scroll = ScrollView(this).apply { isFillViewport = false; isVerticalScrollBarEnabled = true; addView(transcript) }
    root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    fun bubble(message: String, user: Boolean) {
        val item = TextView(this).apply {
            text = message; textSize = 15f
            setTextColor(if (user) 0xFFFFFFFF.toInt() else SENE_TEXT)
            setPadding(d(13), d(11), d(13), d(11))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if (user) intArrayOf(GREEN_MAIN, GREEN_MAIN) else intArrayOf(0xFFFFFFFF.toInt(), SENE_TINT)
            ).apply { cornerRadius = d(16).toFloat() }
            setLineSpacing(d(2).toFloat(), 1.04f)
            if (!user) {
                Linkify.addLinks(this, Linkify.WEB_URLS)
                setLinkTextColor(GREEN_DARK)
                movementMethod = LinkMovementMethod.getInstance()
            }
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (user) Gravity.RIGHT else Gravity.LEFT
            setPadding(d(2), d(4), d(2), d(4))
            addView(item, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * .78f).toInt(), -2))
        }
        transcript.addView(line)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
    bubble("¡Hola! Soy SENE IA. Pregúntame, por ejemplo: «¿Cuánto vendí hoy?», «¿Qué movimientos hubo ayer?», «¿Cuánto queda en caja?» o «¿Cuándo se actualizó el inventario?».", false)
    val composer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, d(8), 0, 0) }
    val question = EditText(this).apply {
        hint = "Escribe tu pregunta…"; textSize = 15f; maxLines = 3
        setTextColor(SENE_TEXT); setHintTextColor(0xFF929BB0.toInt())
        setPadding(d(12), d(10), d(12), d(10))
        background = GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = d(13).toFloat(); setStroke(d(1), SENE_BORDER) }
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
    }
    val send = Button(this).apply {
        text = "Enviar"; isAllCaps = false; textSize = 14f
        typeface = Typeface.create("sans-serif-bold", Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt())
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(GREEN_MAIN, GREEN_MAIN)).apply { cornerRadius = d(13).toFloat() }
        setPadding(d(10), d(8), d(10), d(8))
    }
    composer.addView(question, LinearLayout.LayoutParams(0, d(50), 1f))
    composer.addView(send, LinearLayout.LayoutParams(d(86), d(50)).apply { leftMargin = d(7) })
    root.addView(composer)
    val dialog = AlertDialog.Builder(this).setView(root).setNegativeButton("Cerrar", null).create()
    fun submit() {
        val raw = question.text.toString().trim()
        if (raw.isBlank()) return
        question.setText("")
        bubble(raw, true)
        val conversationalAnswer = conversation.respond(raw)
        val localAnswer = conversationalAnswer ?: SeneLocalAssistant.answer(this, raw)
        val asksInternet = conversationalAnswer == null && SeneWebLookup.shouldSearch(raw)
        fun searchInternet() {
            val waiting = TextView(this).apply {
                text = "Investigando en Internet…"
                textSize = 13f; setTextColor(SENE_MUTED)
                setPadding(d(12), d(7), d(12), d(7))
            }
            transcript.addView(waiting)
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            Thread {
                val result = SeneWebLookup.search(raw)
                runOnUiThread {
                    transcript.removeView(waiting)
                    bubble(result ?: "No encontré una respuesta gratuita para esa consulta. Puedes intentar formularla de otra manera.", false)
                }
            }.start()
        }
        if (asksInternet) {
            searchInternet()
        } else if (localAnswer.startsWith("Puedo ayudarte con ventas, movimientos, pagos a proveedores, caja e inventario.")) {
            bubble("No encontré esa respuesta en mi conocimiento local. ¿Quieres que la busque en Internet? No guardaré la consulta ni los resultados.", false)
            val choices = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(d(4), d(3), d(4), d(8))
            }
            val yes = Button(this).apply {
                text = "Sí, buscar"; isAllCaps = false
                setOnClickListener {
                    isEnabled = false
                    choices.findViewWithTag<Button>("no_web")?.isEnabled = false
                    bubble("Sí, busca en Internet.", true)
                    searchInternet()
                }
            }
            val no = Button(this).apply {
                tag = "no_web"
                text = "No, gracias"; isAllCaps = false
                setOnClickListener {
                    yes.isEnabled = false
                    isEnabled = false
                    bubble("De acuerdo. No haré ninguna búsqueda. Puedes explicarme qué respuesta esperabas para mejorar mi conocimiento local.", false)
                }
            }
            choices.addView(yes)
            choices.addView(no)
            transcript.addView(choices)
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        } else {
            bubble(localAnswer, false)
        }
    }
    send.setOnClickListener { submit() }
    question.setOnEditorActionListener { _, action, event ->
        if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
            (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && !event.isShiftPressed)) { submit(); true } else false
    }
    dialog.setOnShowListener {
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * .94f).toInt(), (resources.displayMetrics.heightPixels * .82f).toInt())
    }
    dialog.show()
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    dialog.window?.setLayout((resources.displayMetrics.widthPixels * .94f).toInt(), (resources.displayMetrics.heightPixels * .82f).toInt())
}

private object SeneLocalAssistant {
    private val locale = Locale("es", "MX")
    private fun fmt() = SimpleDateFormat("dd/MM/yyyy", locale)
    private fun bounds(date: Date): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { time = date; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val start = c.timeInMillis; c.add(Calendar.DAY_OF_MONTH, 1); return start to c.timeInMillis
    }
    // M39 (auditoría 2026-12-07): si la pregunta menciona una fecha que no
    // se pudo entender (por ejemplo "el 5 de noviembre"), devuelve null
    // para no contestar con las ventas de otro día.
    private fun mentionsUnparsedDate(q: String): Boolean {
        val months = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "setiembre", "octubre", "noviembre", "diciembre")
        if (months.any { it in q }) return true
        return Regex("""\b(el|del|día|dia)\s+\d{1,2}\b""").containsMatchIn(q)
    }
    private fun requestedDate(q: String): Date? {
        val c = Calendar.getInstance()
        if ("anteayer" in q || "antier" in q) c.add(Calendar.DAY_OF_MONTH, -2)
        else if ("ayer" in q) c.add(Calendar.DAY_OF_MONTH, -1)
        else {
            val m = Regex("""(?<!\d)(\d{1,2})[/-](\d{1,2})[/-](\d{2,4})(?!\d)""").find(q)
            if (m != null) {
                val y0 = m.groupValues[3].toInt(); val y = if (y0 < 100) 2000 + y0 else y0
                try { return fmt().parse("%02d/%02d/%04d".format(locale, m.groupValues[1].toInt(), m.groupValues[2].toInt(), y)) ?: Date() } catch (_: Exception) { }
            }
            if (mentionsUnparsedDate(q)) return null
        }
        return c.time
    }
    // Datos reales del trabajador y del turno (entrenamiento SENE IA
    // 2026-12-04): se leen del perfil y del turno activo, nunca se inventan.
    private fun dayName(calDay: Int): String = when (calDay) {
        Calendar.SUNDAY -> "domingo"
        Calendar.MONDAY -> "lunes"
        Calendar.TUESDAY -> "martes"
        Calendar.WEDNESDAY -> "miércoles"
        Calendar.THURSDAY -> "jueves"
        Calendar.FRIDAY -> "viernes"
        else -> "sábado"
    }
    private fun workDaysText(days: Set<Int>): String {
        val ordered = listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY).filter { it in days }
        if (ordered == listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY)) return "de lunes a sábado"
        if (ordered == listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)) return "de lunes a viernes"
        if (ordered.isEmpty()) return ""
        return "los días " + ordered.joinToString(", ") { dayName(it) }
    }
    private fun moneyWhole(cents: Long): String =
        if (cents % 100L == 0L) "$" + String.format(Locale.US, "%,d", cents / 100L) else Store.moneyCents(cents)
    private fun paydayText(payDay: Int): String {
        val todayDow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val ahead = (payDay - todayDow + 7) % 7
        val date = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, ahead) }.time
        val whenText = SimpleDateFormat("EEEE d 'de' MMMM", locale).format(date)
        return when (ahead) {
            0 -> "Te pagan el " + dayName(payDay) + ". Hoy es tu día de pago: " + whenText + "."
            1 -> "Te pagan el " + dayName(payDay) + ". Esta semana, mañana " + whenText + "."
            else -> "Te pagan el " + dayName(payDay) + ". Esta semana, el " + whenText + "."
        }
    }
    private fun timeNowText(): String {
        val c = Calendar.getInstance()
        val h24 = c.get(Calendar.HOUR_OF_DAY)
        val h12 = c.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val m = c.get(Calendar.MINUTE)
        val period = when (h24) { in 5..11 -> "de la mañana"; in 12..19 -> "de la tarde"; else -> "de la noche" }
        val hm = h12.toString() + ":" + String.format(Locale.US, "%02d", m)
        return (if (h12 == 1) "Es la " else "Son las ") + hm + " " + period + "."
    }
    fun answer(a: Activity, raw: String): String {
        val q = raw.lowercase(locale)
        val shiftExitQuery = listOf("a que hora salgo", "a qué hora salgo", "hora de salida", "cuando termina mi jornada", "cuándo termina mi jornada").any { it in q }
        if (shiftExitQuery) return SeneApprovedKnowledge.shiftExitAnswer(a)
            ?: "No hay un turno activo para consultar un horario de salida."
        // Preguntas con datos reales (entrenamiento SENE IA 2026-12-04): se
        // contestan con el perfil y el turno reales, nunca con cifras fijas.
        if (listOf("que hora es", "qué hora es", "que hora son", "qué hora son", "dime la hora").any { it in q }) return timeNowText()
        val cfg = try { EmployeePayroll.config(a) } catch (_: Exception) { null }
        if ("al mes" !in q && listOf("cual es mi sueldo", "cuál es mi sueldo", "cuanto es mi sueldo", "cuánto es mi sueldo", "cual es mi salario", "cuánto gano", "cuanto gano").any { it in q }) {
            val cents = cfg?.weeklySalaryCents ?: return "No encuentro tu sueldo registrado. Pregúntale al patrón."
            if (cents <= 0L) return "No encuentro tu sueldo registrado. Pregúntale al patrón."
            return "Tu sueldo es de " + moneyWhole(cents) + " a la semana."
        }
        if (listOf("cuando descanso", "cuándo descanso", "que dia descanso", "qué día descanso", "cual es mi dia de descanso", "mi dia de descanso", "cuando es mi descanso").any { it in q }) {
            if (cfg == null) return "No encuentro tu horario registrado. Pregúntale al patrón."
            return "Descansas el " + dayName(cfg.restDay) + ". Trabajas " + workDaysText(cfg.workDaysOfWeek) + "."
        }
        if (listOf("cuando me pagan", "cuándo me pagan", "que dia me pagan", "qué día me pagan", "cuando es el dia de pago", "dia de pago", "cuando pagan la nomina", "cuando cobro mi sueldo", "cuando cobro mi nomina").any { it in q }) {
            if (cfg == null) return "No encuentro tu día de pago registrado. Pregúntale al patrón."
            return paydayText(cfg.payDay)
        }
        val shiftNow = Store.shift(a)
        if (listOf("cuanto me falta para salir", "cuánto me falta para salir", "cuanto falta para salir", "cuánto falta para salir", "cuanto tiempo me falta para salir", "me falta para salir").any { it in q }) {
            if (shiftNow == null) return "No hay un turno activo. Inicia tu turno para ver a qué hora sales."
            val end = shiftNow.optLong("expectedEndTs", 0L)
            if (end <= 0L) return "No encuentro la hora de salida de este turno. Pregúntale al patrón."
            val left = end - System.currentTimeMillis()
            if (left <= 0L) return "Ya es tu hora de salida."
            val h = left / 3600000L; val m = (left % 3600000L) / 60000L
            val endText = SimpleDateFormat("HH:mm", locale).format(Date(end))
            val parts = mutableListOf<String>()
            if (h > 0L) parts.add(h.toString() + if (h == 1L) " hora" else " horas")
            if (m > 0L) parts.add(m.toString() + if (m == 1L) " minuto" else " minutos")
            if (parts.isEmpty()) return "Te falta menos de un minuto para salir. Tu turno termina a las " + endText + "."
            return "Te faltan " + parts.joinToString(" y ") + " para salir. Tu turno termina a las " + endText + "."
        }
        if ("ayer" !in q && listOf("a que hora entre hoy", "a qué hora entré hoy", "a que hora entre", "a qué hora entré", "cuando entre hoy", "a que hora empece hoy", "a que hora empece el turno").any { it in q }) {
            if (shiftNow == null) return "Hoy no iniciaste turno."
            val start = shiftNow.optLong("startTs", 0L)
            if (start <= 0L) return "No encuentro la hora de entrada de hoy."
            return "Entraste hoy a las " + SimpleDateFormat("HH:mm", locale).format(Date(start)) + "."
        }
        // G6 (auditoría 2026-12-07): "¿A qué hora entro mañana?" se resuelve
        // con la hora real del horario fijo (WorkerScheduleStore), nunca con
        // una frase genérica ni con una hora inventada. Sin turno activo se
        // usa el horario único si solo hay uno guardado; si no hay horario
        // fijo, se dice.
        if (("mañana" in q || "manana" in q) && listOf("a que hora entro", "a qué hora entro", "hora de entrada", "a que hora empiezo", "a qué hora empiezo").any { it in q }) {
            val empId = shiftNow?.optString("employeeId").orEmpty()
            val schedule = if (empId.isNotBlank()) WorkerScheduleStore.get(a, empId)
                else WorkerScheduleStore.all(a).singleOrNull()
            if (schedule == null) return "No encuentro un horario fijo registrado para ti. Pregúntale al patrón a qué hora entras mañana."
            return "Mañana entras a las " + schedule.entryHour + ", según tu horario fijo."
        }
        SeneApprovedKnowledge.answer(a, raw)?.let { return it }

        val today = fmt().format(Date())
        val parsedDate = requestedDate(q)
        val date = parsedDate ?: Date()
        val (from, until) = bounds(date)
        val label = fmt().format(date)
        val sales = Store.sales(a); val moves = Store.moves(a); val shift = Store.shift(a); val products = Store.products(a)
        val salesQuery = listOf("venta", "ventas", "vendí", "vendi", "vendido", "vendió", "vendio", "vendimos", "se vendió", "se vendio", "recaud").any { it in q }
        val moveQuery = listOf("movimiento", "movimientos", "proveedor", "pago", "gasto", "abasto").any { it in q }
        val stockQuery = listOf("stock", "inventario", "existencia", "agot", "producto").any { it in q }
        val cashQuery = listOf("caja", "efectivo", "dinero").any { it in q }
        // Las preguntas de procedimiento deben resolverse antes de consultar el stock.
        // Evita interpretar "¿por qué no puedo agregar inventario?" como búsqueda de existencias bajas.
        val inventoryHelp = listOf("agregar inventario", "añadir inventario", "no puedo agregar", "no me deja agregar",
            "como agrego", "cómo agrego", "como puedo agregar", "cómo puedo agregar", "registrar producto",
            "dar de alta", "llego proveedor", "llegó proveedor").any { it in q }
        if (inventoryHelp) return listOf(
            "Para recibir mercancía: escanea el código en VENTAS. Si es un producto nuevo o está agotado, la app te ofrecerá AGREGAR INVENTARIO. Captura la cantidad recibida y revisa los datos en las dos confirmaciones antes de guardar.",
            "Si llegó un producto que no aparece en el catálogo, escanea su código y elige AGREGAR INVENTARIO. Escribe descripción, precio de venta y cantidad recibida. Si ya existe pero está en cero, se conserva su descripción y precio; solo agregas las piezas que llegaron.",
            "El permiso del trabajador es para dar de alta productos nuevos que llegaron del proveedor o reponer productos agotados. No es para cambiar precios ni modificar existencias de productos que todavía tienen stock. Confirma cuidadosamente: el ingreso no se puede deshacer."
        ).random()

        // Guía de operación: se entrega una sola explicación breve por pregunta.
        val workflowHelp: String? = when {
            listOf("primer inventario", "crear inventario", "hacer inventario inicial", "inventario inicial", "dar de alta productos").any { it in q } ->
                listOf(
                    "Para crear el inventario inicial, entra a Soy Patrón y pulsa Hacer primer inventario. Escanea cada producto o captura su código, descripción, cantidad inicial y precio de venta. Pulsa AGREGAR PRODUCTO y, al terminar, GUARDAR INVENTARIO.",
                    "El primer inventario se captura desde Soy Patrón. Agrega los productos uno por uno con código, nombre, existencia y precio. Revisa la lista antes de guardar el archivo en INVENTARIO SENE.",
                    "Si todavía no existe un catálogo, el patrón debe crear el primer inventario. La app te pedirá seleccionar o crear la carpeta INVENTARIO SENE para guardar el respaldo con fecha y hora."
                ).random()
            listOf("guardar inventario", "guardar txt", "respaldo de inventario", "respaldar inventario", "exportar inventario", "copia de inventario", "carpeta segura").any { it in q } ->
                listOf(
                    "Para guardar una copia del stock, entra a Soy Patrón y pulsa GUARDAR TXT DEL STOCK. El archivo se guarda en INVENTARIO SENE. Si aún no configuraste la carpeta, selecciónala cuando la app lo solicite.",
                    "El respaldo del inventario se guarda como TXT con fecha y hora. Desde Soy Patrón usa GUARDAR TXT DEL STOCK; conserva esa carpeta para que SENE pueda guardar ahí los siguientes respaldos.",
                    "El respaldo TXT sirve para recuperar el catálogo y sus existencias. No lo confundas con el reporte de ventas del turno: son archivos distintos."
                ).random()
            listOf("cada cuanto", "cada cuánto", "dos horas", "2 horas", "reporte pendiente", "no me deja vender", "no permite vender", "bloqueo de venta").any { it in q } ->
                listOf(
                    "SENE pide guardar un reporte cada 3 horas. Cuando el contador llega a cero, aparece REPORTE PENDIENTE: GUARDA PARA CONTINUAR y se bloquea temporalmente el botón de venta hasta que guardes el reporte con GUARDAR REPORTE. Al guardarlo, se envía al servidor.",
                    "El aviso SIGUIENTE REPORTE EN cuenta el tiempo restante para el reporte de cada 3 horas. Si aparece REPORTE PENDIENTE: GUARDA PARA CONTINUAR, toca GUARDAR REPORTE; después podrás continuar vendiendo.",
                    "El reporte periódico es un respaldo de los movimientos del turno, cada 3 horas. No es un cobro adicional: sirve para guardar y conservar la información registrada en el servidor."
                ).random()
            listOf("cambiar precio", "modificar precio", "actualizar precio", "precio incorrecto", "subir precio", "bajar precio").any { it in q } ->
                listOf(
                    "Para cambiar un precio, entra a Soy Patrón, pulsa AGREGAR O MODIFICAR PRODUCTO y escanea el código. Selecciona MODIFICAR PRECIO, captura el nuevo importe y guarda. El trabajador no tiene permiso para cambiar precios.",
                    "Los precios se administran desde Soy Patrón con el PIN. Localiza el producto con el escáner y elige MODIFICAR PRECIO. Revisa el importe antes de confirmar.",
                    "Si el producto ya existe, el precio se conserva durante una recepción normal del trabajador. Para modificarlo debes entrar como patrón."
                ).random()
            listOf("quitar existencia", "quitar stock", "retirar producto", "ajustar inventario", "ajuste de inventario", "corregir existencia").any { it in q } ->
                listOf(
                    "Los ajustes manuales de existencia se hacen desde Soy Patrón. Entra a AGREGAR O MODIFICAR PRODUCTO, escanea el artículo y elige AGREGAR MÁS o QUITAR EXISTENCIA. El sistema no permite retirar más piezas de las que existen.",
                    "Para corregir una cantidad, el patrón debe localizar el producto con el escáner y elegir el ajuste correspondiente. La app guarda el cambio y registra un movimiento de ajuste.",
                    "El trabajador solo puede recibir productos nuevos o reponer productos agotados conforme al permiso de recepción. Los ajustes manuales del catálogo corresponden al patrón."
                ).random()
            listOf("no aparece el producto", "producto no registrado", "producto no encontrado", "sin registrar", "no está registrado", "no esta registrado", "producto agotado", "está agotado", "esta agotado").any { it in q } ->
                listOf(
                    "Si al escanear aparece NO REGISTRADO o el producto está agotado, el trabajador puede usar AGREGAR INVENTARIO para registrar la mercancía recibida del proveedor. Captura los datos solicitados y confirma antes de guardar.",
                    "Si es un producto nuevo, captura su descripción, precio y cantidad recibida. Si ya existe pero está en cero, se conserva el nombre y precio registrados y solo se agrega la cantidad recibida.",
                    "No uses esta opción para cambiar precios ni para aumentar productos que todavía tienen existencia. Está destinada a mercancía nueva o reposición recibida del proveedor."
                ).random()
            listOf("no escanea", "no lee el codigo", "no lee el código", "lector no funciona", "camara no abre", "cámara no abre", "permiso de camara", "permiso de cámara").any { it in q } ->
                listOf(
                    "En VENTAS pulsa ESCANEAR PRODUCTO y permite el acceso a la cámara si Android lo solicita. Busca buena iluminación y coloca el código dentro del recuadro. Si no lo lee, puedes escribir el código manualmente.",
                    "Si el escáner no abre, revisa en Ajustes de Android que SENE VENTAS tenga permiso de Cámara. Cierra y vuelve a abrir la app después de concederlo.",
                    "También puedes capturar el código en el campo Código de barras y pulsar AGREGAR AL TICKET. Verifica que no falte ni sobre ningún dígito."
                ).random()
            listOf("pago insuficiente", "no alcanza", "falta dinero", "pago incompleto", "cliente dio menos", "me dio menos").any { it in q } ->
                listOf(
                    "Si el efectivo recibido es menor que el total, SENE muestra cuánto falta y no registra la venta. Captura el importe correcto que entrega el cliente y cobra solo cuando cubra el total.",
                    "Revisa el TOTAL del ticket y el efectivo recibido. La app calcula automáticamente el cambio o cuánto falta; no confirma una venta con pago insuficiente.",
                    "No registres un cobro por fuera para cuadrar la caja. Corrige el importe recibido en el campo de pago antes de pulsar COBRAR."
                ).random()
            listOf("whatsapp no abre", "no abre whatsapp", "no puedo enviar", "no se envia", "no se envía", "cambiar numero", "cambiar número", "numero de reportes", "número de reportes").any { it in q } ->
                listOf(
                    "El número que recibe los reportes se configura desde Soy Patrón > CAMBIAR NÚMERO DE WHATSAPP. Captúralo con código de país, solo dígitos, y guarda. Para compartir necesitas tener WhatsApp instalado y conexión a Internet.",
                    "Si WhatsApp no abre, comprueba que esté instalado y actualizado. Revisa también que el número configurado en Soy Patrón incluya el código de país y sea correcto.",
                    "SENE prepara el texto del reporte y abre WhatsApp para que lo compartas. Revisa el destinatario y confirma el envío dentro de WhatsApp; la app no puede confirmar por sí sola que el mensaje llegó."
                ).random()
            listOf("iniciar turno", "comenzar turno", "encender y comenzar", "abrir turno", "entrar a ventas").any { it in q } ->
                listOf(
                    "Para iniciar tu turno, toca INICIAR TURNO, elige tu perfil, escribe tu PIN y cuenta el dinero de la caja. Después pulsa COMENZAR A TRABAJAR.",
                    "Antes de vender, inicia el turno: toca INICIAR TURNO, elige tu perfil y escribe tu PIN. Cuenta el dinero que recibes para empezar y confirma con COMENZAR A TRABAJAR.",
                    "El turno comienza tocando INICIAR TURNO y eligiendo tu perfil con tu PIN. Cuenta únicamente el efectivo que te entregan al inicio para la caja y pulsa COMENZAR A TRABAJAR."
                ).random()
            listOf("cargar txt", "cargar desde txt", "importar txt", "archivo txt", "inventario desde txt", "cargar inventario").any { it in q } ->
                listOf(
                    "La carga del inventario TXT se hace desde Soy Patrón (PIN). Entra a Cargar inventario desde TXT, selecciona el archivo de inventario y espera la confirmación. Después el catálogo queda guardado en el teléfono para trabajar en VENTAS.",
                    "Para sustituir o cargar el catálogo, entra a Soy Patrón, abre Cargar inventario desde TXT y elige el archivo correcto. Verifica que sea el respaldo de inventario que deseas usar antes de confirmar.",
                    "El trabajador no necesita importar el TXT al comenzar cada turno si el inventario ya está cargado en el teléfono. La carga y administración del archivo corresponden a Soy Patrón."
                ).random()
            listOf("escanear", "lector", "codigo de barras", "código de barras", "buscar producto").any { it in q } ->
                listOf(
                    "En VENTAS pulsa ESCANEAR PRODUCTO y apunta la cámara al código de barras. Cuando lo lea, revisa el producto y agrégalo al ticket. También puedes escribir el código manualmente.",
                    "Si el lector no captura el código, puedes escribirlo en el campo Código de barras y pulsar AGREGAR AL TICKET. Comprueba que el código corresponda al producto que entregas.",
                    "Escanea cada artículo que el cliente llevará. Si el producto está registrado y tiene existencia, se agrega al ticket; si no está registrado o está agotado, la app ofrece la opción de recepción de proveedor."
                ).random()
            listOf("hacer una venta", "realizar una venta", "cobrar", "cobro", "ticket", "cuanto me pagan", "cuánto me pagan", "dar cambio").any { it in q } ->
                listOf(
                    "Para cobrar, escanea los productos para formar el ticket. Captura cuánto te entrega el cliente y revisa TOTAL y Cambio a dar. Pulsa COBRAR solo cuando el pago sea suficiente.",
                    "Agrega al ticket únicamente los productos que el cliente comprará. Antes de cobrar, verifica cantidades, total y efectivo recibido. La app calcula el cambio y descuenta las piezas del inventario al guardar la venta.",
                    "Si el cliente entrega más dinero que el total, SENE calcula el cambio. Si entrega menos, te muestra cuánto falta y no registra la venta hasta que el pago cubra el total."
                ).random()
            listOf("limpiar ticket", "borrar ticket", "quitar ticket", "me equivoque", "me equivoqué", "cancelar venta").any { it in q } ->
                listOf(
                    "Si todavía no has cobrado, usa Limpiar ticket para vaciar los artículos capturados y empezar de nuevo. Hazlo antes de registrar la venta.",
                    "Revisa el ticket antes de cobrar. Si aún no se ha registrado, puedes limpiarlo y volver a escanear los productos correctos. Si ya se cobró, no intentes corregirlo creando otra venta; solicita al patrón que revise el movimiento.",
                    "La opción Limpiar ticket solo borra los artículos pendientes de cobro; no elimina ventas que ya quedaron registradas."
                ).random()
            listOf("pagar proveedor", "pago proveedor", "pago a proveedor", "abonar proveedor", "gasto proveedor").any { it in q } ->
                listOf(
                    "Al registrar Llegó proveedor puedes indicar cuánto pagarás en ese momento. La app descuenta ese importe de la caja y registra el pago como movimiento del turno. Si no pagarás ahora, captura 0.",
                    "Antes de confirmar el ingreso, escribe el importe que realmente entregarás al proveedor. No puede superar el efectivo disponible en caja. Revisa el resumen dos veces porque el registro no se puede deshacer.",
                    "Los pagos a proveedores se descuentan de la caja disponible y aparecen en el resumen y reporte del turno. La recepción de mercancía y el pago quedan registrados como movimientos."
                ).random()
            listOf("cerrar turno", "finalizar turno", "terminar turno", "cierre de turno", "reporte final", "enviar reporte", "mandar reporte", "whatsapp").any { it in q } ->
                listOf(
                    "Para terminar, usa la opción de reporte o cierre de turno en VENTAS. SENE prepara el reporte con ventas, pagos a proveedores y el inventario actualizado; al guardarlo, se envía al servidor. Verifica que se haya guardado.",
                    "El reporte de cierre reúne los movimientos del turno y el stock al momento del respaldo. Si es la primera vez, la app puede pedir elegir la carpeta donde guardará los TXT. Sigue el selector y concede permiso a la carpeta.",
                    "Antes de cerrar, revisa ventas y pagos a proveedores. Genera el reporte final y guárdalo; al guardarlo se envía al servidor. Conserva el TXT como respaldo."
                ).random()
            listOf("soy patron", "soy patrón", "administrador", "pin", "cambiar whatsapp", "numero de whatsapp", "número de whatsapp").any { it in q } ->
                listOf(
                    "Soy Patrón es el área administrativa protegida por PIN. Desde ahí se puede crear el inventario inicial, administrar productos, consultar el inventario, guardar un TXT, cargar inventario desde TXT y cambiar el número de WhatsApp para reportes.",
                    "Las tareas administrativas se realizan desde Soy Patrón y requieren el PIN. El trabajador debe usar VENTAS para atender clientes y registrar recepciones permitidas; no debe modificar el catálogo ni sus precios.",
                    "Si necesitas cambiar el WhatsApp que recibe los reportes, entra a Soy Patrón, pulsa Cambiar número de WhatsApp, captura el número con código de país y guarda."
                ).random()
            listOf("hora de internet", "hora del celular", "reloj", "fecha y hora", "no avanza la hora").any { it in q } ->
                listOf(
                    "SENE muestra por separado la hora del celular y la hora de Internet. La hora del teléfono avanza continuamente; la de Internet se consulta al iniciar y después se mantiene avanzando con el reloj interno.",
                    "Si la hora de Internet no está disponible, revisa la conexión. La hora del celular sigue mostrándose y los reportes conservan la fecha y hora registradas por el dispositivo.",
                    "En Inicio de Turno puedes consultar la hora de Internet. En VENTAS también se muestran ambos relojes para que puedas comparar la hora del teléfono con la referencia de Internet."
                ).random()
            listOf("que puede hacer la ia", "qué puede hacer la ia", "inteligencia artificial", "chat ia", "chat sene", "preguntarte").any { it in q } ->
                listOf(
                    "Puedo orientarte sobre el uso de SENE VENTAS y consultar los registros locales de ventas, movimientos, caja e inventario. No puedo cobrar, modificar existencias ni cerrar el turno desde este chat.",
                    "Pregúntame cómo realizar una tarea o consulta los datos guardados en este teléfono. Mis respuestas se basan en las funciones y registros disponibles en la app; no sustituyo la autorización del patrón.",
                    "Puedo explicarte un procedimiento y ayudarte a revisar información registrada. Por seguridad, el chat no ejecuta ventas, pagos, cambios de inventario ni operaciones administrativas."
                ).random()
            else -> null
        }
        if (workflowHelp != null) return workflowHelp
        if (listOf("qué fecha", "que fecha", "qué día", "que dia", "fecha de hoy", "qué hora", "que hora").any { it in q })
            return "Hoy es " + today + ". La hora del teléfono y la hora de Internet se muestran por separado en SENE VENTAS."
        if (cashQuery) {
            if (shift == null) return "No hay un turno activo. La caja se calcula al iniciar un turno."
            val start = shift.optLong("startTs", 0L)
            var sold = 0.0
            for (i in 0 until sales.length()) { val x = sales.optJSONObject(i) ?: continue; if (x.optLong("ts", 0L) >= start) sold += x.optDouble("subtotal") }
            // F-21: la caja estimada es la misma del cierre (Store.cashBalance):
            // caja inicial + ventas - proveedor - préstamos. Antes no restaba
            // los préstamos y decía $900 más de lo real con un préstamo de $900.
            val expenses = Store.providerExpenses(a, start); val loans = Store.loanDisbursements(a, start); val opening = shift.optDouble("cash")
            return "RESUMEN DE CAJA\nTrabajador: " + shift.optString("worker") + "\nCaja inicial: " + Store.money(opening) +
                "\nVentas del turno: " + Store.money(sold) + "\nPagos a proveedores: " + Store.money(expenses) +
                "\nPréstamos entregados: " + Store.money(loans) +
                "\nCAJA ACTUAL ESTIMADA: " + Store.money(Store.cashBalance(a))
        }
        if (salesQuery) {
            if (parsedDate == null) return "No entendí qué fecha me pides. Escríbela completa en formato DD/MM/AAAA, por ejemplo: «ventas del 05/11/2026»."
            var total = 0.0; var units = 0; var count = 0
            val names = linkedMapOf<String, Int>()
            for (i in 0 until sales.length()) {
                val x = sales.optJSONObject(i) ?: continue; val ts = x.optLong("ts", 0L)
                if (ts in from until until || (ts == 0L && x.optString("time").startsWith(label))) {
                    total += x.optDouble("subtotal"); units += x.optInt("qty", 1); count++
                    val name = x.optString("name", "Producto"); names[name] = (names[name] ?: 0) + x.optInt("qty", 1)
                }
            }
            if (count == 0) return "No encuentro ventas registradas para el " + label + "."
            val detail = names.entries.sortedByDescending { it.value }.take(8).joinToString("\n") { "• " + it.key + ": " + it.value + " pza(s)" }
            return "VENTAS DEL " + label + "\nTotal: " + Store.money(total) + "\nRenglones: " + count + "\nPiezas: " + units + "\n\nProductos con movimiento:\n" + detail
        }
        if (moveQuery) {
            if (parsedDate == null) return "No entendí qué fecha me pides. Escríbela completa en formato DD/MM/AAAA, por ejemplo: «movimientos del 05/11/2026»."
            val found = mutableListOf<String>(); var paid = 0.0
            for (i in 0 until moves.length()) {
                val x = moves.optJSONObject(i) ?: continue; val ts = x.optLong("ts", 0L)
                if (!(ts in from until until || (ts == 0L && x.optString("time").startsWith(label)))) continue
                if (x.optString("type") == "PROVIDER_PAYMENT") paid += x.optDouble("amount")
                found.add("• " + x.optString("time") + ": " + x.optString("text", "Movimiento registrado"))
            }
            if (found.isEmpty()) return "No encuentro movimientos registrados para el " + label + ". Puedes pedirme otra fecha en formato DD/MM/AAAA."
            return "MOVIMIENTOS DEL " + label + "\n" + found.takeLast(30).joinToString("\n") + "\n\nPagos a proveedores: " + Store.money(paid)
        }
        if (stockQuery) {
            if (products.length() == 0) return "Todavía no hay inventario cargado."
            val search = Regex("""(?:de|del|para)\s+(.+)$""").find(q)?.groupValues?.get(1)?.trim()
            if (!search.isNullOrBlank() && search !in listOf("hoy", "ayer", "inventario", "stock")) {
                for (i in 0 until products.length()) {
                    val p = products.optJSONObject(i) ?: continue
                    if (p.optString("name").lowercase(locale).contains(search) || p.optString("code").contains(search))
                        return "INVENTARIO · " + p.optString("name") + "\nCódigo: " + p.optString("code") + "\nExistencia: " + p.optInt("stock") + "\nPrecio: " + Store.money(p.optDouble("price"))
                }
            }
            val low = mutableListOf<String>(); var units = 0
            for (i in 0 until products.length()) { val p = products.optJSONObject(i) ?: continue; units += p.optInt("stock"); if (p.optInt("stock") <= 3) low.add(p.optString("name") + ": " + p.optInt("stock")) }
            return "INVENTARIO ACTUAL\nProductos: " + products.length() + "\nPiezas: " + units + "\nÚltima actualización: " + Store.stockUpdatedAtText(a) +
                "\n\n" + if (low.isEmpty()) "No detecto productos con 3 piezas o menos." else "Existencias bajas:\n" + low.take(15).joinToString("\n")
        }
        if (listOf("cómo", "como ", "ayuda", "para qué", "funciona", "usar", "aplicación", "app", "sene ventas").any { it in q })
            return "Puedo consultar ventas por día, movimientos, pagos a proveedores, caja e inventario. Ejemplos:\n• ¿Cuánto vendí hoy?\n• ¿Qué movimientos hubo ayer?\n• Ventas del 05/11/2026\n• ¿Cuánto queda en caja?\n• ¿Qué productos tienen poco stock?\n\nNo hago cobros, cambios de inventario ni cierres desde el chat."
        if (listOf("fecha", "hoy", "ayer", "anteayer", "antier", "/", "mañana").any { it in q })
            return "Hoy es " + today + ". Para consultar otro día escribe la fecha completa DD/MM/AAAA, por ejemplo: «ventas del 05/11/2026»."
        return "Puedo ayudarte con ventas, movimientos, pagos a proveedores, caja e inventario. Prueba: «¿Cuánto vendí hoy?», «¿Qué movimientos hubo ayer?» o «¿Cuánto queda en caja?». Mis respuestas se basan en los registros locales de esta app."
    }
}


/**
 * Conversación natural limitada a la sesión actual del chat.
 * No guarda mensajes ni envía contexto a Internet o al servidor.
 * Las consultas que requieren registros reales siguen pasando a SeneLocalAssistant.
 */
private class SeneConversation {
    private val locale = Locale("es", "MX")
    private var topic = ""
    private var pending = ""
    private var rememberedCost: Double? = null
    private var rememberedPrice: Double? = null

    private fun normalize(value: String): String =
        java.text.Normalizer.normalize(value.lowercase(locale), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9.$% ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    // F-23: siempre 2 decimales, punto decimal y separador de miles ($100.50, $1,000.50).
    private fun money(value: Double): String =
        "$" + String.format(Locale.US, "%,.2f", value)

    fun respond(raw: String): String? {
        val q = normalize(raw)
        if (q.isBlank()) return null

        // Respuestas a aclaraciones pendientes: permiten contestar "50 y 80".
        if (pending == "profit" || (rememberedCost == null && Regex("^\\d+(?:[.,]\\d+)?\\s+y\\s+\\d+(?:[.,]\\d+)?$").matches(q))) {
            val nums = Regex("\\d+(?:[.,]\\d+)?").findAll(q).mapNotNull { it.value.replace(",", ".").toDoubleOrNull() }.toList()
            if (nums.size >= 2) {
                rememberedCost = nums[0]; rememberedPrice = nums[1]; pending = ""
                val gain = nums[1] - nums[0]
                return if (gain < 0) "Hay algo que revisar: el costo es " + money(nums[0]) + " y el precio de venta es " + money(nums[1]) + ", así que la diferencia es una pérdida de " + money(-gain) + " por unidad. ¿Confirmamos esos datos?"
                else "Tu ganancia bruta por unidad es de " + money(gain) + ", antes de otros gastos."
            }
        }
        if (pending == "monthly_profit") {
            pending = ""
            return "Gracias. Para calcularlo correctamente también necesitamos conocer los gastos del mes. Si me compartes ventas, costo de mercancía y gastos, lo calculamos paso a paso."
        }

        // Captura de costo/precio y correcciones dentro de la misma conversación.
        val costMatch = Regex("(?:costo|cuesta|compro|compre|me costo)\\s*(?:era|es|de)?\\s*\\$?([0-9]+(?:[.,][0-9]{1,2})?)").find(q)
        val priceMatch = Regex("(?:vendo|vender|precio de venta|lo vendo)\\s*(?:a|en|por)?\\s*\\$?([0-9]+(?:[.,][0-9]{1,2})?)").find(q)
        if (costMatch != null) rememberedCost = costMatch.groupValues[1].replace(",", ".").toDoubleOrNull()
        if (priceMatch != null) rememberedPrice = priceMatch.groupValues[1].replace(",", ".").toDoubleOrNull()
        if (rememberedCost != null && rememberedPrice != null && (costMatch != null || priceMatch != null)) {
            val gain = rememberedPrice!! - rememberedCost!!
            return if (gain < 0) "Hay algo que no coincide: compras a " + money(rememberedCost!!) + " y vendes a " + money(rememberedPrice!!) + ". La diferencia es una pérdida de " + money(-gain) + " por unidad. Revisemos los datos."
            else "Perfecto, tengo esos datos para este cálculo. Tu ganancia bruta es de " + money(gain) + " por unidad. Si corriges algún dato, actualizo el cálculo."
        }
        if (q.startsWith("perdon") || q.startsWith("me equivoque")) {
            val n = Regex("\\$?([0-9]+(?:[.,][0-9]{1,2})?)").find(q)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()
            if (n != null && rememberedCost != null) {
                rememberedCost = n
                val gain = (rememberedPrice ?: n) - n
                return "No hay problema. Actualizo el costo a " + money(n) + ". " + if (rememberedPrice != null) "La ganancia bruta ahora es " + money(gain) + " por unidad." else "¿Cuál es el precio de venta?"
            }
        }

        // Respuestas sociales.
        if (q in listOf("hola", "hola sene", "hola sene ia", "buenos dias", "buenas tardes", "buenas noches", "que tal"))
            return "¡Hola! Qué gusto saludarte. ¿Cómo va tu negocio hoy? ¿En qué te puedo ayudar?"
        if (q in listOf("como estas", "como esta sene", "que tal estas"))
            return "¡Muy bien y lista para ayudarte! ¿Qué vamos a revisar hoy en tu negocio?"
        if (q.startsWith("gracias") || q.contains("muchas gracias"))
            return "¡Para eso estoy! Me alegra que te haya servido. Aquí seguimos trabajando para que tu negocio vaya mejor."
        if (q.contains("hasta manana") || q == "adios" || q == "nos vemos")
            return "¡Con mucho gusto! Que tengas un excelente día y que mañana tengas muchas ventas."
        if (q.contains("no se que hacer hoy") || q.contains("no se que preguntar"))
            return "Podemos empezar revisando tus ventas, inventario o gastos. También podemos pensar en una estrategia para atraer más clientes."
        if (q.contains("hoy vendi muy poco") || q.contains("vendi poco"))
            return "Hay días más tranquilos que otros. Podemos revisar qué ocurrió y pensar en una acción sencilla para mejorar las ventas de mañana."
        if (q == "si" || q == "ok" || q == "vale" || q == "entiendo") {
            return when (topic) {
                "ventas" -> "Perfecto. Podemos revisar tus productos más solicitados y pensar cómo darles mayor visibilidad."
                "promocion" -> "Una buena opción es ofrecer un paquete o una promoción temporal, cuidando que el precio siga cubriendo tus costos."
                else -> "¡Claro! Dime qué te gustaría revisar y lo vemos juntos."
            }
        }

        // Mantener el hilo de la conversación.
        if (q.contains("como puedo vender mas") || q.contains("quiero vender mas")) {
            topic = "ventas"
            return "Podemos empezar por tus productos más solicitados. ¿Quieres que pensemos cómo promocionarlos?"
        }
        if (q.startsWith("y como los promociono") || q.contains("como los promociono") || q.contains("y que promocion")) {
            topic = "promocion"
            return "Para esos productos, puedes probar promociones por tiempo limitado o paquetes. Lo importante es cuidar tu margen de ganancia."
        }
        if (q.contains("compro mas mercancia") || q.contains("debo comprar mas") || q.contains("resurtir"))
            return "Antes de decidir, revisemos cuánto tienes, qué tanto se vende y cuánto tarda tu proveedor en surtir."
        if (q.contains("organizar mi negocio"))
            return "Vamos por partes. Primero ordenamos tus productos, después revisamos ventas y gastos, y finalmente establecemos una rutina de revisión."
        if (q.contains("que me recomiendas") || q.contains("dame un consejo"))
            return "Si hoy tienes tiempo, revisa tus productos de mayor movimiento. Mantenerlos disponibles puede ayudarte a evitar ventas perdidas."

        // Cálculos y aclaraciones.
        if (q.contains("calcular una ganancia") || q.contains("calcular mi ganancia")) {
            pending = "profit"
            return "Claro. ¿Cuál es el costo y el precio de venta? Puedes escribirlos, por ejemplo: 50 y 80."
        }
        if (q.contains("cuanto gane") || q.contains("cuanto gano") || q.contains("ganancia del mes")) {
            pending = "monthly_profit"
            return "Claro, pero necesito saber de qué periodo hablamos y si quieres calcular la ganancia con costos y gastos o solo la diferencia entre venta y costo."
        }
        if (q.contains("cuanto gano al mes") || q.contains("ganar al mes")) {
            pending = "monthly_profit"
            return "¿Cuánto vendes aproximadamente al mes y cuánto te cuesta la mercancía vendida?"
        }
        if (q.contains("margen de ganancia") || q.contains("que es el margen"))
            return "Es la parte de cada venta que queda después de descontar el costo del producto. Te ayuda a saber qué tan rentable es venderlo."
        if (q.contains("explicamelo mas facil") || q.contains("mas sencillo"))
            return "Claro. Dicho sencillo: es el dinero que te queda después de pagar lo que te costó el producto."
        if (q.contains("ganar 30") || q.contains("que significa ganar"))
            return "Significa que por cada $100 de venta, $30 representan el margen de ganancia, según la forma en que hayas calculado ese porcentaje."
        if (q.contains("que producto me conviene") || q.contains("comparar dos productos"))
            return "Para comparar necesito que me digas qué dos productos quieres comparar, y de cada uno su costo y su precio de venta. Sin esos datos no te puedo decir cuál deja más ganancia."
        if (q.contains("20 mas 30") || q.contains("20 + 30")) return "Son 50."
        if (q.contains("explicame como mejorar mis ganancias"))
            return "Claro. Podemos revisar costos, precios, gastos, productos más vendidos y promociones para encontrar oportunidades."

        // Orientación y transparencia.
        if (q.contains("donde reviso mi inventario"))
            return "Te puedo orientar para localizar el módulo de inventario y revisar las existencias de tus productos."
        if (q.contains("que significa este resultado"))
            return "Compárteme el dato o resultado que aparece y te explico qué significa y qué puedes hacer."
        if (q.contains("que se esta vendiendo mas") || q.contains("que se vende mas"))
            return "Entiendo que quieres conocer tus productos con mayor movimiento. Podemos revisar las cantidades vendidas en el periodo disponible."
        if (q.contains("no tengo informacion suficiente") || q.contains("no sabes"))
            return "No tengo información suficiente para asegurarlo. Prefiero decírtelo claramente antes que darte un dato incorrecto."

        return null
    }
}
