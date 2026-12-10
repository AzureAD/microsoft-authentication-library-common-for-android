<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Cloud endpoint validation flight premortem

## Ownership and scope

- **Owner:** cesaracosta
- **Reviewers:** Android Auth SDK and release owners before rollout
- **Flight:** `CommonFlight.VALIDATE_CLOUD_TOKEN_ENDPOINT`
- **ECS key:** `ValidateCloudTokenEndpoint`
- **Type:** Kill switch
- **Code default:** On
- **Consumers:** Common4j token acquisition through MSAL and Broker; consuming applications must take an updated library version to receive the change.
- **Work item and private decisions:** [AB#3824049](https://dev.azure.com/IdentityDivision/Engineering/_workitems/edit/3824049)

## Purpose and expected behavior

When enabled, cloud-specific endpoint selection uses validated cloud metadata. When disabled, the existing selection behavior is unchanged. An absent cloud hint retains the configured endpoint.

## Risks and mitigations

| Risk | Impact | Detection | Mitigation |
|---|---|---|---|
| A valid cloud alias has not been discovered | Interactive authentication may fail | Compare bounded validation outcomes and authentication failures with the established baseline | Validate supported cloud scenarios before release; correct metadata or pause the affected rollout |
| A consumer uses a nonstandard endpoint configuration | Endpoint selection behavior may change | Compare supported-configuration tests and authentication error trends | Confirm supported configurations with owners; use the approved release rollback if necessary |
| Cloud metadata is unavailable | Authentication may fail or take longer | Review bounded metadata-unavailable outcomes and operation failures where telemetry is enabled | Investigate discovery availability; use the approved rollback path if the change causes a regression |
| A consuming app has not taken the updated dependency | Behavior and monitoring differ across versions | Check released dependency versions and consumer build results | Coordinate SDK and app updates; do not treat an unreleased source change as deployed |

## Production monitoring

The `CloudEndpointSelection` span event records only `allowed`, `rejected`, or `metadata_unavailable` when tracing is available. It contains no host, token, authorization response, or user identifier. The Broker span exporter flattens the event's `operation_outcome` attribute as `event_CloudEndpointSelectionoperation_outcome` on the parent span row; the unprefixed `operation_outcome` column is a different attribute. Run these read-only queries in the approved Android Broker telemetry database. Other consumers need their own telemetry validation.

First confirm that ingestion exposes the event property. An empty result means the field is not yet present, **not** that no requests failed:

```kql
android_spans
| getschema
| where ColumnName == "event_CloudEndpointSelectionoperation_outcome"
| project ColumnName, DataType
```

Once an updated consumer has emitted a known event and the field is available, count the observed outcomes by hour and Broker version:

```kql
android_spans
| where EventInfo_Time >= ago(6h)
| extend cloud_outcome = tostring(column_ifexists(
    "event_CloudEndpointSelectionoperation_outcome", ""))
| where cloud_outcome in ("allowed", "rejected", "metadata_unavailable")
| summarize observed = count() by hour = bin(EventInfo_Time, 1h),
          cloud_outcome, broker_version
| order by hour asc
```

**Illustrative rows only (fabricated, not production measurements):**

| hour (UTC) | cloud_outcome | broker_version | observed |
|---|---|---|---:|
| 2099-01-01 12:00 | allowed | example-version | 4 |
| 2099-01-01 12:00 | rejected | example-version | 1 |
| 2099-01-01 12:00 | metadata_unavailable | example-version | 2 |

Compare authentication health within the **same** emitting app and Broker-version cohort, using completed UTC days from the existing aggregated views:

```kql
let start = startofday(ago(7d));
let finish = startofday(now());
let all = InteractiveAuthStatsAllRequests
    | where EventInfo_Time >= start and EventInfo_Time < finish
    | summarize attempts = sum(countRequests) by day = EventInfo_Time,
              broker_version, active_broker_package_name;
let ok = InteractiveAuthStatsRequestsWithoutError
    | where EventInfo_Time >= start and EventInfo_Time < finish
    | summarize ok_spans = sum(countRequests) by day = EventInfo_Time,
              broker_version, active_broker_package_name;
all
| join kind=leftouter ok on day, broker_version, active_broker_package_name
| extend ok_spans = coalesce(ok_spans, tolong(0))
| project day, broker_version, active_broker_package_name, attempts,
          ok_span_pct = round(100.0 * ok_spans / attempts, 2)
| order by day asc, broker_version asc
```

**Illustrative row only (fabricated):** `day=2099-01-01`, `broker_version=example-version`, `active_broker_package_name=example-app`, `attempts=100`, `ok_span_pct=95.0`. This is a sampled-span diagnostic, not a sign-in success rate or an approved threshold. Match the released Common dependency to the consumer version before comparing cohorts. Outcome events do not establish flight-OFF population or coverage of all SDK consumers; zero events do not prove that validation ran or that sign-in is healthy. Baselines, rollout cohorts, thresholds, and approvals remain in the linked corp-gated work item rather than this public document.

## Rollout and rollback

1. Before release, verify the paired ON/OFF tests, supported public and sovereign cloud sign-ins, consumer builds, and the monitoring plan with the SDK/release owners.
2. Release the updated Common dependency through the normal consumer release process; review the bounded outcomes and authentication health before broader adoption.
3. Roll back through supported host configuration or a versioned SDK release as appropriate for each consumer. Assign the release operator and timing in the linked work item before production rollout.

## Completion and retirement

Complete only after the owner confirms supported sign-ins, consumer versions, monitoring, and any required release follow-up. Review the flight for retirement after rollout and compatibility evidence are available; preserve its OFF behavior until that decision. Keep sensitive investigation details and operational decisions in the linked work item.

## Evidence and decisions

- [AB#3824049](https://dev.azure.com/IdentityDivision/Engineering/_workitems/edit/3824049) is the restricted source for case-specific evidence, rollout approval, and follow-up decisions.
- The PR and CI results provide code and automated-test evidence; they are not production sign-off.
