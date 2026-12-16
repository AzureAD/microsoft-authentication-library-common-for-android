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

The two hosts do not need to match or belong to the same cloud, provided each
passes its own checks. These checks do not validate the current WebView page,
the relying party, or the relationship between the source and destination.
Passkey registration policies are unchanged.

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

The `ProcessPasskeyEndpointPolicy` span records bounded endpoint verdicts:
`ALLOW` when both endpoints pass, `WOULD_REJECT` for an observation-mode mismatch,
and `BLOCK` when enforcement rejects the challenge before provider selection.
Policy attributes contain no raw URL, hostname, query string, or challenge data.
They are read from the `Payload` column on the span row.

Run these read-only queries in `ad-accounts-android-otel` on
`https://idsharedeus2.kusto.windows.net/`. Set `brokerPackage` and `brokerVersion`
to the emitting app and release being monitored; empty values include all
packages or versions. Other Common consumers need their own telemetry validation.

First confirm that an updated consumer has emitted a known policy evaluation.
Then count observed verdicts within the same app/version cohort. No rows or blank
verdicts do not establish that validation passed or that authentication is healthy.

```kql
let startTime = ago(2h);
let endTime = now();
let brokerPackage = "";
let brokerVersion = "";
android_spans
| where EventInfo_Time between (startTime .. endTime)
| where span_name == "ProcessPasskeyEndpointPolicy"
| where isempty(brokerPackage) or active_broker_package_name == brokerPackage
| where isempty(brokerVersion) or broker_version == brokerVersion
| extend action=tostring(Payload.passkey_endpoint_policy_action),
         enforced=tostring(Payload.passkey_endpoint_policy_enforced),
         incoming=tostring(Payload.passkey_incoming_endpoint_result),
         submit=tostring(Payload.passkey_submit_endpoint_result)
| summarize Evaluations=count(), First=min(EventInfo_Time), Last=max(EventInfo_Time)
    by active_broker_package_name, broker_version, action, enforced, incoming, submit, span_status
| order by Last desc
```

Inspect recent `WOULD_REJECT` and `BLOCK` evaluations for compatibility issues.
Host/route classes are bounded categories, not the rejected URL. Confirm a
rejected endpoint's legitimacy through controlled reproduction before changing
an allowlist. `AAD_CLOUD` indicates validated cloud metadata, not allowlist
acceptance; use the endpoint verdicts to determine policy acceptance:

```kql
let startTime = ago(2h);
let endTime = now();
let brokerPackage = "";
let brokerVersion = "";
android_spans
| where EventInfo_Time between (startTime .. endTime)
| where span_name == "ProcessPasskeyEndpointPolicy"
| where isempty(brokerPackage) or active_broker_package_name == brokerPackage
| where isempty(brokerVersion) or broker_version == brokerVersion
| extend action=tostring(Payload.passkey_endpoint_policy_action)
| where action in ("WOULD_REJECT", "BLOCK")
| project EventInfo_Time, active_broker_package_name, broker_version, action,
          configured=tostring(Payload.passkey_endpoint_policy_configured),
          enforced=tostring(Payload.passkey_endpoint_policy_enforced),
          incoming=tostring(Payload.passkey_incoming_endpoint_result),
          submit=tostring(Payload.passkey_submit_endpoint_result),
          incoming_host_class=tostring(Payload.passkey_incoming_host_class),
          submit_host_class=tostring(Payload.passkey_submit_host_class),
          submit_route_class=tostring(Payload.passkey_submit_route_class),
          span_status, elapsed_time, trace_id, correlation_id_v2
| order by EventInfo_Time desc
| take 100
```

Use a policy evaluation's `trace_id` to inspect related authentication spans,
including Fido outcomes when exported. Set `selectedTraceId` below and adjust the
window for older events. Use timestamps and span/parent IDs to distinguish
repeated evaluations within one trace. Results are limited to the first 200
spans in the window and may not include the complete trace:

```kql
let startTime = ago(2h);
let endTime = now();
let selectedTraceId = "";
android_spans
| where EventInfo_Time between (startTime .. endTime)
| where isnotempty(selectedTraceId) and trace_id == selectedTraceId
| project EventInfo_Time, span_name, span_status, elapsed_time, error_code,
          passkey_error_code, passkey_dom_exception_name, fido_manager,
          span_id, parent_span_id, correlation_id_v2
| order by EventInfo_Time asc
| take 200
```

These are observed policy evaluations, not unique sign-ins or an authentication
success rate. `ALLOW` does not mean authentication succeeded, and `WOULD_REJECT`
is not an authentication failure. Broker samples policy spans at 100% by default,
independently of the parent decision, but span/app ECS overrides can change this.
Independently sampled policy and
Fido counts must not be used as a completion ratio; missing spans do not prove
success or that a provider was never invoked.

Compare authentication outcomes and duration within the same emitting app/version
cohort. Review legitimate mismatches before enabling enforcement; stop expansion
and review rollback for a confirmed policy-caused legitimate-flow regression.
Record the monitoring owner, baselines, observation period, stop thresholds,
and rollout approvals in the linked work item before production rollout.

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
