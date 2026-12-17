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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** CTL-WM-207 pre-trade KID disclosure (LWM-ORD-4031): parity scenarios P1–P4 on the Android client. */
class KidDisclosureTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val otherFund = OrderRequest("BIA-20417", "GB00LW000315", 2_500_000)
    private val sent = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<HttpResponse>()
    private val service = OrderService("http://api.test") { request ->
        sent += request
        responses.removeFirst()
    }

    private fun disclosure(token: String, isin: String = "GB00LW000207", version: String = "2026-11") =
        """{"isin":"$isin","fundName":"LW Sustainable Global Equity Fund","kidVersion":"$version","kidUrl":"/kid/$isin-$version.pdf",
           "documentTitle":"Key Information Document · LW Sustainable Global Equity Fund B Acc","riskIndicator":5,
           "costsSummary":"Ongoing charges 0.32% a year · no dealing charge","acknowledgementField":"kidAcknowledgement",
           "token":"$token","expiresInSeconds":600,"control":"CTL-WM-207 pre-trade KID disclosure"}"""

    private fun kidRequired(token: String, isin: String = "GB00LW000207") = HttpResponse(
        403,
        """{"success":false,"code":"KID_ACKNOWLEDGEMENT_REQUIRED","errorClass":"DisclosureRequired","requestId":"req-kid","disclosure":${disclosure(token, isin)}}""",
    )

    private fun tokenInvalid(token: String) = HttpResponse(
        403,
        """{"success":false,"code":"DISCLOSURE_TOKEN_INVALID","errorClass":"DisclosureRequired","reason":"expired","requestId":"req-inv","disclosure":${disclosure(token)}}""",
    )

    private val accepted = HttpResponse(
        201,
        """{"success":true,"requestId":"req-ok","order":{"orderId":"ORD-77120","fundName":"LW Sustainable Global Equity Fund","amountPence":2500000,"estimatedUnits":10074.55,"settlement":"T+3"}}""",
    )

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
    fun p1KidRequiredIsNotAPlatformFailureAndIsNeverReported() {
        responses += kidRequired("kid_a")
        val error = expectError { service.placeOrder(order) }

        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertFalse(error.isPlatformFailure)
        assertNotNull(error.kidChallenge)
        val challenge = error.kidChallenge!!
        assertEquals(order, challenge.order)
        assertEquals("2026-11", challenge.disclosure.kidVersion)
        assertEquals("Key Information Document · LW Sustainable Global Equity Fund B Acc", challenge.disclosure.documentTitle)
        assertEquals(5, challenge.disclosure.riskIndicator)
        assertEquals("Ongoing charges 0.32% a year · no dealing charge", challenge.disclosure.costsSummary)
        assertEquals("LW Sustainable Global Equity Fund", challenge.disclosure.fundName)

        val reporter = FailureReporter(
            ReportConfig.from(baseUrl = "http://alerts.test", disabled = false, appVersion = "26.12.1", device = "test", osVersion = "test"),
            transport = { fail("KID step must never be reported"); HttpResponse(500, "") },
            log = {},
        )
        assertEquals(ReportOutcome.Ignored, reporter.report(error, order))
    }

    @Test
    fun p1ConfirmResubmitsTheIdenticalOrderWithTheIssuedAcknowledgement() {
        responses += kidRequired("kid_a")
        responses += accepted
        val challenge = expectError { service.placeOrder(order) }.kidChallenge!!

        val placed = service.placeOrder(challenge)

        assertEquals("ORD-77120", placed.orderId)
        val first = body(0)
        val second = body(1)
        assertFalse(first.has("kidAcknowledgement"))
        listOf("accountId", "isin", "side", "amountPence", "channel").forEach { key ->
            assertEquals(key, first.get(key), second.get(key))
        }
        val ack = second.getJSONObject("kidAcknowledgement")
        assertEquals("2026-11", ack.getString("kidVersion"))
        assertEquals("kid_a", ack.getString("disclosureToken"))
        assertEquals(2, ack.length())
    }

    @Test
    fun p2CancelPlacesNothing() {
        responses += kidRequired("kid_a")
        expectError { service.placeOrder(order) }
        // Cancelling the sheet simply drops the challenge: exactly one POST went out and it carried no acknowledgement.
        assertEquals(1, sent.size)
        assertFalse(body(0).has("kidAcknowledgement"))
    }

    @Test
    fun p3TokenIsNeverCachedOrSentForAnotherOrder() {
        responses += kidRequired("kid_a")
        val challenge = expectError { service.placeOrder(order) }.kidChallenge!!

        // A later order for a different fund goes out clean and gets its own disclosure.
        responses += kidRequired("kid_b", isin = "GB00LW000315")
        val other = expectError { service.placeOrder(otherFund) }.kidChallenge!!
        assertFalse(body(1).has("kidAcknowledgement"))
        assertEquals(otherFund, other.order)

        // Each acknowledgement carries only the token issued for that exact order.
        responses += accepted
        responses += accepted
        service.placeOrder(challenge)
        service.placeOrder(other)
        assertEquals("GB00LW000207", body(2).getString("isin"))
        assertEquals("kid_a", body(2).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
        assertEquals("GB00LW000315", body(3).getString("isin"))
        assertEquals("kid_b", body(3).getJSONObject("kidAcknowledgement").getString("disclosureToken"))

        // A challenge whose disclosure was issued for another fund is refused before anything is sent.
        val mismatched = KidChallenge(otherFund, challenge.disclosure)
        val before = sent.size
        try {
            service.placeOrder(mismatched)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(before, sent.size)
    }

    @Test
    fun p4InvalidTokenStaysInlineWithAFreshDisclosure() {
        responses += kidRequired("kid_a")
        responses += tokenInvalid("kid_fresh")
        responses += accepted
        val challenge = expectError { service.placeOrder(order) }.kidChallenge!!

        val error = expectError { service.placeOrder(challenge) }

        assertEquals(OrderError.Kind.KID_REQUIRED, error.kind)
        assertEquals("DISCLOSURE_TOKEN_INVALID", error.backendCode)
        assertTrue(error.isDisclosureInvalid)
        assertFalse(error.isPlatformFailure)
        val fresh = error.kidChallenge!!
        assertEquals("kid_fresh", fresh.disclosure.token)
        assertEquals(order, fresh.order)

        service.placeOrder(fresh)
        assertEquals("kid_fresh", body(2).getJSONObject("kidAcknowledgement").getString("disclosureToken"))
    }

    @Test
    fun kidRefusalWithoutADisclosureIsStillAPlatformFailure() {
        responses += HttpResponse(403, """{"success":false,"code":"KID_ACKNOWLEDGEMENT_REQUIRED","requestId":"req-x"}""")
        val error = expectError { service.placeOrder(order) }
        assertEquals(OrderError.Kind.REJECTED, error.kind)
        assertNull(error.kidChallenge)
        assertTrue(error.isPlatformFailure)
    }
}
