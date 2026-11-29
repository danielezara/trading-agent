package com.tradingagent.api

import com.tradingagent.modules.brokerread.DemoEntryDispatch
import com.tradingagent.modules.brokerread.DemoKeyMaterial
import com.tradingagent.modules.brokerread.DemoMarketClose
import com.tradingagent.modules.brokerread.DemoOpenResult
import com.tradingagent.modules.brokerread.DemoOperationJournal
import com.tradingagent.modules.brokerread.HttpPost
import com.tradingagent.modules.brokerread.JdkHttpPost
import com.tradingagent.modules.brokerread.OperationAction
import com.tradingagent.modules.brokerread.OperationSource
import com.tradingagent.modules.brokerread.WhitelistMarketData
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.readmodel.DashboardReadModel
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

@RestController
@RequestMapping("/api/v1/demo")
class DemoTradeController(
    private val killSwitch: KillSwitch,
    private val readModel: DashboardReadModel,
    private val whitelist: WhitelistMarketData,
    private val journal: DemoOperationJournal,
) {
    private val transport: HttpPost = JdkHttpPost()
    private val keys: () -> DemoKeyMaterial? = { DemoKeyMaterial.fromEnvironment(System.getenv()) }
    private val entries = DemoEntryDispatch(transport = transport, keys = keys)

    @PostMapping("/orders/open")
    fun open(@RequestBody body: OpenDemoOrderRequest, response: HttpServletResponse): DemoTradeResponse {
        response.setHeader("Cache-Control", "no-store")
        if (killSwitch.armed()) {
            return DemoTradeResponse(status = "NOT_SENT", reason = "KILL_SWITCH")
        }
        val amount = body.amount?.let { runCatching { BigDecimal(it) }.getOrNull() }
            ?: return DemoTradeResponse(status = "NOT_SENT", reason = "AMOUNT")
        val instrumentId = body.instrumentId?.trim().orEmpty()
        whitelist.snapshot()
        if (!whitelist.allows(instrumentId)) {
            return DemoTradeResponse(status = "NOT_SENT", reason = "NOT_IN_WHITELIST")
        }
        val allowed = whitelist.instrumentIds()
        val held = readModel.portfolio().positions.orEmpty()
            .map { it.instrumentId }
            .filter { it in allowed }
            .toSet()
        val result = entries.submit(instrumentId, amount, held, body.leverage)
        if (result.status == "ACCEPTED" || result.status == "REJECTED") {
            journal.record(
                action = OperationAction.OPEN,
                source = OperationSource.MANUALE,
                status = result.status,
                reason = result.reason,
                instrumentId = instrumentId,
                orderId = result.orderId,
                amount = "${amount.stripTrailingZeros().toPlainString()} USD",
            )
        }
        return result.toResponse()
    }

    @PostMapping("/orders/close/{positionId}")
    fun close(@PathVariable positionId: String, response: HttpServletResponse): DemoTradeResponse {
        response.setHeader("Cache-Control", "no-store")
        if (killSwitch.armed()) {
            return DemoTradeResponse(status = "NOT_SENT", reason = "KILL_SWITCH")
        }
        whitelist.snapshot()
        val allowed = whitelist.instrumentIds()
        val position = readModel.portfolio().positions.orEmpty()
            .firstOrNull { it.positionId == positionId.trim() }
            ?: return DemoTradeResponse(status = "NOT_SENT", reason = "POSITION_UNKNOWN")
        if (position.instrumentId !in allowed) {
            return DemoTradeResponse(status = "NOT_SENT", reason = "NOT_IN_WHITELIST")
        }
        val material = keys() ?: return DemoTradeResponse(status = "NOT_SENT", reason = "KEYS_MISSING")
        val result = try {
            DemoMarketClose.submit(transport, material, positionId.trim(), position.instrumentId)
        } catch (_: Exception) {
            DemoOpenResult("REJECTED", "TRANSPORT")
        }
        if (result.status == "ACCEPTED" || result.status == "REJECTED") {
            val pnl = position.unrealizedPnlMinor?.let { minor ->
                val currency = position.value?.currency ?: "USD"
                ConsoleController.formatReturn(minor, position.initialDollarsMinor, currency)
            }
            journal.record(
                action = OperationAction.CLOSE,
                source = OperationSource.MANUALE,
                status = result.status,
                reason = result.reason,
                instrumentId = position.instrumentId,
                positionId = position.positionId,
                orderId = result.orderId,
                amount = ConsoleController.formatMoney(position.value),
                pnl = pnl,
            )
        }
        return result.toResponse()
    }

    private fun DemoOpenResult.toResponse() = DemoTradeResponse(
        status = status,
        reason = reason,
        httpStatus = httpStatus,
        orderId = orderId,
    )
}

data class OpenDemoOrderRequest(
    val instrumentId: String? = null,
    val amount: String? = null,
    val leverage: Int? = 1,
)

data class DemoTradeResponse(
    val status: String,
    val reason: String,
    val httpStatus: Int? = null,
    val orderId: String? = null,
)
