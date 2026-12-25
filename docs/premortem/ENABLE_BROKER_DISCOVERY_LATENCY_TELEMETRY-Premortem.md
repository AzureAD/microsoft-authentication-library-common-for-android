<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Flight governance document: `ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY`

> **Pre-mortem artifact:** Pending implementation completion and PBI dispatch (`PBI-3` will complete the full post-implementation pre-mortem analysis, validated KQL query drafts, and named human review after both `common` and `broker` implementation PRs merge, prior to production activation).

## Ownership and scope

- Accountable person/team: `shjameel` / Android Auth Client SDK & Broker Team
- Reviewers: Android Auth Client SDK & Broker Team (named human review completed in `PBI-3` prior to production rollout)
- Flight constant and ECS key: `CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY` (`EnableBrokerDiscoveryLatencyTelemetry`)
- Type: Release
- Code default and affected consumers/providers: Code default `false`; configuration-failure / uninitialized-manager / provider-exception fallback `false`; initial production ECS default `false`. Consumed by `common` (`BrokerDiscoveryClient`) and `broker` (`BrokerDiscoveryManager`, `BrokerSelectionIpcHelper`). Standalone MSAL/OneAuth processes without an initialized `CommonFlightsManager` resolve to compile-time `false`.
- Work item / change: [AB#3847649](https://identitydivision.visualstudio.com/Engineering/_workitems/edit/3847649) — Add default-off, PII-free OpenTelemetry latency telemetry for active broker discovery.

## Purpose and expected behavior

Active broker discovery determines which installed broker app (Microsoft Authenticator, Company Portal, or Link to Windows) services authentication and device registration requests on Android. This release flight gates OpenTelemetry latency span and attribute emission across `common` (`BrokerDiscoveryClient`) and `broker` (`BrokerDiscoveryManager`, `BrokerSelectionIpcHelper`) using three non-PII `SystemMetadata` attributes: `broker_discovery_protocol_version` (closed 7-token allowlist), `broker_discovery_candidate_count` (`Long >= 0`), and `broker_discovery_total_duration_ms` (`Long >= 0`, monotonic).

- **Flight OFF (`false`, default):** Strict off-path isolation. `BrokerDiscoveryClient` invokes the baseline path directly with zero new OpenTelemetry span creation, zero new `System.nanoTime()` calls, zero new allocations, and zero reads of `BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY`. Active broker selection, protocol fallback order, 60-minute AccountManager TTL, and all MSAL/OneAuth IPC and callback contracts remain unchanged.
- **Flight ON (`true` via ECS):** `BrokerDiscoveryClient` emits `SpanName.BrokerDiscoveryClientDiscovery` with sanitized `broker_discovery_protocol_version`, installed-and-valid `broker_discovery_candidate_count`, and monotonic `broker_discovery_total_duration_ms` (measured from before mutex acquisition) across in-memory cache hit, persistent cache hit, cached AccountManager, IPC discovery, AccountManager fallback, `forceBrokerRediscovery`, and unexpected exception paths. No PII, account identifiers, certificate thumbprints, raw exception messages, or tokens are emitted, and `span.recordException` is never called on `BrokerDiscoveryClientDiscovery`.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|------------------|-----------------|-----------|------------|
| Telemetry or flight provider exception during discovery | Could abort active broker discovery if unguarded | Unit tests (provider-throws fallback) and discovery error rate monitoring | Flight reads and OTel span/attribute calls are wrapped in non-throwing `runCatching` guards; provider failures default to `false` |
| Untrusted or malformed IPC `BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY` value | Potential PII or high-cardinality attribute pollution | Strict allowlist unit tests and attribute completeness KQL query | Closed 7-token allowlist sanitizer (`BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion`) maps all unknown/malformed values to `"unknown"` |
| Elevated telemetry volume from frequent cache hits | Increased Aria ingestion COGS | Span volume monitoring across `BrokerDiscoveryClientDiscovery` and `BrokerDiscoveryManagerGetActiveBroker` | Default-off flight, `0.02` sampling rate in `DefaultAndroidBrokerTelemetrySamplingConfig` (runtime-tunable via ECS), and immediate ECS kill-back to `false` |

## Production monitoring

- Dashboard/query and responsible monitor: `shjameel` / Android Broker Team DRI. Full validated KQL queries and dashboard links will be finalized in the post-implementation pre-mortem (`PBI-3`) after implementation completes.
- Baseline, expected signal, and cohort/version filters: Compare builds with `EnableBrokerDiscoveryLatencyTelemetry == true` against control cohorts over rolling 24h and 7d windows across `BrokerDiscoveryClientDiscovery`, `BrokerDiscoveryManagerPerformDiscoveryProcess`, and `BrokerDiscoveryManagerGetActiveBroker`, aggregating `broker_discovery_total_duration_ms` (not wall-clock `elapsed_time`).
- Success and rollback thresholds: Pending post-implementation pre-mortem (`PBI-3`) and Dogfood/Canary enabled-E2E query validation; any statistically significant regression in discovery error rate, AccountManager fallback rate, latency, or attribute drop rate triggers rollback.
- Monitoring limitations: Standalone MSAL/OneAuth processes without an initialized `CommonFlightsManager` / `OpenTelemetryHolder` remain at compile-time `false` and emit no spans. Existing Lab-API UI E2E suites validate selection/sign-in outcomes rather than Aria ingestion; enabled-E2E Kusto validation in Canary/Dogfood serves as the telemetry verification gate.

## Rollout and rollback

- Targeting/stages and observation periods: Ship dark (`false`) in `common` and `broker` -> enable for internal Dogfood / Canary rings for enabled-E2E Kusto validation -> complete `PBI-3` post-implementation pre-mortem and named human review -> staged production ramp.
- Preconditions and approval: Both `common` (`PBI-1`) and `broker` (`PBI-2`) PRs merged with passing Tier 1 unit/contract tests, Dogfood/Canary Kusto validation passed, and `PBI-3` post-implementation pre-mortem approved by named human reviewer.
- Exact rollback action, expected delay, and responsible operator: `shjameel` or Android Broker on-call flips ECS `EnableBrokerDiscoveryLatencyTelemetry = false`. Takes effect immediately on all new discovery calls once ECS refreshes (zero grace buffer; no persisted state requires cleanup).
- Dependencies on older deployed app/library versions: `BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY` is additive, optional, and flight-gated. Older brokers omitting the key map cleanly to `"unknown"` without fallback; older MSAL/OneAuth clients ignore the optional key.

## Completion and retirement

- Criteria for declaring the change complete: Stable telemetry ingestion and healthy discovery metrics across full production ramp with no regressions.
- Code-default alignment and first shipped version: Ships defaulted to `false`; code default alignment and retirement tracked after production bake.
- Configuration/test-pin disposition, preserving older versions and test coverage: Retain flight-off and flight-on unit tests until the release flag is retired.
- Next review or source-flight retirement action and owner: `shjameel` / Android Broker Team after `PBI-3` review and `100%` production bake.

## Evidence and decisions

- Pre-mortem artifact: Pending implementation completion and PBI dispatch (`PBI-3`).
- Stage 0 requirements approval revision: `1aa9b11f-0c6d-4f09-8fc8-a977d89a5824`.
- Implementation PR validation (`common` / `PBI-1`): Tier 1 JVM/Robolectric unit tests, lint, SpotBugs, and blocking `flight-governance` check.
