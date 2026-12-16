package com.lloyds.wealth.demo

import com.lloyds.wealth.demo.core.OrderError
import com.lloyds.wealth.demo.core.OrderRequest
import com.lloyds.wealth.demo.core.OrderService
import com.lloyds.wealth.demo.report.HttpRequest
import com.lloyds.wealth.demo.report.HttpResponse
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
}
