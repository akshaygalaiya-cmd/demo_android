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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** LWM-ORD-4031 remediation: CTL-WM-207 KID step, parity scenarios P1–P4. */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val otherFund = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<HttpResponse>()
    private val service = OrderService("http://api.test") { request -> sent += request; responses.removeFirst() }

    private fun disclosure(isin: String, token: String, code: String = OrderError.KID_ACKNOWLEDGEMENT_REQUIRED) = HttpResponse(
        403,
        """{"success":false,"code":"$code","requestId":"req-$token","error":"KID required","disclosure":{"isin":"$isin",
            "fundName":"LW Sustainable Global Equity Fund","kidVersion":"2026.12","kidUrl":"/kid/$isin-2026.12.pdf",
            "documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc","riskIndicator":5,
            "costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement",
            "token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}}""",
    )

    private val accepted = HttpResponse(
        201,
        """{"success":true,"order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}""",
    )

    private fun challengeFor(request: OrderRequest, isin: String, token: String): KidChallenge {
        responses += disclosure(isin, token)
        val error = expectError { service.placeOrder(request) }
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        return error.challenge!!
    }

    private fun expectError(block: () -> Unit): OrderError {
        try {
            block()
        } catch (error: OrderError) {
            return error
        }
        fail("expected OrderError")
        throw IllegalStateException()
    }

    private fun body(index: Int) = JSONObject(sent[index].body)

    @Test
    fun p1KidRequiredShowsTheDisclosureThenResubmitsTheIdenticalOrderWithTheAcknowledgement() {
        val challenge = challengeFor(order, "GB00LW000207", "kid_a")
        val error = OrderError(OrderError.Kind.KID_REQUIRED, 403, OrderError.KID_ACKNOWLEDGEMENT_REQUIRED, "req-kid_a", challenge = challenge)
        assertFalse(error.isPlatformFailure)
        assertFalse(error.isDisclosureInvalid)
        assertEquals("Key Information Document · LW Sustainable Global Equity Fund B Acc", challenge.disclosure.documentTitle)
        assertEquals("2026.12", challenge.disclosure.kidVersion)
        assertEquals(5, challenge.disclosure.riskIndicator)
        assertEquals("Ongoing charges 0.32% a year · no dealing charge", challenge.disclosure.costsSummary)

        responses += accepted
        val placed = service.placeOrder(challenge)
        assertEquals("ORD-77120", placed.orderId)

        val first = body(0)
        val second = body(1)
        assertFalse(first.has("kidAcknowledgement"))
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { assertEquals(first.get(it), second.get(it)) }
        val ack = second.getJSONObject("kidAcknowledgement")
        assertEquals("2026.12", ack.getString("kidVersion"))
        assertEquals("kid_a", ack.getString("disclosureToken"))
        assertEquals(2, ack.length())
    }

    @Test
    fun p2KidStepIsNeverReportedAndPlacesNothingUntilConfirmed() {
        val challenge = challengeFor(order, "GB00LW000207", "kid_a")
        assertEquals(1, sent.size)
        val reporter = FailureReporter(
            ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
            transport = { fail("KID step must not be reported"); HttpResponse(500, "") },
            log = {},
        )
        val error = OrderError(OrderError.Kind.KID_REQUIRED, 403, OrderError.KID_ACKNOWLEDGEMENT_REQUIRED, "req-kid_a", challenge = challenge)
        assertEquals(ReportOutcome.Ignored, reporter.report(error, order))
    }

    @Test
    fun p3TokenIsOnlyEverSentForTheOrderItWasIssuedFor() {
        val forFund207 = challengeFor(order, "GB00LW000207", "kid_a")
        val forFund315 = challengeFor(otherFund, "GB00LW000315", "kid_b")
        assertFalse("a new order never carries a cached token", body(1).has("kidAcknowledgement"))

        responses += accepted
        responses += accepted
        service.placeOrder(forFund315)
        service.placeOrder(forFund207)

        val sent315 = body(2)
        assertEquals("GB00LW000315", sent315.getString("isin"))
        assertEquals("kid_b", sent315.getJSONObject("kidAcknowledgement").getString("disclosureToken"))
        val sent207 = body(3)
        assertEquals("GB00LW000207", sent207.getString("isin"))
        assertEquals("kid_a", sent207.getJSONObject("kidAcknowledgement").getString("disclosureToken"))

        responses += accepted
        service.placeOrder(otherFund)
        assertFalse("acknowledged tokens are not reused", body(4).has("kidAcknowledgement"))
    }

    @Test
    fun p4InvalidDisclosureTokenReturnsTheFreshDisclosureInlineAndIsNotReported() {
        val stale = challengeFor(order, "GB00LW000207", "kid_a")
        responses += disclosure("GB00LW000207", "kid_fresh", OrderError.DISCLOSURE_TOKEN_INVALID)
        val error = expectError { service.placeOrder(stale) }
        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertTrue(error.isDisclosureInvalid)
        assertFalse(error.isPlatformFailure)
        val fresh = error.challenge!!
        assertEquals("kid_fresh", fresh.disclosure.token)
        assertNotEquals(stale.disclosure.token, fresh.disclosure.token)
        assertEquals(order, fresh.order)
        val reporter = FailureReporter(
            ReportConfig.from("https://bridge.test", false, "26.12.1", "Pixel 6", "Android 14"),
            transport = { fail("DISCLOSURE_TOKEN_INVALID must not be reported"); HttpResponse(500, "") },
            log = {},
        )
        assertEquals(ReportOutcome.Ignored, reporter.report(error, order))

        responses += accepted
        service.placeOrder(fresh)
        assertEquals("kid_fresh", body(2).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
    }

    @Test
    fun other403sWithoutADisclosureRemainPlatformFailures() {
        responses += HttpResponse(403, """{"code":"KID_ACKNOWLEDGEMENT_REQUIRED","requestId":"req-x"}""")
        val missing = expectError { service.placeOrder(order) }
        assertEquals(OrderError.Kind.REJECTED, missing.kind)
        assertTrue(missing.isPlatformFailure)

        responses += HttpResponse(403, """{"code":"ACCOUNT_RESTRICTED","requestId":"req-y","disclosure":{}}""")
        val restricted = expectError { service.placeOrder(order) }
        assertEquals(OrderError.Kind.REJECTED, restricted.kind)
        assertEquals("LWM-ORD-4031 · Ref: req-y", restricted.reference)
    }
}
