plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Shared orders API (akshaygalaiya-cmd/demo_web_app `npm start`). 10.0.2.2 is the host from the emulator.
val apiBaseUrl = findProperty("lloydsApiBaseUrl") as? String ?: "http://10.0.2.2:4010"
// Failure reports stay off unless an alert base URL is configured (property or `--es alertBaseUrl`).
val alertBaseUrl = findProperty("lloydsAlertBaseUrl") as? String ?: ""
val disableReports = (findProperty("lloydsDisableFailureReports") as? String) == "true"

android {
    namespace = "com.lloyds.wealth.demo"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.lloyds.wealth.demo"
        minSdk = 26
        targetSdk = 34
        versionCode = 2612
        versionName = "26.12.1"

        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
        buildConfigField("String", "ALERT_BASE_URL", "\"$alertBaseUrl\"")
        buildConfigField("boolean", "DISABLE_FAILURE_REPORTS", "$disableReports")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
