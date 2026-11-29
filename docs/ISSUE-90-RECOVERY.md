# Issue #90: adaptive HTTP recovery and execution evidence

Baseline: master `370e04e9bcfa040e0340e073aaabdfeb87e85c8f`.
Released comparison: `245.v03f8918b_0a_d2` / `03f8918b0ad239baeea3a8b41158f7586ac5b0fa`.
This branch is independent of PR #99. It transfers the compatible timeout value object,
step binding, scoped Pipeline result reads and HTTP ownership changes, without importing
workflow log traversal or task-failure-message features. GET log policy is outside scope.

## Requirements and implementation evidence

| Requirement | Verification |
| --- | --- |
| Recover temporary lookup failure before stopping a Pipeline | AdaptiveExecutionTest: ten-step sequence with a first lookup 503 at step five |
| Keep confirmed AAP failure distinct from missing result | Terminal failure, NOT_LAUNCHED and UNKNOWN result tests |
| Monitor the accepted execution without another launch | Known-ID status recovery and project-sync recovery tests count POSTs |
| Reconcile accepted response identity without its JSON ID | Location fallback test; wrong-origin/resource rejection tests |
| Avoid multiplying the timeout by retry count | Monotonic budget tests, slow-body and slow-drip HTTP fixtures |
| Honor backpressure and bound retries | Jitter growth and Retry-After seconds/date/overflow tests |
| Stop on user cancellation | In-flight interruption test and scoped cancellation deadline |
| Cancel an accepted execution when status I/O or retry sleep is interrupted | InterruptedExecutionTest: job, workflow and project sync; exact cancel POST count, restored interrupt flag, cancellation rejection/deadline |
| Retain cancellation ownership while accepted identity becomes a handle | AcceptedExecutionLifecycleTest: interrupted launch bodies/first reads for jobs, workflows and syncs, including async launch handoff |
| Bound cancellation and OAuth cleanup by one deadline | CancellationCleanupTest: username/password, slow DELETE, delayed cancel and exhausted budget; HttpClientLifecycleTest: legacy/Gateway cleanup failure closes the pool without another DELETE |
| Keep unreadable accepted mutations distinct from requests never dispatched | MutationResponseTest: truncated/malformed chunked launch/sync responses; AdaptiveTransportTest: interruption before dispatch versus during an accepted response |
| Preserve existing defaults and overrides | Per-step binding, config round trips, installation and serialization tests |
| Close HTTP resources on error/success | Real pool lease, response-body failure, reopen and constructor-failure tests |

## Design decisions

The request deadline replaces the count of five retries as the primary recovery bound.
Every managed read attempt, authentication request and retry wait shares its budget.
Healthy polling starts a new logical read; it does not use up a playbook runtime budget.
The polling coordinator does not retry an already-exhausted transport budget. Library
retries are disabled for managed reads and mutations. Existing legacy HEAD/log reads
retain their library behavior inside the transport deadline; no log retry/parser/cursor
feature is added.

The client cannot distinguish a launch never received by AAP from one still queued
when no response identity exists. No inferred exactly-once guarantee, automatic POST
repetition, latest-job matching or hidden template PATCH is introduced. Native AAP
idempotency remains unverified and unused.

A trusted Created/Accepted Location retains the execution ID without a confirmation GET
before the handle is created, including when body reception is interrupted. Monitoring
that accepted execution is a subsequent read operation, not a repeat launch. Project sync
loads missing related metadata on first use, after its handle exists. Location is constrained to the configured origin and expected
resource family; redirects are not followed. Gateway header behavior must still be
verified on the particular deployment before claiming universal AAP compatibility.

Existing strict Pipeline behavior remains the default. The new metadata explains an
adapter failure without fabricating an AAP terminal result. A non-throwing caller must
explicitly handle UNKNOWN/NOT_LAUNCHED instead of assuming success.

Interruption during accepted-job monitoring triggers best-effort remote cancellation,
including when HTTP aborts or retry sleep surface as AnsibleTowerException. The runner
temporarily clears the interrupt flag for cancellation's separate bounded request window
and restores both the flag and INTERRUPTED metadata even if cancellation fails. A cancel
acknowledgement still does not establish a terminal canceled execution status.
The same ownership applies between launch acceptance and async handoff. The connector
owns cancel and OAuth deletion in one window of at most ten seconds; cleanup uses only
the remaining time and skips remote I/O after expiry/interruption. It always closes local
transport and discards local temporary-token state, so another close cannot restart DELETE.

Mutation certainty is recorded at the transport boundary, independently of retry
classification. Missing responses and unreadable accepted bodies, including malformed
chunk framing, remain UNKNOWN without a repeat POST. A received 4xx rejection or an
interruption before dispatch does not assert that a launch was sent.

## Verification provenance

Before implementation, the five initial functional probes on master produced two
assertion failures and one error: transient lookup stopped the sequence, suppressing
exceptions hid the missing launch, and Location identity was ignored. The matching
regressions passed after implementation. Additional tests cover budgets, I/O and outcomes.
Tests that previously expected an exact five-retry count now verify that the coordinator
does not add retries after HTTP recovery is exhausted. Per-attempt timeout tests supply
an explicit short request budget so they test their intended layer without waiting for
the normal recovery window. Assertions and CI gates are not disabled.

The opt-in live test uses a real controller with a harmless Hello World template from
ansible/ansible-tower-samples, launched by an isolated Jenkins test harness. Credentials,
internal URLs and raw live logs are not stored in this repository. The existing external
Jenkins installation remains on the released plugin; it is not upgraded or restarted.
Timeout/overload reproduction uses local fixtures, not the real controller.

JDK 21 / Maven 3.9.11 are used locally; repository CI also includes JDK 25. Live Controller
version observed during the smoke test: 4.8.12. A separate harmless live launch returned
201 with a same-origin jobs Location, and its execution finished successful. This confirms
the header on the observed job endpoint, not every workflow/sliced/Gateway version.
A successful smoke test does not establish
that queue saturation is resolved, that every AAP 2.6 Gateway preserves Location, or that
restart-safe async authentication has been implemented.
