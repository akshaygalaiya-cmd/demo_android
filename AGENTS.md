# demo_android · Lloyds Wealth (Kotlin/Compose)

Android client of the synthetic Lloyds Wealth estate used by the event-driven Devin `/lloyds` demo. Not affiliated
with Lloyds Banking Group.

- `LloydsWealthApp/` — the app (`com.lloyds.wealth.demo`). `core/OrderService.kt` talks to the shared orders API,
  `report/FailureReporter.kt` reports platform failures, `ui/` renders the screens.
- Shared backend + web client + incident skill: `akshaygalaiya-cmd/demo_web_app` (`npm ci && npm start`, port 4010).
- iOS twin: `akshaygalaiya-cmd/demo_ios`. Screens, copy, data and test tags follow `demo_web_app/docs/UI-SPEC.md`;
  change all clients together. Compose `testTag`s are exposed as resource-ids for UI Automator.

```bash
make test                      # ./gradlew :LloydsWealthApp:testDebugUnitTest (JDK 17)
make build
make emulator                  # separate terminal, AVD "devin"
make run                       # API at http://10.0.2.2:4010 (-PlloydsApiBaseUrl=… to change)
scripts/qa-android.sh          # Log on → Review order → Confirm order, screenshots in artifacts/android/
EXPECT=success scripts/qa-android.sh   # P1: KID sheet → acknowledge → Order placed
EXPECT=cancel scripts/qa-android.sh    # P2: Cancel at the KID step places nothing
EXPECT=expired scripts/qa-android.sh   # P4: backend with DISCLOSURE_TTL_SECONDS=1 → inline kid-error
```

AGP 8.5 needs JDK 17: export `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64` if another JDK is inherited.

## Client identity contract

`FailureReporter` reports with exactly: service `customer-lloyds-wealth`, source `lloyds-wealth/android`, release
`lloyds-wealth-android@<versionName>`, endpoint `POST /api/lloyds/wealth/error` on the alert base URL. Remediation
work must not change these values or the payload keys.

## Reproduction safety

Reports are off unless an alert base URL is configured (`-PlloydsAlertBaseUrl=…` or `--es alertBaseUrl …`).
`-PlloydsDisableFailureReports=true` or `--ez disableFailureReports true` force them off; `make run` and
`qa-android.sh` always pass the latter. Validation errors (400/422) stay inline and are never reported.

`403 KID_ACKNOWLEDGEMENT_REQUIRED` / `DISCLOSURE_TOKEN_INVALID` from the orders API release 26.12 (CTL-WM-207) is
not a platform failure: `OrderService.placeOrder` raises `OrderError.Kind.KID_REQUIRED` with a `KidDisclosure` bound
to that exact order, the UI shows the "Before you invest" sheet and resubmits the identical order with
`kidAcknowledgement` (LWM-ORD-4031 remediation; contract: `demo_web_app/.agents/skills/lloyds-wealth-incident-fix/SKILL.md`).
