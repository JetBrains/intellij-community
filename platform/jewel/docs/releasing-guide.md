# Releasing new versions of Jewel

Releasing a new Jewel version is a complex process that involves cherry-picking changes from the master branch to the
target release branches, and it can only be done by someone at JetBrains with access to the monorepo. After the
cherry-picks are done and merged to the respective branches, they need to trigger the TeamCity job to publish the
artefacts to Maven Central.

Please ping Jakub, Nebojsa, or Sasha for help and guidance.

Run the commands of this guide from the `platform/jewel` folder, unless a step names another folder.

High-level steps:

## Before cutoff

1. Run the Gradle checks to make sure everything is ok:
   ```shell
   ./gradlew check detekt detektMain detektTest --continue
   ```
2. Verify that the current Metalava dumps are valid for the release:
   ```shell
   ./scripts/metalava-signatures.main.kts validate
   ```
3. Write the release notes for the release – use the script to get the draft. Run it from the repository root:
   ```shell
   ./bazel.cmd run //platform/jewel/build-scripts/bazel:extractReleaseNotes
   ```
    * Put the options of the script after `--`, so that Bazel passes them to the script
    * The script collects the release notes from the PRs of the release that is in development. That release starts
      after the commit that added the notes of the previous release. If another version bump is between that commit
      and the version bump of the release, the release starts at the commit that sets its version in
      `gradle.properties`
    * The script reads only the commits whose first line starts with a Jewel issue ID, such as `[JEWEL-1234]`. It
      skips each other commit, also when that commit changes Jewel files. When a commit of another team changes
      something for the users of Jewel, add its note by hand
    * To get the draft of another release, pass its version, for example `-- --release 0.44`. The version must be 0.36
      or newer: before 0.36, the version bump did not open the release, so the script cannot find its commits
    * The script stops and writes no draft when it cannot read a PR. Fix the cause and run it again
    * The script warns when PRs landed before the version bump of the release. The artifacts of the previous release
      can contain them. To check, find the newest artifact of the previous release on Maven Central, for example
      `0.42.0-263.7307.200`. Its last part is the IDE build, and the tag `idea/263.7307.200` in this repository is
      the commit of that build. If the tag contains the commit of the PR, put the note in the section of the previous
      release
    * The script creates a [`new_release_notes.md`](../new_release_notes.md) file in the Jewel root that you can copy in
      the [`RELEASE NOTES.md`](../RELEASE%20NOTES.md) file
    * Add the version header for your new release, and double check the CMP/IJP targets, then paste the script output
    * Clean up the stuff you pasted — make sure the format and tone are consistent with the other release notes
    * Also make sure you're including all the relevant commits in the release notes (e.g., some PRs may be missing the
      release notes or have them in an invalid format that isn't picked up), and that the release notes only include the
      notes for the commits actually included in the release. Cross-reference with the cherry-pick commits list if
      needed
    * When the section is ready, run the script with `--check`. It writes no draft. It reads the section of the
      release from `RELEASE NOTES.md` and prints each PR with release notes that the section does not link. A PR that
      another section links is only reported. A PR that no section links makes the script exit with 1
      ```shell
      ./bazel.cmd run //platform/jewel/build-scripts/bazel:extractReleaseNotes -- --check
      ```
    * The check also exits with 1 for a PR whose release notes section has no list item with text, when no section
      links that PR. Edit the description of that PR: write each note as a list item, or remove the section
4. Commit all changes and get them merged to `master`
5. When the commit is on `master`, run the check again from the repository root for the released version, for
   example with `-- --release 0.44 --check`. A PR that landed while the release notes waited for the merge is in no
   draft, and this second check finds it

## Cutoff

1. Cherry-pick the release-preparation changes to the target release branches (e.g., `261`). The cherry-pick point is
   the release cut.
   1. Make sure you've not included IJP major release-specific changes
   2. Update the Kotlin version in the [Gradle version catalog](../gradle/libs.versions.toml) to match the IJ Platform's Kotlin version
   3. Update other related versions if needed
   4. Run `./gradlew generateThemes --rerun-tasks` to update the standalone theme definitions
   5. Run all Gradle-based checks
   6. Run all IJ tests (e.g., via the `tests.cmd` script in the repository root)
   7. Verify everything works in the Jewel Standalone sample (components, Markdown rendering)
   8. Verify everything works in the Jewel IDE samples (toolwindow, component showcase)
   9. Verify that the publishing works locally (including POMs, especially for newly added/changed modules — see below)
   10. Verify that the Metalava signatures are matching the ones on `master`
   11. Open a merge request for each cherry-pick branch on Space

## After cutoff

1. After the cherry-picks are merged and the release is cut, bump `jewel.release.version` to the next development
   version, run the version updater, and generate the new API dumps for ongoing development. These stable and
   experimental dumps become the compatibility baseline for all future changes. From this point on, every intentional
   API change must update the dumps for GitHub Actions to pass successfully.
   ```shell
   ./scripts/jewel-version-updater.main.kts
   ./scripts/metalava-signatures.main.kts update
   ```
2. Bump the IJP target to the latest stable in the [Gradle version catalog](../gradle/libs.versions.toml)
3. Reset the Metalava baselines for the new development cycle:
   ```shell
   ./scripts/metalava-signatures.main.kts clean-baselines
   ```
4. When both MRs are approved and merged:
   1. Run the TeamCity job to publish the artefacts to Maven Central
   2. Tag the commits the releases were cut from, with this format: `JEWEL-[Jewel version]-[major IJP version]`. For
      example, for Jewel 0.30.0, `JEWEL-0.30.0-253` on the 251 branch and `JEWEL-0.30.0-261` on the 252 branch.

## Testing publishing locally

Before pulling the trigger on a release process, it's a good idea to make sure that all and only the artefacts that
should be published actually get published. You should also inspect the POM files to make sure that all the dependencies
are set up correctly.

The version of the artefacts is a concatenation of:
 * The Jewel API version as set in [`gradle.properties`](../gradle.properties) — e.g., 0.35.0
 * A hyphen
 * The IJP build, which is composed of the major IJP version, a dot, and the build number
   * For local builds, the latter will be set to `SNAPSHOT`

To do a test publish run, you can run the command
```shell
./scripts/publishJewelStandaloneToMavenLocal.cmd [<platform-build-number>]
```
This will publish Jewel Standalone to the local Maven repository (`~/.m2/repository`). The build number is optional:
when you omit it, the script reads it from [`build.txt`](../../../build.txt) in the project root, e.g., `263.SNAPSHOT`.

The script builds the `//build:jewel_standalone_maven_artifacts` Bazel target. That compiles the Jewel modules and
generates the artefacts into `out/idea-ce/artifacts/maven-artifacts`, then copies them into `~/.m2/repository`. You can
inspect the POMs in either place, but keep in mind the `out/` copy is wiped and regenerated on every run.

Generation runs with validation on, so [`JewelMavenArtifacts.validate`](../../../build/src/org/jetbrains/intellij/build/JewelMavenArtifacts.kt)
fails the build when an artefact is missing, has an unexpected `groupId`, or publishes a POM containing the IntelliJ
Platform fork of coroutines (`org.jetbrains.intellij.deps.kotlinx`). The fork shares the `kotlinx.coroutines.*` packages
with the stock artefact but has a different `groupId`, so Gradle and Maven cannot conflict-resolve the two and consumers
end up with both jars.

> [!NOTE]
> The script tolerates exit code 1. A JVM shutdown hook in the build framework can throw `CancellationException` after
> the build has already succeeded, so only exit codes of 2 or higher are real failures.
