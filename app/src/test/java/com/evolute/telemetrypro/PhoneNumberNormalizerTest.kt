package com.evolute.telemetrypro

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneNumberNormalizerTest {
    @Test
    fun convertsRussianNationalPrefixEightToSeven() {
        assertEquals("79001234567", PhoneNumberNormalizer.normalizeRussianPhone("89001234567"))
    }

    @Test
    fun keepsAlreadyNormalizedRussianNumber() {
        assertEquals("79001234567", PhoneNumberNormalizer.normalizeRussianPhone("79001234567"))
    }

    @Test
    fun removesFormattingCharactersBeforeNormalization() {
        assertEquals("79001234567", PhoneNumberNormalizer.normalizeRussianPhone("8 (900) 123-45-67"))
    }

    @Test
    fun doesNotRewriteNumbersWithOtherLengthsOrPrefixes() {
        assertEquals("490123456789", PhoneNumberNormalizer.normalizeRussianPhone("+49 0123 456789"))
        assertEquals("8900123456", PhoneNumberNormalizer.normalizeRussianPhone("8900123456"))
    }
}
