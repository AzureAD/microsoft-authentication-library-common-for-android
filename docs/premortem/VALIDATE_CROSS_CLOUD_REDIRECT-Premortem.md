<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Cross-cloud redirect flight premortem

## Ownership and scope

- Accountable team: Android Auth Client (`androididentity`). Reviewers: Common and consumer release owners.
- `CommonFlight.VALIDATE_CROSS_CLOUD_REDIRECT` / `ValidateCrossCloudRedirect`: Kill Switch, default **on**.
- Change: [Common WebView destination handling](../../changelog.txt). Affects updated embedded sign-in hosts with cloud transitions. Hosts without a provider use the code default.

## Purpose and expected behavior

Where the host already supports cross-cloud redirects, the destination is selected by validated cloud host. On applies the shared policy to that destination: if it does not pass, the page still loads but without credential headers. Off restores prior cross-cloud handling only. Same-cloud navigation should not gain a new transition.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|---|---|---|---|
| A supported cloud transition no longer completes | Repeated prompts or sign-in failures | Compare supported cloud pairs on candidate and stable builds | Pause the affected ring and check cloud metadata |
| Routing and continuation disagree | Additional navigation or abandoned sign-in | Exercise both directions and a same-cloud control | Check version and effective configuration before resuming |

## Production monitoring

Android Auth Client on-call compares interactive completion and repeat prompts by consumer and version to a stable build and the prior seven complete UTC days. Use the interactive health query in [production monitoring](VALIDATE_CLOUD_TOKEN_ENDPOINT-Premortem.md#production-monitoring) for Broker and the host's sign-in dashboard elsewhere. Expect no regression. Aggregates can hide low-volume cloud pairs and do not attribute flight state. Require explicit test passes on supported pairs; missing traffic is not a pass.

## Rollout and rollback

1. Common and consumer owners approve the cloud matrix, paired test results and health limits. Observe internal builds then a limited ring for at least one complete day each, extending for sparse cohorts.
2. Pause for a limit breach. On confirmed loss of a supported transition or new repeat prompts, the release operator sets `ValidateCrossCloudRedirect=false` for affected configurable hosts only. Allow until the next successful provider refresh, then verify the effective value and retest both directions.
3. For compiled defaults, stop widening and use a corrected or prior approved build; recovery depends on adoption. Older builds without the key are unaffected.

## Completion and retirement

Record first adopting versions and confirm the on default after a stable release cycle. Android Auth Client reviews removal with release owners next cycle. Clear temporary test pins, preserve older supported builds' settings and retain transition regression tests.

## Evidence and decisions

Use the change's PR checks for automated results. Record cloud matrix outcomes, limits, approvals and operator decisions in the restricted release record before expansion.
