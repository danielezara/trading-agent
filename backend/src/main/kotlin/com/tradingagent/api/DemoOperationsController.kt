package com.tradingagent.api

import com.tradingagent.modules.brokerread.ClosedTradeRead
import com.tradingagent.modules.brokerread.DemoInstrumentNameRead
import com.tradingagent.modules.brokerread.DemoKeyMaterial
import com.tradingagent.modules.brokerread.DemoOperation
import com.tradingagent.modules.brokerread.DemoOperationJournal
import com.tradingagent.modules.brokerread.DemoPortfolioRead
import com.tradingagent.modules.brokerread.EtoroRejectMessages
import com.tradingagent.modules.brokerread.JdkHttpGet
import com.tradingagent.modules.brokerread.OperationAction
import com.tradingagent.modules.brokerread.OperationSource
import com.tradingagent.modules.brokerread.ReadOutcome
import com.tradingagent.modules.brokerread.WhitelistMarketData
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

@RestController
@RequestMapping("/api/v1/demo")
class DemoOperationsController(
    private val journal: DemoOperationJournal,
    private val closedTrades: ClosedTradeRead,
    private val whitelist: WhitelistMarketData,
) {
    private val transport = JdkHttpGet()
    private val names = DemoInstrumentNameRead(
        keys = { DemoKeyMaterial.fromEnvironment(System.getenv()) },
        transport = transport,
    )

    @GetMapping("/operations")
    fun operations(response: HttpServletResponse): DemoOperationsResponse {
        response.setHeader("Cache-Control", "no-store")
        whitelist.snapshot()
        val allowed = whitelist.instrumentIds()
        val openInstruments = liveOpenInstrumentIds(allowed)
        val closed = closedTrades.read(Instant.now()).orEmpty()
        val rawLogged = journal.withPnl(closed)
        val knownCloses = rawLogged
            .filter { it.action == OperationAction.CLOSE }
            .mapNotNull { it.positionId }
            .toSet()
        val external = closed
            .filter { it.positionId !in knownCloses }
            .map { trade ->
                DemoOperation(
                    id = "broker-${trade.positionId}",
                    at = trade.closedAt ?: Instant.EPOCH.toString(),
                    action = OperationAction.CLOSE,
                    source = OperationSource.SCONOSCIUTO,
                    instrumentId = trade.instrumentId,
                    name = null,
                    positionId = trade.positionId,
                    orderId = null,
                    amount = null,
                    pnl = trade.netProfit?.let { "$it USD" },
                    status = "ACCEPTED",
                    reason = "BROKER_HISTORY",
                )
            }
        val withBrokerCloses = rawLogged + external
        // Closes of broker-adopted positions have no OPEN in our journal: synthesize one.
        val impliedOpens = withBrokerCloses
            .filter { it.action == OperationAction.CLOSE }
            .mapNotNull { close -> impliedOpenForClose(close, withBrokerCloses) }
        val withImplied = withBrokerCloses + impliedOpens
        val logged = withImplied.map { row ->
            reconcileOpen(row, openInstruments, withImplied, closed)
        }
        val openWithoutJournal = openInstruments
            .filter { id ->
                logged.none {
                    it.action == OperationAction.OPEN &&
                        it.instrumentId == id &&
                        it.status in setOf("ACCEPTED", "APERTA") &&
                        it.reason != "NON_IN_PORTAFOGLIO"
                }
            }
            .map { id ->
                DemoOperation(
                    id = "live-open-$id",
                    at = Instant.EPOCH.toString(),
                    action = OperationAction.OPEN,
                    source = OperationSource.SCONOSCIUTO,
                    instrumentId = id,
                    name = null,
                    positionId = null,
                    orderId = null,
                    amount = null,
                    pnl = null,
                    status = "APERTA",
                    reason = "IN_PORTAFOGLIO",
                )
            }
        val merged = (logged + openWithoutJournal)
            .sortedWith(
                compareByDescending<DemoOperation> { it.at }
                    .thenBy { if (it.action == OperationAction.CLOSE) 0 else 1 },
            )
            .take(200)
        val nameMap = names.read(merged.mapNotNull { it.instrumentId }.distinct()).orEmpty()
        return DemoOperationsResponse(
            operations = merged.map { row ->
                val orphan = row.reason == "NON_IN_PORTAFOGLIO"
                DemoOperationDto(
                    id = row.id,
                    at = row.at,
                    action = when (row.action) {
                        OperationAction.OPEN -> "apertura"
                        OperationAction.CLOSE -> "chiusura"
                    },
                    source = when (row.source) {
                        OperationSource.BOT -> "bot"
                        OperationSource.MANUALE -> "manuale"
                        OperationSource.SCONOSCIUTO -> "sconosciuto"
                    },
                    engine = row.engine,
                    instrumentId = row.instrumentId,
                    name = row.name
                        ?: row.instrumentId?.let { nameMap[it] }
                        ?: row.instrumentId?.let { "Instrument #$it" }
                        ?: "—",
                    positionId = row.positionId,
                    orderId = row.orderId,
                    amount = row.amount ?: "—",
                    pnl = row.pnl ?: "—",
                    status = if (orphan) "NON_IN_PORTAFOGLIO" else row.status,
                    reason = displayReason(row.status, row.reason),
                )
            },
        )
    }

    private fun displayReason(status: String, reason: String?): String? {
        if (reason.isNullOrBlank()) {
            return reason
        }
        if (reason in setOf(
                "OK",
                "PENDING",
                "POI_CHIUSA",
                "ADOTTATA",
                "IN_PORTAFOGLIO",
                "BROKER_HISTORY",
                "NON_IN_PORTAFOGLIO",
            )
        ) {
            return reason
        }
        if (status == "REJECTED" || reason.startsWith("ERR_") || reason.startsWith("ORDER_")) {
            return EtoroRejectMessages.describe(reason)
        }
        return EtoroRejectMessages.describe(reason).takeIf { it != reason } ?: reason
    }

    private fun impliedOpenForClose(
        close: DemoOperation,
        rows: List<DemoOperation>,
    ): DemoOperation? {
        val id = close.instrumentId ?: return null
        val closeAt = runCatching { Instant.parse(close.at) }.getOrNull()
        val hasOpen = rows.any { open ->
            open.action == OperationAction.OPEN &&
                open.instrumentId == id &&
                (
                    closeAt == null ||
                        runCatching { Instant.parse(open.at) }.getOrNull()
                            ?.let { !it.isAfter(closeAt) } == true
                    )
        }
        if (hasOpen) {
            return null
        }
        val openAt = closeAt?.minusSeconds(1)?.toString() ?: close.at
        return DemoOperation(
            id = "implied-open-${close.positionId ?: close.id}",
            at = openAt,
            action = OperationAction.OPEN,
            source = close.source,
            instrumentId = id,
            name = close.name,
            positionId = close.positionId,
            orderId = null,
            amount = null,
            pnl = null,
            status = "ACCEPTED",
            reason = "ADOTTATA",
        )
    }

    private fun reconcileOpen(
        row: DemoOperation,
        openInstruments: Set<String>,
        allRows: List<DemoOperation>,
        closedTrades: List<com.tradingagent.modules.brokerread.ClosedTrade>,
    ): DemoOperation {
        if (row.action != OperationAction.OPEN || row.status != "ACCEPTED") {
            return row
        }
        val id = row.instrumentId ?: return row
        if (id in openInstruments) {
            return row.copy(reason = row.reason ?: "IN_PORTAFOGLIO")
        }
        val openedAt = runCatching { Instant.parse(row.at) }.getOrNull() ?: return row
        if (Instant.now().isBefore(openedAt.plusSeconds(120))) {
            return row
        }
        val closedLaterInJournal = allRows.any { close ->
            close.action == OperationAction.CLOSE &&
                close.instrumentId == id &&
                runCatching { Instant.parse(close.at) }.getOrNull()?.let { !it.isBefore(openedAt) } == true
        }
        val closedLaterAtBroker = closedTrades.any { trade ->
            trade.instrumentId == id &&
                trade.closedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }?.let { !it.isBefore(openedAt) } == true
        }
        if (closedLaterInJournal || closedLaterAtBroker) {
            return row.copy(reason = "POI_CHIUSA")
        }
        return row.copy(reason = "NON_IN_PORTAFOGLIO")
    }

    private fun liveOpenInstrumentIds(allowed: Set<String>): Set<String> {
        val material = DemoKeyMaterial.fromEnvironment(System.getenv()) ?: return emptySet()
        val outcome = when (
            val pnl = DemoPortfolioRead.execute(transport, material, endpoint = DemoPortfolioRead.PNL_ENDPOINT)
        ) {
            is ReadOutcome.Pass -> pnl
            else -> DemoPortfolioRead.execute(transport, material, endpoint = DemoPortfolioRead.ENDPOINT)
        }
        if (outcome !is ReadOutcome.Pass) {
            return emptySet()
        }
        return outcome.account.positions.orEmpty()
            .map { it.instrumentId }
            .filter { it in allowed }
            .toSet()
    }
}

data class DemoOperationDto(
    val id: String,
    val at: String,
    val action: String,
    val source: String,
    val engine: String? = null,
    val instrumentId: String?,
    val name: String,
    val positionId: String?,
    val orderId: String?,
    val amount: String,
    val pnl: String,
    val status: String,
    val reason: String?,
)

data class DemoOperationsResponse(
    val operations: List<DemoOperationDto>,
)
