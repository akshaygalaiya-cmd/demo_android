package com.lloyds.wealth.demo.core

import com.lloyds.wealth.demo.report.HttpRequest
import com.lloyds.wealth.demo.report.HttpTransport
import com.lloyds.wealth.demo.report.UrlConnectionTransport
import org.json.JSONArray
import org.json.JSONObject

/**
 * kind INVALID (inline, user can fix), KID_REQUIRED (CTL-WM-207: show the KID sheet with [disclosure], never reported),
 * REJECTED (unexpected backend rejection: a platform failure that is reported) or UNAVAILABLE (connectivity, stays
 * local). Mirrors OrderError on web and iOS.
 */
class OrderError(
    val kind: Kind,
    val status: Int = 0,
    val backendCode: String = "",
    val backendRequestId: String = "",
    detail: String = "",
    val disclosure: KidDisclosure? = null,
) : Exception(detail.ifEmpty { "$CLIENT_ERROR_CODE: order rejected (${backendCode.ifEmpty { kind.name }})" }) {
    enum class Kind { INVALID, KID_REQUIRED, REJECTED, UNAVAILABLE }

    val isPlatformFailure: Boolean get() = kind == Kind.REJECTED && backendRequestId.isNotEmpty()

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

    /**
     * Places a BUY order; returns the accepted order or throws [OrderError]. Pass the [disclosure] the API issued for
     * this exact order to acknowledge the KID; a disclosure issued for any other order is never sent.
     */
    fun placeOrder(order: OrderRequest, disclosure: KidDisclosure? = null): PlacedOrder {
        require(disclosure == null || disclosure.issuedFor == order) { "KID disclosure was issued for a different order" }
        val payload = JSONObject()
            .put("accountId", order.accountId)
            .put("isin", order.isin)
            .put("side", "BUY")
            .put("amountPence", order.amountPence)
            .put("channel", CHANNEL)
        disclosure?.let {
            payload.put("kidAcknowledgement", JSONObject().put("kidVersion", it.kidVersion).put("disclosureToken", it.token))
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
        if (response.statusCode == 403 && (code == OrderError.KID_ACKNOWLEDGEMENT_REQUIRED || code == OrderError.DISCLOSURE_TOKEN_INVALID)) {
            parseDisclosure(body.optJSONObject("disclosure"), order)?.let {
                throw OrderError(OrderError.Kind.KID_REQUIRED, 403, code, body.optString("requestId"), body.optString("error"), it)
            }
        }
        val kind = if (response.statusCode == 400 || response.statusCode == 422) OrderError.Kind.INVALID else OrderError.Kind.REJECTED
        throw OrderError(kind, response.statusCode, body.optString("code"), body.optString("requestId"), body.optString("error"))
    }

    private fun parseDisclosure(json: JSONObject?, order: OrderRequest): KidDisclosure? {
        if (json == null || json.optString("isin") != order.isin) return null
        val token = json.optString("token")
        val kidVersion = json.optString("kidVersion")
        if (token.isEmpty() || kidVersion.isEmpty()) return null
        return KidDisclosure(
            issuedFor = order,
            fundName = json.optString("fundName"),
            kidVersion = kidVersion,
            documentTitle = json.optString("documentTitle"),
            riskIndicator = json.optInt("riskIndicator"),
            costsSummary = json.optString("costsSummary"),
            token = token,
        )
    }

    private fun get(path: String): String {
        val response = transport.execute(HttpRequest("GET", baseUrl + path, JSON_HEADERS, ""))
        check(response.statusCode == 200) { "GET $path failed with HTTP ${response.statusCode}" }
        return response.body
    }

    private fun <T> JSONArray.map(transform: (JSONObject) -> T): List<T> = (0 until length()).map { transform(getJSONObject(it)) }

    companion object {
        const val CHANNEL = "lloyds-wealth-android"
        private val JSON_HEADERS = mapOf("Content-Type" to "application/json", "Accept" to "application/json")
    }
}
