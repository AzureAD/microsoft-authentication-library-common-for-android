<!-- Copyright (c) Microsoft Corporation. All rights reserved. Licensed under the MIT License. -->

# Browser continuation flight premortem

## Ownership and scope

- Accountable team: Android Auth Client (`androididentity`). Reviewers: Common and consumer release owners.
- `CommonFlight.VALIDATE_SWITCH_BROWSER_ACTION` / `ValidateSwitchBrowserAction`: Kill Switch, default **on**.
- Change: [Common WebView destination handling](../../changelog.txt). Updated hosts supporting browser continuation use their provider or the compiled default.

## Purpose and expected behavior

On applies the shared policy and browser-specific requirements to continuation destinations. Off restores the previous browser action decision only. Existing state checks remain independent.

## Risks and mitigations

| Failure scenario | Expected impact | Detection | Mitigation |
|---|---|---|---|
| A supported action format is not recognized | Sign-in stops at handoff | Compare completion and malformed-action errors by version | Hold distribution and review supported formats with the service owner |
| Return from one browser differs from another | Users restart sign-in | Exercise resume and external handoff across supported browsers | Isolate the affected consumer and pause expansion |

## Production monitoring

Android Auth Client on-call compares consumer sign-in dashboards and the Broker interactive health query in [production monitoring](VALIDATE_CLOUD_TOKEN_ENDPOINT-Premortem.md#production-monitoring) against the previous seven complete UTC days and a stable app version. Expect stable completion and no increase in action errors. Aggregate health alone cannot isolate browser returns or flight cohorts. Confirm both handoff directions on devices; missing signals block expansion.

## Rollout and rollback

1. Common and consumer owners approve paired tests, browser coverage and health limits. Observe internal and then limited consumer builds for at least one full day per stage.
2. Hold on a limit breach. For a reproducible new handoff or resume failure, the release operator sets `ValidateSwitchBrowserAction=false` only in affected configurable cohorts. Confirm the effective setting after the next successful provider refresh and retry both paths.
3. Without a provider, halt distribution and ship a corrected or prior approved build. Recovery depends on consumer uptake; older libraries do not read this key.

## Completion and retirement

Record first adopting builds and confirm stable browser completion with the on default for one release cycle. Android Auth Client reviews retirement next cycle. Remove temporary pins, preserve settings needed by older releases and retain both continuation tests.

## Evidence and decisions

Use the change's PR checks for automated results. Record device coverage, limits, approvals and rollout decisions in the restricted release record before expansion.
