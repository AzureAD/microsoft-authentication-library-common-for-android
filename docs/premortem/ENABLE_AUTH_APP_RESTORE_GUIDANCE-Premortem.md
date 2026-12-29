<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Premortem - `ENABLE_AUTH_APP_RESTORE_GUIDANCE`

**Owner:** Android Auth Client  |  **Approver:** TBD

**Work item:** [AB#3841371](https://identitydivision.visualstudio.com/Engineering/_workitems/edit/3841371)

`EnableAuthAppRestoreGuidance` is a Common-owned, default-off, **temporary** switch for the
restore-state lookup that Broker uses before an embedded WebView opens. It is independent of
`EnableAuthAppAvailabilityConsumer` and of Broker's `EnableAuthAppRestoreGuidanceBrokered`.
Broker's process can override it through ECS. Retire it, the lookup and the Broker UI when
AuthUX PBI [3825572](https://identitydivision.visualstudio.com/Engineering/_workitems/edit/3825572)
ships.

## Purpose and expected behavior

| Flight state | Behavior |
|---|---|
| Off (default, unreadable) | `lookup()` returns `FLIGHT_OFF` with no Authenticator IPC. |
| On | One bounded (1 s), fail-open Authenticator query for the request's login hint. Only `NEEDS_RESTORE` can lead Broker to show UI. |

The lookup reuses the Authenticator v1 provider (same URI and protocol version) with an extra
`fields=restore` argument. Every other outcome, including timeout, an older Authenticator that
ignores `fields`, an ambiguous match or a malformed row, leaves sign-in unchanged. The result is
request-scoped UX routing, never an authentication decision, and is not logged or persisted.

## Failure scenarios and rollback

| Risk | Detection | Mitigation / rollback |
|---|---|---|
| Authenticator is absent, unverified or older | `PROVIDER_UNAVAILABLE` / `FIELDS_UNSUPPORTED` outcomes | Fail open to the original WebView. |
| Provider is slow or blocked | `TIMEOUT` outcome and added sign-in latency | Query is capped at 1 s and shares the Work 1 worker permits; disable the flight in ECS. |
| Wrong account is matched | Normalization and ambiguous-match tests | Match only a single row whose UPN equals the normalized hint; otherwise `NO_MATCH`. |
| Restore state or UPN leaks | Code review of logs and telemetry | Neither is logged; outcomes are low-cardinality. |

## Monitoring

Common does not emit telemetry for this lookup (it only logs fail-open reasons locally, never the
UPN or restore state). Broker records the result on the current request span, and that is the
signal to watch. The Broker attribute names below come from Broker's `AuthAppRestoreGuidance`.

- **Data source:** `android_spans` in `ad-accounts-android-otel`, the same table as the
  [consumer flight dashboard](ENABLE_AUTH_APP_AVAILABILITY_CONSUMER-Dashboard.md). Read the new
  columns with `column_ifexists` so missing schema is never mistaken for zero.
- **Signals:** `auth_app_restore_eligibility`, `auth_app_restore_lookup_outcome` (the lower-case
  `AuthAppRestoreLookupOutcome` name), `auth_app_restore_route`, `auth_app_restore_handoff`.
- **Watch during ramp:** the share of eligible requests that end in `timeout`, `error`,
  `provider_unavailable` or `fields_unsupported` (any of these means guidance was silently skipped),
  and interactive sign-in latency and cancellation for the flight cohort against control.
- **Existing dashboards to watch now:** the
  [consumer flight dashboard runbook](ENABLE_AUTH_APP_AVAILABILITY_CONSUMER-Dashboard.md) covers
  sign-in outcomes, cancellation and p95 latency (Query 3) for the flight cohort against control, and
  Authenticator IPC outcome and latency (Queries 1 and 2). This lookup shares the Work 1 worker
  permits, so a hung Authenticator shows up in both. None of these queries read the `auth_app_restore_*`
  attributes.
- **Restore-specific page (required before ramp):** a page for the attributes above will be added to
  the shared
  [New Android Broker Dashboard](https://dataexplorer.azure.com/dashboards/3f6536b7-62e6-407d-8071-31575adb78bb),
  next to the pages for other Broker flights. Broker emits the signals, so its premortem
  (`docs/premortem/auth-app-restore-guidance-brokered-flight-premortem.md` in the Broker repo) owns
  the page link. Do not ramp the flight until the attributes are queryable in production and that
  page is linked from both documents.

## Rollout and rollback

1. Keep the default `false` in every build; ship the Authenticator provider change first.
2. Enable together with Broker's `EnableAuthAppRestoreGuidanceBrokered` only for a small cohort.
3. Roll back by setting `EnableAuthAppRestoreGuidance` to `false`; effect is immediate for new
   requests and needs no app update.

## Completion and retirement

Remove the flight, `AndroidAuthAppRestoreStateLookup`, its Common4j API and the
`fields=restore` client path when AuthUX PBI 3825572 is enabled and the Broker UI is removed.
