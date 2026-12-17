package com.lloyds.wealth.demo

import com.lloyds.wealth.demo.core.KidDisclosure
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** CTL-WM-207 "Before you invest" step: parity scenarios P1–P4 (demo_web_app lloyds-wealth-incident-fix skill). */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val otherFundOrder = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<HttpResponse>()
    private val service = OrderService("http://api.test") { request -> sent += request; responses.removeFirst() }

    private fun disclosureBody(code: String, token: String, isin: String = "GB00LW000207") = """{"success":false,"code":"$code",
        "errorClass":"DisclosureRequired","requestId":"req-$token","error":"Review the KID.","disclosure":{"isin":"$isin",
        "fundName":"LW Sustainable Global Equity Fund","kidVersion":"2026-11","kidUrl":"/kid/$isin-2026-11.pdf",
        "documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc","riskIndicator":5,
        "costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement",
        "token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}}"""

    private val accepted = """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund",
        "amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}"""

    private fun disclosureFor(request: OrderRequest): OrderError {
        try {
            service.placeOrder(request)
        } catch (error: OrderError) {
            return error
        }
        fail("expected OrderError")
        throw IllegalStateException()
    }

    @Test
    fun p1KidRequiredShowsTheDisclosureThenResubmitsTheIdenticalOrderWithTheAcknowledgement() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_aaa"))
        responses += HttpResponse(201, accepted)

        val required = disclosureFor(order)
        assertEquals(OrderError.Kind.DISCLOSURE_REQUIRED, required.kind)
        assertFalse(required.isPlatformFailure)
        val disclosure = required.disclosure!!
        assertEquals(order, disclosure.order)
        assertEquals("Key Information Document · LW Sustainable Global Equity Fund B Acc", disclosure.documentTitle)
        assertEquals("2026-11", disclosure.kidVersion)
        assertEquals(5, disclosure.riskIndicator)
        assertEquals("Ongoing charges 0.32% a year · no dealing charge", disclosure.costsSummary)
        assertFalse(JSONObject(sent[0].body).has("kidAcknowledgement"))

        assertEquals("ORD-77120", service.placeOrder(order, disclosure).orderId)
        val first = JSONObject(sent[0].body)
        val resubmitted = JSONObject(sent[1].body)
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { assertEquals(first.get(it), resubmitted.get(it)) }
        val ack = resubmitted.getJSONObject("kidAcknowledgement")
        assertEquals("2026-11", ack.getString("kidVersion"))
        assertEquals("kid_aaa", ack.getString("disclosureToken"))
        assertEquals(2, ack.length())
    }

    @Test
    fun p2KidStepIsNeverReportedAndNothingIsPlacedUntilAcknowledged() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_aaa"))
        val required = disclosureFor(order)
        val reports = mutableListOf<HttpRequest>()
        val reporter = FailureReporter(
            ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
            transport = { reports += it; HttpResponse(202, "{}") },
            log = {},
        )
        assertEquals(ReportOutcome.Ignored, reporter.report(required, order))
        assertTrue(reports.isEmpty())
        // Cancel drops the disclosure: the only request on the wire is the unacknowledged one that was refused.
        assertEquals(1, sent.size)
    }

    @Test
    fun p3TokenIssuedForOneOrderIsNeverSentWithAnother() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_207"))
        val issuedFor207 = disclosureFor(order).disclosure!!
        try {
            service.placeOrder(otherFundOrder, issuedFor207)
            fail("expected the 207 token to be refused for 315")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            service.placeOrder(order.copy(amountPence = 1_000_000), issuedFor207)
            fail("expected the token to be refused for a different amount")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(1, sent.size)

        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_315", isin = "GB00LW000315"))
        val issuedFor315 = disclosureFor(otherFundOrder).disclosure!!
        assertFalse(JSONObject(sent[1].body).has("kidAcknowledgement"))
        assertEquals(otherFundOrder, issuedFor315.order)
        assertNotEquals(issuedFor207.token, issuedFor315.token)
    }

    @Test
    fun p3DisclosureForAnotherFundIsAPlatformFailureNotAKidStep() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_315", isin = "GB00LW000315"))
        val error = disclosureFor(order)
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertEquals(null, error.disclosure)
    }

    @Test
    fun p4ExpiredTokenKeepsTheKidStepWithTheFreshDisclosure() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_old"))
        responses += HttpResponse(403, disclosureBody("DISCLOSURE_TOKEN_INVALID", "kid_new"))
        responses += HttpResponse(201, accepted)

        val stale: KidDisclosure = disclosureFor(order).disclosure!!
        val invalid = try {
            service.placeOrder(order, stale)
            fail("expected DISCLOSURE_TOKEN_INVALID")
            throw IllegalStateException()
        } catch (error: OrderError) {
            error
        }
        assertEquals(OrderError.Kind.DISCLOSURE_REQUIRED, invalid.kind)
        assertEquals(OrderError.DISCLOSURE_TOKEN_INVALID, invalid.backendCode)
        assertFalse(invalid.isPlatformFailure)
        assertEquals("kid_new", invalid.disclosure!!.token)

        service.placeOrder(order, invalid.disclosure)
        assertEquals("kid_new", JSONObject(sent[2].body).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
    }

    @Test
    fun kid403WithoutADisclosureStaysAPlatformFailure() {
        responses += HttpResponse(403, """{"success":false,"code":"KID_ACKNOWLEDGEMENT_REQUIRED","requestId":"req-9"}""")
        val error = disclosureFor(order)
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertTrue(error.isPlatformFailure)
        assertEquals("LWM-ORD-4031 · Ref: req-9", error.reference)
    }
}
