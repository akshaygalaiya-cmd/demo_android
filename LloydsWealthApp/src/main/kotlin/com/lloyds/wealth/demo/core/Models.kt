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

/** CTL-WM-207 Key Information Document disclosure returned with a 403 by the orders API. */
data class KidDisclosure(
    val isin: String,
    val fundName: String,
    val kidVersion: String,
    val documentTitle: String,
    val riskIndicator: Int,
    val costsSummary: String,
    val token: String,
)

/**
 * A disclosure bound to the exact order it was issued for. Acknowledging it resubmits that order only,
 * so a token can never be sent for another fund, account or amount.
 */
class KidChallenge internal constructor(val order: OrderRequest, val disclosure: KidDisclosure)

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
