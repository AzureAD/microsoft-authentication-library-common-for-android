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

- Dashboard/query and responsible monitor: Android Auth Client on-call / release owner monitoring Broker `GetAccounts` and `GetCurrentAccount` operation success and error rates in Kusto (`android_spans`).
- Baseline, expected signal, and cohort/version filters: Filter to Broker versions containing the updated Common pin; compare `GetAccounts` / `GetCurrentAccount` success rate and client error counts against baseline.
- Success and rollback thresholds: No attributable drop in `GetAccounts`, `GetCurrentAccount`, or `AcquireTokenSilent` success rates across stages.
- Monitoring limitations: Account-bundle serialization happens in-process without a separate per-record span; operation-level health and client error telemetry serve as rollout signals.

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
