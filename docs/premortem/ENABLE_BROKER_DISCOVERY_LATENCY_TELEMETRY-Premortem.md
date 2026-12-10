<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Flight governance document: `ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY`

Pre-mortem artifact: Pending implementation completion and PBI dispatch.

This initial flight-governance document satisfies repository flight governance metadata
requirements for `CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY`. Full post-implementation
pre-mortem analysis, Kusto (KQL) query drafts, and enabled-cohort query validation are deferred to
the dedicated post-implementation pre-mortem PBI after implementation PBIs complete.

## Ownership and scope

- Accountable person/team: `androididentity` / Android Auth Engineering
- Reviewers: Android Auth Engineering; Android Auth Telemetry / Release Engineering
- Flight constant and ECS key: `CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY` (`EnableBrokerDiscoveryLatencyTelemetry`)
- Type: Release
- Code default and affected consumers/providers: Code default `false` (`defaultValue = false`, `configurationFailureValue = false`, `productionDefaultValue = false`). Evaluated via `CommonFlightsManager.getFlightsProvider(0)` (backed by `AndroidBrokerFlightsManager` / `EcsFlightsProvider` / `LocalStorageFlightsProvider` in Broker host processes; backed by `DefaultValueFlightsManager` in uninitialized MSAL/OneAuth app processes). Affects `BrokerDiscoveryClient` (`common`) and `BrokerDiscoveryManager` / `BrokerSelectionIpcHelper` (`broker`).
- Work item / change: AB#3844108 — Add active broker discovery latency OpenTelemetry schema, default-off flight, and client/broker latency instrumentation.

## Purpose and expected behavior

Emits structured, non-PII `SystemMetadata` OpenTelemetry span attributes (`broker_discovery_protocol_version`, `broker_discovery_candidate_count`, `broker_discovery_duration_ms`, and `broker_data_source`) for active broker discovery across in-memory cache, persistent cache, IPC query, AccountManager backoff/fallback, forced rediscovery, and broker-side discovery paths.

- **Flight OFF (`false`, default in code, config failure, and production):** Executes exact baseline active broker discovery, cache, lock, fallback order, `IBrokerDiscoveryClientTelemetryCallback`, and IPC bundle behavior with zero new spans, attributes, `System.nanoTime()` reads, helper allocations, or optional protocol bundle keys.
- **Flight ON (`true`):** Evaluates the flight once at each converging discovery entry point and emits bounded non-PII latency telemetry on `BrokerDiscoveryClientGetActiveBroker` (`common`) and broker discovery spans (`broker`), with strict IPC protocol string sanitization (`"unresolved"` fallback) and exception isolation so telemetry failures never alter discovery outcomes.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|------------------|-----------------|-----------|------------|
| Malformed or high-cardinality protocol string crossing IPC boundary | Potential cardinality inflation or privacy violation | Unit tests (`BrokerDiscoveryClientTests`, `BrokerDiscoveryDiagnosticsContractTest`) and Broker `DefaultAttributeFilter` allowlist | `BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion` restricts values to max 4 ASCII digits or closed sentinels (`cached`, `account_manager`, `unresolved`); Broker allowlist enforces `SystemMetadata` |
| Unexpected runtime exception in telemetry span or flight lookup | Potential disruption of active broker discovery | Unit test failure injection and discovery error monitoring | Telemetry helper isolates `RuntimeException` failures and fails closed to `false` without altering discovery outcomes or fallback order |
| Unexpected span volume or latency regression when enabled | Increased telemetry volume or hot-path overhead | Post-implementation pre-mortem monitoring on enabled test cohort (pending PBI-4) | Default-off flight (`false`), zero extra PackageManager calls, uniform `0.02` sampling in Broker, and immediate ECS rollback to `false` |

## Production monitoring

- Pre-mortem artifact: Pending implementation completion and PBI dispatch.
- Dashboard/query and responsible monitor: Pending post-implementation pre-mortem PBI (Android Auth Telemetry / Release Engineering).
- Baseline, expected signal, and cohort/version filters: Pending enabled-cohort validation after implementation PBIs merge.
- Success and rollback thresholds: Pending post-implementation pre-mortem review (not fabricated prior to implementation).
- Monitoring limitations: Uninitialized MSAL/OneAuth app processes resolve `CommonFlightsManager` to `false` and `OpenTelemetryHolder` to no-op; older brokers omit the optional IPC protocol key and report `"unresolved"` until upgraded.

## Rollout and rollback

- Targeting/stages and observation periods: Production remains `false` until CI verification, post-implementation pre-mortem review, enabled-cohort query validation on internal dogfood / staging E2E devices (`EnableBrokerDiscoveryLatencyTelemetry=true`), and separate release approval complete.
- Preconditions and approval: Owned by Android Auth Release Engineering; PBI implementation and design approval do not authorize production activation.
- Exact rollback action, expected delay, and responsible operator: Android Auth Release Engineering disables `EnableBrokerDiscoveryLatencyTelemetry` (`false`) in ECS. Takes effect immediately on new/uncommitted discovery boundaries (zero grace buffer) upon device flight refresh; in-flight calls complete cleanly with zero persisted state to clean up.
- Dependencies on older deployed app/library versions: Optional additive `BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY` is ignored by older MSAL/OneAuth clients and absent from older brokers (mapped to `"unresolved"`), preserving bidirectional IPC compatibility.

## Completion and retirement

- Criteria for declaring the change complete: Post-implementation pre-mortem accepted, enabled-cohort queries validated, and staged rollout completed without regressions.
- Code-default alignment and first shipped version: Ships defaulted to `false`; code-default alignment and retirement planned after validated production rollout.
- Configuration/test-pin disposition, preserving older versions and test coverage: Dual-state unit tests cover both flight-off and flight-on behavior until retirement.
- Next review or source-flight retirement action and owner: Android Auth Engineering / Release Engineering after post-implementation pre-mortem and staged rollout.

## Evidence and decisions

- Initial flight-governance stub committed with `common` implementation (AB#3844108).
- Full post-implementation pre-mortem artifact, KQL drafts, and enabled-cohort validation evidence are pending implementation completion and dispatch of the dependent pre-mortem PBI.
