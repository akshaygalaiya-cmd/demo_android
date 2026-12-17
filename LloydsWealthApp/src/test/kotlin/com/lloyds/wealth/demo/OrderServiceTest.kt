package com.lloyds.wealth.demo

import com.lloyds.wealth.demo.core.KidDisclosure
import com.lloyds.wealth.demo.core.OrderError
import com.lloyds.wealth.demo.core.OrderRequest
import com.lloyds.wealth.demo.core.OrderService
import com.lloyds.wealth.demo.report.HttpRequest
import com.lloyds.wealth.demo.report.FailureReporter
import com.lloyds.wealth.demo.report.HttpResponse
import com.lloyds.wealth.demo.report.ReportConfig
import com.lloyds.wealth.demo.report.ReportOutcome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class OrderServiceTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()

    private fun service(status: Int, body: String) = OrderService("http://api.test") { request ->
        sent += request
        HttpResponse(status, body)
    }

    private fun failure(status: Int, body: String): OrderError {
        try {
            service(status, body).placeOrder(order)
        } catch (error: OrderError) {
            return error
        }
        fail("expected OrderError")
        throw IllegalStateException()
    }

    @Test
    fun acceptedOrderIsReturnedAndRequestCarriesTheOrder() {
        val placed = service(201, """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}""").placeOrder(order)
        assertEquals("ORD-77120", placed.orderId)
        val body = JSONObject(sent.single().body)
        assertEquals("http://api.test/api/wealth/orders", sent.single().url)
        assertEquals("BUY", body.getString("side"))
        assertEquals(2_500_000, body.getLong("amountPence"))
        assertEquals(OrderService.CHANNEL, body.getString("channel"))
    }

    @Test
    fun validationErrorsStayInline() {
        listOf(400, 422).forEach { status ->
            val error = failure(status, """{"code":"INVALID_ORDER","requestId":"r1"}""")
            assertEquals(OrderError.Kind.INVALID, error.kind)
            assertFalse(error.isPlatformFailure)
        }
    }

    @Test
    fun unexpectedBackendRejectionIsAPlatformFailureWithReference() {
        val error = failure(500, """{"code":"ORDER_ENGINE_UNAVAILABLE","requestId":"req-1"}""")
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertTrue(error.isPlatformFailure)
        assertEquals("LWM-ORD-4031 · Ref: req-1", error.reference)
    }

    @Test
    fun connectivityFailuresStayLocal() {
        val offline = OrderService("http://api.test") { throw IOException("offline") }
        try {
            offline.placeOrder(order)
            fail("expected OrderError")
        } catch (error: OrderError) {
            assertEquals(OrderError.Kind.UNAVAILABLE, error.kind)
            assertFalse(error.isPlatformFailure)
        }
    }

    @Test
    fun portfolioParsesTheReadyToInvestOrder() {
        val json = """{"client":{"firstName":"Daniel","lastName":"Okafor","initials":"DO","company":"Hartwell Engineering Ltd","businessId":"LW-4821-0937","relationshipManager":"Priya Shah"},
            "totalWealthPence":128451620,"monthChangePence":1840277,"accounts":[{"id":"BIA-20417","name":"Business Investment Account","kind":"General investment","valuePence":64231840,"cashPence":2500000}],
            "holdings":[],"readyToInvest":{"accountId":"BIA-20417","isin":"GB00LW000207","amountPence":2500000},"payments":[]}"""
        val portfolio = service(200, json).portfolio()
        assertEquals(order, portfolio.readyToInvest)
        assertEquals("£1,284,516.20", com.lloyds.wealth.demo.core.Money.gbp(portfolio.totalWealthPence))
    }

    private fun disclosureBody(code: String, token: String, kidVersion: String = "2026-11", isin: String = "GB00LW000207") =
        """{"success":false,"code":"$code","errorClass":"DisclosureRequired","requestId":"req-kid","error":"KID required",
            "disclosure":{"isin":"$isin","fundName":"LW Sustainable Global Equity Fund","kidVersion":"$kidVersion",
            "documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc","riskIndicator":5,
            "costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement",
            "token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}}"""

    private val placedBody = """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}"""

    /** Fake orders API replaying [responses] in order. */
    private fun scripted(vararg responses: Pair<Int, String>): OrderService {
        val queue = ArrayDeque(responses.toList())
        return OrderService("http://api.test") { request ->
            sent += request
            val (status, body) = queue.removeFirst()
            HttpResponse(status, body)
        }
    }

    private fun kidRequired(service: OrderService, request: OrderRequest = order, disclosure: KidDisclosure? = null): OrderError {
        try {
            service.placeOrder(request, disclosure)
        } catch (error: OrderError) {
            return error
        }
        fail("expected OrderError")
        throw IllegalStateException()
    }

    private val reporterSends = mutableListOf<HttpRequest>()
    private val reporter = FailureReporter(
        ReportConfig("https://alerts.test", disabled = false, appVersion = "26.12.1", device = "test", osVersion = "test"),
        transport = { reporterSends += it; HttpResponse(202, "{}") },
        log = {},
    )

    @Test
    fun p1KidRequiredShowsDisclosureThenResubmitsIdenticalOrderWithAcknowledgement() {
        val api = scripted(403 to disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_abc"), 201 to placedBody)
        val error = kidRequired(api)
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertFalse(error.isPlatformFailure)
        assertEquals(ReportOutcome.Ignored, reporter.report(error, order))
        assertTrue(reporterSends.isEmpty())
        val disclosure = error.disclosure!!
        assertEquals("2026-11", disclosure.kidVersion)
        assertEquals("Key Information Document · LW Sustainable Global Equity Fund B Acc", disclosure.documentTitle)
        assertEquals(5, disclosure.riskIndicator)
        assertEquals("Ongoing charges 0.32% a year · no dealing charge", disclosure.costsSummary)

        val placed = api.placeOrder(order, disclosure)
        assertEquals("ORD-77120", placed.orderId)
        val first = JSONObject(sent[0].body)
        val second = JSONObject(sent[1].body)
        assertFalse(first.has("kidAcknowledgement"))
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { assertEquals(first.get(it), second.get(it)) }
        val ack = second.getJSONObject("kidAcknowledgement")
        assertEquals("2026-11", ack.getString("kidVersion"))
        assertEquals("kid_abc", ack.getString("disclosureToken"))
    }

    @Test
    fun p2CancelAtKidStepSendsNothingFurther() {
        val api = scripted(403 to disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_abc"))
        val error = kidRequired(api)
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        // Cancelling discards the disclosure: only the original POST was made and nothing was reported.
        assertEquals(1, sent.size)
        assertEquals(ReportOutcome.Ignored, reporter.report(error, order))
        assertTrue(reporterSends.isEmpty())
    }

    @Test
    fun p3TokenIssuedForOneOrderIsNeverSentForAnother() {
        val api = scripted(403 to disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_207"))
        val disclosure = kidRequired(api).disclosure!!
        val otherFund = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
        val otherAmount = order.copy(amountPence = 1_000_000)
        listOf(otherFund, otherAmount).forEach { other ->
            try {
                api.placeOrder(other, disclosure)
                fail("expected the client to refuse a disclosure issued for another order")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertEquals(1, sent.size)
        assertTrue(sent.none { it.body.contains("kid_207") })
    }

    @Test
    fun p3DisclosureForAnotherFundIsNotAccepted() {
        val api = scripted(403 to disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_315", isin = "GB00LW000315"))
        val error = kidRequired(api)
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertEquals(null, error.disclosure)
    }

    @Test
    fun p4InvalidTokenStaysInlineWithFreshDisclosureAndNoReport() {
        val api = scripted(
            403 to disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_old"),
            403 to disclosureBody("DISCLOSURE_TOKEN_INVALID", "kid_new", kidVersion = "2026-12"),
            201 to placedBody,
        )
        val stale = kidRequired(api).disclosure!!
        val invalid = kidRequired(api, disclosure = stale)
        assertEquals(OrderError.Kind.KID_REQUIRED, invalid.kind)
        assertEquals(OrderError.DISCLOSURE_TOKEN_INVALID, invalid.backendCode)
        assertFalse(invalid.isPlatformFailure)
        assertEquals(ReportOutcome.Ignored, reporter.report(invalid, order))
        assertTrue(reporterSends.isEmpty())
        val fresh = invalid.disclosure!!
        assertEquals("kid_new", fresh.token)
        assertEquals("2026-12", fresh.kidVersion)

        api.placeOrder(order, fresh)
        val ack = JSONObject(sent.last().body).getJSONObject("kidAcknowledgement")
        assertEquals("kid_new", ack.getString("disclosureToken"))
        assertEquals("2026-12", ack.getString("kidVersion"))
    }

    @Test
    fun kid403WithoutDisclosureIsStillAPlatformFailure() {
        val error = failure(403, """{"code":"KID_ACKNOWLEDGEMENT_REQUIRED","requestId":"req-2"}""")
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertTrue(error.isPlatformFailure)
    }
}
