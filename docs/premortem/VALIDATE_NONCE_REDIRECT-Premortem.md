<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Nonce redirect flight premortem

## Ownership and scope

- Accountable team: Android Auth Client (`androididentity`). Reviewers: Common and consumer release owners.
- `CommonFlight.VALIDATE_NONCE_REDIRECT` / `ValidateNonceRedirect`: Kill Switch, default **on**.
- Change: [Common WebView destination handling](../../changelog.txt). Applies to updated embedded sign-in hosts. Configurable hosts read their provider; others use the library default.

## Purpose and expected behavior

On uses the shared destination policy within the existing nonce check. Off restores the previous nonce decision without changing cross-cloud or browser continuation settings. Confirm that the host enables the existing nonce check before comparing cohorts.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|---|---|---|---|
| A supported cloud alias is unavailable during setup | Additional prompts | Compare cold and warm starts | Check metadata readiness and pause adoption |
| A host has stale configuration | Recovery varies by app version | Check effective settings after refresh | Verify provider propagation before resuming |

## Production monitoring

Android Auth Client on-call compares completed UTC days by app and version against the prior seven days and a stable build. Use the interactive health query in [production monitoring](VALIDATE_CLOUD_TOKEN_ENDPOINT-Premortem.md#production-monitoring) for Broker and consumer dashboards for other apps. Expect stable completion and prompt counts. Aggregates cannot identify a particular handler or prove exposure. Verify a representative nonce flow separately. Missing data blocks expansion.

## Rollout and rollback

1. Common and consumer owners review paired tests, public and sovereign cloud sign-in, and record approved health limits before release. Start with internal builds, then a limited consumer ring. Observe at least one complete day in each before widening.
2. Hold for any agreed limit breach. Roll back for a confirmed new prompt loop or reproducible completion regression. The release operator sets `ValidateNonceRedirect=false` only for affected configurable cohorts. Expect the next successful provider refresh, not immediate effect. Verify the effective setting and repeat sign-in.
3. For fixed-default hosts pause distribution and use a corrected or prior approved build; recovery depends on uptake. Older libraries do not read this key.

## Completion and retirement

Release owners record the first adopting versions, verify stable health through a full release cycle and confirm the on default. Review continued need next cycle with Android Auth Client. Remove temporary test pins after validation, retain automated coverage and preserve overrides needed by supported older builds.

## Evidence and decisions

Use the change's PR checks for automated results. Record device results, approval, thresholds and rollback decisions in the restricted release record before expansion.
