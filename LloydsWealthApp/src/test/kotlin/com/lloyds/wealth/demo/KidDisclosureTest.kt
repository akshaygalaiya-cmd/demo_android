package com.lloyds.wealth.demo

import com.lloyds.wealth.demo.core.KidChallenge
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** CTL-WM-207 KID step (LWM-ORD-4031 remediation), parity scenarios P1–P4. */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val otherFund = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<HttpResponse>()
    private val service = OrderService("http://api.test") { request -> sent += request; responses.removeFirst() }

    private fun kid(code: String, token: String, isin: String = "GB00LW000207", requestId: String = "req-kid") = HttpResponse(
        403,
        """{"success":false,"code":"$code","errorClass":"DisclosureRequired","requestId":"$requestId","error":"KID required",
           "disclosure":{"isin":"$isin","fundName":"LW Sustainable Global Equity Fund","kidVersion":"2026-12",
           "kidUrl":"/kid/$isin-2026-12.pdf","documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc",
           "riskIndicator":5,"costsSummary":"Ongoing charges 0.32% a year · no dealing charge",
           "acknowledgementField":"kidAcknowledgement","token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}}""",
    )

    private val accepted = HttpResponse(
        201,
        """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}""",
    )

    private fun challengeFor(order: OrderRequest, block: () -> Unit = { service.placeOrder(order) }): OrderError =
        assertThrows(OrderError::class.java) { block() }

    private fun body(index: Int) = JSONObject(sent[index].body)

    private fun reporter() = FailureReporter(
        ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
        transport = { request -> sent += request; HttpResponse(202, """{"reference":"LW-REF-1"}""") },
        log = {},
    )

    @Test
    fun p1KidRequiredShowsTheSheetAndResubmitsTheIdenticalOrderWithThisResponsesToken() {
        responses += kid("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_first")
        val error = challengeFor(order)
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertFalse(error.isPlatformFailure)
        assertNotNull(error.kidChallenge)
        val challenge = error.kidChallenge!!
        assertEquals(order, challenge.order)
        assertEquals("2026-12", challenge.disclosure.kidVersion)
        assertEquals(5, challenge.disclosure.riskIndicator)
        assertFalse(body(0).has("kidAcknowledgement"))

        responses += accepted
        assertEquals("ORD-77120", service.placeOrder(challenge).orderId)
        val first = body(0)
        val resubmitted = body(1)
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { assertEquals(first.get(it), resubmitted.get(it)) }
        val ack = resubmitted.getJSONObject("kidAcknowledgement")
        assertEquals("2026-12", ack.getString("kidVersion"))
        assertEquals("kid_first", ack.getString("disclosureToken"))
        assertEquals(setOf("kidVersion", "disclosureToken"), ack.keySet())
    }

    @Test
    fun p1KidResponsesAreNeverReportedAsPlatformFailures() {
        responses += kid("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_first")
        responses += kid("DISCLOSURE_TOKEN_INVALID", "kid_fresh")
        val required = challengeFor(order)
        val invalid = challengeFor(order) { service.placeOrder(required.kidChallenge!!) }
        val reporter = reporter()
        sent.clear()
        assertEquals(ReportOutcome.Ignored, reporter.report(required, order))
        assertEquals(ReportOutcome.Ignored, reporter.report(invalid, order))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun p2CancelPlacesNothing() {
        responses += kid("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_first")
        challengeFor(order)
        assertEquals(1, sent.size)
        assertTrue(responses.isEmpty())
    }

    @Test
    fun p3TokenIsNeverSentForAnotherOrder() {
        responses += kid("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_207")
        val challenge = challengeFor(order).kidChallenge!!

        responses += kid("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_315", isin = "GB00LW000315")
        val other = challengeFor(otherFund)
        assertFalse("no cached token for another fund", body(1).has("kidAcknowledgement"))
        assertEquals("kid_315", other.kidChallenge!!.disclosure.token)

        assertThrows(IllegalArgumentException::class.java) { KidChallenge(otherFund, challenge.disclosure) }
        assertEquals(2, sent.size)
        assertFalse(sent.any { it.body.contains("kid_207") })
    }

    @Test
    fun p4InvalidOrExpiredTokenSwapsInTheFreshDisclosure() {
        responses += kid("KID_ACKNOWLEDGEMENT_REQUIRED", "kid_first")
        val first = challengeFor(order).kidChallenge!!

        responses += kid("DISCLOSURE_TOKEN_INVALID", "kid_fresh", requestId = "req-expired")
        val invalid = challengeFor(order) { service.placeOrder(first) }
        assertEquals(OrderError.Kind.KID_REQUIRED, invalid.kind)
        assertEquals(OrderError.DISCLOSURE_TOKEN_INVALID, invalid.backendCode)
        assertFalse(invalid.isPlatformFailure)
        val fresh = invalid.kidChallenge!!
        assertEquals(order, fresh.order)
        assertEquals("kid_fresh", fresh.disclosure.token)

        responses += accepted
        service.placeOrder(fresh)
        assertEquals("kid_fresh", body(2).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
    }

    @Test
    fun a403WithoutADisclosureIsStillAPlatformFailure() {
        responses += HttpResponse(403, """{"code":"ACCOUNT_RESTRICTED","requestId":"req-9"}""")
        val error = challengeFor(order)
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertTrue(error.isPlatformFailure)
    }
}
