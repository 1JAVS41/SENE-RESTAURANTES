package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Test

// Pruebas de centavos (F-11, requisito 2026-12-01): las 4 sumas obligatorias
// sobre las funciones reales de VENTAS, más los casos trampa donde el Double
// pierde un centavo si se recorta en vez de redondear. Lógica pura: sin
// teléfono, sin red, sin servidor. Se corren con el flujo manual de pruebas
// antes de la APK final (ventas-tests.yml solo corre en PR o manual, no en
// cada subida directa a main).
class CentsTest {

    // 100.50 + 25.75 = 126.25 (parseo + suma, como una venta de 2 productos).
    @Test
    fun sum10050plus2575is12625() {
        val a = parseAmount("100.50")!!
        val b = parseAmount("25.75")!!
        assertEquals("126.25", SeneSyncCore.money(a + b))
        assertEquals(12625L, Store.moneyToCents(a) + Store.moneyToCents(b))
    }

    // 500.00 - 125.50 = 374.50 (caja: apertura menos pago a proveedor).
    @Test
    fun sub500minus12550is37450() {
        val caja = Store.moneyToCents(500.00)
        val pago = Store.moneyToCents(125.50)
        assertEquals("374.50", SeneSyncCore.moneyCents(caja - pago))
    }

    // 99.99 + 0.01 = 100.00 (el centavo que se perdía al recortar).
    @Test
    fun sum9999plus001is10000() {
        assertEquals(10000L, Store.moneyToCents(99.99) + Store.moneyToCents(0.01))
        assertEquals("100.00", SeneSyncCore.moneyCents(Store.moneyToCents(99.99) + Store.moneyToCents(0.01)))
        assertEquals("100.00", SeneSyncCore.money(parseAmount("99.99")!! + parseAmount("0.01")!!))
    }

    // 3 x 12.50 = 37.50 (total de venta: 3 unidades a $12.50).
    @Test
    fun threeTimes1250is3750() {
        assertEquals(3750L, ticketTotalCents(listOf(12.50 to 3)))
        assertEquals("37.50", SeneSyncCore.moneyCents(ticketTotalCents(listOf(12.50 to 3))))
    }

    // Trampa: 19.99*100 en Double es 1998.9999...; recortar daría 1998.
    @Test
    fun moneyToCentsRoundsInsteadOfTruncating() {
        assertEquals(1999L, Store.moneyToCents(19.99))
        assertEquals(29L, Store.moneyToCents(0.29))
        assertEquals(10050L, Store.moneyToCents(100.50))
    }

    // Total con precios que no caen exactos en binario.
    @Test
    fun ticketTotalWithInexactPrices() {
        assertEquals(5997L, ticketTotalCents(listOf(19.99 to 3)))
        assertEquals(87L, ticketTotalCents(listOf(0.29 to 3)))
        assertEquals(1305L, ticketTotalCents(listOf(4.35 to 3)))
        assertEquals("59.97", SeneSyncCore.moneyCents(ticketTotalCents(listOf(19.99 to 3))))
    }

    // Caja en centavos: apertura 500 + ventas 126.25 - proveedor 125.50 = 500.75.
    @Test
    fun cashBalanceArithmeticInCents() {
        val caja = Store.moneyToCents(500.00) + Store.moneyToCents(126.25) - Store.moneyToCents(125.50)
        assertEquals(50075L, caja)
        assertEquals("500.75", SeneSyncCore.moneyCents(caja))
    }

    // parseAmount con coma (F-01): "100,50" vale $100.50.
    @Test
    fun parseAmountCommaIsDecimal() {
        assertEquals(100.50, parseAmount("100,50")!!, 0.0)
        assertEquals(100.50, parseAmount("100.50")!!, 0.0)
    }

    // F-15: más de 2 decimales se rechaza (nulo), no se redondea en silencio.
    @Test
    fun parseAmountRejectsMoreThan2Decimals() {
        assertEquals(null, parseAmount("100.505"))
        assertEquals(null, parseAmount("100,500"))
        assertEquals(null, parseAmount("100.999"))
        assertEquals(100.50, parseAmount("100.50")!!, 0.0)
        assertEquals(1000.50, parseAmount("1,000.50")!!, 0.0)
    }

    // F-34: Store.money forma el texto desde centavos enteros, sin Double.
    // El formato visible es el mismo de siempre: $ con 2 decimales, sin
    // separador de miles ("$1000.50"), y el negativo como "$-5.00".
    @Test
    fun moneyFormatsFromIntegerCents() {
        assertEquals("$19.99", Store.moneyCents(1999L))
        assertEquals("$100.50", Store.moneyCents(10050L))
        assertEquals("$0.50", Store.moneyCents(50L))
        assertEquals("$1000.50", Store.moneyCents(100050L))
        assertEquals("$0.00", Store.moneyCents(0L))
        assertEquals("$-5.00", Store.moneyCents(-500L))
        assertEquals("$0.29", Store.moneyCents(29L))
        assertEquals("$4.35", Store.moneyCents(435L))
        assertEquals("$19.99", Store.money(19.99))
        assertEquals("$100.50", Store.money(100.50))
        assertEquals("$0.29", Store.money(0.29))
    }
}
