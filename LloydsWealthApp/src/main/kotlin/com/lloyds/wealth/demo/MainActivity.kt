package com.lloyds.wealth.demo

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.lloyds.wealth.demo.core.OrderService
import com.lloyds.wealth.demo.report.FailureReporter
import com.lloyds.wealth.demo.report.ReportConfig
import com.lloyds.wealth.demo.ui.LloydsWealthApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val apiBaseUrl = intent.getStringExtra("apiBaseUrl") ?: BuildConfig.API_BASE_URL
        val config = ReportConfig.from(
            baseUrl = intent.getStringExtra("alertBaseUrl") ?: BuildConfig.ALERT_BASE_URL,
            disabled = BuildConfig.DISABLE_FAILURE_REPORTS || intent.getBooleanExtra("disableFailureReports", false),
            appVersion = BuildConfig.VERSION_NAME,
            device = Build.MODEL,
            osVersion = "Android ${Build.VERSION.RELEASE}",
        )
        setContent { LloydsWealthApp(OrderService(apiBaseUrl.trimEnd('/')), FailureReporter(config), config) }
    }
}
