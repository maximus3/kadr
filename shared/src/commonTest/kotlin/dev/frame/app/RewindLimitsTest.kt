package dev.frame.app

import kotlin.test.*

class RewindLimitsTest {
    @Test fun optionsApplyWithoutOverflow() {
        assertEquals(512, RewindLimits.option(-1).mib)
        assertEquals(512, RewindLimits.option(Int.MAX_VALUE).mib)
        assertEquals(0, RewindLimits.option(0).mib)
        assertEquals(2_147_483_648L, RewindLimits.option(2048).mib * 1024L * 1024)
        assertEquals("2 ГБ",RewindLimits.option(2048).label)
        assertTrue(RewindLimits.hint(512).contains("7 мин"))
    }
}
