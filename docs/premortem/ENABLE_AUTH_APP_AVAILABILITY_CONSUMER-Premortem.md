<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Premortem - `ENABLE_AUTH_APP_AVAILABILITY_CONSUMER`

**Owner:** Android Auth Client  |  **Approver:** TBD

**Work item:** [AB#3851517](https://identitydivision.visualstudio.com/Engineering/_workitems/edit/3851517)

`EnableAuthAppAvailabilityConsumer` is a Common-owned, default-off kill switch. It is
independent of the Broker `EnableAuthAppLocalAvailabilityBrokered` and Company Portal
`EnableAuthAppLocalAvailabilityCompanyPortalLocal` flow gates. Migrate any provisional
`EnableAuthAppLocalAvailability` ECS overrides to the exact Common key; there is no fallback
that enables the feature.

| Gate | Required state before provider query |
|---|---|
| Common `EnableAuthAppAvailabilityConsumer` | On and readable |
| Selected flow gate | On; the other flow gate is never ORed with it |
| Host, authorization agent and destination | Verified broker/Company Portal host, embedded WebView 88 or later, supported platform and public-cloud HTTPS eSTS `/authorize` |
| Provider | Authenticator package and signing identity verified |

If either gate is off or unreadable, preserve the normal sign-in path without assessment,
IPC or header attachment. If preparation succeeds but the Common master switch is disabled
before the initial WebView load, use only reusable headers and discard the pending result
without recording a new outcome, so a recreated activity cannot send it after re-enablement.
The header must be destination-bound, contain no account data beyond the encoded
UPN list, and be handed to WebView only on the matching first request. It is never part of
the reusable headers, so Common-initiated loads (challenges, nonce redirects, MSA header
forwarding, compliance recheck), retries and recreation never carry it. After the handoff,
WebView applies its existing `loadUrl` header handling, unchanged from dev: it keeps the
header on same-origin redirects and on Back or native reload of that entry, and drops it on
cross-origin redirects such as federation. eSTS must treat a repeated identical value within
one sign-in as harmless.

## Failure scenarios and rollback

| Risk | Detection | Mitigation / rollback |
|---|---|---|
| Wrong host, endpoint or provider is trusted | `rejected`/`invalid_response` outcomes and identity/schema regression tests | Keep both flows off; fix the allowlist or provider contract. Never relax signer verification to restore traffic. |
| Provider is disabled, slow, incomplete or malformed | Distinct `provider_disabled`, `provider_timeout`, `incomplete` and `invalid_response` outcomes | Omit the header and continue ordinary sign-in. Disable `EnableAuthAppAvailabilityConsumer` in ECS to stop all Common assessment without an app release. |
| Header is forwarded beyond eSTS or causes sign-in regression | Device tests covering same-origin and cross-origin redirects, federation, Back, challenges, retries, recreation and changed destinations; compare sign-in outcomes | Common hands the header off once and strips it from reusable headers. Redirect and history handling stay identical to dev; WebView 88 and later, which eligibility requires, drops `loadUrl` headers on cross-origin redirects. Disable the Common master switch immediately if a regression is attributed to the feature. |
| Header size or encoding is invalid | Boundary tests at 511/512/513 bytes and Unicode/plus-sign tests | Omit the whole header above 512 bytes; never truncate or emit `empty` for invalid/incomplete data. |
| Telemetry is absent, sampled or unjoinable | Check schema presence, Flow A span attributes, eSTS join coverage and sample volume | Do not ramp on empty tiles. Confirm ingestion and comparable join coverage by cohort before exposure. |

## Rollout and rollback

1. Keep the Common master switch defaulted to `false` in every build.
2. Obtain provider contract, privacy and eSTS approval; validate the v1 response schema and
   telemetry columns in an isolated fixture before any production exposure.
3. Ship the compatible Authenticator provider and Common consumer. Confirm that the Common
   master remains off and that an off build performs no provider query or header handoff.
4. Validate Flow A cohort assignment, outcomes, latency, eSTS join coverage and all four
   dashboard queries with controlled fixtures. Device evidence is required for redirect,
   Back and fallback behavior.
5. Ramp only by enabling the Common master and then the selected flow gate. Flow B has no
   telemetry dependency; its telemetry and comparative reporting remain deferred.
6. On any attributable regression, set `EnableAuthAppAvailabilityConsumer` to `false`.
   This restores the existing request path without an app update. Do not rely on disabling
   only one flow gate as the global rollback.

## Validation status

The local implementation has focused contract tests for request single-use, URL eligibility,
response metadata/schema/state handling, header sanitization, 511/512/513-byte sizing,
master/flow-gate decisions, blocked-provider timeout and worker cleanup, stale telemetry
callbacks, concurrent single-use handoff and reusable-header stripping.
Production ingestion, eSTS join coverage, privacy approval, provider interoperability and
redirect/fallback device evidence are release gates and are not established by local tests.
The dashboard queries below are design queries pending schema/ingestion validation; they
must not be treated as production-validated monitoring.
