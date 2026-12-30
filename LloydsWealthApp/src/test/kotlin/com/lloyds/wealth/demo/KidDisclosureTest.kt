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

/** CTL-WM-207 KID step (LWM-ORD-4031 remediation): parity scenarios P1–P4 against a scripted orders API. */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val otherFund = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()

    private fun kidRequired(token: String, code: String = OrderError.KID_ACKNOWLEDGEMENT_REQUIRED, isin: String = "GB00LW000207") = HttpResponse(
        403,
        """{"success":false,"code":"$code","errorClass":"DisclosureRequired","requestId":"req-$token",
           "disclosure":{"isin":"$isin","fundName":"LW Sustainable Global Equity Fund","kidVersion":"2026-11",
           "documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc","riskIndicator":5,
           "costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement",
           "token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}}""",
    )

    private val accepted = HttpResponse(201, """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}""")

    private fun service(vararg responses: HttpResponse): OrderService {
        val queue = ArrayDeque(responses.toList())
        return OrderService("http://api.test") { request -> sent += request; queue.removeFirst() }
    }

    private fun kidError(block: () -> Unit): OrderError {
        try {
            block()
        } catch (error: OrderError) {
            return error
        }
        fail("expected OrderError")
        throw IllegalStateException()
    }

    private val enabledReporter = FailureReporter(
        ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
        transport = { request -> sent += request; HttpResponse(202, "{}") },
        log = {},
    )

    @Test
    fun p1KidRequiredShowsTheDisclosureThenResubmitsTheIdenticalOrderWithItsToken() {
        val api = service(kidRequired("kid_a"), accepted)
        val error = kidError { api.placeOrder(order) }
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertFalse(error.isPlatformFailure)
        assertFalse(error.isDisclosureInvalid)
        val disclosure = error.disclosure!!
        assertEquals(order, disclosure.order)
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
        assertEquals("kid_a", ack.getString("disclosureToken"))
    }

    @Test
    fun p1KidRequiredIsNeverReportedAsAPlatformFailure() {
        val error = kidError { service(kidRequired("kid_a")).placeOrder(order) }
        assertEquals(ReportOutcome.Ignored, enabledReporter.report(error, order))
        assertEquals(1, sent.size)
    }

    @Test
    fun p2CancelPlacesNothing() {
        val api = service(kidRequired("kid_a"))
        val error = kidError { api.placeOrder(order) }
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertFalse(error.isPlatformFailure)
        assertEquals(1, sent.size)
        assertFalse(JSONObject(sent.single().body).has("kidAcknowledgement"))
    }

    @Test
    fun p3TokenIssuedForOneFundIsNeverSentForAnother() {
        val disclosure = kidError { service(kidRequired("kid_207")).placeOrder(order) }.disclosure!!
        sent.clear()
        val api = service(accepted)
        listOf(otherFund, order.copy(amountPence = 1_000_000), order.copy(accountId = "BIA-99999")).forEach { different ->
            try {
                api.placeOrder(different, disclosure)
                fail("token for ${order.isin} must not be sent with $different")
            } catch (expected: IllegalArgumentException) {
                // refused before any request
            }
        }
        assertTrue(sent.isEmpty())
    }

    @Test
    fun p3DisclosureForAnotherFundIsNotAccepted() {
        val error = kidError { service(kidRequired("kid_315", isin = "GB00LW000315")).placeOrder(order) }
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertEquals(null, error.disclosure)
    }

    @Test
    fun p3DisclosureIsBoundToTheOrderItWasIssuedFor() {
        val first = kidError { service(kidRequired("kid_207")).placeOrder(order) }.disclosure!!
        val second = kidError { service(kidRequired("kid_315", isin = "GB00LW000315")).placeOrder(otherFund) }.disclosure!!
        assertEquals(order, first.order)
        assertEquals(otherFund, second.order)
        assertNotEquals(first.token, second.token)
    }

    @Test
    fun p4ExpiredTokenKeepsTheKidStepWithAFreshDisclosureAndIsNotReported() {
        val api = service(kidRequired("kid_old"), kidRequired("kid_new", code = OrderError.DISCLOSURE_TOKEN_INVALID), accepted)
        val stale: KidDisclosure = kidError { api.placeOrder(order) }.disclosure!!
        val error = kidError { api.placeOrder(order, stale) }
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertTrue(error.isDisclosureInvalid)
        assertFalse(error.isPlatformFailure)
        assertEquals(ReportOutcome.Ignored, enabledReporter.report(error, order))
        val fresh = error.disclosure!!
        assertEquals("kid_new", fresh.token)

        assertEquals("ORD-77120", api.placeOrder(order, fresh).orderId)
        assertEquals("kid_new", JSONObject(sent.last().body).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
        assertEquals(3, sent.size)
    }

    @Test
    fun kid403WithoutADisclosureIsStillAPlatformFailure() {
        val error = kidError { service(HttpResponse(403, """{"code":"KID_ACKNOWLEDGEMENT_REQUIRED","requestId":"req-9"}""")).placeOrder(order) }
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertTrue(error.isPlatformFailure)
        assertEquals("LWM-ORD-4031 · Ref: req-9", error.reference)
    }
}
