package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignalLevelParserTest {
    @Test fun mapsGsmSignalLevelsToFiveBars() {
        assertEquals(0, SignalLevelParser.bars("0"))
        assertEquals(1, SignalLevelParser.bars("6"))
        assertEquals(2, SignalLevelParser.bars("10"))
        assertEquals(4, SignalLevelParser.bars("20"))
        assertEquals(5, SignalLevelParser.bars("31"))
    }

    @Test fun missingMalformedAndOutOfRangeValuesRemainUnknown() {
        assertNull(SignalLevelParser.bars(null))
        assertNull(SignalLevelParser.bars(""))
        assertNull(SignalLevelParser.bars("unknown"))
        assertNull(SignalLevelParser.bars("-1"))
        assertNull(SignalLevelParser.bars("32"))
        assertNull(SignalLevelParser.bars("20.5"))
    }
}
