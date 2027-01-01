# Jewel PR Guide

First of all, read the [Jewel contribution](https://github.com/JetBrains/intellij-community/blob/master/platform/jewel/docs/jewel-contribution-guide.md)
guide.

To get your pull requests merged with any further complications in the community repository, it is advised to follow
these steps:

1. Make sure your commit message first line starts with `[JEWEL-<Jewel YouTrack Id>] `, and squash all the changes in a
   single commit
2. Prefix the PR title with `[JEWEL-<Jewel YouTrack Id>] `, add the `jewel` label, assign yourself and request three
   reviewers from the Jewel team
   * The reviewer roster is published at [jewel-ui.dev/data/maintainers.json](https://jewel-ui.dev/data/maintainers.json)
   * Always request three reviewers, but note that how many approvals are needed to merge depends on the change: one
     Jewel team approval is enough for a small or simple change, or for one confined to `platform/jewel`; anything else
     needs two approvals, at least one of them from a JetBrains maintainer
   * See the [approval rules](jewel-contribution-guide.md#approval-rules) for the details
3. Avoid creating pull requests from chains of feature branches (branching from feature branches) if at all possible, as
   this can create issues when cherry-picking for a release
   * If this can't be avoided, open the PR as a draft
   * Only move it to ready for review when the previous PR in the chain has been merged
   * Make sure your PR is rebased on master before moving it to ready for review
4. Before pushing, run all the GitHub CI checks locally and fix any issues that are found
5. Ensure impacted public APIs are properly covered by KDocs and the docs are up to date
6. Run `ApiCheckTest` to make sure the API dumps are up to date. In an Ultimate checkout, run
   `./tests.cmd --module intellij.projectStructureTests --test com.intellij.ideaProjectStructure.api.ApiCheckTest`. In a community checkout, run
   `./tests.cmd --module intellij.platform.testFramework.monorepo.tests --test com.intellij.platform.testFramework.monorepo.api.ApiCheckTest`
7. Ensure there are no binary compatibility breakages and avoid source compatibility breakages in stable APIs where practical. See the
   [API compatibility guide](api-compatibility.md) for the expected compatibility-preserving patterns and the Metalava workflow.
8. Check that there are no new issues reported by Metalava either, with `./scripts/metalava-signatures.main.kts validate`
   from the Jewel root; if an intentional API change is reported, update the API dumps, and if a finding should be
   suppressed instead, update the baseline files with the `--update-baseline` parameter. See the
   [API compatibility guide](api-compatibility.md).
9. If your PR has any user-visible changes, add release notes to the bottom of the PR description using this template:

   ```
   ## Release notes

   ### ⚠️ Important Changes
    *

   ### New features
    *

   ### Bug fixes
    *

   ### Deprecated API
    *
   ```

   Remove the sections you do not need. Use the [existing release notes](https://github.com/JetBrains/intellij-community/blob/master/platform/jewel/RELEASE%20NOTES.md)
   as reference for style and tone.
10. If the PR introduces visual changes, always include at a minimum an "after" screenshot or video. If relevant, please
    add "before" ones too, and anything else that you think could be useful to evaluate the changes.

If your change includes changes to the module structure and/or to dependencies, refer to the following sections as well
for more guidance.

If you follow all these instructions correctly, the merge can happen automatically in most circumstances, given the
necessary approvals are in place. Try to avoid circumstances in which a manual merge is required, as that is
a time-consuming bottleneck.

That said, there are circumstances in which a manual merge may still be necessary:
1. Compose upgrades (see [this guide](upgrade-compose.md))
2. Changes that make some tests or checks fail in the monorepo and are not visible until we try to merge

When a manual merge is necessary, someone from the JetBrains side of the Jewel team will take on the task. Usually, that
is Jakub, but others can help if he is away or there is urgency.

## Adding modules

There are multiple tests ensuring the quality of the Community project. Changes to the module structure may trip these
tests during safe-push if not done correctly, and prevent automated merging.

These rules should be followed in addition to the rules above:

1. Ensure that `.idea/modules.xml` is sorted alphabetically
2. Source roots declared in the module `.iml` should match the folder structure. Do not add source roots that don't exist
   and vice versa
3. Place a file called `<module name>.xml` at the root of the `resources` folder for the module
   * The file contains the v2 Plugin configuration for the module
   * For Jewel modules, it is essential to at least declare the dependencies on other modules in this file
   * Use similar existing files as reference, as the format is sadly still undocumented as of the time of writing
4. Avoid manually editing `iml` files and revert all spurious changes that may crop up
5. Run the [`jpsModelToBazelCommunityOnly.cmd`](../../../build/jpsModelToBazelCommunityOnly.cmd) script to update the
   Bazel project structure
   * Double-check all changes it makes and revert unrelated/unnecessary ones
6. Ensure the new module is also present and correctly set up in the Gradle build
7. Ensure the Jewel publishing logic is aware of the new module and its dependencies and that publishing locally creates
   a well-formed POM file
   * See [this guide](RELEASING.md) for more details
8. If the module has public API, add its path to the `METALAVA_MODULE_PATHS` list in
   [`MetalavaModules.kt`](../build-scripts/bazel/src/main/kotlin/org/jetbrains/jewel/scripts/bazel/MetalavaModules.kt),
   then write its first API dumps and baseline files. Without this step, the Bazel Metalava API checks do not include
   the module. A module with dumps but no list entry makes a Bazel run for all modules fail
   * See [this guide](api-compatibility.md#run-the-checks-with-bazel) for the commands

## Adding external dependencies

There are multiple tests ensuring the quality of the Community project. Changes to the dependencies may trip these tests
during safe-push if not done correctly, and prevent automated merging.

1. New module dependencies have to be included in the list of 3p libraries with their licenses, which is stored in
   [`CommunityLibraryLicenses.kt`](../../build-scripts/licenses/src/CommunityLibraryLicenses.kt).
   * If you're adding a new artefact from an existing library, as a separate JPS library, you need to add it to the
     existing library entry, using the `additionalLibraryNames()` API
   * For example, we already have an entry for Compose Multiplatform; if we need a new dependency that's not part of the
     existing JPS entry for Compose, we need to add the new JPS library entry to the `additionalLibraryNames` list
2. Alternatively, a library used by multiple modules can be added to the `libraries` list as a separate module,
   containing only the dependency itself
   * Skiko and Compose Foundation Desktop are such examples
3. Carefully consider the use of the "exported" flag
   * If the flag is off, the dependency is not exposed as a transitive dependency of the module (like Gradle's
     `implementation()`)
   * If the flag is on, the dependency will be exposed as a transitive dependency (like Gradle's `api()`)
   * If libraries expose any non-IJP API, you need to run `ApiCheckTest` as step 6 says
4. Make sure that dependencies already contained in the platform are not included as transitive dependencies
   * The same applies if the current module depends on another module with this dependency already added
5. Consider the right scope to add the dependency with, and use the narrowest possible one that works
   * [This page](https://www.jetbrains.com/help/idea/working-with-module-dependencies.html#z4mc5ow_51) documents the JPS
     scopes and how they work
   * They roughly map to Gradle scopes as follows:

     | JPS scope                | Gradle scope         |
     |--------------------------|----------------------|
     | `compile` (not exported) | `implementation`     |
     | `compile` (exported)     | `api`                |
     | `test` (not exported)    | `testImplementation` |
     | `test` (exported)        | `testApi`            |
     | `runtime`                | `runtimeOnly`        |
     | `provided`               | `compileOnly`        |
6. Add the dependency to the Gradle build, too, and run the Gradle build to validate it's set up correctly
7. Run the [`jpsModelToBazelCommunityOnly.cmd`](../../../build/jpsModelToBazelCommunityOnly.cmd) script to update the
   Bazel project structure
   * Double-check all changes it makes and revert unrelated/unnecessary ones
8. Ensure the Jewel publishing logic is aware of the new module and its dependencies and that publishing locally creates
   a well-formed POM file
   * See [this guide](RELEASING.md) for more details
