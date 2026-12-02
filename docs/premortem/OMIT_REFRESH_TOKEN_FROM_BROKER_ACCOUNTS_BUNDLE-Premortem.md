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

- Dashboard/query and responsible monitor: No dedicated standalone dashboard is required for this kill switch; Android Auth Client on-call / `pedroro` monitors Broker account-query health using Kusto (`https://idsharedeus2.kusto.windows.net`, database `ad-accounts-android-otel`, tables `android_spans` and `android_metrics`).
- Success vs. failure categorization:
  - **Broker dispatch (`android_spans` where `span_name == "BrokerOperationRequestDispatcher"` and `operation_name in ("GetAccountsMsalBrokerOperation", "GetCurrentAccountMsalBrokerOperation")`):**
    - **Success:** `span_status == "OK"` (broker returned a serialized account bundle without throwing).
    - **Failure:** `span_status == "ERROR"` (exception during protocol validation, cache lookup, or bundle serialization). Corroborated by `android_metrics` counters `failed_get_account_operation_count`, `failed_get_current_account_operation_count`, and `failed_broker_operation_requests_count`.
  - **Client-side (`android_spans` where `span_name == "GetAccounts"`):**
    - **Success:** `span_status == "OK"` (client deserialized the bundle via `getAccountsFromResultBundle` and adapted accounts).
    - **Failure:** `span_status == "ERROR"` (for example, `invalid_broker_bundle` deserialization error or unexpected exception).
- Flight-state telemetry: `MsalBrokerResultAdapter.bundleFromAccounts` records `AttributeName.omit_refresh_token_from_broker_accounts_bundle_flight_enabled` (`true`/`false`) on the current OpenTelemetry span. Mirror this attribute name in Broker's `AttributeName` enum during the Broker submodule bump so Broker's OpenTelemetry exporter retains it on active Broker spans.
- Reference KQL query (Broker dispatch success/error rate by Broker version):

```kql
android_spans
| where EventInfo_Time >= ago(7d)
| where span_name == "BrokerOperationRequestDispatcher"
| where operation_name in ("GetAccountsMsalBrokerOperation", "GetCurrentAccountMsalBrokerOperation")
| summarize
    total = count(),
    ok = countif(span_status == "OK"),
    errors = countif(span_status == "ERROR")
  by bin(EventInfo_Time, 1h), operation_name, broker_version
| extend error_rate_pct = round(100.0 * errors / total, 4)
```

- Baseline, expected signal, and cohort/version filters: Filter by `broker_version` for releases containing the updated Common pin and compare `error_rate_pct` and `failed_get_account_operation_count` against the preceding Broker release baseline.
- Success and rollback thresholds: No attributable increase in `GetAccounts` or `GetCurrentAccount` error rate (`span_status == "ERROR"`) or `invalid_broker_bundle` client failures relative to the prior Broker release baseline.
- Monitoring limitations: `BrokerOperationRequestDispatcher` does not call `SpanExtension.makeCurrentSpan()` (to avoid propagating its lower sampling rate to child spans), and `GetAccountsMsalBrokerOperation` does not currently open its own child span. Consequently, `omit_refresh_token_from_broker_accounts_bundle_flight_enabled` is emitted only when a caller has an active current span (such as `ProvisionResourceAccountOperation` or any future `GetAccounts` span); cohort attribution for `GetAccounts` primarily relies on `broker_version` plus ECS configuration state.

## Rollout and rollback

- Targeting/stages and observation periods: Enabled by default (`true`) in the Common release; monitor Broker `GetAccounts` and `GetCurrentAccount` metrics as updated Broker releases roll out.
- Preconditions and approval: Common PR merged and consumed by Broker release candidate; unit tests covering both flight states passing.
- Exact rollback action, expected delay, and responsible operator: Explicitly set `OmitRefreshTokenFromBrokerAccountsBundle=false` in ECS; takes effect upon client/broker ECS config refresh.
- Dependencies on older deployed app/library versions: Deserialization via `MsalBrokerResultAdapter.getAccountsFromResultBundle` already treats `mRefreshToken` as nullable (standard non-FoCI `getAccounts` records already omit `mRefreshToken`), so older MSAL and OneAuth clients remain wire-compatible.

## Completion and retirement

- Criteria for declaring the change complete: Stable across at least one full Broker release cycle at `100%` adoption with no attributable regressions.
- Code-default alignment and first shipped version: Ships defaulted to `true`; remove the kill switch in a follow-up cleanup PR once bake completes.
- Configuration/test-pin disposition, preserving older versions and test coverage: Retain paired unit tests until the flag is retired in source.
- Next review or source-flight retirement action and owner: `pedroro` / Android Auth Client after `100%` production bake.

## Evidence and decisions

- Unit tests in `MsalBrokerResultAdapterTests` validate both `false` (legacy behavior preserved) and `true` (`mRefreshToken` omitted across compressed and uncompressed account bundles while preserving account and ID token data).
