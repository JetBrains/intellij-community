<!-- TEMPLATE:COMMENT -->
To regenerate, run `./bazel.cmd run //.ai:render-guides`.
<!-- /TEMPLATE:COMMENT -->

## Project Invariants

- `*.iml` files are the source of truth. They generate the `BUILD.bazel` files. Keep an `*.iml` in the canonical form that the IDE writes: no comment, no reformat or whitespace change, no trailing newline, and no added, removed or reordered element or attribute.
<!-- IF_EDITION:ULTIMATE -->- Register a new or edited JPS module `.iml` with `bun build/jps-module.mjs register <path-to-iml> --fix-iml-eof`, then run `./build/jpsModelToBazel.cmd`. Never edit `.idea/modules.xml` by hand.<!-- /IF_EDITION:ULTIMATE --><!-- IF_EDITION:COMMUNITY -->- Register a new or edited JPS module `.iml` with `bun build/jps-module.mjs register <path-to-iml> --fix-iml-eof`, then run `./build/jpsModelToBazelCommunityOnly.cmd`. Never edit `.idea/modules.xml` by hand.<!-- /IF_EDITION:COMMUNITY -->
- User-visible strings belong in `*.properties` for localization.
<!-- IF_EDITION:ULTIMATE -->- Give a new file under `community/` or `contrib/` the JetBrains Apache 2.0 copyright header. Give a new proprietary file no JetBrains copyright header. Do not copy the header of a near file, because many old proprietary files still have the Apache header. Safe Push fails on that header in new proprietary code. The `ignore` list of the inspection `a4c8e210-7b3d-49f1-9c62-5e80d14f3b29` in `.idea/inspectionProfiles/qodana_zero_tolerance_local.yml` shows only where the inspection allows the Apache header. It does not tell the correct header. A path with its own `LICENSE` file gets the header of that license. Give a file under a path of the `MitOssPaths` scope in `.idea/scopes/MitOssPaths.xml` no JetBrains Apache header. Keep each third-party license notice.<!-- /IF_EDITION:ULTIMATE --><!-- IF_EDITION:COMMUNITY -->- Give each new file the JetBrains Apache 2.0 copyright header. Keep each third-party license notice.<!-- /IF_EDITION:COMMUNITY -->

## Language

Before you write or review code, read [Code Style](../.agents/skills/code-style/SKILL.md).
Before you write or review code that uses coroutines, the EDT, or `ModalityState`, also read [Coroutines](../.agents/skills/platform-coroutines-structured-concurrency/SKILL.md).
Read it also when a `Disposer` lifetime controls a coroutine job or job completion triggers disposal.

## Writing

Write every user-visible artifact in [ASD-STE100 Simplified Technical English](https://www.asd-ste100.org/), and keep it short. This covers a comment, KDoc, a commit message, documentation, a spec, and a report to the user. Use the active voice and a simple tense, state one topic per sentence, write positively, and use no noun cluster longer than three words. The five that catch most of the damage here:

- Keep a sentence at or under 25 words.
- Make an aside its own sentence. Do not put it between dashes.
- Keep the articles. Write "the session", not "session".
- One term per concept. Never introduce a synonym for a term the area already defines.
- In a report to the user, say what you left out and why. Do not pad the report to look complete.

Each kind of text has one home. Rationale and evidence for a change go in the commit message, not in a code comment. Document a declaration in KDoc on it, not in a `README.md`.

{{PARTIAL:module-specific}}

## Mandatory Rules

### Before the First Edit

Create a Git worktree or a clone of this repository only on an explicit user request. The repository is too large for an ad hoc copy.

The `branch-deck` skill is optional. The skill list of the agent names it, or `~/.agents/skills/branch-deck/SKILL.md` exists. With the skill, run `brd workspace -C <repo>` before the first edit, build or commit, and follow its output. When `lease.on` is true, edit, build and commit only in the `path` of `brd lease get`. Each plan that edits code then starts with a workspace stage. Without the skill, work in the current checkout.

### After Code Changes

- **Run the affected tests:** `{{TOOLS_DIR}}/bt.cmd <ClassName|FQN>...` (several classes in one call, or `'ClassName#method'`), `{{TOOLS_DIR}}/bt.cmd --changed` for the test classes that reach the change, `{{TOOLS_DIR}}/bt.cmd <label>...`, or `node --test <file>` for a `*.test.mjs` file. Use `--module <module>` for a whole module, or `--module <module> --filter <package>` for a package. When bt refuses the module, run the first command of the refusal. Neither runner needs a `bazel build` first, and a module rule can override the runner. Read the whole digest; do not cut it. Skip this when the plugin has no tests. See [TESTING](../.agents/skills/testing/SKILL.md).
- **Rust workspaces built by Bazel:** run tests and clippy with `{{TOOLS_DIR}}/bt.cmd <label>...`, not `cargo test` or `cargo clippy`. Use `cargo` only for tasks outside Bazel (`cargo fmt`, `manual` tests, benchmarks, and `Cargo.lock`).
- **Bazel compilation without tests:** run `{{TOOLS_DIR}}/bt.cmd build <target>` for the affected modules. Skip this when you changed only `.js`, `.mjs`, `.md`, `.txt`, or `.json` files.
- After you change a `BUILD*`, `MODULE.bazel`, `WORKSPACE*` or `*.bzl` file, run `./bazel.cmd run //:format.check`. If it reports a diff, run `./bazel.cmd run //:format`, inspect the changes, and run the check again.
<!-- IF_EDITION:ULTIMATE -->- After you change an `*.iml`, a `BUILD.bazel`, or a `.idea/` file, run `./build/jpsModelToBazel.cmd`.
- After you change the dependencies in an `*.iml`, run `./bazel.cmd run //platform/buildScripts:plugin-model-tool`. It writes the generated `<dependencies>` region of each module descriptor. Read each change that it makes.
- After you change the version of a repository library, follow [Library Versions](../../.ai/library-versions.md).<!-- /IF_EDITION:ULTIMATE --><!-- IF_EDITION:COMMUNITY -->- After you change an `*.iml`, a `BUILD.bazel`, or a `.idea/` file, run `./build/jpsModelToBazelCommunityOnly.cmd`.<!-- /IF_EDITION:COMMUNITY -->

### Before a Commit

Read the [commits](../.agents/skills/commits/SKILL.md) skill before each commit, amend or reword. It holds the subject form that SafePush checks and the form of the body. A Branch Deck prefix goes before that form: `(dev-dist-cache) setup build: <sentence>`. The push removes the prefix.

## Tools

To search the repository:

- These are denied: `find`, a recursive `grep`, `git grep`, and the `Glob` and `Grep` tools. Do not use the `search_*` tools of an IDE MCP server.
<!-- IF_EDITION:ULTIMATE -->- The IDE CLI plugin writes a command table into the context at the session start. When that table lists `ide search`, search with IDE CLI, the `ide` command.
- Search with `{{TOOLS_DIR}}/accio.cmd` in each other session, and when an `ide` command exits with an error or answers `warming up` or `building`. accio also answers each search that IDE CLI has no command for, such as `accio trace`.
<!-- /IF_EDITION:ULTIMATE --><!-- IF_EDITION:COMMUNITY -->- Search with `{{TOOLS_DIR}}/accio.cmd`.
<!-- /IF_EDITION:COMMUNITY -->- An accio answer that is not `exact` and `complete` is a lead: read the code it points to.
- Never cut a search output with `head`, `grep` or a similar tool, because a cut output proves no absence.
- The same rules apply in a lease.
- For a log, a build output or a diff, use `grep` or `{{TOOLS_DIR}}/rg.cmd`. For a path outside the repository, use `{{TOOLS_DIR}}/rg.cmd` or `{{TOOLS_DIR}}/fd.cmd`.
<!-- IF_EDITION:ULTIMATE -->- For a rename or a move, use `ide rename` or `ide move-file` when that command table lists them, and read `git diff` after each. Without them, `accio locate '<regex>' --mode regex --files` lists the files to change.
<!-- /IF_EDITION:ULTIMATE --><!-- IF_EDITION:COMMUNITY -->- For a rename or a move, `accio locate '<regex>' --mode regex --files` lists the files to change.
<!-- /IF_EDITION:COMMUNITY --><!-- IF_EDITION:ULTIMATE -->
Ask the Product DSL for a plugin model answer, not `rg` or `bazel cquery`: `./bazel.cmd run //platform/buildScripts:plugin-model-tool -- --json='<request>'`. The `plugin-model-analyzer` guide of the `plugin-modules` skill holds the request shapes.
<!-- /IF_EDITION:ULTIMATE -->
When JetBrains MCP is available, use `rename_refactoring` instead of a search and replace. An IDE answers from the project that it has open, not from a lease.

Shell is allowed where this guide documents it, and for git, build, and test. Outside the working copy, read only what the task names. The allowlist, the Windows rules, and the tool inventory: [Tools Reference](./tools.md).

### Skills

Before you improvise a procedure, look for a skill that covers it in <!-- IF_EDITION:ULTIMATE -->[`.agents/skills/INDEX.md`](../../.agents/skills/INDEX.md)<!-- /IF_EDITION:ULTIMATE --><!-- IF_EDITION:COMMUNITY -->[`.agents/skills/INDEX.md`](../.agents/skills/INDEX.md)<!-- /IF_EDITION:COMMUNITY -->.

Before a plan that adds a responsibility, run the owner check of the `duplicate-and-dead-code` skill. Run it before you write the plan, not as a step of the plan.

{{PARTIAL:knowledge-mcps}}

## Individual Preferences

The file `.ai/local.md` is optional and is not in Git. When it does not exist, skip it.

**Local Preferences:** @./.ai/local.md
