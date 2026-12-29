<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Dashboard - `ENABLE_AUTH_APP_AVAILABILITY_CONSUMER`

## Data source and rollout guardrails

- **Android table:** `android_spans` in `ad-accounts-android-otel`
- **Feature span:** `AcquireTokenInteractive` (Flow A only)
- **eSTS correlation:** `android_spans.correlation_id_v2` to Android eSTS
  `AllPerRequestTable.CorrelationId`
- **Sampling:** Counts are sampled spans, not total sign-ins. Report join coverage by cohort;
  unmatched or scrubbed correlation IDs are not silently dropped from the eligible count.
- **Schema status:** A bounded aggregate confirmed Android eSTS interactive rows use
  `IsInteractive == true` and `Call == "OAuth2:Authorize"`. Confirm exported availability
  columns with telemetry owners. Overall interactive latency uses the existing Android
  `elapsed_time` column. New availability columns are read with
  `column_ifexists` so pre-ingestion queries do not mistake missing schema for zero-valued
  telemetry.

Do not ramp until `auth_app_availability_group`, `auth_app_availability_outcome`, and numeric
`auth_app_availability_duration_ms` are queryable, the eSTS join is validated, and join
coverage is comparable between `flight` and `control`. A missing cohort or empty result means
no observed sampled data; it is not a zero rate.

## Shared prelude

Prepend this block to each query below. It retains sign-ins without a joinable correlation ID
for coverage reporting, deduplicates retries by correlation ID (or trace ID when correlation
is missing), and matches Android interactive eSTS requests.

```kusto
let WindowStart = ago(30d);
let WindowEnd = now();
let Feature = materialize(
    android_spans
    | where EventInfo_Time between (WindowStart .. WindowEnd)
    | where span_name == "AcquireTokenInteractive"
    | extend
        cohort = tostring(column_ifexists("auth_app_availability_group", "")),
        outcome = tostring(column_ifexists("auth_app_availability_outcome", "")),
        check_ms = todouble(column_ifexists("auth_app_availability_duration_ms", real(null))),
        overall_ms = todouble(elapsed_time),
        correlation_id = tostring(column_ifexists("correlation_id_v2", "")),
        sign_in_status = tostring(span_status),
        sign_in_error = tostring(error_code),
        sign_in_error_message = tostring(error_message)
    | where cohort in ("flight", "control")
    | extend sign_in_key = iff(
        isempty(correlation_id) or correlation_id == "Scrubbed",
        strcat("trace:", tostring(trace_id)),
        strcat("correlation:", correlation_id))
    | summarize arg_max(
        EventInfo_Time,
        cohort,
        outcome,
        check_ms,
        overall_ms,
        correlation_id,
        trace_id,
        sign_in_status,
        sign_in_error,
        sign_in_error_message)
        by sign_in_key, cohort
    | extend Day = bin(EventInfo_Time, 1d)
    | extend outcome = iff(isempty(outcome), "missing_outcome", outcome)
);
let Ests = materialize(
    cluster("https://estswus2.kusto.windows.net/")
        .database("ESTS").AllPerRequestTable
    | where env_time between (WindowStart .. WindowEnd)
    | where DevicePlatformForUI == "Android"
    | where IsInteractive == true
    | where Call == "OAuth2:Authorize"
    | where isnotempty(CorrelationId)
    | summarize ests_rows = count()
        by correlation_id = tostring(CorrelationId)
);
let Matched = materialize(
    Feature
    | join kind=leftouter hint.remote=right Ests on correlation_id
    | extend ests_rows = coalesce(ests_rows, 0)
);
```

## Query 1: Daily outcome percentages and correlation coverage

The denominator for each outcome percentage is the matched eligible sign-in count for that
day and cohort, not just `header_sent`. The coverage percentage uses all evaluated Flow A
sign-ins, including those without a usable correlation ID. A cohort/day with no matched
sign-ins remains visible as `no_matched_outcomes` with a null outcome percentage.

```kusto
let Coverage =
    Matched
    | summarize
        eligible_signins = count(),
        matched_signins = countif(ests_rows > 0)
        by Day, cohort;
let Outcomes =
    Matched
    | where ests_rows > 0
    | summarize outcome_signins = count() by Day, cohort, outcome;
Coverage
| join kind=leftouter Outcomes on Day, cohort
| extend
    outcome = coalesce(outcome, "no_matched_outcomes"),
    outcome_signins = coalesce(outcome_signins, 0),
    outcome_pct = iff(
        matched_signins > 0,
        round(100.0 * outcome_signins / matched_signins, 2),
        real(null)),
    join_coverage_pct = iff(
        eligible_signins > 0,
        round(100.0 * matched_signins / eligible_signins, 2),
        real(null))
| project Day, cohort, outcome, outcome_signins, matched_signins,
    eligible_signins, outcome_pct, join_coverage_pct
| order by Day asc, cohort asc, outcome asc
```

## Query 2: Availability-check p50/p95 latency

The duration is the Common check only; it excludes WebView handoff and eSTS time. Rows with
missing duration remain visible in coverage counts but are not assigned a synthetic zero.

```kusto
let Coverage =
    Matched
    | summarize
        eligible_signins = count(),
        matched_signins = countif(ests_rows > 0)
        by Day, cohort;
let Latencies =
    Matched
    | where ests_rows > 0
    | summarize
        measured_checks = countif(isnotnull(check_ms)),
        p50_check_ms = percentile(check_ms, 50),
        p95_check_ms = percentile(check_ms, 95)
        by Day, cohort;
Coverage
| join kind=leftouter Latencies on Day, cohort
| extend
    measured_checks = coalesce(measured_checks, 0),
    join_coverage_pct = iff(
        eligible_signins > 0,
        round(100.0 * matched_signins / eligible_signins, 2),
        real(null))
| project Day, cohort, eligible_signins, matched_signins, join_coverage_pct,
    measured_checks, p50_check_ms, p95_check_ms
| order by Day asc, cohort asc
```

## Query 3: Sign-in outcomes and p95 overall latency

This classifies the existing interactive span, not the availability outcome. Cancellation
codes follow the Android Broker dashboard convention.

```kusto
let Coverage =
    Matched
    | summarize
        eligible_signins = count(),
        matched_signins = countif(ests_rows > 0)
        by Day, cohort;
let SignInOutcomes =
    Matched
    | where ests_rows > 0
    | extend sign_in_outcome = case(
        sign_in_error in (
            "User cancelled",
            "auth_cancelled_by_sdk",
            "Broker request cancelled",
            "CANCELED")
            or tolower(sign_in_error_message) contains "cancel",
            "cancelled",
        sign_in_status == "OK", "success",
        sign_in_status == "ERROR", "error",
        "other")
    | summarize
        signins = count(),
        p95_overall_latency_ms = percentile(overall_ms, 95)
        by Day, cohort, sign_in_outcome;
Coverage
| join kind=leftouter SignInOutcomes on Day, cohort
| extend
    sign_in_outcome = coalesce(sign_in_outcome, "no_matched_signins"),
    signins = coalesce(signins, 0),
    outcome_pct = iff(
        matched_signins > 0,
        round(100.0 * signins / matched_signins, 2),
        real(null)),
    join_coverage_pct = iff(
        eligible_signins > 0,
        round(100.0 * matched_signins / eligible_signins, 2),
        real(null))
| project Day, cohort, sign_in_outcome, signins, matched_signins,
    eligible_signins, outcome_pct, join_coverage_pct, p95_overall_latency_ms
| order by Day asc, cohort asc, sign_in_outcome asc
```

## Query 4: Daily loop-candidate proxy rate

The candidate numerator is at least two Authenticator approval requests with no approval and
no other MFA completion. The denominator is all matched eligible sign-ins in that cohort.
This is a proxy, not a confirmed cause. The sample `datatable` below is deliberately
synthetic and makes the query executable for denominator/numerator review. Replace it only
with the privacy-approved Authenticator event source and owner-validated field mapping;
the Common availability provider does not expose approval events.

```kusto
let AuthenticatorApprovalFixture = datatable(
    correlation_id: string,
    event_name: string
)
[
    "fixture-candidate", "approval_request",
    "fixture-candidate", "approval_request",
    "fixture-approved", "approval_request",
    "fixture-approved", "approval_request",
    "fixture-approved", "approval",
    "fixture-alternate", "approval_request",
    "fixture-alternate", "approval_request",
    "fixture-alternate", "other_mfa_completion",
    "fixture-single", "approval_request"
];
let ApprovalSummary =
    AuthenticatorApprovalFixture
    | summarize
        approval_requests = countif(event_name == "approval_request"),
        approvals = countif(event_name == "approval"),
        other_mfa_completions = countif(event_name == "other_mfa_completion")
        by correlation_id;
Matched
| where ests_rows > 0
| join kind=leftouter ApprovalSummary on correlation_id
| extend
    approval_requests = coalesce(approval_requests, 0),
    approvals = coalesce(approvals, 0),
    other_mfa_completions = coalesce(other_mfa_completions, 0)
| summarize
    matched_eligible_signins = count(),
    loop_candidates = countif(
        approval_requests >= 2 and approvals == 0 and other_mfa_completions == 0)
    by Day, cohort
| extend loop_candidate_pct =
    round(100.0 * loop_candidates / matched_eligible_signins, 2)
| order by Day asc, cohort asc
```

## Interpretation and release gates

- Retain rows with missing correlation IDs in eligible-sign-in counts; show them as unmatched
  in join coverage rather than counting them as eSTS failures.
- Deduplicate both Common sign-in spans and eSTS requests before calculating rates. Validate
  duplicate IDs and unmatched IDs with controlled fixtures.
- Compare coverage, app version and sampling by cohort. Do not compare raw sampled counts as
  population totals or interpret empty data as zero.
- Query 4 remains a fixture until the approval-event source, schema and privacy boundary are
  approved. Flow B has no telemetry requirement in this work item.
- All four query shapes were exercised against controlled inline fixtures in the sandbox,
  including duplicate and missing correlation IDs, an unmatched-only cohort, a no-data
  denominator, and a known loop-candidate numerator. Verify actual Android span ingestion
  and comparable eSTS join coverage before a production ramp.
