package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadySignalParserTest {
    @Test fun explicitBooleanValuesArePreserved() {
        assertEquals(true, ReadySignalParser.parse(true))
        assertEquals(false, ReadySignalParser.parse(false))
    }

    @Test fun missingAndMalformedValuesRemainUnknown() {
        assertNull(ReadySignalParser.parse(null))
        assertNull(ReadySignalParser.parse("true"))
        assertNull(ReadySignalParser.parse("false"))
        assertNull(ReadySignalParser.parse(1))
        assertNull(ReadySignalParser.parse(0))
        assertNull(ReadySignalParser.parse("null"))
    }
}
