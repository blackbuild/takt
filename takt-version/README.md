# Takt Project Version

Takt-Version is a plugin to calculate a single, deterministic and reproducible Git-derived version for a Gradle project. It follows the same goals as Nebula Release Plugin, Reckon and their common ancestor, grGit Plugin, with two crucial differences:

- Takt is strictly read-only. My release workflow is set on annotated tags created outside of an automated workflow, Tag creation and publication are two separate steps. Thus, Takt never creates or pushes tags, and never modifies the working tree. It only reads the local git history and derives a version from it. Release workflows, tag creation,
  and publication belong to the consuming repository.
- Takt is upmerge-aware and uses first-parent history for release version calculation. This allows maintenance branches to be merged into mainline without disrupting its version sequence, as long as merges preserve the receiving branch's first-parent history.

Reproducibility and determinism are directly tied to my branching model. Using a different model can result in strange or unexpected (or even wrong) version numbers. 

## How to use

Apply the plugin in the root build script with a publicly verified release version. The
[release runbook](../docs/takt-0.1.1-release.md) records the availability gate for 0.1.1.

```groovy
plugins {
    id 'com.blackbuild.takt.version' version '<verified Takt version>'
}
```

Run `./gradlew --quiet printVersion` to see the calculated version. The plugin reads local Git history and refs,
then assigns the same version to the root and every subproject during application. Replace any existing version
assignment when adopting the plugin.

On GitHub Actions, Takt uses local tracking refs to validate detached branch pushes and pull requests.
Feature-target PRs require a uniquely proven primary or maintenance lifecycle. Native stacks that
report a separate trunk use the existing GitHub event file to verify the immediate target. Tag pushes use
the ordinary exact version when the pushed release tag is available locally and peels to the event
commit at HEAD. Deliberate source checkouts require
`TAKT_GITHUB_PR_HEAD_SHA`. Pull request builds use development versions and cannot select a release
version. Set `takt.version.ci=off` to select Git-only calculation.

The [Git version lifecycle](../docs/version-plugin-lifecycle.md) explains the required Git state, branch and tag
rules, `canRelease` local preflight, and the `versionPolicy` extension. If configuration fails, start with the
[lifecycle recovery runbook](../docs/version-plugin-lifecycle-recovery.md).

## Use the build timestamp

`versionPolicy.buildTimestamp` is a read-only `Provider<Instant>` from the root project. Every consumer gets
the same value to whole-second precision. The provider uses the checkout observed by ordinary version
selection. Run Gradle again after changing the checkout.

- **Clean checkout** uses the Git committer time of the admitted `HEAD`. Named, detached and tagged builds
  of that commit agree. A GitHub pull request build uses the tested merge commit for a merge checkout and
  the checked-out source commit for an intentional source checkout. A failed Git read fails the timestamp query.
- **Dirty checkout** uses the wall-clock time at the first timestamp query in that Gradle invocation. Tracked,
  staged and unignored untracked changes follow the version plugin's existing dirty rules. Dirty timestamps
  are invocation-specific and cannot be reproduced from the commit. Ignored build output leaves the checkout clean.

Add this task to the root `build.gradle` after applying the plugin, then run
`./gradlew writeBuildTimestamp --configuration-cache`.

```groovy
abstract class WriteBuildTimestamp extends DefaultTask {
    @Input abstract Property<java.time.Instant> getTimestamp()
    @OutputFile abstract RegularFileProperty getOutputFile()

    @TaskAction void write() {
        outputFile.get().asFile.text = timestamp.get().toString()
    }
}

def buildTimestamp = versionPolicy.buildTimestamp
tasks.register('writeBuildTimestamp', WriteBuildTimestamp) {
    timestamp.set(buildTimestamp)
    outputFile.set(layout.buildDirectory.file('build-timestamp.txt'))
}
```

Wire the root provider into task inputs so clean tasks can stay up-to-date and dirty invocations can obtain
a fresh timestamp even when reusing the configuration cache. Querying the provider during configuration
makes the timestamp a configuration input, so it can invalidate the cache when it changes.

Use `buildTimestamp.map { it.epochSecond }` for Unix epoch seconds (`SOURCE_DATE_EPOCH`) or
`buildTimestamp.map { it.toString() }` for UTC ISO-8601. Consumers choose the serialization and any
format-specific normalization for their outputs.

In a clean Maven checkout, apply the same commit-time convention by passing the commit's epoch seconds to
timestamp-aware plugins. See [Maven's reproducible builds guide](https://maven.apache.org/guides/mini/guide-reproducible-builds.html).

```sh
timestamp=$(git show -s --format=%ct HEAD) &&
  mvn -Dproject.build.outputTimestamp="$timestamp" verify
```
