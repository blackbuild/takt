# Recover from Takt lifecycle errors

Takt checks Git history during plugin application. Use the first Takt error from the Gradle or IDE log and run
these read-only Git commands in the affected checkout. They work even when `help`, tests, and IDE import fail.

## Check the checkout and CI evidence

```sh
git rev-parse --is-shallow-repository
git rev-list --parents -n 1 HEAD
git symbolic-ref --quiet --short HEAD
git for-each-ref --format='%(refname) %(objectname) %(symref)' refs/heads/ refs/remotes/
```

`git symbolic-ref` exits with status 1 for detached HEAD. A shallow checkout needs complete history and the
required tags and branch refs. Compare the recorded HEAD, parents, branch refs, and CI event fields with the
[checkout rules](version-plugin-lifecycle.md#checkout-context-and-gradle-surface). Check the configured primary
branch and any `referenceBranch` assertion. In GitHub Actions, distinguish a branch push, a PR merge checkout,
and a deliberate PR source checkout. In Git-only mode, use a direct local branch ref where required.
`-Ptakt.version.ci=off` selects Git-only context for diagnosis. Lifecycle checks still apply and release
authorization still belongs to the repository owner.

## Locate the failing tag and rule

Substitute the tag named in the error. The second command resolves nested annotated tags as well as direct tags.

```sh
ref=refs/tags/v1.9.0
git cat-file -t "$ref"
git rev-parse --verify "${ref}^{commit}"
git rev-parse --verify 'refs/tags/version-policy/1^{commit}'
```

Object type `tag` indicates an annotated tag. Type `commit` indicates a lightweight tag. A ref that exists but
fails `^{commit}` cannot be placed on a commit path. Apply the same type check to `version-policy/1` if it exists.

```sh
tip=HEAD
git log --first-parent --reverse --decorate=short --decorate-refs='refs/tags/*' --format='%H %d %s' "$tip"
```

Start at the actual build commit. Compare the peeled tag and marker SHAs with this oldest-first path. When
diagnosing inherited state, also inspect the path ending at the evaluated feature fork or tested PR target
commit, using that SHA as `tip`. For a PR merge this is HEAD's first parent. For a PR source checkout use
`git merge-base --all HEAD refs/remotes/origin/main`, substituting the validated target ref, and confirm the
unique merge base lies on both first-parent paths.

Match the error to the [tag grammar](version-plugin-lifecycle.md#tag-grammar-and-timing) and
[stage and line rules](version-plugin-lifecycle.md#stage-and-line-rules). Check the annotation, other tags on the
same commit, and the preceding active core and stage. For a prerelease number error, use
`git rev-list --first-parent --count "$anchor..$tag_commit"` with the applicable anchor SHA and the peeled
tag SHA after confirming both are on the path and the anchor is at or before the tag. For example, an active
`2.3.0` followed by `v1.9.0` violates the forward-core rule. A later `stage/2.4.0/bump` still fails when Takt
reaches `v1.9.0` during replay.

For a [maintenance patch on shared history](version-plugin-lifecycle.md#a-maintenance-patch-on-shared-first-parent-history),
check that the tagged commit is on the first-parent path of every direct ref for its maintenance line. A retired line
uses the same-named annotated archive tag, for example `refs/tags/release/0.2.x`. Inspect ref names explicitly while
the branch and archive coexist.

```sh
git for-each-ref --format='%(refname) %(objecttype) %(objectname) %(symref)' \
  refs/heads/release/0.2.x 'refs/remotes/*/release/0.2.x' refs/tags/release/0.2.x
git rev-list --first-parent 'refs/tags/release/0.2.x^{commit}'
```

If the ref listing omits an archive named in a diagnostic, check the exact name with
`git symbolic-ref --quiet --no-recurse refs/tags/release/0.2.x`. A symbolic archive can be listed this way even when
its target is missing. A valid archive is a direct annotated tag.

For missing or conflicting evidence, have the repository owner verify the authoritative branch or archive tip, then
restore or fetch the verified ref and its full history. Before deleting a finished maintenance branch, create and
verify the protected archive at its final tip. Keep the published release tags and their identities intact.

## Choose a recovery with the repository maintainer

To compare the local tag with the authoritative remote, inspect the direct object ID and any peeled target.
Replace `origin` if the canonical remote has another name.

```sh
git for-each-ref --format='%(objectname) %(refname)' "$ref"
git ls-remote --tags origin "$ref" "${ref}^{}"
```

- **Local discrepancy or unpublished mistake.** Reproduce from a clean checkout with canonical refs. If a
  bad ref needs correction, the maintainer verifies whether it was shared, protected, or used for publication
  before authorizing repair and coordinating affected clones. A missing remote tag alone cannot establish
  that a version is unused in registries.
- **Valid but unintended high core.** If the anchor must be preserved, continue on a valid forward lifecycle
  from that core. The maintainer can assess correction of an unpublished anchor using the same checks.
- **Protected or published history.** Preserve protected refs and published release identities. If the sole
  marker `version-policy/1` is unused, the maintainer can evaluate the existing
  [migration cutover](version-plugin-lifecycle.md#migrating-an-existing-repository). It takes an annotated
  marker and exactly one co-located annotated bump or cut anchor. It excludes only events strictly before
  the marker on paths containing it. Local release tag names still reserve their identities in preflight.
  An existing immutable marker leaves no second supported cutover for a later invalid transition.
- **Non-peeling ref.** A non-peeling `version-policy/1` fails even if the build would otherwise use another
  path. With an active cutover, any non-peeling reserved tag fails because Takt cannot place it before or
  after the marker. Escalate the ref itself to the maintainer.

Once the checkout or lifecycle is valid, rerun `./gradlew --quiet printVersion` in the intended context.
The repository maintainer owns ref repair, remote and registry checks, and publication authorization.
