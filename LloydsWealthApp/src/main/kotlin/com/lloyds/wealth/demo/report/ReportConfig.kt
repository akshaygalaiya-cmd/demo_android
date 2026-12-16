package com.lloyds.wealth.demo.report

/**
 * Failure reports are off unless an alert base URL is configured (`-PlloydsAlertBaseUrl=…` or
 * `--es alertBaseUrl …`). `-PlloydsDisableFailureReports=true` / `--ez disableFailureReports true` force them off.
 */
data class ReportConfig(
    val baseUrl: String,
    val disabled: Boolean,
    val appVersion: String,
    val device: String,
    val osVersion: String,
    val devinEmail: String = DEFAULT_DEVIN_EMAIL,
    val devinOrgId: String = DEFAULT_DEVIN_ORG_ID,
    val devinUserId: String = "",
) {
    val enabled: Boolean get() = !disabled && baseUrl.isNotEmpty()

    companion object {
        const val DEFAULT_DEVIN_EMAIL = "akshay.galaiya@cognition.ai"
        const val DEFAULT_DEVIN_ORG_ID = "org_69IXJFLrljx8zSAw"

        fun from(baseUrl: String?, disabled: Boolean, appVersion: String, device: String, osVersion: String): ReportConfig {
            val cleaned = baseUrl?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }?.trimEnd('/').orEmpty()
            return ReportConfig(cleaned, disabled, appVersion, device, osVersion)
        }
    }
}
