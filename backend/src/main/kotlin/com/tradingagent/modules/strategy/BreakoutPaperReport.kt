package com.tradingagent.modules.strategy

import com.tradingagent.modules.configuration.BreakoutParameters

data class PaperTrade(
    val instrumentId: String,
    val action: String,
    val reason: String,
    val barIndex: Int,
    val priceMinor: Long?,
)

data class PaperReport(
    val instruments: Int,
    val entries: Int,
    val exits: Int,
    val holds: Int,
    val trades: List<PaperTrade>,
    val note: String,
)

/**
 * Cammina le candele chiuse e applica la stessa regola breakout (senza broker).
 * PnL monetario non simulato: conta segnali ENTER/EXIT per validare la logica.
 */
object BreakoutPaperReport {
    fun run(
        books: Map<String, List<BreakoutBar>>,
        params: BreakoutParameters,
        maxTrades: Int = 200,
    ): PaperReport {
        val trades = mutableListOf<PaperTrade>()
        var entries = 0
        var exits = 0
        var holds = 0
        books.forEach { (instrumentId, bars) ->
            if (bars.size < params.entryLookback + 1) {
                return@forEach
            }
            var held: BreakoutPosition? = null
            for (index in bars.indices) {
                val window = bars.subList(0, index + 1)
                val signal = BreakoutStrategy.signal(instrumentId, window, held, params)
                when (signal.action) {
                    BreakoutStrategy.ENTER -> {
                        if (held == null) {
                            entries += 1
                            val fill = signal.closeMinor ?: window.last().closeMinor
                            val stop = (fill.toBigDecimal() * (java.math.BigDecimal.ONE - params.stopDistanceRatio))
                                .setScale(0, java.math.RoundingMode.HALF_UP).longValueExact()
                            held = BreakoutPosition(
                                instrumentId = instrumentId,
                                sizeMinor = params.positionSizeMinor,
                                entryFillMinor = fill,
                                stopMinor = stop,
                            )
                            trades += PaperTrade(instrumentId, "ENTER", signal.reason, index, signal.closeMinor)
                        }
                    }
                    BreakoutStrategy.EXIT -> {
                        if (held != null) {
                            exits += 1
                            held = null
                            trades += PaperTrade(instrumentId, "EXIT", signal.reason, index, signal.closeMinor)
                        }
                    }
                    else -> holds += 1
                }
                if (trades.size >= maxTrades) {
                    return PaperReport(
                        instruments = books.size,
                        entries = entries,
                        exits = exits,
                        holds = holds,
                        trades = trades.take(maxTrades),
                        note = "troncato a $maxTrades trade",
                    )
                }
            }
        }
        return PaperReport(
            instruments = books.size,
            entries = entries,
            exits = exits,
            holds = holds,
            trades = trades,
            note = "simulazione segnali breakout su candele chiuse (senza costi/slippage)",
        )
    }
}
