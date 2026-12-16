<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Flight governance document: native PassKey endpoint policy

This is the shared pre-mortem for the Common policy and its Broker integration.

## Ownership and scope

- Accountable person/team: prsaminathan / Android authentication.
- Reviewers: Pending human review before release.
- Flight constant and ECS key:
  - `ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION` / `EnablePasskeyEndpointPolicyObservation`.
  - `ENFORCE_PASSKEY_ENDPOINT_POLICY` / `EnforcePasskeyEndpointPolicy`.
- Type: Observation is a Kill Switch; enforcement is a Release flight.
- Code default and affected consumers/providers: Observation ON, enforcement OFF.
  Common's host-installed provider supplies overrides in Broker. Without one,
  MSAL/OneAuth app processes use compile-time defaults; Broker ECS cannot disable
  their observation. The flights are defined only in Common. After
  AndroidBrokerFlightsManager initialization, Broker's ECS provider reads the
  same keys and falls back to Common's defaults for absent/invalid configuration;
  no duplicate BrokerFlight definitions are required.
- Work item / change: AB#3851638; native `urn:http-auth:PassKey` authentication only.

## Purpose and expected behavior

Independently check the original authorization-request host and response
HTTPS host/exact raw path against supported native-authentication inventories.
Queries do not affect endpoint identity. Approved aliases may respond to a
different listed host, including another cloud. This does not authorize the
current WebView page or bind the relying party/source cloud to the destination.
Registration-bridge policies are unchanged.

Observation ON/enforcement OFF records bounded policy verdicts and continues
legacy authentication, including error responses. Both ON reject unsupported
endpoints locally before provider selection or any response forwarding.
Observation OFF skips all policy work and enforcement, including policy spans,
even if the enforcement flight is ON.

`evaluateAndRecord()` coordinates independent incoming/submit endpoint evaluators,
records both verdicts through `recordPolicyResults()`, then enforces the decision.
Each URL is parsed once. Malformed submit fields are recorded without throwing
in shadow mode; enforcement records the verdicts before rejecting. This internal
separation does not change the inventories, telemetry schema, or flight behavior.
Policy mismatches also emit a non-PII warning containing only the enforcement
boolean and incoming/submit verdict enums. Allowed evaluations add no policy log;
URLs, hosts, query strings, and challenge data are never included in this warning.

When activity baggage supplies a caller package, the policy span includes it at
creation so Broker's app-specific sampler can select the intended override.
Missing caller metadata preserves the existing creation path. Tenant/correlation
attributes and parent context are retained; unrelated spans keep their existing
creation-time sampling behavior.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|------------------|-----------------|-----------|------------|
| Legitimate endpoint/path not listed | Enforcement interrupts authentication | WOULD_REJECT/BLOCK reasons and legitimate-flow tests | Observe before enforcement; disable enforcement and review exact inventory |
| URI interpretation differs from WebView | Routing checks may be bypassed | Malformed/encoded URI fixtures and device validation | Strict absolute HTTPS, default/443 port, no userinfo/fragment/backslash, exact raw path |
| Observation affects legacy behavior | Authentication regression before enforcement | Shadow-versus-disabled tests and existing Fido outcomes | Disable observation where supported; fix before widening |
| Policy telemetry is absent or misread | False confidence or false auth-failure rate | Export/sampler checks; distinguish policy verdicts from Fido outcome | Register all eight attributes in Broker; verify receiving build and sampling; do not treat WOULD_REJECT as auth failure |
| Common change is not adopted | Shipped Broker remains unprotected | Packaged Common revision and effective flight check | Verify adoption before claiming protection |
| Rollback is assumed to cancel active work | An admitted ceremony may still respond | Toggle-between/during-attempt validation | Rollback affects later admissions, not already-dispatched work |
| Accepted response URL redirects | Initial check alone does not establish final header destination | Authorized real-WebView redirect validation | Record behavior/gap before enforcement; revisit design if necessary |

## Production monitoring

- Dashboard/query and responsible monitor: Use the existing telemetry store;
  final schema-verified queries and named release monitor are pending.
  Inspect `ProcessPasskeyEndpointPolicy` action, incoming/submit result,
  inventory-configured and effective enforcement; use existing Fido
  outcomes/duration as supporting legitimate-flow evidence.
- Baseline, expected signal, and cohort/version filters: Compare equivalent
  builds/cohorts; shadow mismatches do not block. Broker companion sampling/export
  verification is required. Broker samples `ProcessPasskeyEndpointPolicy` at 100%
  by default, independently of parent decisions and equally for all actions;
  existing span/app ECS overrides can change this. No new dashboard or general
  metrics framework.
- Success and rollback thresholds: Before enforcement, review legitimate
  mismatches and agree release-owner stop conditions. A confirmed policy-caused
  legitimate-flow regression requires stopping expansion and rollback review.
  Numerical thresholds and observation duration remain pending, not fabricated.
- Monitoring limitations: Policy rates use observed policy evaluations.
  Blocked attempts have no Fido ceremony; independently sampled span counts are
  not an unbiased completion ratio. Missing traffic/export is not zero failures.
  Bounded classifications cannot discover exact unknown endpoints.

## Rollout and rollback

- Targeting/stages and observation periods: Validate in test builds, then release
  observation ON/enforcement OFF. Observation starts on adoption; choose staged
  distribution/verified host controls before shipping. Enforcement cohort and
  observation period require separate release approval.
- Preconditions and approval: Four-cell legitimate/invalid x enforcement OFF/ON
  evidence, shadow parity, privacy/export/sampling checks, consumer checks, and
  owned device/provider/redirect gaps. Human review and activation approval pending.
- Exact rollback action, expected delay, and responsible operator: In Broker,
  set `EnforcePasskeyEndpointPolicy=false` to stop blocking subsequent admissions,
  or `EnablePasskeyEndpointPolicyObservation=false` to skip the entire policy.
  Effective delay depends on existing ECS fetch/cache propagation and must be
  verified; operator remains pending. In app processes without a configurable
  provider, observation rollback needs a verified host mechanism or app/library
  update. No rollback cancels an already-admitted provider call.
- Dependencies on older deployed app/library versions: Only adopting builds
  evaluate the policy. Verify exact packaged revision and effective flags;
  source merge, observation and effective protection are separate milestones.

## Completion and retirement

- Criteria for declaring the change complete: Legitimate-flow validation and
  effective enforcement in an identified shipped build, with reviewed evidence.
  Observation alone is not protection.
- Code-default alignment and first shipped version: Observation ON/enforcement
  OFF; first shipped and first protected versions pending. Do not silently change
  the defaults while widening configuration.
- Configuration/test-pin disposition, preserving older versions and test coverage:
  Keep both modes tested; retain older-build rollback controls while needed.
  Broker Common adoption requires a real committed, available revision.
- Next review or source-flight retirement action and owner: prsaminathan to
  review after rollout evidence. No retirement date or server deprecation date
  is assumed; removal requires a separate reviewed change.

## Evidence and decisions

Selected contract: independent inventories; observation-first defaults; owner
prsaminathan.

Local JDK 17 validation of this change:

```powershell
.\gradlew.bat :common:testLocalDebugUnitTest --tests '*PasskeyEndpointPolicyTest' --tests '*PasskeyEndpointDispatchTest' --tests '*AuthFidoChallengeHandlerTest' --tests '*AzureActiveDirectoryWebViewClientTest' :common:lintLocalDebug
```

After extracting the endpoint evaluators and telemetry helper, the same command
passed 238 selected tests with zero failures/errors/skips (9 policy, 13 dispatch,
13 challenge-handler, 203 WebView-client tests). Lint reported 56 warnings and
zero errors, with none in the policy or dispatch test files. Two additional
unselected XML suites contain zero tests; they are not included in the 238.
`git diff --check` passed. This remains focused JVM/lint validation, not a full
suite or device/provider run.

After adding bounded mismatch logging, rerunning the policy and dispatch
selectors with `:common:lintLocalDebug` passed 24 tests (11 policy, 13 dispatch),
with zero failures/errors/skips. Lint remained at 56 warnings and zero errors,
with none in these files. Logging tests cover shadow/enforced mismatches,
absence of raw protocol data in the warning, and no policy logs for allowed URLs.

After removing policy-version telemetry, combined sibling-source validation
passed the same 24 Common tests and 35 Broker flight/sampling/export tests with
zero failures/errors/skips. Common/Broker lint reported 56/86 warnings and zero
errors, with none in the changed policy/metadata/export-test files. Eight policy
attributes remain; monitoring uses existing build/app context rather than a
separate policy-version field. No Common pin or rollout configuration changed.

Broker's same 35 tests also passed against its unchanged pinned Common:

```powershell
.\gradlew.bat :AADAuthenticator:testLocalDebugUnitTest --tests '*EcsFlightsProviderDeterministicTest' --tests '*AndroidBrokerTelemetrySamplerV2Test' --tests '*AriaSpanDataAdapterTest'
```

Run this command from the Broker checkout. Coverage includes absent/malformed ECS
fallback, overrides/rollback reads, independent sampling and ECS/app overrides,
and all eight policy attributes through the real default-filter span adapter.
Passing against the pinned Common verifies Broker preparation, not policy adoption
or receiving production telemetry.

After removing the duplicate BrokerFlight entries, the same Broker command passed
35 selected tests (12 flight-provider, 10 sampler, 13 exporter), with zero
failures/errors/skips. At that stage, PassKey-specific flight tests exercised
Common-style defaults and ECS overrides without Broker policy-flight definitions.
Those two tests and their test-only constants were subsequently removed because
the flight provider has no production changes; its existing tests remain unchanged.
Sampler and exporter tests remain part of the Broker change. The pinned Common
remains unchanged; lint and device/provider scenarios were not rerun for this removal.

Caller-aware span-creation validation, from the Common checkout:

```powershell
.\gradlew.bat :common:assembleLocalDebug :common:testLocalDebugUnitTest --tests '*PasskeyEndpointPolicyTest' --tests '*PasskeyEndpointDispatchTest' --tests '*AuthFidoChallengeHandlerTest' --tests '*AzureActiveDirectoryWebViewClientTest' :common:lintLocalDebug :common:spotbugsLocalDebug
```

Result: 241 selected tests passed (11 policy, 14 dispatch, 13 challenge-handler,
203 WebView-client), with zero failures/errors/skips. A test-only OpenTelemetry
SDK dependency exercises the actual WebView dispatch and default span factory
with opposing app-specific/span-wide rates of 0%/100% and 100%/0%, while checking
parent, tenant, request correlation, rejection status, and policy action.
Restoring the original span-creation call made this regression fail because
the sampler saw a null caller; restoring the fix passed. Lint reported 56
warnings and zero errors, with none on the newly changed lines. SpotBugs completed
with zero bugs and zero analysis errors, but reported 120 missing Android classes,
limiting analysis completeness. No device/provider or receiving-production
telemetry validation was performed for this sampling fix.

Initial implementation result: 237 selected tests passed, zero failures/skips. Lint completed with 56
warnings and no errors; none points to the new policy or tests. The initial test
run found a Mockito verification-order error in a new test, corrected before
this successful run. This is not a full-suite or device/provider validation.
After removing a test-only policy getter, local source-substitution validation
also passed the 21 new Common policy/dispatch tests alongside 35 Broker
flight/sampling/export tests. Broker lint completed with 86 warnings and no
errors. MSAL's Kotlin and Java consumer compilation passed against the same
staged Common sources. Consumer pins were not changed; these checks do not prove
packaged adoption. OneAuth/provider/device/redirect validation, receiving
telemetry, runtime/release approval and human review remain pending. Keep
restricted case evidence outside this public repository; this document is not
a security incident report.
