# Takt release build

Run the Gradle 9.7.1 wrapper in a clean, full Git checkout on the named release line. Both modules
take their version from the root Git lifecycle and retain independent plugin markers. The release
request binds the intended version, full HEAD SHA and checked-out line together. `main` is Takt's
primary line. A candidate request also sets the existing `version.stage` input to `candidate`.

```bash
head='FULL_QUALIFIED_SOURCE_SHA'
line=main
candidate=0.2.0-rc.1
final=0.2.0
checkout_args=("-Ptakt.releaseCommit=$head" "-Ptakt.releaseLine=$line")

./gradlew --offline "${checkout_args[@]}" "-Ptakt.releaseVersion=$candidate" \
  -Pversion.stage=candidate :canRelease check validatePlugins

# After the annotated v0.2.0-rc.1 tag is present at the same qualified HEAD.
./gradlew --offline "${checkout_args[@]}" "-Ptakt.releaseVersion=$final" \
  :canRelease check validatePlugins
```

Candidate identity comes from the Git lifecycle and the first-parent distance to its active anchor.
On `main`, use the annotated `stage/<version>/candidate` anchor. A maintenance line can also enter
candidate at an annotated cut or, for the next patch, at the preceding annotated final tag.
Final selection calls `versionPolicy.buildFinal` before the subprojects configure
their publications. It requires the matching annotated RC at HEAD and an unused final tag identity.
Staging, signing and final Portal tasks depend on the local `canRelease` check. Ordinary builds use
the Git build identity. Central file staging and signing require the complete release request, and
the Portal requires a final request.

## Local rehearsal

Use a disposable full clone with no release credentials. In that clone, annotate the proposed
candidate anchor with `git tag -a stage/0.2.0/candidate <anchor-sha> -m 'Rehearsal anchor'`.
Use the actual first-parent distance for `N` in `0.2.0-rc.N`. Run the candidate command above, then
annotate the qualified HEAD with `git tag -a v0.2.0-rc.N -m 'Rehearsal RC'` and repeat for final.
Run both verification lanes with Java 17 and 21. Run the Real-Git TestKit fixtures with
`./gradlew --offline :buildSrc:test` after the suite has cached its public build dependencies.

For a signed rehearsal, use a passphrase-protected throwaway signing key in a Gradle home without real release credentials. Run
`publishAllPublicationsToCentralBundleRepository` with the final request, `--offline` and
`--no-configuration-cache`. Inspect `build/central-repository/<version>/` for two implementation
coordinates, two marker coordinates, and 12 payloads with detached signatures and checksums. Use the
ZIP and payload inventory in the [historical runbook](takt-0.1.1-release.md#3-freeze-the-signed-final-payload),
substituting the rehearsed version.

For Portal parity, save this init script outside the checkout and pass it with `-I` to each
`publishPlugins` task using the same final request, signing inputs, `--offline` and
`--no-configuration-cache`. It replaces Plugin Publish 2.2.1's upload action while retaining the
parity guard. Verify the sentinel runs. Change one staged byte and verify the guard fails before
the sentinel, then restore the file. A Gradle `--dry-run` checks task wiring only.

```groovy
gradle.projectsEvaluated {
    if (rootProject.name != 'takt') { return }
    [':takt-version', ':takt-ide'].each { path ->
        rootProject.project(path).tasks.named('publishPlugins').configure { task ->
            def actions = task.actions.toList()
            if (actions*.displayName != ['Execute doFirst {} action', 'Execute executeTask']) {
                throw new GradleException('Unexpected Portal action layout')
            }
            task.setActions([actions.first()])
            task.doLast { logger.lifecycle("Rehearsal passed Portal parity for ${task.path}") }
        }
    }
}
```

For a real release, the operator authorizes signing and uses the frozen files for Central and Portal
delivery. The operator verifies registry resolve-back before creating the annotated final tag on the
qualified RC commit. The [historical runbook](takt-0.1.1-release.md#4-deliver-and-reconcile-the-registries)
records the artifact preservation and registry checks.
