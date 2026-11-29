# Remaining issue reconciliation — 2026-11-29

## Baseline and scope

Current master is `fc016b14af71e53d399c7980ed7b8d1549d03e65`, including #100.
This integration combines the remaining functionality from #99 (`5aa0342`) with
that baseline. It preserves #100's HTTP deadlines, safe-read retry ownership,
accepted execution identity, interruption/cancellation behavior and shared cleanup
budget. There is no new runtime dependency or Jenkins baseline change.

The implementation reuses the connector's existing event parsers, the runner's
single EnvInject publication, and the sandbox-readable `TowerStepResult` from
#100. It does not introduce a second transport or result abstraction.

## Requirements and evidence

| Requirement | Implementation and regression coverage |
| --- | --- |
| #68 / #79: sliced and nested workflow output | Follow executed child resource types recursively; `SlicedJobTest`, `SlicedLaunchRunnerTest` |
| Retain output after a later child/page fails | Stage cursors, processed nodes and exports; restore state on failure and commit after complete traversal; `WorkflowRetryTest` |
| Preserve existing Java/async export views | Commit into the original exported map; `WorkflowRetryTest` |
| Wait for children that have not finished | Process only terminal statuses; `WorkflowPendingTest` |
| Reject workflow cycles without consuming output | Ancestor detection with rollback; `WorkflowRetryTest` |
| #60: return failed task text | Collect bounded, deduplicated stderr/message/stdout during event parsing; `JobFailureMessageTest` |
| Exclude ignored and confidential failures | Ignore ignored/no_log/censored results; `JobFailureMessageTest` |
| Deliver results to actual consumers | CPS sandbox reads after suspension and Freestyle post-build EnvInject reads; `JobFailureMessageTest` |
| Keep failure metadata authoritative | Captured fields overwrite colliding controller exports before EnvInject publication; `JobFailureMessageTest` |
| Omitted project-operation flags and null legacy log flags | Null-safe conversion at existing binding/execution boundaries; `PerStepTimeoutTest`, `LogModeBindingTest` |
| #64: preserve variables and explain ignored overrides | Send supplied extra_vars; warn with ignored field names only; no implicit template PATCH; `WorkflowLaunchPolicyTest` |

## Outstanding external issues

#64 describes Tower 3.3 resetting `ask_variables_on_launch` after workflow edits.
The plugin sends supplied variables and now reports ignored field names, but
cannot override controller prompt policy in the launch payload. Verify the workflow
prompt setting after edits or upgrade the affected controller. This integration
does not claim that the server-side behavior is fixed.

#80 has no surviving exception, reproduction, attachment or version information.
The independently reproduced null/default defects are covered here; they cannot
be identified as the original report's cause. Keep #80 open pending a sanitized
configuration, actual error and Jenkins/plugin/controller versions.

#31 and #98 were closed as superseded by merged #97 and #100. #95 and #96 can be
closed as superseded by #99 once the consolidated implementation is published and
verified. #60, #68 and #79 remain open until their implementation is merged.

## Verification

Use JDK 21 and the repository's Maven `clean verify` lifecycle. The combined suite
must include the existing accepted-handle, HTTP budget, interruption and
cancellation-cleanup regressions from #100 as well as the cases above. Preserve
all assertions and CI gates. Record exact revision and results in the PR.

Baseline probes run the unchanged `WorkflowRetryTest` and `WorkflowPendingTest`
against master sources in a temporary directory, to distinguish missing baseline
behavior from integration regressions.

No live AAP/OpenShift load test or production Jenkins modification is performed.
Local HTTP fixtures do not certify every historical controller or restart scenario.
Event import remains best effort and `LOG_IMPORT_RESULT` describes partial import;
disabled or partial import can leave failure text empty or incomplete. The failure
message is limited to 16,384 characters. Synchronous successful jobs return an empty
failure message. Async callers import events before reading their captured message.
