# Upgrade guide

## Upgrading from 245.v03f8918b_0a_d2

The first release containing the changes below includes the merged PRs listed
here. GitHub release notes identify which PRs belong to each published version;
`master` and a draft release named `next` are not published plugin versions.

- **HTTP recovery and timeouts (#91, #92, #93, #100):** safe metadata/status reads
  recover within a per-call request budget, including authentication, response-body
  reads and retry waits. Connect/pool defaults remain 10 seconds and read timeout
  remains 30 seconds. Request budget defaults to the larger of 120 seconds and the
  effective read timeout. This is not a playbook runtime limit. For a controller
  whose launch response can take 69 seconds, set both read timeout and request
  budget to at least 120 seconds.
- **Uncertain launches (#100):** launch/sync POSTs are not automatically repeated.
  An accepted ID or a validated same-origin Location preserves the handle. If the
  outcome cannot be confirmed, inspect `OPERATION_STATE` and `ERROR_TYPE`; a missing
  `JOB_RESULT` or `SYNC_RESULT` is not success. Wrapping the entire launch step in
  Jenkins `retry` can still create another execution after an uncertain outcome.
- **Interruption (#104):** Pipeline timeout and user-abort retain `ABORTED` and
  prevent normal downstream execution even with `throwExceptionWhenFail: false`.
  Remote cancellation is best effort; its acknowledgement is not proof of a terminal
  canceled status. Cancellation and temporary-token cleanup share a bounded window.
- **Workflow output and failed-task text (#99, #104):** nested/sliced workflow
  traversal retains unread output across failed imports. `JOB_FAILURE_MESSAGE`,
  optional EnvInject `TOWER_JOB_FAILURE_MESSAGE`, and async `getFailureMessage()`
  expose bounded task failure text. Event import must be enabled; partial import
  can leave text empty/incomplete. Ignored/no_log/censored events are excluded.
- **Pipeline result access (#100):** plugin results remain Properties-compatible
  and support sandbox reads without a global approval for Dictionary access.
- **Credentials (#94):** private user credentials must be selected through a
  Credentials Parameter and resolved in the build context. Ordinary string
  parameters or fixed private credential IDs do not grant access to a user's store.
- **Job DSL (#97, #99):** Freestyle `importTowerLogs` accepts Boolean values or
  `false`, `true`, `vars`, and `full` strings. Omitted values default safely. Pipeline
  string modes still use `towerLogLevel`.

Jenkins baseline and runtime dependencies were not raised by these changes.
Restart/resume recovery of active operations is not guaranteed. Test an upgrade
using representative jobs on a staging controller before replacing the plugin.

## Force Trust Cert for legacy HTTPS endpoints

**Force Trust Cert (insecure)** is an installation-level opt-in for legacy Tower
endpoints accessed by IP or using untrusted certificates. It skips both certificate
chain and hostname verification for that installation's connections, including
Test Connection, authentication, launch, polling and cancellation/token cleanup.
An attacker who can intercept the connection can impersonate the server and obtain
credentials or alter responses.

The default is **off**. Prefer a trusted certificate whose Subject Alternative Name
contains the endpoint's IP address or use its matching DNS name.

The old checkbox was removed by #48. Its deprecated `towerTrustCert` XML field and
Java constructor arguments remain compatibility shims and do not activate this
exception. To opt in after upgrading, an administrator must explicitly enable the
restored checkbox and save the installation. The new stored field is
`skipTlsVerification`; it is not a Pipeline step parameter.

This option does not enable redirects, weaker TLS protocols/ciphers, or encryption
for plain HTTP. An HTTP-to-HTTPS redirect can still produce a 302 failure: configure
the HTTPS endpoint directly. Test Connection reports a warning when a connection
succeeds with Force Trust Cert enabled.
