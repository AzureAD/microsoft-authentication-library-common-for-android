<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Native PassKey endpoint policy premortem

## Ownership and scope

- **Owner:** prsaminathan / Android authentication
- **Reviewers:** Android Auth SDK and release owners before rollout
- **Flights and ECS keys:**
  - `CommonFlight.ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION` / `EnablePasskeyEndpointPolicyObservation`
  - `CommonFlight.ENFORCE_PASSKEY_ENDPOINT_POLICY` / `EnforcePasskeyEndpointPolicy`
- **Type:** Observation kill switch and enforcement release flight
- **Code defaults:** Observation ON, enforcement OFF
- **Consumers:** Common's embedded-WebView native passkey authentication in Broker
  and MSAL/OneAuth app processes; consumers must adopt the updated Common dependency.
- **Configuration:** Broker uses its ECS flight provider after initialization,
  falling back to Common's defaults for missing or invalid settings. Separate app
  processes without a custom flight provider use Common's compile-time defaults;
  Broker ECS does not control them.
- **Work item and release decisions:** [AB#3851638](https://dev.azure.com/IdentityDivision/Engineering/_workitems/edit/3851638)

## Purpose and expected behavior

The policy independently validates two endpoints before native passkey provider
selection:

- Original authorization-request URL: Must be a structurally valid HTTPS URL
  with a host in the incoming-host allowlist.
- Challenge submit URL: Must be a structurally valid HTTPS URL whose host and
  exact raw path match the response-endpoint allowlist, such as
  `https://login.microsoftonline.com/common/credential`.

Both require absolute HTTPS URLs, no userinfo, fragment, or backslash, and an
absent or 443 port. Host matching ignores case. Submit paths are case-sensitive
and are not decoded or normalized. Query parameters are ignored for endpoint
matching but preserved when forwarding a response.

Policy telemetry uses the shared WebView span-creation helper and span-wide
sampling configuration. Caller metadata is attached after span creation for
diagnostics; this policy does not supply it for caller-specific sampling.

Shadow inspection does not construct validation exceptions or add legacy error
events. Invalid submit fields remain `MALFORMED` policy verdicts; the existing
challenge handler retains its validation and error reporting.

The two hosts do not need to match or belong to the same cloud, provided each
passes its own checks. These checks do not validate the current WebView page,
the relying party, or the relationship between the source and destination.
Passkey registration policies are unchanged.

Debug Common builds additionally allow `login.windows-ppe.net` as an incoming
authorization host. Release incoming-host inventories are unchanged. PPE is not
an allowed response host in either build: its native passkey submit endpoint has
not been confirmed. A debug PPE request must still use an existing approved
response endpoint; this is not full PPE native passkey authentication support.

The original URL is read lazily from
`IAuthorizationCompletionCallback.getOriginalAuthorizationRequestUrl()`.
`WebViewAuthorizationFragment` supplies its existing request-owned, saved/restored
authorization URL, not the mutable navigation URL used for switch-browser
continuations. Custom WebView hosts must supply the same context; the compatible
default callback returns null, which records `MISSING` and blocks when enforcement
is enabled. There is no fallback to the current navigation. Observation OFF does
not invoke this getter or capture additional URL state, so enabling observation
later in the request still reads the original URL.

The effective flight settings determine the behavior:

- Observation ON, enforcement OFF (shadow mode): Record the verdicts, including
  `WOULD_REJECT` for mismatches, and continue existing challenge handling.
- Observation ON, enforcement ON: Record both verdicts, then reject if either
  check fails. Rejection happens before provider selection or forwarding any
  passkey response to the submit URL.
- Observation OFF: Skip all policy evaluation, warnings, spans, and enforcement,
  even when the enforcement flight is ON.

For challenges that reach the policy, malformed submit fields are recorded
without a policy rejection in shadow mode. Challenge parsing occurs before the
policy gate and can still fail through existing error handling. Mismatch warnings
contain only the enforcement setting and verdict enums, never raw endpoint or
challenge data.

## Risks and mitigations

| Risk | Impact | Detection | Mitigation |
|---|---|---|---|
| Legitimate URL fails an allowlist or strict URL/path check | Enforcement blocks an otherwise working sign-in | Review WOULD_REJECT/BLOCK verdicts; test legitimate hosts, paths, and URL variants | Validate shadow results before enforcement; disable enforcement if legitimate traffic is blocked and review the rejected case |

## Production monitoring

Monitor the [Passkey Endpoint Policy dashboard page](https://dataexplorer.azure.com/dashboards/3f6536b7-62e6-407d-8071-31575adb78bb?p-_startTime=14days&p-_endTime=now&p-_broker_versions=all&p-_active_broker_host=all&p-_bin=v-1d#a212c5b1-7f0e-49eb-9204-01cdc19ab47b),
backed by `android_spans` in the production `ad-accounts-android-otel` database
on `https://idsharedeus2.kusto.windows.net/`.

Use the existing time, Broker version, host, and caller filters to select the
release being monitored. For active rollout monitoring, select **Last 24 hours**
with **1-hour bins**; use a longer window for baseline comparison.

| Visualization | Monitoring purpose |
|---|---|
| Telemetry readiness | Confirm recent policy events, usable decision metadata, and caller/trace coverage before interpreting other tiles. |
| Observed enforcement share | Track enforcement-enabled evaluations within the selected cohort; verify the configured flight percentage separately in ECS. |
| Shadow mismatch / block rates | Track `WOULD_REJECT` among observation evaluations and `BLOCK` among enforcement evaluations, using separate denominators. |
| Rejection reasons | Identify incoming-endpoint and submit-endpoint checks responsible for mismatches. |
| Caller / version impact | Identify affected calling apps and Broker versions, considering both mismatch counts and rates. |
| Fido error-rate context | Compare Fido operation errors across the selected release cohorts as supporting authentication-health context. |
| Recent mismatches / investigation | Inspect individual mismatches and invalid metadata, using trace/correlation IDs for follow-up. The table shows only the latest 200 matching events. |

### Observation and enforcement review

With observation ON and enforcement OFF, review `WOULD_REJECT` reasons and
affected callers before enabling enforcement. Investigate suspected legitimate
endpoint mismatches and resolve compatibility concerns before proceeding.

During enforcement flighting, review observed exposure, block rates, rejection
reasons, caller/version impact, and authentication-health context before each
expansion. Keep observation ON.

Record the monitoring owner, baseline, review period, stop thresholds, and
expansion approval in [AB#3851638](https://dev.azure.com/IdentityDivision/Engineering/_workitems/edit/3851638).

### Pause and rollback criteria

- **Hold expansion** if telemetry is missing, stale, or has unexplained invalid
  decision metadata.
- **Pause and investigate** unexplained increases in mismatches, blocks, or
  authentication errors, especially when concentrated in a caller/version cohort.
- **Disable enforcement** for confirmed policy-caused blocking of legitimate
  sign-ins, following the rollback procedure below. A high block count alone does
  not establish a regression; rejected endpoints may be genuinely invalid.

### Interpretation limits

`ALLOW` means endpoint acceptance, not authentication success. `WOULD_REJECT`
records a shadow mismatch without policy blocking. `BLOCK` records an enforced
rejection before provider selection.

Observed enforcement share is request-weighted, not the configured ECS percentage
or device coverage. Policy-blocked challenges do not reach Fido, so a stable Fido
error rate does not rule out legitimate-flow blocking. Policy and Fido spans can
be sampled differently; their counts must not be divided to calculate sign-in
completion.

Observation OFF emits no policy evaluations. No data does not establish healthy
authentication or successful rollback. This Broker dashboard also does not
establish coverage for separate MSAL/OneAuth app processes; those consumers
require their own telemetry validation.

## Rollout and rollback

1. Before release, verify supported endpoint scenarios, legitimate/invalid
   challenges with enforcement ON/OFF, observation ON/OFF parity, consumer builds,
   and telemetry export/sampling with the SDK and release owners. Confirm that
   the adopting Broker includes the companion attribute-registration and sampler
   changes, not only the updated Common dependency.
2. Release the updated Common dependency through the normal consumer release
   process with observation ON and enforcement OFF. Confirm the packaged revision
   and effective flight settings, then review observed mismatches and authentication
   health before enabling enforcement. The percentages below apply only to
   flighting, not app-release distribution.
3. After observation review and separate release approval, enable enforcement in
   Broker through ECS cohorts: `1%` -> `5%` -> `10%` -> `25%` -> `50%` -> `100%` of the
   eligible adopting population. Keep observation ON and review policy verdicts
   and authentication health before each flight expansion. Record cohort eligibility,
   observation periods, and expansion approval in the linked work item; app-release
   adoption alone does not enable enforcement. Separate MSAL/OneAuth app processes
   need their own supported rollout controls.
4. In Broker, set `EnforcePasskeyEndpointPolicy=false` to stop blocking subsequent
   admissions, or `EnablePasskeyEndpointPolicyObservation=false` to bypass the
   entire policy. Verify ECS fetch/cache propagation and assign the rollback
   operator in the linked work item before rollout. App processes without
   configurable flight controls need a supported host mechanism or versioned
   app/library update. Rollback does not cancel already-admitted provider work.

## Completion and retirement

Complete only after the owner confirms supported sign-ins, consumer adoption,
effective enforcement in an identified shipped build, and reviewed monitoring
evidence. Observation alone is not endpoint protection.

Record the first shipped/protected versions and release follow-up in the linked
work item. Keep both modes tested and retain rollback controls while older builds
need them. The owner will review flight retirement after rollout; default changes
or flight removal require a separate reviewed change.

## Evidence and decisions

- [AB#3851638](https://dev.azure.com/IdentityDivision/Engineering/_workitems/edit/3851638)
  is the reference for case-specific evidence, rollout approval, and follow-up
  decisions. Keep restricted investigation details outside this public repository.
- Common's policy/dispatch tests and Broker's sampler/exporter tests provide
  automated contract coverage. Record validation results and remaining gaps with
  the change review; automated tests and local device checks are not production
  sign-off.
