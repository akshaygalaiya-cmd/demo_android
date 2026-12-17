package com.lloyds.wealth.demo.core

import java.util.Locale
import kotlin.math.abs

data class Client(
    val firstName: String,
    val lastName: String,
    val initials: String,
    val company: String,
    val businessId: String,
    val relationshipManager: String,
)

data class Account(val id: String, val name: String, val kind: String, val valuePence: Long, val cashPence: Long)

data class Holding(val isin: String, val name: String, val valuePence: Long, val changePct: Double)

data class Fund(
    val isin: String,
    val name: String,
    val shareClass: String,
    val pricePence: Double,
    val ocfPct: Double,
    val riskIndicator: Int,
    val kidRequired: Boolean,
    val kidVersion: String?,
)

data class Payment(val id: String, val payee: String, val date: String, val amountPence: Long)

data class OrderRequest(val accountId: String, val isin: String, val amountPence: Long)

/**
 * CTL-WM-207 pre-trade KID disclosure from a 403 on POST /api/wealth/orders. [order] is the order the backend
 * issued [token] for; the token is single-use and only ever sent back with that identical order.
 */
data class KidDisclosure(
    val order: OrderRequest,
    val fundName: String,
    val documentTitle: String,
    val kidVersion: String,
    val riskIndicator: Int,
    val costsSummary: String,
    val token: String,
)

data class Portfolio(
    val client: Client,
    val totalWealthPence: Long,
    val monthChangePence: Long,
    val accounts: List<Account>,
    val holdings: List<Holding>,
    val readyToInvest: OrderRequest,
    val payments: List<Payment>,
)

data class PlacedOrder(
    val orderId: String,
    val fundName: String,
    val amountPence: Long,
    val estimatedUnits: Double,
    val settlement: String,
)

object Money {
    fun gbp(pence: Long): String {
        val formatted = String.format(Locale.UK, "%,.2f", abs(pence) / 100.0)
        return (if (pence < 0) "−£" else "£") + formatted
    }

    fun units(value: Double): String = String.format(Locale.UK, "%,.2f", value)

    fun estimatedUnits(amountPence: Long, pricePence: Double): Double = Math.floor(amountPence / pricePence * 100) / 100
}
