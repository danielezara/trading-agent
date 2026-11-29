package com.tradingagent.modules.strategy

import com.tradingagent.modules.configuration.BreakoutParameters
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class BreakoutPaperReportTest {
    @Test
    fun `a rising series produces at least one enter`() {
        val bars = (0 until 12).map { index ->
            val close = 10_000L + index * 20L
            BreakoutBar(index * 300L, Long.MAX_VALUE, close + 10, close - 10, close)
        }
        val params = BreakoutParameters(
            strategy = "breakout/1",
            timeframe = "FiveMinutes",
            barSeconds = 300,
            entryLookback = 5,
            exitLookback = 3,
            stopDistanceRatio = BigDecimal("0.02"),
            positionSizeMinor = 7_500,
            maxPositionMinor = 7_500,
            maxExposureMinor = 30_000,
            maxPositions = 4,
            priority = "instrument_id",
        )
        val report = BreakoutPaperReport.run(mapOf("1001" to bars), params)
        assertTrue(report.entries >= 1)
    }
}
