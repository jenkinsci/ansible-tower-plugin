# Maintainer reconciliation — 2026-11-29

## Baseline and scope

- Latest published release: `245.v03f8918b_0a_d2` (`03f8918b0ad2`).
- Reviewed upstream master: `370e04e9bcfa`.
- Release-to-master delta: 14 files, 657 insertions, 45 deletions; merged PRs
  #91 (backoff), #92 (numeric lookup), #93 (installation timeout), #94
  (run-scoped credentials), and #97 (Job DSL binding).
- GitHub issues updated since 2026-11-22: 38 issues, six open. Most activity is
  Jira migration, not newly reported defects. Original creation dates and imported
  discussions must be considered when deciding whether a code change is justified.
- Implementation reconciles the maintainer's open PRs #98, #96, and #95 on top of
  current master. It does not replace already merged fixes or import draft #31.
- No remote issues, PR descriptions, comments, approvals, labels, or merges were changed.

## Decisions and implementation

### HTTP timeouts and ownership (#90, #98)

Installation read timeout remains the default when a step omits its override.
Global Test Connection keeps the editable installation timeout, including unsaved
form values. Empty step fields survive configuration round trips as inherited
values. Defaults remain 10 seconds for connect/acquisition and 30 seconds for read
when no installation value is set. Binding validates the original number before
integer narrowing; fractional and overflowing values cannot silently become 1.

Each connector owns a transient connection pool. Requests detach their response
body before returning, so status errors and unused bodies cannot retain leases.
All controller/authentication requests use the same transport and timeout settings.
Runner operations use try-with-resources; Test Connection and async callers release
both token and transport through `releaseToken()`. A later async handle call can
reopen the client with its retained timeout values. There is no global shared pool
or new runtime dependency. Existing Java signatures and serialized timeout defaults
are retained. Cancellation still runs before final operation cleanup.

The transport reads JSON API responses into memory before returning the public
`HttpResponse`; it is not a streaming download API. Read timeout still measures
inactivity, not total operation duration. Body-read failures now reach the same
unknown-launch-outcome diagnostic as failures before response headers. Launch POSTs
are never retried automatically.

### Sliced and nested workflow output (#68, #79, #96)

The launched resource type owns lifecycle endpoints and UI/async identity. Existing
`submitTemplate()` callers keep their long return value; the runner uses the typed
launch result. Workflow traversal reuses existing job/project/inventory importers.

Import stages copies of cursors, processed-node sets, and exports. A failed call
returns none of its buffered output and restores the previous state, so a retry
replays earlier siblings/pages rather than dropping them. The entry point is
synchronized to avoid overlapping imports committing incompatible cursor snapshots.
Update-event cursors commit after the whole page traversal. Cyclic workflow data
is rejected without committing visited nodes.
Only terminal child states are marked processed; `new`, `waiting`, `pending`, and
`running` nodes remain unread until their output is available.

### Failure text and result compatibility (#60, #95)

Failure text is collected in the existing event parser with no extra HTTP fetches.
It is bounded, deduplicated, and excludes ignored/no_log/censored failures.
Synchronous successful jobs return an empty message. Partial import remains explicit
through `LOG_IMPORT_RESULT`.

`TowerStepResult` retains the Java `Properties` contract. Its read whitelist checks
the receiver type before allowing the Dictionary signature Groovy selects, rather
than granting global access to Dictionary objects. Real sandboxed CPS tests read
the result after a Pipeline suspension without approving signatures. A real
Freestyle publisher verifies EnvInject delivery. The duplicate EnvInject write in
the runner was removed.

### Controller prompt policy (#64)

The plugin sends supplied workflow variables even if the controller prompt flag is
false. It must not silently PATCH a shared workflow template to change controller
policy. A launch response's ignored fields now produce a warning containing only
submitted field names, never their values. The controller-side Tower 3.3 behavior
remains an operational issue; this change does not claim to fix that server.

## Issue disposition

For #80 the original Jira REST record was also inspected: reporter Jose Flores,
2020 description with no error text, no remaining attachments, three attachment-
removal comments and one automated migration notice. The Jenkins Service Account
notice confirms migration; it does not include a runtime diagnostic. Current source
inspection independently reproduced omitted optional Boolean flags failing Freestyle
project operations, and found null legacy Pipeline `importTowerLogs` conversion.
These paths now use the same safe defaults as the job builder and have real Job DSL
and CPS execution coverage. This evidence supports those fixes, not a claim that the
unrecorded original #80 failure has been identified or resolved.

“Existing” means the relevant implementation was found in the reviewed release or
master. It does not claim that every historical controller deployment was reproduced.
Closed issues are not automatically reopened or reclassified merely because Jira
import updated their timestamps.

| Issue | Upstream state | Disposition / evidence |
| --- | --- | --- |
| #90 | Open | Local timeout/fallback/transport fixes; polling and lookup fixes already in master. Form, binding, auth, pool-wait and non-retried launch tests. |
| #89 | Closed | Keep #97: constructor/setter/default compatibility and actual Job DSL generation/execution tests. Draft #31 is superseded. |
| #88 | Closed | Existing legacy/AAP API and gateway token routing. Retained route/auth regressions; no live AAP certification claimed. |
| #87 | Closed | Existing long event IDs/cursors; no new narrowing introduced. |
| #86 | Closed | Existing explicit UTF-8 JSON encoding and regression test retained. |
| #85 | Closed | Existing workflow UI URL mapping and tests retained. |
| #83 | Closed | Existing extra-vars/YAML input path; historical usage question, no new defect evidence. |
| #82 | Closed | Existing workspace-relative extra-vars file expansion; historical usage question, no new defect evidence. |
| #81 | Closed | Keep #94 and run-scoped credential resolution/permission tests. |
| #80 | Open | Original Jira also inspected; no diagnostic/attachments remain. Related null/default defects in legacy Pipeline and generated project builders are reproduced and fixed, but cannot be asserted to be the original report. |
| #79 | Open | Local nested/sliced workflow fix with failed-sibling/page retries, deduplication and cycle guards. |
| #78 | Closed | Existing Freestyle project credential override; #94 ensures all operations resolve in the run context. |
| #77 | Closed | Existing independent status/log retry scheduling; keep #91 slow-failure backoff guards. |
| #76 | Closed | Existing environment expansion of SCM branch before launch. |
| #74 | Closed | Existing credential list parsing and modern `credentials` payload. No controller policy bypass added. |
| #73 | Closed | Existing credential lookup and modern launch payload; related credential regression coverage retained. |
| #72 | Closed | Same credential-version boundary; retain legacy and modern paths. |
| #71 | Closed | Existing cancellation; operation cleanup now also runs after interruption. Live controller cancellation is not reproduced. |
| #70 | Closed | Existing async handles; retain typed sliced handle and timeout serialization coverage. |
| #69 | Closed | Existing export path retained, duplicate EnvInject write removed. New test proves Freestyle post-build failure variable, not every historical Pipeline env-scoping scenario. |
| #68 | Open | Local sliced launch resource/lifecycle/output fix; same regression suite as #79. |
| #67 | Closed | Existing credentials select control retained. Configuration round trips run; historical Add-button interaction is not re-certified against an old Jenkins UI. |
| #66 | Closed | Runner returns controller job failure; actual failed job/Pipeline/Freestyle tests retained and extended. |
| #65 | Closed | Existing modern credentials array encoding and payload test retained. |
| #64 | Open | Controller prompt policy remains external; guarded launch payload and sanitized ignored-field warning, with operational documentation. No implicit template mutation. |
| #63 | Closed | Existing legacy `Token` versus OAuth `Bearer` handling retained; legacy/gateway authentication fixtures checked. |
| #62 | Closed | Existing Tower credential name/ID lookup, distinct from Jenkins authentication credentials. |
| #61 | Closed | Historical compatibility metadata issue; no minimum-version migration added in this work. |
| #60 | Open | Local bounded failure-text feature plus real CPS sandbox and Freestyle post-build consumers. |
| #59 | Closed | Existing template-ID help resource/reference retained. |
| #58 | Closed | Existing OAuth support and legacy fallback retained; gateway never falls back to component auth. |
| #57 | Closed | Existing supplied variables preserved in launch payload; controller policy diagnostic now covered by #64 test. |
| #56 | Closed | Existing temporary auth token reuse retained; HTTP connections now reused within the operation as well. |
| #55 | Closed | Existing API-mode-aware Test Connection retained, including installation timeout. No missing historical wiki reproduction invented. |
| #54 | Closed | Historical 400 response with insufficient original payload; do not infer a new implementation requirement. |
| #53 | Closed | Existing debug configuration and structured logger retained; no request secrets added to diagnostics. |
| #52 | Closed | Existing project/inventory update type-specific links and tests retained. |
| #51 | Closed | Existing `job_tags` payload retained; ignored prompt-controlled fields now produce names-only diagnostics. |

## Verification and delivery

Run with JDK 21 and Maven 3.9.11 using the repository's `clean verify` lifecycle.
Test-only workflow dependencies support real CPS execution; the runtime dependency
and Jenkins baseline are unchanged. The local environment required fontconfig and
fonts for HtmlUnit, supplied outside the repository without disabling assertions.

Important regressions: `PerStepTimeoutTest`, `TowerInstallationTest`,
`HttpClientLifecycleTest`, `WorkflowRetryTest`, `SlicedJobTest`,
`WorkflowPendingTest`,
`SlicedLaunchRunnerTest`, `JobFailureMessageTest`, `WorkflowLaunchPolicyTest`,
`LogModeBindingTest`, `RunCredentialsTest`, and `JobPollingCoordinatorTest`.

Workflow retry first failed on the imported PR implementation, then passed after
state rollback. The CPS consumer similarly exposed the Dictionary signature before
the receiver-scoped permission fix. Final complete build results are recorded in
the accompanying maintainer report; targeted successes alone are not approval.

The local commits are split by responsibility. Before remote PR updates, the
timeout and HTTP lifecycle changes should be reviewed together; #96 owns traversal
and #95 consumes imported events. Recheck the combined branch after any revision.
Keep #64 and #80 open unless their external requirements are resolved. Closing #31
as superseded and publishing any PR updates still require explicit authorization.

No live AWX/Tower/AAP, OpenShift load test, old-to-new running-controller upgrade,
or private Red Hat support case was used. Async timeout serialization is covered;
this is not a claim that all historical async credential/restart scenarios work.
