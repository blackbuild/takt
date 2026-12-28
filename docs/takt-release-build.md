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

Candidate identity comes from the annotated `stage/<version>/candidate` anchor and its first-parent
distance to HEAD. Final selection calls `versionPolicy.buildFinal` before the subprojects configure
their publications. It requires the matching annotated RC at HEAD and an unused final tag identity.
Staging, signing and final Portal tasks depend on the local `canRelease` check. Ordinary builds use
the Git build identity. Central file staging and signing require the complete release request, and
the Portal requires a final request.

## Local rehearsal

Use a disposable full clone with no release credentials. In that clone, annotate the proposed
candidate anchor with `git tag -a stage/0.2.0/candidate <anchor-sha> -m 'Rehearsal anchor'`.
Use the actual first-parent distance for `N` in `0.2.0-rc.N`. Run the candidate command above, then
annotate the qualified HEAD with `git tag -a v0.2.0-rc.N -m 'Rehearsal RC'` and repeat for final.
Run both verification lanes with Java 17 and 21. The standalone Real-Git TestKit fixtures run with
`./gradlew --offline -p buildSrc test` after the suite has cached its public build dependencies.

For a signed rehearsal, use a throwaway signing key in a credential-free Gradle home. Run
`publishAllPublicationsToCentralBundleRepository` with the final request, `--offline` and
`--no-configuration-cache`. Inspect `build/central-repository/<version>/` for two implementation
coordinates, two marker coordinates, and 12 payloads with detached signatures and checksums. Use the
ZIP and payload inventory in the [historical runbook](takt-0.1.1-release.md#3-freeze-the-signed-final-payload),
substituting the rehearsed version.

To exercise the Portal parity gate locally, replace only the Portal task's upload action with a
local sentinel through a temporary init script. Run each `publishPlugins` task against its staged
files and verify the sentinel runs. Change one staged byte and verify the parity check fails before
the sentinel. A Gradle `--dry-run` checks task wiring only.

For a real release, the operator authorizes signing and uses the frozen files for Central and Portal
delivery. The operator verifies registry resolve-back before creating the annotated final tag on the
qualified RC commit. The [historical runbook](takt-0.1.1-release.md#4-deliver-and-reconcile-the-registries)
records the artifact preservation and registry checks.
