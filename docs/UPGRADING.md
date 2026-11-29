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

## Force Trust Cert

**Force Trust Cert (insecure)** restores the original `towerTrustCert` installation
setting for Tower, AWX and AAP HTTPS endpoints, whether the URL uses a DNS name or
IP address. When enabled, it skips certificate-chain and hostname verification,
including rejection of self-signed, untrusted, expired and hostname-mismatched
certificates. The policy covers Test Connection, authentication, launch, polling,
event reads, cancellation and token cleanup for that installation only.
An attacker who can intercept the connection can impersonate the server and obtain
credentials or alter responses.

The default for a new installation is **off**. Prefer adding the server CA to the
Jenkins JVM truststore and using a valid certificate whose Subject Alternative Name
matches the endpoint's DNS name or IP address.

**Upgrade behavior:** #48 disabled and then removed the old checkbox while retaining
its saved XML field. This release restores that field's original meaning:
`towerTrustCert: true` disables verification again, and `false` keeps verification
enabled. Review **Manage Jenkins → System → Ansible Tower → Force Trust Cert**
before running jobs after upgrade, including settings saved before #48. No new
configuration field or Pipeline parameter is required. Existing Java constructor
arguments and `setTrustAllCerts` also regain their original effect.

This option does not enable redirects, weaker TLS protocols/ciphers, or encryption
for plain HTTP. An HTTP-to-HTTPS redirect can still produce a 302 failure: configure
the HTTPS endpoint directly. Test Connection reports a warning when a connection
succeeds with Force Trust Cert enabled.
