# Jewel Release Helper

This workflow is an **interactive checklist**. Work through one step at a time.
After completing each step, show a progress summary and ask the user to confirm before moving to the next. Never skip ahead.

Check the [`platform/jewel/docs`](../../../../../platform/jewel/docs) folder for detailed guides:
- [`releasing-guide.md`](../../../../../platform/jewel/docs/releasing-guide.md) — full release process, cherry-pick workflow, publishing validation
- [`api-compatibility.md`](../../../../../platform/jewel/docs/api-compatibility.md) — Metalava API dump validation, update workflow, compatibility-preserving patterns
- [`pr-guide.md`](../../../../../platform/jewel/docs/pr-guide.md) — PR conventions, commit message format, release notes template

If this skill's steps differ from the docs', use the docs' — that's the canonical source.

**Important:** Do NOT add `Co-Authored-By` trailers or any AI attribution
to commits, tags, or release notes.

---

## How to use this checklist

- Present each step as `[ ] Step name` when pending, `[x] Step name` when done.
- At each step: explain what will happen, run the commands, report the result, and ask for confirmation before marking complete.
- If a step requires manual action (e.g., IDE smoke testing), ask the user to confirm they've done it.

---

## 0. Pre-flight checks

- [ ] Confirm working directory is `intellij-community` and branch is `master` (you want to avoid worktrees in this case)
- [ ] Confirm working tree is clean and branch is up to date with the remote
- [ ] Read current Jewel version from `platform/jewel/gradle.properties` (`jewel.release.version`)
- [ ] Read previous release version/date from `platform/jewel/RELEASE NOTES.md`

Ask the user:

- What is the **new version** to release?
- What are the **target release branches** (e.g., `253`, `261`)?
- What is the **YouTrack issue** for the release prep (e.g., `JEWEL-1250`)?

**Wait for user confirmation before proceeding.**

---

## 1. Verify master is ready for release

- [ ] **1a. Gradle checks**: `cd platform/jewel && ./gradlew check detekt detektMain detektTest --continue --no-daemon`
- [ ] **1b. Metalava validation** (see [`api-compatibility.md`](../../../../../platform/jewel/docs/api-compatibility.md) for the full workflow):
  `cd platform/jewel && ./scripts/metalava-signatures.main.kts validate`
- [ ] **1c. IJP target version**: Ask if the IJP target version in `platform/jewel/gradle/libs.versions.toml` needs updating; if so,
  update it.
- [ ] **1d. Formatting**: Ask the user how they run ktfmt, then format any changed files as needed.
- [ ] **1e. Bazel checks**: Run Bazel compilation and tests for Jewel (`./tools/bt.cmd --module <jps-module> --filter org.jetbrains.jewel`
  or `./bazel.cmd build //platform/jewel/...`).

**Wait for user confirmation.**

---

## 2. Prepare release metadata on master

- [ ] **2a. Draft release notes**: from the repository root, run
  `./bazel.cmd run //platform/jewel/build-scripts/bazel:extractReleaseNotes`
  (the script reads the PRs since the notes commit of the previous release, and only the commits whose first line
  starts with `[JEWEL-<id>]`; put the options of the script after `--`, for example `-- --release <version>` to draft
  another release; it writes no draft when it cannot read a PR). The script does not read the commits of other teams.
  When such a commit changes something for the users of Jewel, add its note by hand.
- [ ] **2b. Finalize release notes** (see the release notes template in [`pr-guide.md`](../../../../../platform/jewel/docs/pr-guide.md)):
  Read the draft, finalize the `RELEASE NOTES.md` entry matching the existing style, get user approval. Tidy up tone as needed. Put
  yourself in the shoes of a dev using Jewel to decide what you care about and what you don't. Do a sanity pass to make sure nothing is
  missing. Then run `./bazel.cmd run //platform/jewel/build-scripts/bazel:extractReleaseNotes -- --check`: it prints
  each PR with release notes that the section does not link, and it exits with 1 when a note is in no section. It
  also exits with 1 for a PR whose release notes section has no list item with text. Edit the description of that
  PR: write each note as a list item, or remove the section.
- [ ] **2c. Commit**: Stage changes and commit with `[JEWEL-xxx] Prepare Jewel <version> release`.
- [ ] **2d. Merge**: Remind user to merge this commit to `master` (suggest the [pull-request workflow](pull-request.md)).
- [ ] **2e. Check again**: When the commit is on `master`, run
  `./bazel.cmd run //platform/jewel/build-scripts/bazel:extractReleaseNotes -- --release <version> --check`. A PR that
  landed while the release notes waited for the merge is in no draft, and this check finds it.

**Wait for user to confirm the commit is merged to master before proceeding.**

---

## 3. Cherry-pick and cut the release

Follow the cutoff checklist in [`releasing-guide.md`](../../../../../platform/jewel/docs/releasing-guide.md) for the detailed procedure.

Repeat for **each target release branch** (ask user which branch to do first):

- [ ] **3a. Checkout & Cherry-pick**: `git checkout <branch> && git pull` then `git cherry-pick <commit-hash>`.
- [ ] **3b. Branch specifics**: Ask user for the correct Kotlin/CMP/IJP versions for this branch and update `libs.versions.toml`
  accordingly, if needed.
- [ ] **3c. Regenerate & Validate**:
  - `./gradlew generateThemes --rerun-tasks`
  - `./gradlew check detekt detektMain detektTest --continue --no-daemon`
  - Run Bazel compilation and tests for Jewel (`./tests.cmd --module <jps-module> --test <pattern>` or
    `./bazel.cmd build //platform/jewel/...`)
  - run IJ tests as needed
- [ ] **3d. Verify publishing** (see "Testing publishing locally" in
  [`releasing-guide.md`](../../../../../platform/jewel/docs/releasing-guide.md)) and confirm Metalava signatures still match `master`.
- [ ] **3e. Smoke test**: Ask user to manually verify Jewel standalone/IDE samples.

**Wait for user confirmation before moving to the next branch.**

Note: this is the last step that someone without access to the internal JetBrains monorepo can help with. The following steps must be
performed by a JetBrains FTE. Confirm with the user if they are.

---

## 4. Prepare the next development cycle

See "After cutoff" in [`releasing-guide.md`](../../../../../platform/jewel/docs/releasing-guide.md) for context.

- [ ] **4a.** After the release is cut, on `master` bump `jewel.release.version` in `platform/jewel/gradle.properties` to the next
  development version.
- [ ] **4b. Run updater**: `cd platform/jewel && ./scripts/jewel-version-updater.main.kts`
- [ ] **4c. Generate API dumps** (see [`api-compatibility.md`](../../../../../platform/jewel/docs/api-compatibility.md) for details):
  `cd platform/jewel && ./scripts/metalava-signatures.main.kts update`
- [ ] **4d. Reset baselines**: `cd platform/jewel && ./scripts/metalava-signatures.main.kts clean-baselines`
- [ ] **4e. Open MRs**: Remind user to open Space merge requests for the cherry-pick branches and get them merged.

**Wait for user to confirm MRs are merged.**

---

## 5. Publish and tag

Once the merge requests are approved and merged:

- [ ] **5a. Publish**: Remind user to trigger the TeamCity publish job.
- [ ] **5b. Tag**: Ask for exact commit hashes and tag the release commits:
  `git tag JEWEL-<version>-<major-ijp-version> <hash>`.
  **Confirm before tagging.**
- [ ] **5c. Push**: `git push origin --tags`. **Confirm before pushing.**

---

## Release complete! 🎉

Print the final checklist showing all steps marked `[x]` and summarize:
- Version released
- Branches updated
- Tags created
- Any follow-up items

---

## Quick reference: release branch patterns

Cherry-picked commits on release branches (e.g., `253`, `261`) have the
same `[JEWEL-xxx]` subject as master, sometimes with a
`(cherry picked from commit <hash>)` trailer and always a
`GitOrigin-RevId` trailer added by the mirror bot.

The `compare-branches.main.kts` script normalizes these cherry-pick
prefixes when comparing, so identical changes are correctly matched.

## Quick reference: release notes format

```markdown
## v<major>.<minor> (<yyyy-mm-dd>)

| Min supported IJP versions | Compose Multiplatform version |
|----------------------------|-------------------------------|
| <versions>                 | <CMP version>                 |

### ⚠️ Important Changes

* **[JEWEL-xxx](https://youtrack.jetbrains.com/issue/JEWEL-xxx)** Description ([#PR](url))

### New features

* **[JEWEL-xxx](https://youtrack.jetbrains.com/issue/JEWEL-xxx)** Description ([#PR](url))

### Bug fixes

* **[JEWEL-xxx](https://youtrack.jetbrains.com/issue/JEWEL-xxx)** Description ([#PR](url))

### Deprecated API

* **[JEWEL-xxx](https://youtrack.jetbrains.com/issue/JEWEL-xxx)** Description ([#PR](url))
```
