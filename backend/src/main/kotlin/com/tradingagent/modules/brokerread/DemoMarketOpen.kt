package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.ObjectMapper
import com.tradingagent.modules.strategy.TradingAmount
import java.math.BigDecimal
import java.net.URI
import java.time.Duration

data class DemoOpenResult(
    val status: String,
    val reason: String,
    val httpStatus: Int? = null,
    val orderId: String? = null,
    val detail: String? = null,
)

fun interface DemoEntrySubmit {
    fun submit(
        instrumentId: String,
        amount: BigDecimal,
        heldInstrumentIds: Set<String>,
        leverage: Int?,
    ): DemoOpenResult
}

object DemoMarketOpen {
    val ENDPOINT: URI = URI.create(
        "https://public-api.etoro.com/api/v1/trading/execution/demo/market-open-orders/by-amount",
    )
    private val mapper: ObjectMapper = ObjectMapper()
    private val instrumentId = Regex("[1-9][0-9]{0,9}")
    private val orderId = Regex("[0-9]{1,18}")
    private val errorCode = Regex("[A-Za-z0-9_]{1,40}")

    fun submit(
        transport: HttpPost,
        material: DemoKeyMaterial,
        instrumentId: String,
        amount: BigDecimal,
        leverage: Int? = null,
        reader: HttpGet? = null,
        sleep: (Duration) -> Unit = { duration ->
            if (!duration.isZero) {
                Thread.sleep(duration.toMillis())
            }
        },
    ): DemoOpenResult {
        val uri = endpoint()
        val id = this.instrumentId.matchEntire(instrumentId)?.value?.toIntOrNull()
            ?: return DemoOpenResult("NOT_SENT", "INSTRUMENT")
        if (leverage != null && leverage != 1) {
            return DemoOpenResult("NOT_SENT", "LEVERAGE")
        }
        if (!TradingAmount.acceptable(amount) || amount.scale() > 2) {
            return DemoOpenResult("NOT_SENT", "AMOUNT")
        }
        val cash = amount.setScale(2)
        val lev = leverage ?: 1
        if (lev != 1) {
            return DemoOpenResult("NOT_SENT", "LEVERAGE")
        }
        // IsNoStopLoss/TakeProfit avoid eToro rejecting with error 609 on default SL/TP rates.
        val body =
            """{"InstrumentID":$id,"IsBuy":true,"Leverage":1,"Amount":${cash.toPlainString()},"IsNoStopLoss":true,"IsNoTakeProfit":true}"""
        val response = transport.post(uri, material.headers(), body)
        if (response.status != 200) {
            return DemoOpenResult(
                status = "REJECTED",
                reason = parseError(response.body) ?: "HTTP_${response.status}",
                httpStatus = response.status,
            )
        }
        val opened = parseOrderId(response.body)
            ?: return DemoOpenResult(status = "ACCEPTED", reason = "ORDER_ID_UNPARSED", httpStatus = 200)
        if (reader == null) {
            return DemoOpenResult(status = "ACCEPTED", reason = "OK", httpStatus = 200, orderId = opened)
        }
        return awaitExecution(reader, material, opened, sleep)
    }

    fun awaitExecution(
        reader: HttpGet,
        material: DemoKeyMaterial,
        orderId: String,
        sleep: (Duration) -> Unit = {},
        attempts: Int = 6,
    ): DemoOpenResult {
        repeat(attempts) { index ->
            if (index > 0) {
                sleep(Duration.ofMillis(800))
            }
            val body = try {
                reader.get(orderUri(orderId), material.headers()).body
            } catch (_: Exception) {
                return@repeat
            }
            val settled = parseSettlement(body, orderId) ?: return@repeat
            return settled
        }
        return DemoOpenResult(status = "ACCEPTED", reason = "PENDING", httpStatus = 200, orderId = orderId)
    }

    fun parseSettlement(body: String, orderId: String): DemoOpenResult? {
        val root = try {
            mapper.readTree(body)
        } catch (_: Exception) {
            return null
        }
        val status = root.get("statusID")?.takeIf { it.isIntegralNumber }?.asInt() ?: return null
        // eToro uses 0 for "no error"; only non-zero codes are failures.
        val err = root.get("errorCode")?.let { node ->
            when {
                node.isIntegralNumber -> node.asInt().takeIf { it != 0 }?.let { "ERR_$it" }
                node.isTextual -> node.asText().trim().takeIf { errorCode.matches(it) && it != "0" }
                else -> null
            }
        }
        val detail = root.get("errorMessage")?.takeIf { it.isTextual }?.asText()?.trim()?.takeIf { it.isNotEmpty() }
        val positions = root.get("positions")
        val hasPosition = positions != null && positions.isArray && positions.size() > 0
        // Live demo orders: 1=executed, 3=filled. 2=cancelled, 4=rejected.
        return when {
            (status == 1 || status == 3) && hasPosition ->
                DemoOpenResult(status = "ACCEPTED", reason = "OK", httpStatus = 200, orderId = orderId)
            (status == 1 || status == 3) && !hasPosition ->
                DemoOpenResult(
                    status = "REJECTED",
                    reason = err ?: "NO_POSITION",
                    httpStatus = 200,
                    orderId = orderId,
                    detail = detail,
                )
            status == 2 ->
                DemoOpenResult(
                    status = "REJECTED",
                    reason = err ?: "CANCELLED",
                    httpStatus = 200,
                    orderId = orderId,
                    detail = detail,
                )
            status == 4 ->
                DemoOpenResult(
                    status = "REJECTED",
                    reason = err ?: "ORDER_4",
                    httpStatus = 200,
                    orderId = orderId,
                    detail = detail,
                )
            else -> null
        }
    }

    fun parseOrderId(body: String): String? {
        val root = try {
            mapper.readTree(body)
        } catch (_: Exception) {
            return null
        }
        val opened = root.get("orderForOpen") ?: return null
        val id = opened.get("orderID") ?: return null
        val text = when {
            id.isIntegralNumber -> id.asText()
            id.isTextual -> id.asText().trim()
            else -> return null
        }
        return text.takeIf { orderId.matches(it) }
    }

    fun parseError(body: String): String? {
        val root = try {
            mapper.readTree(body)
        } catch (_: Exception) {
            return null
        }
        val code = root.get("errorCode")?.takeIf { it.isTextual }?.asText()?.trim().orEmpty()
        return code.takeIf { errorCode.matches(it) }
    }

    fun orderUri(orderId: String): URI {
        require(this.orderId.matches(orderId)) { "order id is not usable" }
        val uri = URI.create("https://public-api.etoro.com/api/v1/trading/info/demo/orders/$orderId")
        require(uri.path.contains("/demo/")) { "demo order path is required" }
        require(!uri.path.contains("real")) { "real trading path is forbidden" }
        return uri
    }

    private fun endpoint(): URI {
        require(ENDPOINT.scheme == "https") { "demo open requires https" }
        require(ENDPOINT.host == "public-api.etoro.com") { "demo open host is fixed" }
        require(ENDPOINT.path == "/api/v1/trading/execution/demo/market-open-orders/by-amount") {
            "demo open path is the market open by amount"
        }
        require(ENDPOINT.path.contains("/demo/")) { "demo open path is required" }
        require(!ENDPOINT.path.contains("real")) { "real trading path is forbidden" }
        require(!ENDPOINT.path.contains("close")) { "closing a position is forbidden" }
        return ENDPOINT
    }
}

class DemoEntryDispatch(
    private val transport: HttpPost,
    private val keys: () -> DemoKeyMaterial?,
    private val reader: HttpGet = JdkHttpGet(),
) : DemoEntrySubmit {
    private val attempted = mutableSetOf<String>()

    override fun submit(
        instrumentId: String,
        amount: BigDecimal,
        heldInstrumentIds: Set<String>,
        leverage: Int?,
    ): DemoOpenResult {
        if (instrumentId in heldInstrumentIds) {
            return DemoOpenResult("NOT_SENT", "EXISTING_POSITION")
        }
        if (!TradingAmount.acceptable(amount)) {
            return DemoOpenResult("NOT_SENT", "AMOUNT")
        }
        if (instrumentId in attempted) {
            return DemoOpenResult("NOT_SENT", "ALREADY_ATTEMPTED")
        }
        val material = keys() ?: return DemoOpenResult("NOT_SENT", "KEYS_MISSING")
        attempted += instrumentId
        return try {
            DemoMarketOpen.submit(transport, material, instrumentId, amount, leverage, reader = reader)
        } catch (_: Exception) {
            DemoOpenResult("REJECTED", "TRANSPORT")
        }
    }
}
