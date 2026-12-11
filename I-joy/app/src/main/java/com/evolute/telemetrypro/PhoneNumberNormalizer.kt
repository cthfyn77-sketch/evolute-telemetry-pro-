package com.evolute.telemetrypro

/** Normalizes Russian national mobile format before EVACONNECT authentication. */
internal object PhoneNumberNormalizer {
    fun normalizeRussianPhone(value: String): String {
        val digits = value.filter(Char::isDigit)
        return if (digits.length == 11 && digits.startsWith('8')) {
            "7" + digits.drop(1)
        } else {
            digits
        }
    }
}
