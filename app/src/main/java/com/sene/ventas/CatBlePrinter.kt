package com.sene.ventas

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Protocolo V5G ("51 78") de las impresoras térmicas BLE tipo "cat printer"
 * (Funprint MX10, MX06, C9, GB01 y similares).
 *
 * Fuentes (código real, no inventado):
 * - NaitLee/Cat-Printer (GPL-3.0): https://github.com/NaitLee/Cat-Printer
 *   printer_lib/commander.py (trama, comandos, CRC8), printer.py (flujo de
 *   impresión, MTU, pausa/reanudación por notificación), printer_lib/models.py
 *   (MX10: 384 puntos por línea, sin "start_printing_new", alimentación con
 *   filas en blanco en vez de comando de avance).
 * - purrint (MIT): https://github.com/raidenmaister/purrint
 *   src/purrint/protocol/v5g.py (trabajo verificado en MX10 real, firmware
 *   1.0.11: orden del trabajo, densidad, calidad, energía), frames.py (trama),
 *   crc.py (CRC8 polinomio 0x07), transport.py (layouts GATT ae30/af30/ff00/
 *   200a y selección de características).
 *
 * Trama: 51 78 | comando | 00 | largo_bajo | largo_alto | datos |
 *         crc8(datos) | FF. CRC8: polinomio 0x07, inicio 0.
 * Trabajo (orden verificado en MX10): F2 densidad, A3 estado, A4 calidad,
 * A6 inicio de rejilla, AF energía, BE modo imagen, BD velocidad, A2 filas,
 * BD velocidad de avance, A1 avance, A6 fin de rejilla, A3 estado.
 * La impresora avisa AE 10 (pausa, búfer lleno) y AE 00 (sigue) por
 * notificación en la característica RX.
 */
object CatProtocol {
    const val WIDTH_DOTS = 384
    const val BYTES_PER_ROW = 48

    // L27 (auditoria 2026-12-07): ancho en puntos segun el papel elegido.
    // 57/58 mm: 384 puntos (lo de siempre); 80 mm: 576 puntos.
    fun widthDotsForPaper(paperWidthMm: Int): Int = if (paperWidthMm == 80) 576 else 384
    fun bytesPerRowForWidth(widthDots: Int): Int = widthDots / 8

    private const val CMD_FEED = 0xA1
    private const val CMD_LINE = 0xA2
    private const val CMD_GET_STATE = 0xA3
    private const val CMD_QUALITY = 0xA4
    private const val CMD_LATTICE = 0xA6
    private const val CMD_ENERGY = 0xAF
    private const val CMD_SPEED = 0xBD
    private const val CMD_MODE = 0xBE
    private const val CMD_DENSITY = 0xF2

    private val LATTICE_START = b(0xAA, 0x55, 0x17, 0x38, 0x44, 0x5F, 0x5F, 0x5F, 0x44, 0x38, 0x2C)
    private val LATTICE_END = b(0xAA, 0x55, 0x17, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x17)
    val FLOW_PAUSE = b(0x51, 0x78, 0xAE, 0x01, 0x01, 0x00, 0x10, 0x70, 0xFF)
    val FLOW_RESUME = b(0x51, 0x78, 0xAE, 0x01, 0x01, 0x00, 0x00, 0x00, 0xFF)

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    fun crc8(data: ByteArray): Int {
        var c = 0
        for (raw in data) {
            c = c xor (raw.toInt() and 0xFF)
            repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF }
        }
        return c
    }

    fun frame(cmd: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(6 + payload.size + 2)
        out[0] = 0x51.toByte(); out[1] = 0x78.toByte()
        out[2] = cmd.toByte(); out[3] = 0
        out[4] = (payload.size and 0xFF).toByte()
        out[5] = ((payload.size shr 8) and 0xFF).toByte()
        payload.copyInto(out, 6)
        out[6 + payload.size] = crc8(payload).toByte()
        out[7 + payload.size] = 0xFF.toByte()
        return out
    }

    /**
     * Trabajo completo para una lista de filas raster (48 bytes cada una).
     * Oscuridad al MÁXIMO del preset de purrint para la MX10 (nivel 7, el más
     * oscuro que ofrece la app del fabricante; valores de purrint
     * protocol/v5g.py y catalog.py, no inventados):
     * - densidad F2 = 150 (perfil por defecto V5G para MX10: bajo 90, medio
     *   120, alto 150, tope 200; el nivel 7 da 150).
     * - energía AF = 20000 (nivel 7 de ENERGY_LEVELS 5000..20000).
     * - calidad A4 = 5 (0x35, máxima 1..5).
     * La velocidad se deja en 10 (la de imágenes en purrint; el preset de
     * oscuridad no la cambia). El umbral ya era máximo: en bitmapToRows todo
     * píxel que no es blanco puro sale negro, y el texto se dibuja sin
     * suavizado, así que lo tenue era falta de calor, no del umbral.
     */
    fun buildJob(rows: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(frame(CMD_DENSITY, b(0x01, 150))) // densidad máxima del preset (nivel 7)
        out.write(frame(CMD_GET_STATE, b(0x00)))
        out.write(frame(CMD_QUALITY, b(0x35))) // calidad 5, máxima (1..5)
        out.write(frame(CMD_LATTICE, LATTICE_START))
        out.write(frame(CMD_ENERGY, b(0x20, 0x4E))) // 20000, nivel 7 (el más oscuro), 2 bytes, el bajo primero
        out.write(frame(CMD_MODE, b(0x00))) // 0 = imagen
        out.write(frame(CMD_SPEED, b(0x0A)))
        for (row in rows) out.write(frame(CMD_LINE, row))
        out.write(frame(CMD_SPEED, b(0x19)))
        out.write(frame(CMD_FEED, b(48, 0))) // avanza 48 puntos (~6 mm)
        out.write(frame(CMD_LATTICE, LATTICE_END))
        out.write(frame(CMD_GET_STATE, b(0x00)))
        return out.toByteArray()
    }

    /**
     * Dibuja el ticket en una imagen de [widthDots] puntos de ancho
     * (384 para papel de 57/58 mm, 576 para papel de 80 mm; L27).
     * Si [barcodeText] no es nulo, dibuja el código de barras Code 128 al
     * final (para corregir la venta escaneando el ticket) y el folio como
     * texto debajo.
     */
    fun renderTicketBitmap(lines: List<String>, barcodeText: String?, folioText: String? = null, widthDots: Int = WIDTH_DOTS): Bitmap {
        val width = widthDots.coerceIn(384, 576)
        val paint = Paint().apply {
            color = Color.BLACK
            typeface = Typeface.MONOSPACE
            textSize = 24f
            isAntiAlias = false
        }
        val lineHeight = 33
        val wrapped = ArrayList<String>()
        for (line in lines) {
            if (line.isEmpty()) {
                wrapped.add("")
                continue
            }
            var rest = line
            while (paint.measureText(rest) > width) {
                var cut = rest.length
                while (cut > 1 && paint.measureText(rest.substring(0, cut)) > width) cut--
                wrapped.add(rest.substring(0, cut))
                rest = rest.substring(cut)
            }
            wrapped.add(rest)
        }
        val code = barcodeText?.takeIf { it.isNotBlank() }
        val hasCode = code != null
        // Código de barras Code 128 (decisión del dueño 2026-12-06: el QR
        // no lo leía el escáner). Lleva el código corto (12 caracteres).
        // Ancho 384 puntos (todo el papel) y alto 100 puntos (12.5 mm):
        // las barras son altas y el escáner lo lee por una sola línea,
        // mucho más fácil que la cuadrícula del QR.
        val barcodeWidth = if (hasCode) width else 0
        val barcodeHeight = if (hasCode) 100 else 0
        // El folio en líneas que sí caben en los 384 puntos: antes se
        // dibujaba en una sola línea de ~690 px y salía cortado.
        val folioPaint = Paint().apply {
            color = Color.BLACK
            typeface = Typeface.MONOSPACE
            textSize = 20f
            isAntiAlias = false
        }
        val folio = (folioText ?: barcodeText)?.takeIf { it.isNotBlank() }
        val folioLines = ArrayList<String>()
        if (folio != null) {
            var rest = "FOLIO: $folio"
            while (folioPaint.measureText(rest) > width) {
                var cut = rest.length
                while (cut > 1 && folioPaint.measureText(rest.substring(0, cut)) > width) cut--
                folioLines.add(rest.substring(0, cut))
                rest = rest.substring(cut)
            }
            folioLines.add(rest)
        }
        val height = wrapped.size * lineHeight +
            (if (hasCode) barcodeHeight + folioLines.size * lineHeight + lineHeight else 0) + 8
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        var y = lineHeight - 8
        for (w in wrapped) {
            canvas.drawText(w, 0f, y.toFloat(), paint)
            y += lineHeight
        }
        if (code != null) {
            try {
                val hints = mapOf(EncodeHintType.MARGIN to 2)
                val matrix = MultiFormatWriter().encode(code, BarcodeFormat.CODE_128, barcodeWidth, barcodeHeight, hints)
                val codeBmp = Bitmap.createBitmap(barcodeWidth, barcodeHeight, Bitmap.Config.ARGB_8888)
                for (yy in 0 until barcodeHeight) for (xx in 0 until barcodeWidth) {
                    codeBmp.setPixel(xx, yy, if (matrix.get(xx, yy)) Color.BLACK else Color.WHITE)
                }
                canvas.drawBitmap(codeBmp, ((width - barcodeWidth) / 2).toFloat(), y.toFloat(), null)
                y += barcodeHeight
            } catch (_: Exception) {
                // Si falla el codigo, el folio se dibuja igual abajo, fuera del try.
            }
            // M33 (auditoria 2026-12-07): el folio se dibuja fuera del try del
            // codigo de barras: si el dibujo del codigo falla, el ticket sale
            // sin codigo pero CON folio.
            for (fl in folioLines) {
                canvas.drawText(fl, (width - folioPaint.measureText(fl)) / 2, (y + 24).toFloat(), folioPaint)
                y += lineHeight
            }
        }
        return bmp
    }

    /**
     * Convierte la imagen a filas de 48 bytes. Bit 0 = punto de la izquierda,
     * 1 = negro. Quita las filas blancas del final.
     */
    // L27: las filas tienen tantos bytes como pide el ancho del bitmap
    // (48 bytes para 384 puntos, 72 para 576 puntos de papel de 80 mm).
    fun bitmapToRows(bmp: Bitmap, bytesPerRow: Int = BYTES_PER_ROW): List<ByteArray> {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val all = ArrayList<ByteArray>(h)
        var lastNonBlank = -1
        for (y in 0 until h) {
            val row = ByteArray(bytesPerRow)
            var blank = true
            for (x in 0 until w) {
                if (pixels[y * w + x] and 0xFFFFFF != 0xFFFFFF) {
                    row[x / 8] = (row[x / 8].toInt() or (1 shl (x % 8))).toByte()
                    blank = false
                }
            }
            all.add(row)
            if (!blank) lastNonBlank = y
        }
        val rows = ArrayList<ByteArray>()
        for (i in 0..lastNonBlank.coerceAtLeast(0)) rows.add(all[i])
        return rows
    }
}

/**
 * Impresora BLE tipo "cat printer" (Funprint MX10 y familia) por GATT.
 * Usar solo desde un hilo en segundo plano: connectBlocking y
 * printBitmapBlocking esperan hasta 12 s / 60 s.
 */
class CatBlePrinter(context: Context, val address: String) {
    private val appContext = context.applicationContext
    @Volatile var isConnected = false
        private set
    var lastError: String? = null
        private set

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    @Volatile private var paused = false
    @Volatile private var mtu = 23
    private var writeLatch: CountDownLatch? = null
    private var connectLatch: CountDownLatch? = null
    @Volatile private var connectOk = false

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false
                if (!connectOk) connectLatch?.countDown()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                connectOk = false
                connectLatch?.countDown()
                return
            }
            var found = false
            for ((svc, wr, nt) in GATT_LAYOUTS) {
                val s = g.getService(UUID.fromString(svc)) ?: continue
                val w = s.getCharacteristic(UUID.fromString(wr)) ?: continue
                writeChar = w
                notifyChar = s.getCharacteristic(UUID.fromString(nt))
                found = true
                break
            }
            if (!found) {
                for (svc in g.services) for (ch in svc.characteristics) {
                    val props = ch.properties
                    if (writeChar == null &&
                        (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 ||
                            props and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
                    ) writeChar = ch
                    if (notifyChar == null &&
                        (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 ||
                            props and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0)
                    ) notifyChar = ch
                }
            }
            if (writeChar == null) {
                connectOk = false
                connectLatch?.countDown()
                return
            }
            val n = notifyChar
            if (n != null) {
                try {
                    g.setCharacteristicNotification(n, true)
                    val d = n.getDescriptor(CCCD_UUID)
                    if (d != null) {
                        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        g.writeDescriptor(d)
                    }
                } catch (_: Exception) {
                }
            }
            try {
                if (!g.requestMtu(247)) finishConnect()
            } catch (_: Exception) {
                finishConnect()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtuValue: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = mtuValue
            finishConnect()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            writeLatch?.countDown()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val data = ch.value ?: return
            if (data.contentEquals(CatProtocol.FLOW_PAUSE)) paused = true
            else if (data.contentEquals(CatProtocol.FLOW_RESUME)) paused = false
        }
    }

    private fun finishConnect() {
        isConnected = true
        connectOk = true
        connectLatch?.countDown()
    }

    /**
     * Conecta por BLE. Devuelve true si quedó lista para imprimir.
     * L29 (auditoria 2026-12-07): 2 intentos de verdad (antes un solo
     * connectGatt), con una pausa corta entre ellos. El timeout de 12 s
     * por intento no cambia. Usar solo desde un hilo en segundo plano.
     */
    fun connectBlocking(timeoutMs: Long = 12000): Boolean {
        if (isConnected && gatt != null) return true
        repeat(2) { attempt ->
            if (connectBlockingOnce(timeoutMs)) return true
            if (attempt < 1) {
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                }
            }
        }
        return false
    }

    private fun connectBlockingOnce(timeoutMs: Long): Boolean {
        if (isConnected && gatt != null) return true
        if (gatt != null) disconnect()
        lastError = null
        connectOk = false
        connectLatch = CountDownLatch(1)
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            lastError = "Sin Bluetooth"
            return false
        }
        val device: BluetoothDevice
        try {
            device = adapter.getRemoteDevice(address)
        } catch (e: Exception) {
            lastError = "Dirección inválida"
            return false
        }
        try {
            gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            lastError = e.message ?: "No se pudo conectar"
            return false
        }
        val done = connectLatch?.await(timeoutMs, TimeUnit.MILLISECONDS) ?: false
        connectLatch = null
        // L30 (auditoria 2026-12-07): si el latch expiro no se da por buena
        // la conexion aunque writeChar ya exista: sin confirmacion no se
        // sabe si la impresora quedo lista para imprimir.
        if (!done || !connectOk) {
            lastError = lastError ?: "No respondió la impresora"
            disconnect()
            return false
        }
        return true
    }

    /** Envía la imagen del ticket a la impresora. Devuelve true si se envió todo. */
    fun printBitmapBlocking(bitmap: Bitmap, timeoutMs: Long = 60000): Boolean {
        if (!isConnected || gatt == null || writeChar == null) {
            lastError = "Impresora no conectada"
            return false
        }
        val job = CatProtocol.buildJob(CatProtocol.bitmapToRows(bitmap, CatProtocol.bytesPerRowForWidth(bitmap.width)))
        val chunkSize = (mtu - 3).coerceIn(20, 200)
        val g = gatt ?: return false
        val ch = writeChar ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        var offset = 0
        try {
            while (offset < job.size) {
                if (System.currentTimeMillis() > deadline) {
                    lastError = "Tiempo agotado enviando"
                    return false
                }
                var waited = 0
                while (paused && waited < 5000) {
                    Thread.sleep(200)
                    waited += 200
                }
                // L30 (auditoria 2026-12-07): si sigue en pausa tras 5 s
                // por bufer lleno, no se escribe igual: se aborta y el
                // ticket queda pendiente en vez de perderse o mezclarse.
                if (paused) {
                    lastError = "La impresora sigue en pausa (búfer lleno)"
                    return false
                }
                val end = minOf(offset + chunkSize, job.size)
                val chunk = job.copyOfRange(offset, end)
                ch.value = chunk
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                val latch = CountDownLatch(1)
                writeLatch = latch
                val ok = try {
                    g.writeCharacteristic(ch)
                } catch (e: Exception) {
                    false
                }
                if (!ok) {
                    lastError = "No se pudo escribir"
                    return false
                }
                latch.await(1500, TimeUnit.MILLISECONDS)
                writeLatch = null
                offset = end
                Thread.sleep(15)
            }
        } catch (e: Exception) {
            lastError = e.message ?: "Error al imprimir"
            return false
        }
        return true
    }

    fun disconnect() {
        try {
            gatt?.disconnect()
        } catch (_: Exception) {
        }
        try {
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        writeChar = null
        notifyChar = null
        isConnected = false
        paused = false
    }

    companion object {
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Layouts GATT conocidos: servicio, escritura, notificación. */
        private val GATT_LAYOUTS = listOf(
            Triple(
                "0000ae30-0000-1000-8000-00805f9b34fb",
                "0000ae01-0000-1000-8000-00805f9b34fb",
                "0000ae02-0000-1000-8000-00805f9b34fb"
            ),
            Triple(
                "0000af30-0000-1000-8000-00805f9b34fb",
                "0000af01-0000-1000-8000-00805f9b34fb",
                "0000af02-0000-1000-8000-00805f9b34fb"
            ),
            Triple(
                "0000ff00-0000-1000-8000-00805f9b34fb",
                "0000ff02-0000-1000-8000-00805f9b34fb",
                "0000ff03-0000-1000-8000-00805f9b34fb"
            ),
            Triple(
                "0000200a-0000-1000-8000-00805f9b34fb",
                "0000202a-0000-1000-8000-00805f9b34fb",
                "0000204a-0000-1000-8000-00805f9b34fb"
            )
        )

        /** Servicios BLE de impresora, para reconocerla en el escaneo. */
        val PRINTER_SERVICE_UUIDS = listOf(
            "0000ae30-0000-1000-8000-00805f9b34fb",
            "0000af30-0000-1000-8000-00805f9b34fb",
            "0000ff00-0000-1000-8000-00805f9b34fb",
            "0000200a-0000-1000-8000-00805f9b34fb"
        )

        /** ¿El nombre anunciado es de una impresora tipo "cat printer"? */
        fun isCatPrinterName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            val n = name.trim().uppercase()
            if (n.contains("FUNPRINT") || n.contains("FUN PRINT")) return true
            // L28 (auditoria 2026-12-07): misma lista que App.kt.isFunprintName
            // (M2/M3/M5 incluidos) y casa tambien el nombre sin separador
            // (MX06BT): el modelo seguido de una letra es el mismo modelo.
            val models = listOf(
                "MX05", "MX06", "MX07", "MX08", "MX09", "MX10", "MX11", "MX12", "MX13",
                "MXW01", "MXW009", "MXW010", "GB01", "GB02", "GB03", "GT01",
                "C9", "C15", "C17", "C18", "C20", "C23", "C31", "X6", "X5", "PD01",
                "M2", "M3", "M5"
            )
            return models.any { n == it || n.startsWith(it + "-") || n.startsWith(it + "_") || n.startsWith(it + " ") || (n.startsWith(it) && n.length > it.length && n[it.length].isLetter()) }
        }
    }
}
