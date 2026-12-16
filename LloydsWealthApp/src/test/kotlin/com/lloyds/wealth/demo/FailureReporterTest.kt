package com.lloyds.wealth.demo

import com.lloyds.wealth.demo.core.OrderError
import com.lloyds.wealth.demo.core.OrderRequest
import com.lloyds.wealth.demo.report.FailureReporter
import com.lloyds.wealth.demo.report.HttpRequest
import com.lloyds.wealth.demo.report.HttpResponse
import com.lloyds.wealth.demo.report.ReportConfig
import com.lloyds.wealth.demo.report.ReportOutcome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureReporterTest {
    private val order = OrderRequest("BIA-20417", "GB00LW000207", 2_500_000)
    private val rejection = OrderError(OrderError.Kind.REJECTED, 403, "SOME_CODE", "req-2")
    private val sent = mutableListOf<HttpRequest>()

    private fun reporter(baseUrl: String?, disabled: Boolean = false) = FailureReporter(
        ReportConfig.from(baseUrl, disabled, "26.12.1", "Pixel 6", "Android 14"),
        transport = { request -> sent += request; HttpResponse(202, """{"reference":"LW-REF-1"}""") },
        log = {},
    )

    @Test
    fun reportsAreOffWithoutAnAlertBaseUrl() {
        assertEquals(ReportOutcome.Suppressed, reporter(null).report(rejection, order))
        assertEquals(ReportOutcome.Suppressed, reporter("https://bridge.test", disabled = true).report(rejection, order))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun validationErrorsAreNeverReported() {
        val invalid = OrderError(OrderError.Kind.INVALID, 400, "INVALID_ORDER", "r1")
        assertEquals(ReportOutcome.Ignored, reporter("https://bridge.test").report(invalid, order))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun deliveredReportKeepsTheIdentityContract() {
        val outcome = reporter("https://bridge.test/").report(rejection, order)
        assertEquals(ReportOutcome.Delivered(202, "LW-REF-1"), outcome)
        val request = sent.single()
        assertEquals("https://bridge.test/api/lloyds/wealth/error", request.url)
        val body = JSONObject(request.body)
        assertEquals("lloyds-wealth/android", body.getString("source"))
        assertEquals("customer-lloyds-wealth", body.getString("service"))
        assertEquals("SOME_CODE", body.getString("backendCode"))
        assertEquals("req-2", body.getString("backendRequestId"))
        assertEquals("LWM-ORD-4031", body.getString("errorCode"))
        assertFalse(request.body.contains("Okafor"))
    }
}
