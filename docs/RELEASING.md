# Automatic releases and release notes

## Actual release path

`.github/workflows/cd.yaml` delegates to Jenkins' reusable `maven-cd.yml@v1`.
A completed check run requests validation; manual workflow dispatch can also run it.
The reusable workflow:

1. Verifies CI status using `verify-ci-status-action`: on a check-run event, the
   check must be the successful completed Jenkins check for the workflow commit
   SHA (the default-branch commit), rather than a different PR head.
2. Runs Release Drafter (currently pinned upstream to v7.7.0) with the draft name,
   tag and version set to `next`.
3. Checks the generated draft for a user-facing category. Documentation,
   maintenance, tests, dependencies and Other changes alone normally do not trigger
   an automatic release.
4. If validation allows release, `jenkins-maven-cd-action` runs Maven with
   `-Dset.changelist`, deploys the artifacts, obtains the Maven version, creates
   the version tag and publishes the existing `next` draft under that version.

`.mvn/maven.config` sets the Git changelist format to `%d.v%s`; the Maven
extension derives the version from Git when CD sets `set.changelist`.
The Maven-generated version/tag is authoritative. Do not hardcode a future version
or `next` in the body: publishing renames the draft but does not rewrite its body.
Do not run `workflow_dispatch` with `validate_only: false` merely to preview notes;
that requests a release. Use **validate_only: true** for draft-only validation.
The workflow has not been changed to bypass CI or to publish from pull requests.

## Where the notes come from

Release Drafter lists merged PR titles/numbers/authors since the previous published
release. It does not use PR descriptions, local Markdown changelogs, or commit
messages as a substitute for those entries. Before this configuration was added,
this repo inherited `jenkinsci/.github`'s config. Unlabelled runtime PRs since 245
were all under Other changes, so successful CD validation repeatedly returned
`INTERESTING_CATEGORY=false` and skipped deployment.

`.github/release-drafter.yml` extends the organization defaults, preserving their
replacers and exclusion labels. It makes label categories exclusive and adds
**Runtime changes** for otherwise-unclassified `src/main/**` changes before the
Other changes fallback. This keeps unlabelled runtime fixes/features eligible for
release without claiming they are all bug fixes. Explicit labels still take
precedence; `skip-changelog`, `no-changelog`, `reverted`, and `invalid` remain excluded.
Documentation-only changes do not become runtime changes.

Use meaningful PR titles and appropriate labels (`bug`, `enhancement`, `breaking`,
`documentation`, `maintenance`, etc.). Put migration details in `UPGRADING.md` and
link it from the generated notes. Do not leave a one-release feature summary in the
permanent template: that would incorrectly repeat it in every later release.

## Preview changes to the release configuration

`.github/workflows/release-notes-preview.yml` runs the same pinned Release Drafter
on pull requests that change the notes configuration or upgrade/release guides.
It uses the PR checkout for configuration and master for the merged-PR range, with
`dry-run: true`, `publish: false`, and a read-only token. The generated body is
shown in the job summary; the candidate PR itself is not listed until it merges.
The job also exercises classification, label precedence, exclusion labels and CD
eligibility against the pinned upstream parser/categorizer. No plugin runtime
dependency or Maven release gate is changed.
This job does not update the live draft, create tags, or call Maven deployment.

## Inspect before publication

```sh
gh release list -R jenkinsci/ansible-tower-plugin
gh api repos/jenkinsci/ansible-tower-plugin/releases \
  --jq '.[] | select(.draft) | {id,name,tag_name,body}'
gh run list -R jenkinsci/ansible-tower-plugin --workflow cd
```

A draft `next` may have no real Git tag; looking it up through the releases-by-tag
API can return 404. Inspect drafts through the release list instead. Check that the
draft contains exactly the intended merged PRs after the previous published tag,
that category selection is appropriate, and that no unreleased feature is claimed.
Manual edits to the draft may be replaced by the next Release Drafter run; put
persistent wording in the configuration/upgrade guide instead.

Validation-only runs can update the draft but do not deploy artifacts or publish a
tag. They are still writes to GitHub; local dry-run previews do not update it.
