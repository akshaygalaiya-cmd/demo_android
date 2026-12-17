package com.lloyds.wealth.demo.core

import com.lloyds.wealth.demo.report.HttpRequest
import com.lloyds.wealth.demo.report.HttpTransport
import com.lloyds.wealth.demo.report.UrlConnectionTransport
import org.json.JSONArray
import org.json.JSONObject

/**
 * kind INVALID (inline, user can fix), REJECTED (unexpected backend rejection: a platform
 * failure that is reported), UNAVAILABLE (connectivity, stays local) or KID_REQUIRED (CTL-WM-207: show the
 * KID sheet with [kidChallenge], never reported). Mirrors OrderError on web and iOS.
 */
class OrderError(
    val kind: Kind,
    val status: Int = 0,
    val backendCode: String = "",
    val backendRequestId: String = "",
    detail: String = "",
    val kidChallenge: KidChallenge? = null,
) : Exception(detail.ifEmpty { "$CLIENT_ERROR_CODE: order rejected (${backendCode.ifEmpty { kind.name }})" }) {
    enum class Kind { INVALID, REJECTED, UNAVAILABLE, KID_REQUIRED }

    val isPlatformFailure: Boolean get() = kind == Kind.REJECTED && backendRequestId.isNotEmpty()

    val isDisclosureInvalid: Boolean get() = kind == Kind.KID_REQUIRED && backendCode == DISCLOSURE_TOKEN_INVALID

    val reference: String get() = if (backendRequestId.isEmpty()) CLIENT_ERROR_CODE else "$CLIENT_ERROR_CODE · Ref: $backendRequestId"

    companion object {
        const val CLIENT_ERROR_CODE = "LWM-ORD-4031"
        const val KID_ACKNOWLEDGEMENT_REQUIRED = "KID_ACKNOWLEDGEMENT_REQUIRED"
        const val DISCLOSURE_TOKEN_INVALID = "DISCLOSURE_TOKEN_INVALID"
    }
}

/** Client of the shared Lloyds Wealth orders API (akshaygalaiya-cmd/demo_web_app backend). */
class OrderService(
    private val baseUrl: String,
    private val transport: HttpTransport = UrlConnectionTransport,
) {
    fun portfolio(): Portfolio {
        val body = JSONObject(get("/api/wealth/portfolio"))
        val client = body.getJSONObject("client")
        val ready = body.getJSONObject("readyToInvest")
        return Portfolio(
            client = Client(
                client.getString("firstName"), client.getString("lastName"), client.getString("initials"),
                client.getString("company"), client.getString("businessId"), client.getString("relationshipManager"),
            ),
            totalWealthPence = body.getLong("totalWealthPence"),
            monthChangePence = body.getLong("monthChangePence"),
            accounts = body.getJSONArray("accounts").map {
                Account(it.getString("id"), it.getString("name"), it.getString("kind"), it.getLong("valuePence"), it.getLong("cashPence"))
            },
            holdings = body.getJSONArray("holdings").map {
                Holding(it.getString("isin"), it.getString("name"), it.getLong("valuePence"), it.getDouble("changePct"))
            },
            readyToInvest = OrderRequest(ready.getString("accountId"), ready.getString("isin"), ready.getLong("amountPence")),
            payments = body.getJSONArray("payments").map {
                Payment(it.getString("id"), it.getString("payee"), it.getString("date"), it.getLong("amountPence"))
            },
        )
    }

    fun funds(): List<Fund> = JSONObject(get("/api/wealth/funds")).getJSONArray("funds").map {
        Fund(
            it.getString("isin"), it.getString("name"), it.getString("shareClass"), it.getDouble("pricePence"),
            it.getDouble("ocfPct"), it.getInt("riskIndicator"), it.getBoolean("kidRequired"),
            if (it.isNull("kidVersion")) null else it.getString("kidVersion"),
        )
    }

    /** Places a BUY order; returns the accepted order or throws [OrderError]. */
    fun placeOrder(order: OrderRequest): PlacedOrder = submit(order, null)

    /** Resubmits the identical order with the acknowledgement for the disclosure issued for it (CTL-WM-207). */
    fun placeOrder(challenge: KidChallenge): PlacedOrder {
        require(challenge.disclosure.isin == challenge.order.isin) { "Disclosure ${challenge.disclosure.isin} was not issued for ${challenge.order.isin}" }
        return submit(challenge.order, challenge.disclosure)
    }

    private fun submit(order: OrderRequest, acknowledged: KidDisclosure?): PlacedOrder {
        val payload = JSONObject()
            .put("accountId", order.accountId)
            .put("isin", order.isin)
            .put("side", "BUY")
            .put("amountPence", order.amountPence)
            .put("channel", CHANNEL)
        if (acknowledged != null) {
            payload.put(
                "kidAcknowledgement",
                JSONObject().put("kidVersion", acknowledged.kidVersion).put("disclosureToken", acknowledged.token),
            )
        }
        val response = try {
            transport.execute(HttpRequest("POST", "$baseUrl/api/wealth/orders", JSON_HEADERS, payload.toString()))
        } catch (exception: Exception) {
            throw OrderError(OrderError.Kind.UNAVAILABLE, detail = exception.message.orEmpty())
        }
        val body = runCatching { JSONObject(response.body) }.getOrDefault(JSONObject())
        if (response.statusCode == 201 && body.optBoolean("success")) {
            val placed = body.getJSONObject("order")
            return PlacedOrder(
                placed.getString("orderId"), placed.getString("fundName"), placed.getLong("amountPence"),
                placed.getDouble("estimatedUnits"), placed.getString("settlement"),
            )
        }
        val code = body.optString("code")
        val disclosure = if (response.statusCode == 403 && code in KID_CODES) parseDisclosure(body.optJSONObject("disclosure")) else null
        if (disclosure != null) {
            throw OrderError(
                OrderError.Kind.KID_REQUIRED, response.statusCode, code, body.optString("requestId"), body.optString("error"),
                kidChallenge = KidChallenge(order, disclosure),
            )
        }
        val kind = if (response.statusCode == 400 || response.statusCode == 422) OrderError.Kind.INVALID else OrderError.Kind.REJECTED
        throw OrderError(kind, response.statusCode, code, body.optString("requestId"), body.optString("error"))
    }

    private fun parseDisclosure(json: JSONObject?): KidDisclosure? = json?.let {
        runCatching {
            KidDisclosure(
                it.getString("isin"), it.getString("fundName"), it.getString("kidVersion"), it.getString("documentTitle"),
                it.getInt("riskIndicator"), it.getString("costsSummary"), it.getString("token"),
            )
        }.getOrNull()
    }

    private fun get(path: String): String {
        val response = transport.execute(HttpRequest("GET", baseUrl + path, JSON_HEADERS, ""))
        check(response.statusCode == 200) { "GET $path failed with HTTP ${response.statusCode}" }
        return response.body
    }

    private fun <T> JSONArray.map(transform: (JSONObject) -> T): List<T> = (0 until length()).map { transform(getJSONObject(it)) }

    companion object {
        const val CHANNEL = "lloyds-wealth-android"
        private val KID_CODES = setOf(OrderError.KID_ACKNOWLEDGEMENT_REQUIRED, OrderError.DISCLOSURE_TOKEN_INVALID)
        private val JSON_HEADERS = mapOf("Content-Type" to "application/json", "Accept" to "application/json")
    }
}
