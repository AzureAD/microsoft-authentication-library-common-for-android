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

The existing operation-outcome span event records bounded outcomes when tracing is available. It contains no host, token, authorization response, or user identifier. Correlate these outcomes with interactive-authentication success and error trends in approved host telemetry. Telemetry availability varies by consumer; absence of events does not prove absence of failures. Baselines, rollout cohorts, thresholds, and approvals remain in the linked corp-gated work item rather than this public document.

## Rollout and rollback

1. Before release, verify the paired ON/OFF tests, supported public and sovereign cloud sign-ins, consumer builds, and the monitoring plan with the SDK/release owners.
2. Release the updated Common dependency through the normal consumer release process; review the bounded outcomes and authentication health before broader adoption.
3. Roll back through supported host configuration or a versioned SDK release as appropriate for each consumer. Assign the release operator and timing in the linked work item before production rollout.

## Completion and retirement

Complete only after the owner confirms supported sign-ins, consumer versions, monitoring, and any required release follow-up. Review the flight for retirement after rollout and compatibility evidence are available; preserve its OFF behavior until that decision. Keep sensitive investigation details and operational decisions in the linked work item.

## Evidence and decisions

- [AB#3824049](https://dev.azure.com/IdentityDivision/Engineering/_workitems/edit/3824049) is the restricted source for case-specific evidence, rollout approval, and follow-up decisions.
- The draft PR and CI results provide code and automated-test evidence; they are not production sign-off.
