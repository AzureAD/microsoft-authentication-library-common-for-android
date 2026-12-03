<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Flight governance document: `OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE`

## Ownership and scope

- Accountable person/team: `pedroro` / Android Auth Client
- Reviewers: Android Auth Client team
- Flight constant and ECS key: `CommonFlight.OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE` (`OmitRefreshTokenFromBrokerAccountsBundle`)
- Type: Kill Switch
- Code default and affected consumers/providers: Default `true` in `CommonFlight`; affects Broker account-list bundle serialization in `MsalBrokerResultAdapter.bundleFromAccounts` (`getAccounts`, `getCurrentAccount`, and `provisionResourceAccount`).
- Work item / change: [AB#3837369](https://identitydivision.visualstudio.com/Engineering/_workitems/edit/3837369) — Omit refresh token records from serialized account-list IPC bundles.

## Purpose and expected behavior

`MsalBrokerResultAdapter.bundleFromAccounts` serializes `List<ICacheRecord>` into `broker_accounts` or `broker_accounts_compressed` for account-query IPC responses. Downstream MSAL (`AccountAdapter.adapt`) and OneAuth (`BrokerResultConverter.accountsFromCacheRecords`) consumers read only account metadata and ID token claims from these records and do not consume `mRefreshToken`.

- **Flight ON (`true`, default):** `MsalBrokerResultAdapter.bundleFromAccounts` strips `mRefreshToken` via `removeRefreshTokenFromCacheRecords` before JSON serialization while preserving `mAccount`, `mIdToken`, `mV1IdToken`, and `mAccessToken`.
- **Flight OFF (`false` via ECS kill switch):** Legacy serialization behavior is restored unchanged.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|------------------|-----------------|-----------|------------|
| An unexpected legacy client path inspects `mRefreshToken` from an account-list bundle | Account-query consumer behavior change | Increase in `GetAccounts` or `GetCurrentAccount` client errors during staged rollout | Set `OmitRefreshTokenFromBrokerAccountsBundle` to `false` in ECS to restore legacy serialization without an app release |

## Production monitoring

- **Data source & owner:** Android Auth Client on-call / `pedroro` monitors Kusto cluster `https://idsharedeus2.kusto.windows.net`, database `ad-accounts-android-otel`, table `android_spans` (no standalone dashboard is required for this kill switch).
- **Signal architecture & success/failure categorization:**
  1. **Primary serialization & effective-flight signal (`span_name == "BundleFromAccounts"`):**
     - Emitted directly by `MsalBrokerResultAdapter.bundleFromAccounts` on every call across `getAccounts`, `getCurrentAccount`, `provisionResourceAccount`, and legacy `MicrosoftAuthServiceOperation` routes — independent of whether the calling operation opened a parent span.
     - Records effective runtime flight state (`omit_refresh_token_from_broker_accounts_bundle_flight_enabled`: `true`/`false`), a privacy-safe omission indicator (`refresh_token_omitted_from_broker_accounts_bundle`: `true` when at least one input record carried a non-null `RefreshTokenRecord` that was stripped, `false` otherwise; never logs tokens or account IDs), and logical serialization outcome (`span_status == "OK"` vs. `"ERROR"` + exception if serialization fails).
     - Paired Broker PR (`security/ad-accounts-for-android#398`) mirrors both attributes in `broker4j`'s `AttributeName` (`SystemMetadata`) and configures `BundleFromAccounts` sampling at `0.02` in `DefaultAndroidBrokerTelemetrySamplingConfig` (matching `BrokerOperationRequestDispatcher` and `GetAllSsoTokens`).
  2. **Resource-account provisioning end-to-end (`span_name == "ProvisionResourceAccount"`):**
     - Sampled at `0.5` in `DefaultAndroidBrokerTelemetrySamplingConfig` (~3.9k spans/7d in `android_spans`).
     - **Success:** `span_status == "OK"`. **Failure:** `span_status == "ERROR"` (covers provisioning through `bundleFromAccounts`).
  3. **Client IPC & bundle extraction (`span_name == "MSAL_PerformIpcStrategy"` where `broker_operation_name == ":getAccounts"`):**
     - Emitted by `BrokerOperationExecutor.performStrategy` (~330k spans/24h across Broker 16.7/16.8 in `android_spans`, baseline error rate ~0.1%–0.4%).
     - **Success:** `span_status == "OK"` (IPC round-trip and `getAccountsFromResultBundle` deserialization succeeded).
     - **Failure:** `span_status == "ERROR"` (covers exceptions encoded into error bundles by `BaseMsalBrokerOperation.execute` via `bundleFromBaseException` as well as `invalid_broker_bundle` deserialization failures).
  4. **Dispatch volume denominator only (`span_name == "BrokerOperationRequestDispatcher"`):**
     - Filtered by `broker_operation in ("GetAccountsMsalBrokerOperation", "GetCurrentAccountMsalBrokerOperation", "ProvisionResourceAccountOperation")` (note: the column is `broker_operation`, not `operation_name`).
     - **Important caveat:** `BaseMsalBrokerOperation.execute` catches operation exceptions and returns an error `Bundle` (`success(false)`), so `BrokerOperationRequestDispatcher` reports `span_status == "OK"` even when the underlying account operation failed. Use it only as a traffic-volume / adoption denominator, never as a logical success/failure gate.
- **Validated reference KQL queries** (all column names verified against `ad-accounts-android-otel` / `android_spans`):

```kql
// 1. Freshness & effective flight attribution + serialization errors (BundleFromAccounts)
android_spans
| where EventInfo_Time between (ago(48h) .. now())
| where span_name == "BundleFromAccounts"
| summarize
    latest_event = max(EventInfo_Time),
    total = count(),
    ok = countif(span_status == "OK"),
    errors = countif(span_status == "ERROR"),
    rt_omitted = countif(refresh_token_omitted_from_broker_accounts_bundle == true)
  by broker_version, omit_refresh_token_from_broker_accounts_bundle_flight_enabled
| extend error_rate_pct = round(100.0 * errors / total, 4)
| order by total desc
```

```kql
// 2. Client IPC + bundle extraction outcomes (:getAccounts)
android_spans
| where EventInfo_Time between (ago(48h) .. now())
| where span_name == "MSAL_PerformIpcStrategy"
| where broker_operation_name == ":getAccounts"
| summarize
    latest_event = max(EventInfo_Time),
    total = count(),
    ok = countif(span_status == "OK"),
    errors = countif(span_status == "ERROR")
  by broker_version, active_broker_package_name
| extend error_rate_pct = round(100.0 * errors / total, 4)
| order by total desc
```

```kql
// 3. ProvisionResourceAccount end-to-end outcomes (7d window for lower volume)
android_spans
| where EventInfo_Time between (ago(7d) .. now())
| where span_name == "ProvisionResourceAccount"
| summarize
    latest_event = max(EventInfo_Time),
    total = count(),
    ok = countif(span_status == "OK"),
    errors = countif(span_status == "ERROR")
  by broker_version
| extend error_rate_pct = round(100.0 * errors / total, 4)
| order by total desc
```

```kql
// 4. Broker dispatch traffic denominator by broker_operation (volume only; not logical outcome)
android_spans
| where EventInfo_Time between (ago(48h) .. now())
| where span_name == "BrokerOperationRequestDispatcher"
| where broker_operation in ("GetAccountsMsalBrokerOperation", "GetCurrentAccountMsalBrokerOperation", "ProvisionResourceAccountOperation")
| summarize latest_event = max(EventInfo_Time), total = count() by broker_operation, broker_version
| order by total desc
```

- **Monitoring limitations (explicitly bounded):**
  - **Client post-deserialization adaptation:** `MSAL_PerformIpcStrategy` covers IPC transport and `getAccountsFromResultBundle` deserialization for OTel-instrumented Broker-hosted callers (`:getAccounts`), but does **not** cover post-deserialization client adaptation (`AccountAdapter.adapt` in MSAL or `BrokerResultConverter.accountsFromCacheRecords` in OneAuth) and currently has zero rows for `:getCurrentAccount` or `:provisionResourceAccount`. Post-deserialization compatibility is compensated by paired unit tests and the fact that standard non-FoCI `getAccounts`, `getCurrentAccount`, and `provisionResourceAccount` records already serialize with `mRefreshToken == null` across all deployed MSAL/OneAuth versions.
  - **Legacy/unpopulated signals excluded:** Legacy `span_name == "GetAccounts"` rows in `android_spans` originate only from Broker 8.x/9.x, and `android_metrics` has zero rows for `failed_get_account_operation_count` / `failed_get_current_account_operation_count` in production; neither is used as a rollout gate.
  - **Silent correctness beyond RT omission:** `refresh_token_omitted_from_broker_accounts_bundle` confirms the stripping path ran without emitting secrets or account IDs, while exact field preservation (`mAccount`, `mIdToken`, `mV1IdToken`, `mAccessToken`) is enforced by paired automated tests in `MsalBrokerResultAdapterTests`.

## Rollout and rollback

- **Targeting, observation window, and review cadence:**
  - Ships enabled by default (`true`) in Common and rolls out with the monthly Broker / Authenticator staged release rings (`5%` -> `10%` -> `25%` -> `50%` -> `100%`).
  - **Observation window:** Minimum `48 hours` per release ring for `BundleFromAccounts` and `MSAL_PerformIpcStrategy` (`:getAccounts`); `7 days` for lower-volume `ProvisionResourceAccount`.
  - **Review cadence:** Checked daily by the release owner / Android Auth on-call during active ring expansion, and weekly during post-100% bake.
- **Freshness / no-data gate (must pass before interpreting `0` errors as healthy):**
  - `latest_event >= ago(2h)` on queries 1–4, and minimum sample sizes reached for the target `broker_version`:
    - `BundleFromAccounts`: `>= 10,000` spans (at `0.02` sampling), with `omit_refresh_token_from_broker_accounts_bundle_flight_enabled == true` observed.
    - `MSAL_PerformIpcStrategy` (`:getAccounts`): `>= 5,000` spans.
    - `ProvisionResourceAccount`: `>= 100` spans over `7d` (below `100`, flag `LOW_SAMPLE` and inspect error codes individually rather than auto-gating on rate).
- **Regression / rollback thresholds (compare target `broker_version` against immediately preceding Broker release baseline):**
  - `BundleFromAccounts` serialization error rate `> 0.10%` (or any unexplained non-zero serialization exception cluster).
  - `MSAL_PerformIpcStrategy` (`:getAccounts`) error rate `> max(baseline + 0.50 pp, 1.5 * baseline)` with new `invalid_broker_bundle` or deserialization errors attributable to the target `broker_version`.
  - `ProvisionResourceAccount` error rate `> max(baseline + 2.00 pp, 1.25 * baseline)` (with `>= 100` spans) attributable to bundle serialization or consumption.
  - Any confirmed customer IcM showing account-query regression attributable to the flight.
- **Preconditions and approval:** Common PR (`#3372`) and paired Broker telemetry PR (`security/ad-accounts-for-android#398`) merged; Common submodule bumped in Broker release candidate; unit tests covering flight ON/OFF, RT omission, and injected serialization failure passing.
- **Rollback procedure & verification:**
  - **Operator:** `pedroro` or current Android Auth Client on-call.
  - **Action:** Explicitly set `OmitRefreshTokenFromBrokerAccountsBundle = false` in ECS (`AuthClientAndroid` / `com.microsoft.identity.broker`).
  - **Propagation bound:** Takes effect upon device ECS refresh (typically within `24 hours`).
  - **Verification:** Re-run Query 1 (`BundleFromAccounts`) and confirm: (a) `omit_refresh_token_from_broker_accounts_bundle_flight_enabled == false` becomes the dominant cohort for the target `broker_version`, (b) `refresh_token_omitted_from_broker_accounts_bundle` drops to `false` on that cohort, and (c) the regressing error rate returns to baseline.
- **Dependencies on older deployed app/library versions:** Deserialization via `MsalBrokerResultAdapter.getAccountsFromResultBundle` already treats `mRefreshToken` as nullable (standard non-FoCI `getAccounts`, `getCurrentAccount`, and `provisionResourceAccount` records already omit `mRefreshToken`), so older MSAL and OneAuth clients remain wire-compatible.

## Completion and retirement

- Criteria for declaring the change complete: Stable across at least one full Broker release cycle at `100%` adoption with no attributable regressions.
- Code-default alignment and first shipped version: Ships defaulted to `true`; remove the kill switch in a follow-up cleanup PR once bake completes.
- Configuration/test-pin disposition, preserving older versions and test coverage: Retain paired unit tests until the flag is retired in source.
- Next review or source-flight retirement action and owner: `pedroro` / Android Auth Client after `100%` production bake.

## Evidence and decisions

- Unit tests in `MsalBrokerResultAdapterTests` validate both `false` (legacy behavior preserved) and `true` (`mRefreshToken` omitted across compressed and uncompressed account bundles while preserving account and ID token data).
