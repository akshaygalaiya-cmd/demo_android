package com.lloyds.wealth.demo.report

import android.util.Log
import com.lloyds.wealth.demo.core.OrderError
import com.lloyds.wealth.demo.core.OrderRequest
import com.lloyds.wealth.demo.core.OrderService
import org.json.JSONObject

sealed class ReportOutcome {
    data object Ignored : ReportOutcome()
    data object Suppressed : ReportOutcome()
    data class Delivered(val status: Int, val reference: String) : ReportOutcome()
    data class Failed(val reason: String) : ReportOutcome()
}

/** Posts order platform failures to the event-driven Devin alert bridge (same payload as web and iOS). */
class FailureReporter(
    private val config: ReportConfig,
    private val transport: HttpTransport = UrlConnectionTransport,
    private val log: (String) -> Unit = { runCatching { Log.i("FailureReporter", it) } },
) {
    /** Client names never leave the device; the bridge only needs order and request identifiers. */
    fun payload(error: OrderError, order: OrderRequest): JSONObject = JSONObject()
        .put("source", SOURCE)
        .put("service", SERVICE)
        .put("platform", "android")
        .put("environment", "prod")
        .put("release", "lloyds-wealth-android@${config.appVersion}")
        .put("appName", "Lloyds Wealth")
        .put("appVersion", config.appVersion)
        .put("screen", "review_order")
        .put("action", "confirm_order")
        .put("channel", OrderService.CHANNEL)
        .put("errorType", "OrderRejected")
        .put("errorCode", OrderError.CLIENT_ERROR_CODE)
        .put("errorMessage", "${OrderError.CLIENT_ERROR_CODE}: wealth order rejected (${error.backendCode.ifEmpty { "unknown" }})")
        .put("backendCode", error.backendCode.ifEmpty { "unknown" })
        .put("backendStatus", error.status)
        .put("backendRequestId", error.backendRequestId)
        .put("accountId", order.accountId)
        .put("isin", order.isin)
        .put("amountPence", order.amountPence)
        .put("stackTrace", error.stackTraceToString().take(4000))
        .put("device", config.device)
        .put("osVersion", config.osVersion)
        .put("devinUserId", config.devinUserId)
        .put("devinEmail", config.devinEmail)
        .put("devinOrgId", config.devinOrgId)

    /** Blocking; call off the main thread. Only platform failures are reported. */
    fun report(error: OrderError, order: OrderRequest): ReportOutcome {
        if (!error.isPlatformFailure) return ReportOutcome.Ignored
        if (!config.enabled) {
            log("report suppressed ${error.reference}")
            return ReportOutcome.Suppressed
        }
        return try {
            val response = transport.execute(
                HttpRequest("POST", "${config.baseUrl}$PATH", mapOf("Content-Type" to "application/json"), payload(error, order).toString()),
            )
            val reference = runCatching { JSONObject(response.body).optString("reference") }.getOrDefault("")
            ReportOutcome.Delivered(response.statusCode, reference)
        } catch (exception: Exception) {
            ReportOutcome.Failed(exception.message.orEmpty())
        }
    }

    companion object {
        const val SOURCE = "lloyds-wealth/android"
        const val SERVICE = "customer-lloyds-wealth"
        const val PATH = "/api/lloyds/wealth/error"
    }
}
