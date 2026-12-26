package com.inventory.app.model

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

data class CurrencyOption(
    val code: String,
    val symbol: String,
    val name: String,
    val decimals: Int = 2,
) {
    val label: String get() = "$code ($symbol) — $name"
    val shortLabel: String get() = "$code ($symbol)"
}

val COMMON_CURRENCIES: List<CurrencyOption> = listOf(
    CurrencyOption("USD", "$", "US Dollar"),
    CurrencyOption("CAD", "CA$", "Canadian Dollar"),
    CurrencyOption("EUR", "€", "Euro"),
    CurrencyOption("GBP", "£", "British Pound"),
    CurrencyOption("AUD", "A$", "Australian Dollar"),
    CurrencyOption("NZD", "NZ$", "New Zealand Dollar"),
    CurrencyOption("CHF", "CHF", "Swiss Franc"),
    CurrencyOption("JPY", "¥", "Japanese Yen", decimals = 0),
    CurrencyOption("CNY", "¥", "Chinese Yuan"),
    CurrencyOption("HKD", "HK$", "Hong Kong Dollar"),
    CurrencyOption("SGD", "S$", "Singapore Dollar"),
    CurrencyOption("INR", "₹", "Indian Rupee"),
    CurrencyOption("KRW", "₩", "South Korean Won", decimals = 0),
    CurrencyOption("MXN", "MX$", "Mexican Peso"),
    CurrencyOption("BRL", "R$", "Brazilian Real"),
    CurrencyOption("SEK", "kr", "Swedish Krona"),
    CurrencyOption("NOK", "kr", "Norwegian Krone"),
    CurrencyOption("DKK", "kr", "Danish Krone"),
    CurrencyOption("PLN", "zł", "Polish Zloty"),
    CurrencyOption("CZK", "Kč", "Czech Koruna"),
    CurrencyOption("ZAR", "R", "South African Rand"),
    CurrencyOption("AED", "AED", "UAE Dirham"),
    CurrencyOption("ILS", "₪", "Israeli Shekel"),
    CurrencyOption("TRY", "₺", "Turkish Lira"),
    CurrencyOption("THB", "฿", "Thai Baht"),
    CurrencyOption("PHP", "₱", "Philippine Peso"),
    CurrencyOption("MYR", "RM", "Malaysian Ringgit"),
    CurrencyOption("IDR", "Rp", "Indonesian Rupiah", decimals = 0),
    CurrencyOption("TWD", "NT$", "New Taiwan Dollar"),
    CurrencyOption("SAR", "SAR", "Saudi Riyal"),
)

private val CURRENCY_BY_CODE = COMMON_CURRENCIES.associateBy { it.code }
private val ISO_CODE_REGEX = Regex("^[A-Z]{3}$")

fun normalizeCurrencyCode(raw: String?): String? {
    val normalized = raw?.trim()?.uppercase(Locale.US).orEmpty()
    return normalized.takeIf { ISO_CODE_REGEX.matches(it) }
}

fun findCurrency(code: String): CurrencyOption {
    val normalized = normalizeCurrencyCode(code) ?: "USD"
    return CURRENCY_BY_CODE[normalized] ?: run {
        val jvm = runCatching { Currency.getInstance(normalized) }.getOrNull()
        CurrencyOption(
            code = normalized,
            symbol = jvm?.symbol ?: normalized,
            name = jvm?.displayName ?: normalized,
            decimals = jvm?.defaultFractionDigits?.coerceAtLeast(0) ?: 2,
        )
    }
}

/** Returns curated currencies, prepending [currentCode] if it is a valid non-listed ISO code. */
fun currencyDropdownOptions(currentCode: String?): List<CurrencyOption> {
    val normalized = normalizeCurrencyCode(currentCode)
    if (normalized == null || normalized in CURRENCY_BY_CODE) return COMMON_CURRENCIES
    return listOf(findCurrency(normalized)) + COMMON_CURRENCIES
}

/** Formats minor-unit [cents] (always stored x100 in Catalogic) for display in [currencyCode]. [wholeUnits] rounds to full units. */
fun formatMoney(cents: Long, currencyCode: String, locale: Locale = Locale.getDefault(), wholeUnits: Boolean = false): String {
    val option = findCurrency(currencyCode)
    val decimals = if (wholeUnits) 0 else option.decimals
    val major = BigDecimal(cents).divide(BigDecimal(100), decimals, RoundingMode.HALF_UP)
    val formatter = NumberFormat.getCurrencyInstance(locale)
    formatter.maximumFractionDigits = decimals
    formatter.minimumFractionDigits = decimals
    return runCatching {
        formatter.currency = Currency.getInstance(option.code)
        formatter.format(major)
    }.getOrElse {
        "${option.code} ${major.toPlainString()}"
    }
}
