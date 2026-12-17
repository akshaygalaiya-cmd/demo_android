package com.lloyds.wealth.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lloyds.wealth.demo.core.Fund
import com.lloyds.wealth.demo.core.KidChallenge
import com.lloyds.wealth.demo.core.Money
import com.lloyds.wealth.demo.core.OrderError
import com.lloyds.wealth.demo.core.OrderRequest
import com.lloyds.wealth.demo.core.OrderService
import com.lloyds.wealth.demo.core.PlacedOrder
import com.lloyds.wealth.demo.core.Portfolio
import com.lloyds.wealth.demo.report.FailureReporter
import com.lloyds.wealth.demo.report.ReportConfig
import com.lloyds.wealth.demo.report.ReportOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Outlined.Home),
    Invest("Invest", Icons.Outlined.ShowChart),
    Payments("Payments", Icons.Outlined.CreditCard),
    More("More", Icons.Outlined.MoreHoriz),
}

private enum class Route { Tabs, Review, Placed }

private data class OrderUiState(
    val busy: Boolean = false,
    val error: OrderError? = null,
    val invalid: String? = null,
    val incident: String? = null,
)

/** "Before you invest" sheet state (CTL-WM-207). [challenge] holds the only token this order may be sent with. */
private data class KidUiState(
    val challenge: KidChallenge,
    val acknowledged: Boolean = false,
    val busy: Boolean = false,
    val invalid: Boolean = false,
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LloydsWealthApp(service: OrderService, reporter: FailureReporter, config: ReportConfig) {
    var portfolio by remember { mutableStateOf<Portfolio?>(null) }
    var funds by remember { mutableStateOf<List<Fund>>(emptyList()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loggedOn by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(Tab.Home) }
    var route by remember { mutableStateOf(Route.Tabs) }
    var orderState by remember { mutableStateOf(OrderUiState()) }
    var placed by remember { mutableStateOf<PlacedOrder?>(null) }
    var kid by remember { mutableStateOf<KidUiState?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { service.portfolio() to service.funds() } }
            .onSuccess { (loadedPortfolio, loadedFunds) -> portfolio = loadedPortfolio; funds = loadedFunds }
            .onFailure { loadError = "Orders API unreachable" }
    }
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(2600)
            toast = null
        }
    }

    fun submit(order: OrderRequest, challenge: KidChallenge?) {
        scope.launch {
            try {
                placed = withContext(Dispatchers.IO) { if (challenge != null) service.placeOrder(challenge) else service.placeOrder(order) }
                kid = null
                orderState = OrderUiState()
                route = Route.Placed
            } catch (error: OrderError) {
                when (error.kind) {
                    OrderError.Kind.KID_REQUIRED -> {
                        orderState = OrderUiState()
                        kid = KidUiState(error.kidChallenge!!, invalid = error.isDisclosureInvalid)
                    }
                    OrderError.Kind.INVALID -> { kid = null; orderState = OrderUiState(invalid = error.message) }
                    OrderError.Kind.UNAVAILABLE -> { orderState = OrderUiState(); kid = kid?.copy(busy = false); toast = "No connection. Try again." }
                    OrderError.Kind.REJECTED -> {
                        kid = null
                        orderState = OrderUiState(error = error)
                        val outcome = withContext(Dispatchers.IO) { reporter.report(error, order) }
                        if (outcome is ReportOutcome.Delivered && outcome.reference.isNotEmpty()) {
                            orderState = orderState.copy(incident = outcome.reference)
                        }
                    }
                }
            }
        }
    }

    val confirm: () -> Unit = confirm@{
        val current = portfolio ?: return@confirm
        orderState = OrderUiState(busy = true)
        submit(current.readyToInvest, null)
    }

    val confirmKid: () -> Unit = confirmKid@{
        val current = kid?.takeIf { it.acknowledged && !it.busy } ?: return@confirmKid
        kid = current.copy(busy = true)
        submit(current.challenge.order, current.challenge)
    }

    BackHandler(enabled = kid != null) { if (kid?.busy == false) kid = null }

    Box(
        Modifier
            .fillMaxSize()
            .background(LW.Page)
            .semantics { testTagsAsResourceId = true },
    ) {
        val loaded = portfolio
        when {
            !loggedOn || loaded == null -> LogOnScreen(loaded, loadError) { loggedOn = true }
            route == Route.Review -> ReviewOrderScreen(
                loaded, funds, orderState,
                onConfirm = confirm,
                onBack = { route = Route.Tabs; orderState = OrderUiState(); kid = null },
                onDismiss = { orderState = OrderUiState() },
            )
            route == Route.Placed -> OrderPlacedScreen(placed!!) { route = Route.Tabs; tab = Tab.Home }
            else -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        Tab.Home -> HomeScreen(loaded, funds) { route = Route.Review }
                        Tab.Invest -> InvestScreen(loaded, funds)
                        Tab.Payments -> PaymentsScreen(loaded) { toast = it }
                        Tab.More -> MoreScreen(loaded, config) { loggedOn = false; tab = Tab.Home }
                    }
                }
                TabBar(tab) { tab = it }
            }
        }
        if (route == Route.Review) {
            kid?.let { state ->
                KidSheet(
                    state,
                    onAcknowledge = { ticked -> kid = state.copy(acknowledged = ticked) },
                    onConfirm = confirmKid,
                    onCancel = { kid = null },
                )
            }
        }
        toast?.let {
            Text(
                it, color = Color.White, fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 96.dp)
                    .background(LW.Ink, RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun Wordmark(light: Boolean = true) {
    val color = if (light) Color.White else LW.BrandDeep
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(30.dp).background(LW.Accent, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            Text("◆", color = Color.White, fontSize = 14.sp)
        }
        Column {
            Text("Lloyds", color = color, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 20.sp)
            Text("WEALTH", color = color.copy(alpha = 0.8f), fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 2.4.sp)
        }
    }
}

@Composable
private fun Avatar(initials: String, size: Int = 44, background: Color = LW.Brand) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size / 3).sp)
    }
}

@Composable
private fun Card(list: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(LW.Card).padding(horizontal = 16.dp, vertical = if (list) 0.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (list) 0.dp else 6.dp),
        content = content,
    )
}

@Composable
private fun PrimaryButton(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = LW.Brand, disabledContainerColor = LW.Brand.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().height(52.dp).testTag(tag),
    ) { Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White) }
}

@Composable
private fun SecondaryButton(text: String, tag: String, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.5.dp, LW.Brand),
        modifier = modifier.height(48.dp).testTag(tag),
    ) { Text(text, fontWeight = FontWeight.Bold, color = LW.Brand) }
}

@Composable
private fun LinkButton(text: String, tag: String, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.testTag(tag)) { Text(text, fontWeight = FontWeight.Bold, color = LW.Brand, fontSize = 16.sp) }
}

@Composable
private fun ListRow(title: String, subtitle: String?, trailing: String?, trailingColor: Color = LW.Ink, trailingSub: String? = null, divider: Boolean = true) {
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = LW.Ink)
                subtitle?.let { Text(it, color = LW.Soft, fontSize = 13.sp) }
            }
            Column(horizontalAlignment = Alignment.End) {
                trailing?.let { Text(it, fontWeight = FontWeight.Bold, color = trailingColor, fontSize = 15.sp) }
                trailingSub?.let { Text(it, color = LW.Brand, fontSize = 13.sp) }
            }
        }
        if (divider) HorizontalDivider(color = LW.Line)
    }
}

@Composable
private fun KeyValue(key: String, value: String, tag: String? = null, divider: Boolean = true) {
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(key, color = LW.Soft, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(value, fontWeight = FontWeight.Bold, fontSize = 14.sp, textAlign = TextAlign.End, color = LW.Ink, modifier = if (tag != null) Modifier.testTag(tag) else Modifier)
        }
        if (divider) HorizontalDivider(color = LW.Line)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = LW.Ink, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
}

@Composable
private fun LogOnScreen(portfolio: Portfolio?, loadError: String?, onLogOn: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(LW.BrandDeep, LW.Brand)))
                .padding(horizontal = 24.dp, vertical = 28.dp),
        ) {
            Wordmark()
            Spacer(Modifier.weight(1f))
            Text("Your business wealth, in one place.", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 34.sp)
            Spacer(Modifier.height(14.dp))
            Text("Investments, cash reserves and pensions for your company and its directors.", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp)
        }
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Welcome back", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = LW.Ink)
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(portfolio?.client?.initials ?: "··")
                    Column {
                        Text(portfolio?.client?.company ?: (loadError ?: "Loading…"), fontWeight = FontWeight.Bold, color = LW.Ink)
                        Text("Business ID ${portfolio?.client?.businessId.orEmpty()}", color = LW.Soft, fontSize = 13.sp)
                    }
                }
            }
            PrimaryButton("Log on", "log-on", enabled = portfolio != null, onClick = onLogOn)
            Text("Demo app · synthetic data · not affiliated with Lloyds Banking Group", color = LW.Soft, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun HomeScreen(portfolio: Portfolio, funds: List<Fund>, onReview: () -> Unit) {
    val ready = portfolio.readyToInvest
    val fund = funds.firstOrNull { it.isin == ready.isin }
    val account = portfolio.accounts.firstOrNull { it.id == ready.accountId }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth().background(LW.BrandDeep).padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 64.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Wordmark()
                Spacer(Modifier.weight(1f))
                Avatar(portfolio.client.initials, size = 34, background = Color.White.copy(alpha = 0.18f))
            }
            Spacer(Modifier.height(20.dp))
            Text("Good morning, ${portfolio.client.firstName}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Text(portfolio.client.company, color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
        }
        Column(Modifier.offset(y = (-48).dp).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(LW.Brand, LW.Accent))).padding(16.dp),
            ) {
                Text("Total wealth", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                Text(Money.gbp(portfolio.totalWealthPence), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 30.sp, modifier = Modifier.testTag("total-wealth"))
                Text("▲ ${Money.gbp(portfolio.monthChangePence)} (1.45%) this month", color = Color.White, fontSize = 13.sp)
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(LW.Card)) {
                Box(Modifier.width(4.dp).height(196.dp).background(LW.Accent))
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Ready to invest", color = LW.Brand, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                            modifier = Modifier.background(LW.BadgeBg, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
                        Spacer(Modifier.weight(1f))
                        Text(account?.id.orEmpty(), color = LW.Soft, fontSize = 13.sp)
                    }
                    Text("${Money.gbp(ready.amountPence)} cash ready to invest", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = LW.Ink)
                    Text("${account?.name.orEmpty()} · ${fund?.name.orEmpty()}", color = LW.Soft, fontSize = 13.sp)
                    PrimaryButton("Review order", "review-order", onClick = onReview)
                }
            }
            SectionTitle("Your accounts")
            Card(list = true) {
                portfolio.accounts.forEachIndexed { index, item ->
                    ListRow(item.name, "${item.id} · ${item.kind}", Money.gbp(item.valuePence), divider = index < portfolio.accounts.lastIndex)
                }
            }
        }
    }
}

@Composable
private fun PlainPage(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 26.sp, color = LW.Ink)
            Text(subtitle, color = LW.Soft, fontSize = 13.sp)
        }
        content()
    }
}

@Composable
private fun InvestScreen(portfolio: Portfolio, funds: List<Fund>) {
    PlainPage("Invest", "Business Investment Account · BIA-20417") {
        SectionTitle("Holdings")
        Card(list = true) {
            portfolio.holdings.forEachIndexed { index, item ->
                ListRow(item.name, item.isin, Money.gbp(item.valuePence), trailingSub = "+%.1f%%".format(item.changePct), divider = index < portfolio.holdings.lastIndex)
            }
        }
        SectionTitle("Explore funds")
        Card(list = true) {
            funds.forEachIndexed { index, item ->
                ListRow(item.name, "${item.shareClass} · Risk ${item.riskIndicator} of 7 · OCF ${"%.2f".format(item.ocfPct)}%", "${"%.2f".format(item.pricePence)}p", divider = index < funds.lastIndex)
            }
        }
    }
}

@Composable
private fun PaymentsScreen(portfolio: Portfolio, onToast: (String) -> Unit) {
    PlainPage("Payments", "Corporate Cash Reserve · CCR-88102") {
        SecondaryButton("Make a payment", "make-payment") { onToast("Payments are not part of this demo") }
        SectionTitle("Recent")
        Card(list = true) {
            portfolio.payments.forEachIndexed { index, item ->
                ListRow(item.payee, item.date, Money.gbp(item.amountPence), trailingColor = if (item.amountPence > 0) LW.Brand else LW.Ink, divider = index < portfolio.payments.lastIndex)
            }
        }
    }
}

@Composable
private fun MoreScreen(portfolio: Portfolio, config: ReportConfig, onLogOff: () -> Unit) {
    PlainPage("More", "") {
        Card {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(portfolio.client.initials)
                Column {
                    Text("${portfolio.client.firstName} ${portfolio.client.lastName}", fontWeight = FontWeight.Bold, color = LW.Ink)
                    Text(portfolio.client.company, color = LW.Soft, fontSize = 13.sp)
                }
            }
        }
        Card(list = true) {
            ListRow("Relationship manager", portfolio.client.relationshipManager, null)
            ListRow("Failure reports", if (config.enabled) "Sent to the alert bridge" else "Local mode (not sent)", null)
            ListRow("App version", "${config.appVersion} (Android)", null, divider = false)
        }
        SecondaryButton("Log off", "log-off", onClick = onLogOff)
    }
}

@Composable
private fun ReviewOrderScreen(
    portfolio: Portfolio,
    funds: List<Fund>,
    state: OrderUiState,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ready = portfolio.readyToInvest
    val fund = funds.first { it.isin == ready.isin }
    val account = portfolio.accounts.first { it.id == ready.accountId }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 12.dp, vertical = 14.dp)) {
            Text("‹ Home", color = LW.Brand, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = onBack).testTag("back"))
            Text("Review order", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = LW.Ink, modifier = Modifier.align(Alignment.Center))
        }
        HorizontalDivider(color = LW.Line)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card {
                Text("You're buying", color = LW.Soft, fontSize = 13.sp)
                Text(fund.name, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = LW.Ink)
                Text("${fund.shareClass} · ${fund.isin}", color = LW.Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    listOf("Risk ${fund.riskIndicator} of 7", "OCF ${"%.2f".format(fund.ocfPct)}%").forEach {
                        Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = LW.Ink,
                            modifier = Modifier.background(LW.Page, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
            }
            Card(list = true) {
                KeyValue("From", "${account.name} (${account.id})")
                KeyValue("Amount", Money.gbp(ready.amountPence), tag = "order-amount")
                KeyValue("Indicative price", "${"%.2f".format(fund.pricePence)}p")
                KeyValue("Estimated units", Money.units(Money.estimatedUnits(ready.amountPence, fund.pricePence)))
                KeyValue("Dealing charge", "£0.00")
                KeyValue("Settlement", "T+3", divider = false)
            }
            Text("Orders are forward priced at the 12:00 UK valuation point. The value of investments can fall as well as rise.", color = LW.Soft, fontSize = 11.sp)
            state.error?.let { error ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(LW.RedBg).padding(16.dp).testTag("order-error"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("We couldn't place your order", color = LW.Red, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Please try again later or contact your relationship manager.", fontSize = 14.sp, color = LW.Ink)
                    Text(error.reference, color = LW.Red, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.testTag("order-error-ref"))
                    state.incident?.let { Text("Incident $it", color = LW.Soft, fontSize = 13.sp, modifier = Modifier.testTag("incident-ref")) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton("Retry", "retry", Modifier.weight(1f), onConfirm)
                        LinkButton("Dismiss", "dismiss", Modifier.weight(1f), onDismiss)
                    }
                }
            }
            state.invalid?.let { Text(it, color = LW.Red, fontSize = 14.sp, modifier = Modifier.testTag("order-invalid")) }
            PrimaryButton(if (state.busy) "Placing order…" else "Confirm order", "confirm-order", enabled = !state.busy, onClick = onConfirm)
            LinkButton("Cancel", "cancel", onClick = onBack)
        }
    }
}

@Composable
private fun KidSheet(state: KidUiState, onAcknowledge: (Boolean) -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val disclosure = state.challenge.disclosure
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(LW.Card)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp)
                .testTag("kid-sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(width = 40.dp, height = 4.dp).background(LW.Line, RoundedCornerShape(2.dp)))
            Text("Before you invest", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = LW.Ink)
            Text("Please read the Key Information Document for ${disclosure.fundName} before you place this order.", color = LW.Soft, fontSize = 14.sp)
            Row(
                Modifier.fillMaxWidth().background(LW.Page, RoundedCornerShape(12.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("📄", fontSize = 22.sp)
                Column(Modifier.weight(1f)) {
                    Text(disclosure.documentTitle, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = LW.Ink)
                    Text("Version ${disclosure.kidVersion}", color = LW.Soft, fontSize = 13.sp)
                }
            }
            Text("Risk indicator ${disclosure.riskIndicator} of 7 · ${disclosure.costsSummary}", color = LW.Ink, fontSize = 13.sp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .toggleable(value = state.acknowledged, enabled = !state.busy, role = Role.Checkbox, onValueChange = onAcknowledge)
                    .testTag("kid-acknowledge")
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = state.acknowledged, onCheckedChange = null, enabled = !state.busy, colors = CheckboxDefaults.colors(checkedColor = LW.Brand))
                Spacer(Modifier.width(10.dp))
                Text("I have read the Key Information Document", fontSize = 14.sp, color = LW.Ink)
            }
            if (state.invalid) {
                Text("This document has been updated or has expired. Please review it again.", color = LW.Red, fontSize = 14.sp, modifier = Modifier.testTag("kid-error"))
            }
            PrimaryButton(if (state.busy) "Placing order…" else "Confirm and invest", "kid-confirm", enabled = state.acknowledged && !state.busy, onClick = onConfirm)
            LinkButton("Cancel", "kid-cancel", onClick = onCancel, enabled = !state.busy)
        }
    }
}

@Composable
private fun OrderPlacedScreen(order: PlacedOrder, onDone: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 48.dp).testTag("order-placed"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(LW.Accent), contentAlignment = Alignment.Center) {
            Text("✓", color = Color.White, fontSize = 36.sp)
        }
        Text("Order placed", fontWeight = FontWeight.Bold, fontSize = 24.sp, color = LW.Ink)
        Text(order.fundName, color = LW.Soft, fontSize = 13.sp)
        Card(list = true) {
            KeyValue("Order", order.orderId, tag = "order-id")
            KeyValue("Amount", Money.gbp(order.amountPence))
            KeyValue("Estimated units", Money.units(order.estimatedUnits))
            KeyValue("Settlement", order.settlement, divider = false)
        }
        PrimaryButton("Done", "done", onClick = onDone)
    }
}

@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White)) {
        HorizontalDivider(color = LW.Line)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp)) {
            Tab.entries.forEach { item ->
                val color = if (item == selected) LW.Brand else LW.Soft
                Column(
                    Modifier.weight(1f).clickable { onSelect(item) }.testTag("tab-${item.name.lowercase()}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(item.icon, contentDescription = null, tint = color)
                    Text(item.label, color = color, fontSize = 11.sp, fontWeight = if (item == selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}
