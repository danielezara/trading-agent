package com.tradingagent.modules.brokerread

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EtoroRejectMessagesTest {
    @Test
    fun `maps six oh nine to a readable italian sentence`() {
        val text = EtoroRejectMessages.describe("ERR_609", "Specified argument was out of the range of valid values.")
        assertTrue(text.contains("fuori range", ignoreCase = true))
        assertTrue(text.contains("Specified argument"))
    }
}
