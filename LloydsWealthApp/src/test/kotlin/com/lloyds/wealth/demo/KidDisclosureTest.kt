package com.lloyds.wealth.demo

import com.lloyds.wealth.demo.core.OrderError
import com.lloyds.wealth.demo.core.OrderRequest
import com.lloyds.wealth.demo.core.OrderService
import com.lloyds.wealth.demo.report.FailureReporter
import com.lloyds.wealth.demo.report.HttpRequest
import com.lloyds.wealth.demo.report.HttpResponse
import com.lloyds.wealth.demo.report.ReportConfig
import com.lloyds.wealth.demo.report.ReportOutcome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** LWM-ORD-4031 · CTL-WM-207 pre-trade KID disclosure (parity scenarios P1–P4). */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<HttpResponse>()
    private val service = OrderService("http://api.test") { request ->
        sent += request
        responses.removeFirst()
    }

    private fun disclosureBody(code: String, token: String, reason: String? = null) = """
        {"success":false,"code":"$code","errorClass":"DisclosureRequired",${reason?.let { "\"reason\":\"$it\"," } ?: ""}"requestId":"req-$token",
         "error":"LW Sustainable Global Equity Fund requires the client to acknowledge the current KID before dealing.",
         "disclosure":{"isin":"GB00LW000207","fundName":"LW Sustainable Global Equity Fund","kidVersion":"2026-11",
           "kidUrl":"/kid/GB00LW000207-2026-11.pdf","documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc",
           "riskIndicator":5,"costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement",
           "token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}}
    """.trimIndent()

    private val placedBody = """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}"""

    private fun disclosureRequired(place: () -> Unit): OrderError {
        try {
            place()
        } catch (error: OrderError) {
            assertEquals(OrderError.Kind.DISCLOSURE_REQUIRED, error.kind)
            return error
        }
        fail("expected DISCLOSURE_REQUIRED")
        throw IllegalStateException()
    }

    @Test
    fun p1KidRequiredShowsDisclosureThenResubmitsTheIdenticalOrderWithTheAcknowledgement() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_first"))
        val error = disclosureRequired { service.placeOrder(order) }
        assertFalse(error.isPlatformFailure)
        val disclosure = requireNotNull(error.disclosure)
        assertEquals(order, disclosure.order)
        assertEquals("LW Sustainable Global Equity Fund", disclosure.fundName)
        assertEquals("Key Information Document · LW Sustainable Global Equity Fund B Acc", disclosure.documentTitle)
        assertEquals("2026-11", disclosure.kidVersion)
        assertEquals(5, disclosure.riskIndicator)
        assertEquals("Ongoing charges 0.32% a year · no dealing charge", disclosure.costsSummary)
        assertFalse(JSONObject(sent[0].body).has("kidAcknowledgement"))

        responses += HttpResponse(201, placedBody)
        assertEquals("ORD-77120", service.placeOrder(disclosure.order, disclosure).orderId)
        val first = JSONObject(sent[0].body)
        val resubmitted = JSONObject(sent[1].body)
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { key -> assertEquals(key, first.get(key), resubmitted.get(key)) }
        val ack = resubmitted.getJSONObject("kidAcknowledgement")
        assertEquals("2026-11", ack.getString("kidVersion"))
        assertEquals("kid_first", ack.getString("disclosureToken"))
        assertEquals(2, ack.length())
    }

    @Test
    fun p2DisclosureIsNotAPlatformFailureSoNothingIsReportedOrPlaced() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_cancel"))
        val error = disclosureRequired { service.placeOrder(order) }
        val reports = mutableListOf<HttpRequest>()
        val reporter = FailureReporter(
            ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
            transport = { request -> reports += request; HttpResponse(202, "{}") },
            log = {},
        )
        assertEquals(ReportOutcome.Ignored, reporter.report(error, order))
        assertTrue(reports.isEmpty())
        assertEquals(1, sent.size)
    }

    @Test
    fun p3TokenIsNeverSentForAnotherFundOrAmountAndNeverCached() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_207"))
        val disclosure = requireNotNull(disclosureRequired { service.placeOrder(order) }.disclosure)
        listOf(order.copy(isin = "GB00LW000315"), order.copy(amountPence = 100_000), order.copy(accountId = "SIPP-30922")).forEach { other ->
            try {
                service.placeOrder(other, disclosure)
                fail("token for ${disclosure.order} was sent with $other")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertEquals(1, sent.size)

        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_next"))
        disclosureRequired { service.placeOrder(order) }
        assertFalse(JSONObject(sent[1].body).has("kidAcknowledgement"))
    }

    @Test
    fun p4InvalidOrExpiredTokenReturnsAFreshDisclosureInline() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_old"))
        val stale = requireNotNull(disclosureRequired { service.placeOrder(order) }.disclosure)
        responses += HttpResponse(403, disclosureBody("DISCLOSURE_TOKEN_INVALID", "kid_fresh", reason = "expired"))
        val error = disclosureRequired { service.placeOrder(order, stale) }
        assertEquals(OrderError.DISCLOSURE_TOKEN_INVALID, error.backendCode)
        assertFalse(error.isPlatformFailure)
        val fresh = requireNotNull(error.disclosure)
        assertEquals("kid_fresh", fresh.token)
        assertEquals(order, fresh.order)

        responses += HttpResponse(201, placedBody)
        service.placeOrder(fresh.order, fresh)
        assertEquals("kid_fresh", JSONObject(sent[2].body).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
    }

    @Test
    fun forbiddenWithoutADisclosureIsStillAPlatformFailure() {
        responses += HttpResponse(403, """{"success":false,"code":"KID_ACKNOWLEDGEMENT_REQUIRED","requestId":"req-9"}""")
        try {
            service.placeOrder(order)
            fail("expected OrderError")
        } catch (error: OrderError) {
            assertEquals(OrderError.Kind.REJECTED, error.kind)
            assertTrue(error.isPlatformFailure)
            assertEquals("LWM-ORD-4031 · Ref: req-9", error.reference)
        }
    }
}
