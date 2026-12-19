<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Android JIT Compliance Remediation Flight Premortem

## Ownership and scope

- Accountable person/team: `prsaminathan`
- **Reviewers:** Android Auth SDK and release owners before rollout
- Master flight constant and ECS key: `CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN`;
  `EnableComplianceRemediationReturn`.
- Msauth sub-flight constant and ECS key:
  `CommonFlight.ENABLE_MSAUTH_COMPLIANCE_REMEDIATION_RETURN`;
  `EnableMsauthComplianceRemediationReturn`. Browser compliance requires only
  the master; msauth compliance requires both flights.
- Type: Release (`FlagType.RELEASE`), not the separate Device CA kill switch.
- Code defaults and affected consumers/providers: **both false**. The Common flights
  manager uses code defaults without a consumer-supplied provider. The new handoff
  is attached only to flight-enabled Broker-auth-process WebView authorization;
  it does not add a public MSAL/ADAL/OneAuth API or external-browser return path.
  Common/Common4j must ship together compatibly; Broker must consume the new
  Common implementation and companion telemetry support. MSAL/OneAuth callers
  depend on the existing Broker authorization/token result contracts. Shared
  management-owner resolution also affects the existing Device CA router
  independently of this flight.
- Work item / change: [AB#3763672][work-item], [Common PR #3400][pr],
  [companion Broker PR #420][broker-pr].

## Purpose and expected behavior

Keep an eligible Broker-hosted WebView authorization pending while the user visits
the trusted management app. On return, reload the
**original authorization URL and headers on the existing WebView** so eSTS can
reevaluate compliance. Normal authorization and token processing determine success;
the management app's Android result is diagnostic only.

### Eligible navigation

Native handoff requires a Broker request, the applicable flights enabled, and the
request-owned return handler. The shared launcher and handler are initialized
under the master flight during Fragment creation; enabling the master afterward
does not retroactively activate them. The msauth sub-flight does not change this
shared initialization.

Only main-frame navigation is eligible:

- **`browser://` compliance links:** require an exact approved portal host,
  compared case-insensitively, and the case-sensitive query value
  `portalAction=Compliance`. No additional path, port, fragment or duplicate-query
  restriction is imposed. Native handling requires the master flight only.
- **`msauth://compliance` redirects:** match scheme and host case-insensitively;
  they do not require the portal-host allowlist or `portalAction` parameter.
  Native handling requires both the master and msauth sub-flight.

Approved portal hosts are:

```text
portal.manage-dogfood.microsoft.com
portal.manage-selfhost.microsoft.com
portal.manage-beta.microsoft.com
portal.manage.microsoft.com
portal.manage-ppe.microsoft.us
portal.manage.microsoft.us
portal.manage-ppe.microsoftonline.cn
portal.manage.microsoftonline.cn
portal.manage.svc.sovcloud.fr
```

Existing challenge, switch-browser and registered-authentication-redirect handling
takes precedence. Ordinary HTTPS pages, subframes, legacy callbacks without
main-frame information, and unrelated navigation retain existing behavior.

### Trusted-app handoff

Select the management app from ownership in the current Android user: Company
Portal profile ownership takes precedence; otherwise, Google DPC profile or device
ownership selects Intune. Missing policy service or unsupported ownership yields
no target; installation alone is insufficient.

The selected app - Company Portal (`com.microsoft.windowsintune.companyportal`) or
Intune (`com.microsoft.intune`) - must be installed/enabled, pass the approved
Intune release-signing-key check, and resolve the intent to its own package. Broker
launches a package-targeted `ACTION_VIEW` for `intune-remediation://compliance`
through the Activity Result API.

**Package trust and intent resolution do not prove protocol compatibility.**
Company Portal and Intune implementation of the new launch/return contract remains
pending.

### Return and cancellation

Only one handoff can be pending per handler; repeated navigation while waiting
does not launch another app. Synchronous returns are supported. An accepted
callback is consumed once and triggers the same authorization recheck for
`RESULT_OK`, `RESULT_CANCELED`, or any other result. Returned extras are not used as
a resume URL. Recheck failures use the authorization error callback.

Later navigation can initiate another handoff; this change adds neither an
attempt cap nor a user-gesture requirement.

Cancellation, terminal authorization results, and view/Fragment destruction
invalidate the handler and prevent subsequent return processing. Duplicate
callbacks without a pending handoff and callbacks without an active WebView are
ignored. An already-admitted launch, recheck or fallback cannot be undone. Ordinary
backgrounding alone does not cancel authorization, and cleanup does not close the
management app or reverse completed management work.

The pending handoff is not persisted across process death or screen recreation,
and no remediation-specific timeout is added. Recovery after interruption and
interaction with existing timeout/cancellation behavior require end-to-end
validation.

### Website fallback

Unsupported ownership, an unavailable or untrusted app, unresolved intent, or
handled `ActivityNotFoundException`/`SecurityException` falls back to existing
website routing **only while authorization remains active**. Unexpected runtime
failures propagate rather than silently falling back.

For `msauth://compliance`, validate `intuneRedirectUrl` only when native handoff
cannot launch:

- Decode once, trim, and require an absolute HTTP, HTTPS or `browser` URL with a
  host. HTTP is accepted; no portal-host allowlist applies.
- Preserve the destination query, then append all outer parameters except
  `intuneRedirectUrl` and empty parameter names, retaining repeated values,
  collisions and supplied `inApp` values.
- Return `WEBCP_URI_INVALID` for a missing or invalid destination, rather than
  entering generic installation handling. Successful native launch does not
  require a valid fallback URL.

Website fallback is **not a return-capable handoff**. Device CA markers can enter
existing Device CA routing; otherwise, browser handling converts `browser://` to
HTTPS and normally ends authorization with `CANCELLED`, or `MDM_FLOW` when already
in WebCP. Selecting website routing does not itself prove a browser opened.

### Flight-disabled behavior

With the master disabled, browser links retain existing website behavior and
`msauth` links retain legacy install/redirect parsing, regardless of the sub-flight.
With the master enabled and msauth sub-flight disabled, browser compliance can
use native remediation while msauth compliance retains legacy handling. Both
flights must be enabled for new msauth remediation handling. Routing telemetry
continues to observe enabled and disabled handling.

Disabling a flight does **not** cancel an already-launched handoff; its return
can still recheck an active authorization request. It also does not revert the
shared management-owner resolver or disable the separate Device CA feature.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|------------------|-----------------|-----------|------------|
| When enabled for Android, the eSTS-generated `msauth://compliance` redirect differs from Broker's implemented contract. | Native remediation or website fallback fails, preventing affected users from completing sign-in. | **Production, after monitoring is configured:** filter instrumented telemetry by `compliance_remediation_redirect_type = msauth_compliance`; monitor recorded operation failures and matched authentication errors/cancellations. Redirects Broker never recognizes require client logs or server-side investigation. | Keep `EnableMsauthComplianceRemediationReturn=false` until real eSTS E2E validation passes across supported Broker/management-app versions. Enable gradually. For msauth-specific regressions, disable this sub-flight while retaining browser remediation under the master flight. Roll back server-side format enablement if legacy handling cannot process the emitted redirect. |

This remains a **future enablement risk**, not an observed current-flow failure.
The new attribute improves attribution; it does not replace E2E validation.

## Production monitoring

**Owner:** `prsaminathan` reviews rollout health and can pause or roll back the
master flight or msauth sub-flight as appropriate.

**Dashboard:** [New Android Broker Dashboard][monitoring-dashboard], page
**Compliance Remediation-(Pre-prod)**. Use the existing **Time range**,
**Broker Version** and **Broker Host App Version** filters. The current page reads
**Pre-prod** telemetry; configure and validate Production monitoring before
production exposure.

Review the four tiles:

1. **Observed activity and routes:** Hourly exported observations by initial
   flight cohort, selected route and redirect type.
2. **Operation health:** Recorded failure, launch-fallback, ignored-return and
   interruption percentages. These signals can overlap and are not a sequential
   funnel or authentication-failure rate.
3. **Authentication outcomes:** Success, cancellation and error percentages among
   classified direct-parent `AcquireTokenInteractive` results, alongside
   classified-outcome coverage. Missing matches are not failures or abandonment.
4. **Handoff latency:** p50/p95 for accepted returns with valid handoff durations.
   Inspect sample counts and duration coverage in the results table; this is not
   total authentication time.

**Interpretation:** Each exported `ComplianceRemediation` span represents one
admitted attempt, not an entire authentication request. Sequential attempts have
distinct span IDs under the original authorization parent. Sampling, unfinished
spans and export loss limit coverage. `RedirectType` identifies the first
recognized navigation admitted to that attempt:
`browser_compliance`, `msauth_compliance`, or `unknown` when the field is absent.
The attempt span and its single routing event retain the admission-time values:

- `compliance_remediation_flight_enabled`: effective enablement; master for browser
  redirects, master AND msauth sub-flight for msauth redirects. Existing ON/OFF
  cohort queries keep this meaning.
- `compliance_remediation_master_flight_enabled`: the master flight value.
- `compliance_remediation_msauth_flight_enabled`: the msauth sub-flight value,
  captured even when the master is OFF; omitted for browser redirects.

The two individual values are also recorded on the routing event. Dashboard KQL
can extract them as additional diagnostic columns/filters without changing the
existing effective-cohort grouping. Missing values on older builds mean unknown,
not OFF; an absent msauth value on browser redirects means not applicable.
Pending duplicate navigation does not overwrite these values.
`native_handling` and `legacy_handling` retain their existing meanings.
Missing flight values are not flight-OFF; routing-event presence is not definitive
build identification.
**Android return and recheck dispatch do not establish authentication success.**

**Evidence and rollout gate:** Initial Pre-prod evidence on 2026-12-14 contained
four earlier-build observations; one authentication outcome joined
(**25% coverage**). Before production exposure, approve comparable cohorts,
baseline, minimum samples, acceptable missing-outcome coverage, review cadence
and numerical pause/rollback thresholds under
[Rollout and rollback](#rollout-and-rollback).
The selected dashboard time range is not an approved rollout observation window.
Low volume or missing outcomes remain inconclusive, not healthy.

## Rollout and rollback

1. **Before rollout:** Complete consolidated-build testing with all four
   master/sub-flight combinations, native launch/return and cancellation.
   Confirm that the sub-flight cannot bypass a disabled master and that disabling
   only the sub-flight preserves browser remediation.
   **Companion-version compatibility is a rollout prerequisite:** verify the
   native flow on supported Company Portal and Intune versions, and browser
   fallback on older versions included in the rollout, before enabling the
   applicable flight. Validate existing Device CA management-app selection and
   routing with the remediation master OFF: the shared owner resolver is not
   isolated by this flight, and disabling it does not revert resolver changes.
   Record supported versions, rollout stages, baseline,
   sample/freshness/coverage gates, review cadence and rollback thresholds in the
   [linked work item][work-item].
2. **Progression:** Keep both code defaults OFF. Enable the master for approved
   browser-remediation cohorts gradually. Enable the msauth sub-flight separately
   only after real eSTS-generated redirect E2E validation and coordinated
   server/client enablement. Review the four dashboard tiles by redirect type
   before expansion. Low volume or missing authentication outcomes is
   inconclusive, not healthy.
3. **Rollback:** For msauth-specific regressions, `prsaminathan` sets
   `EnableMsauthComplianceRemediationReturn=false`, leaving the master enabled
   when browser remediation remains healthy. For shared-handler or broader
   regressions, set `EnableComplianceRemediationReturn=false` to disable new
   handling for both formats. Verify effective values on new requests and
   confirm propagation timing; already-admitted handoffs may still complete.
   A client flight does not change a redirect already issued by eSTS: coordinate
   server-side format rollback if legacy handling cannot process it. Use an
   approved app rollback if configuration changes do not contain the regression.

## Completion and retirement

Complete after supported-version E2E validation and the approved production
observation period show no attributable regressions. Record first-shipped versions
and sign-off in the [linked work item][work-item]. `prsaminathan` reviews the
master and sub-flight for retirement after rollout; default-on or removal requires
separate approval and must preserve the documented gating relationship.
Preserve older-version configuration and the four-combination tests until
retirement is approved.

## Evidence and decisions

- **Historical automated validation:** Focused Common and Broker tests passed,
  with no lint errors. Record revision-specific validation evidence in the
  [linked work item][work-item] before rollout.
- **Telemetry evidence:** The monitoring dashboard and earlier-build Pre-prod
  observations are documented under [Production monitoring](#production-monitoring).
  They do not establish candidate-build readiness or production approval.
- **Manual compatibility testing:** `prsaminathan` tested an unsupported companion
  configuration: Broker followed website fallback and opened the browser.
  Record the exact companion/Broker versions and test steps in the
  [linked work item][work-item]; broader compatibility validation remains pending.
- **Decision record:** Record supported companion versions, candidate-build
  revisions, rollout approval and follow-up decisions in [AB#3763672][work-item].
  `prsaminathan` is accountable for the flight.
- **Governance:** Publish this premortem in Common, link it from the flight
  metadata and rerun required checks before release sign-off.

[pr]: https://github.com/AzureAD/microsoft-authentication-library-common-for-android/pull/3400
[broker-pr]: https://msft.ghe.com/security/ad-accounts-for-android/pull/420
[work-item]: https://identitydivision.visualstudio.com/Engineering/_workitems/edit/3763672
[monitoring-dashboard]: https://dataexplorer.azure.com/dashboards/3f6536b7-62e6-407d-8071-31575adb78bb
