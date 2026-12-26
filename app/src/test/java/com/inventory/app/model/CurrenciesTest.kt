package com.inventory.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class CurrenciesTest {
    @Test
    fun findsKnownCurrenciesAndProvidesFallbackForCustomCodes() {
        val usd = findCurrency("usd")
        assertEquals("USD", usd.code)
        assertEquals("$", usd.symbol)

        val cad = findCurrency("CAD")
        assertEquals("CAD", cad.code)

        val custom = findCurrency("zzz")
        assertEquals("ZZZ", custom.code)
        assertEquals("ZZZ", custom.name)
    }

    @Test
    fun normalizesValidIsoCodesAndRejectsInvalidOnes() {
        assertEquals("EUR", normalizeCurrencyCode(" eur "))
        assertNull(normalizeCurrencyCode(""))
        assertNull(normalizeCurrencyCode("US"))
        assertNull(normalizeCurrencyCode("US1"))
        assertNull(normalizeCurrencyCode("USDT"))
    }

    @Test
    fun formatsMoneyWithCurrencySymbolOrCode() {
        val usd = formatMoney(12550L, "USD")
        assertTrue("Expected formatted USD to contain 125.50: $usd", usd.contains("125.50"))

        val jpy = formatMoney(150000L, "JPY")
        assertTrue("Expected formatted JPY: $jpy", jpy.contains("1,500") || jpy.contains("1500"))
    }

    @Test
    fun includesCommonCurrenciesInDropdownCatalog() {
        val codes = COMMON_CURRENCIES.map { it.code }.toSet()
        assertTrue(codes.containsAll(listOf("USD", "CAD", "EUR", "GBP", "AUD", "JPY", "CHF")))
        assertNotNull(COMMON_CURRENCIES.firstOrNull { it.code == "USD" })
    }

    @Test
    fun `whole units round half up and leave currencies without decimals alone`() {
        assertEquals("\$14,821", formatMoney(1482050L, "USD", Locale.US, wholeUnits = true))
        assertEquals("\$14,820.50", formatMoney(1482050L, "USD", Locale.US))
        assertEquals("\$14,820", formatMoney(1482049L, "USD", Locale.US, wholeUnits = true))
        assertEquals(formatMoney(150000L, "JPY", Locale.US), formatMoney(150000L, "JPY", Locale.US, wholeUnits = true))
    }
}
