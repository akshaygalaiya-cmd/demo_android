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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** LWM-ORD-4031 · CTL-WM-207 KID step, parity scenarios P1–P4 at the service layer. */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<HttpResponse>()
    private val service = OrderService("http://api.test") { request -> sent += request; responses.removeFirst() }

    private fun disclosureBody(code: String, token: String, isin: String = "GB00LW000207") = """{"success":false,"code":"$code","errorClass":"DisclosureRequired","requestId":"req-$token",
        "error":"LW Sustainable Global Equity Fund requires the client to acknowledge the current KID before dealing.",
        "disclosure":{"isin":"$isin","fundName":"LW Sustainable Global Equity Fund","kidVersion":"2026-11","kidUrl":"/kid/$isin-2026-11.pdf",
        "documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc","riskIndicator":5,
        "costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement","token":"$token","expiresInSeconds":600,
        "control":"CTL-WM-207 pre-trade KID disclosure"}}"""

    private val accepted = """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}"""

    private fun place(target: OrderRequest, acknowledged: KidDisclosure? = null): OrderError {
        try {
            service.placeOrder(target, acknowledged)
        } catch (error: OrderError) {
            return error
        }
        fail("expected OrderError")
        throw IllegalStateException()
    }

    private fun reporter(reports: MutableList<HttpRequest>) = FailureReporter(
        ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
        transport = { request -> reports += request; HttpResponse(202, "{}") },
        log = {},
    )

    @Test
    fun p1KidRequiredShowsDisclosureThenResubmitsIdenticalOrderWithAcknowledgement() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_first"))
        responses += HttpResponse(201, accepted)

        val required = place(order)
        assertEquals(OrderError.Kind.DISCLOSURE_REQUIRED, required.kind)
        assertFalse(required.isPlatformFailure)
        val kid = required.disclosure!!
        assertEquals("LW Sustainable Global Equity Fund", kid.fundName)
        assertEquals("Key Information Document · LW Sustainable Global Equity Fund B Acc", kid.documentTitle)
        assertEquals("2026-11", kid.kidVersion)
        assertEquals(5, kid.riskIndicator)
        assertEquals("Ongoing charges 0.32% a year · no dealing charge", kid.costsSummary)
        assertEquals(order, kid.order)
        assertFalse(JSONObject(sent[0].body).has("kidAcknowledgement"))

        val placed = service.placeOrder(kid.order, kid)
        assertEquals("ORD-77120", placed.orderId)
        val first = JSONObject(sent[0].body)
        val resubmit = JSONObject(sent[1].body)
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { assertEquals(first.get(it), resubmit.get(it)) }
        val ack = resubmit.getJSONObject("kidAcknowledgement")
        assertEquals("2026-11", ack.getString("kidVersion"))
        assertEquals("kid_first", ack.getString("disclosureToken"))
        assertEquals(setOf("kidVersion", "disclosureToken"), ack.keySet())
    }

    @Test
    fun p2DisclosureRequiredIsNotReportedAndCancelPlacesNothing() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_cancel"))
        val required = place(order)
        val reports = mutableListOf<HttpRequest>()
        assertEquals(ReportOutcome.Ignored, reporter(reports).report(required, order))
        assertTrue(reports.isEmpty())
        assertEquals(1, sent.size)
    }

    @Test
    fun p3TokenIsNeverSentForAnotherFundOrAmount() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_207"))
        val kid = place(order).disclosure!!

        val otherFund = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
        val otherAmount = order.copy(amountPence = 1_000_000)
        val otherAccount = order.copy(accountId = "BIA-99999")
        listOf(otherFund, otherAmount, otherAccount).forEach { target ->
            responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_fresh", target.isin))
            val fresh = place(target, kid)
            assertFalse(JSONObject(sent.last().body).has("kidAcknowledgement"))
            assertFalse(sent.last().body.contains("kid_207"))
            assertEquals(target, fresh.disclosure!!.order)
        }
    }

    @Test
    fun p4InvalidTokenReturnsFreshDisclosureInlineWithoutReport() {
        responses += HttpResponse(403, disclosureBody("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_expired"))
        responses += HttpResponse(403, disclosureBody("DISCLOSURE_TOKEN_INVALID", "kid_fresh"))
        responses += HttpResponse(201, accepted)
        val kid = place(order).disclosure!!

        val invalid = place(kid.order, kid)
        assertEquals(OrderError.Kind.DISCLOSURE_REQUIRED, invalid.kind)
        assertEquals(OrderError.DISCLOSURE_TOKEN_INVALID, invalid.backendCode)
        assertFalse(invalid.isPlatformFailure)
        assertEquals("kid_fresh", invalid.disclosure!!.token)
        val reports = mutableListOf<HttpRequest>()
        assertEquals(ReportOutcome.Ignored, reporter(reports).report(invalid, order))
        assertTrue(reports.isEmpty())

        service.placeOrder(invalid.disclosure!!.order, invalid.disclosure)
        assertEquals("kid_fresh", JSONObject(sent.last().body).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
    }

    @Test
    fun other403WithoutDisclosureIsStillAPlatformFailure() {
        responses += HttpResponse(403, """{"success":false,"code":"ACCOUNT_RESTRICTED","requestId":"req-9"}""")
        val error = place(order)
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertTrue(error.isPlatformFailure)
        assertEquals("LWM-ORD-4031 · Ref: req-9", error.reference)
    }
}
