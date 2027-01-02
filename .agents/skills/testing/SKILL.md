---
name: testing
description: "Run, write or troubleshoot IntelliJ tests: `bt.cmd`, `tests.cmd`, JUnit 5 fixtures and EDT, migration of module tests to Bazel."
---

# Testing Guide for IntelliJ IDEA

This page runs tests. Two tasks have their own guide:

- Write a JUnit 5 test, with its fixtures, lifecycle and EDT rules: [writing-tests](writing-tests/GUIDE.md).
- Migrate the tests of a JPS module to Bazel, or debug a test that fails only under Bazel: [bazel-test-migration](bazel-test-migration/GUIDE.md).

## Quick Start

Run tests with `bt.cmd`. In a community checkout, the wrapper is `./tools/bt.cmd`.

Pass a bare class name, `ClassName#method`, or FQN for a test. bt resolves the owning module and target through the pinned `accio`, so you do not need to guess `--module`. Pass several classes in one call: the classes of one target run in one JVM. Pass one or more Bazel labels, target patterns, or directories to run several targets in one call. After an edit, `--changed` runs the test classes that reach the change and the Rust tests of the changed crates.

```bash
# One or several test classes (bare name or FQN), in one call
./community/tools/bt.cmd FileUtilLightTest
./community/tools/bt.cmd FileUtilLightTest PathUtilTest com.intellij.openapi.util.io.FileUtilHeavyTest

# Specific test method
./community/tools/bt.cmd 'FileUtilLightTest#isAncestor'

# The test classes that reach the local change (the edit loop)
./community/tools/bt.cmd --changed

# A flaky test: run it 5 times, the digest counts the failed runs of each test
./community/tools/bt.cmd FileUtilLightTest --runs 5

# Multiple targets, patterns, or directories in one run
./community/tools/bt.cmd //a:test //b:test
./community/tools/bt.cmd //a/... //b/...
./community/tools/bt.cmd dir1 dir2

# Whole module or all test classes of a package
./community/tools/bt.cmd --module intellij.platform.util.tests
./community/tools/bt.cmd --module intellij.platform.util.tests --filter com.intellij.openapi.util.io
```

- `--module`: the JPS test module (the `.iml` name without the extension). Use it for a whole module or with `--filter <package>` for a package.
- `--filter` (alias `--test_filter`): an FQN, `FQN#method`, a dotted package, or a Rust libtest filter. A package needs at least one dot whose segments start with a lower-case letter.

bt runs a module when the migrated list names it, or when a `bt.json` area owns its directory. The [bt README](../../../tools/bt/README.md#modules) gives the resolution rules. Use `./bazel.cmd test` only for CI or as an emergency fallback when `bt.cmd` itself is broken.

### The rules of a bt run

bt prints a short summary of the run, the digest. The rules:

- **Read the whole digest. Do not filter or cut it.** Do not pipe it to `grep`, `rg`, `head`, `tail`, `sed`, `awk`, `cut` or a similar tool. The digest stays within 40 lines; a longer one names `digest.txt` of the run on its `more` line, and keeps the verdict, the first failures and the `log`, `kept` and `rerun` lines. The first line of a test run gives the status: `PASS`, `FAIL`, `FLAKY`, `NO TESTS`, `BUILD FAILED` or `INFRA`. A pipe that drops the first line hides the result. The exit code gives the same status. A refusal prints no digest. It prints its message on stderr and exits 2, or 6 for a broken repository or host.
- **Several classes run in one call.** `bt FooTest BarTest` runs the classes of one target in one JVM, and several `jps_test` targets in parallel in one Bazel run, with one digest. Do not run one class per call, and do not write a shell loop over classes. To run every class of a package, pass `--module <module> --filter <package>`.
- **Multi-target runs accept labels, patterns, or directories.** Pass several labels, target patterns, or directories in one call. bt runs them with `-k` and accepts no `--filter`. Explicit labels keep their tags, while patterns and directories add the area wildcard guards.
- **`--runs <N>` repeats a test.** Do not call `bazel test --runs_per_test` yourself. The digest has one failure per test with `failed k/N`, and is `FLAKY` with exit 3 when a failed test also passed.
- **`--module` is the test module.** Its name usually ends with `.tests`.
- **bt checks `--filter` before the build.** It changes a value with a clear meaning into the form of the runner, and a `note` line names the change. `pkg.Class.method` and a simple `Class#method` become the FQN `Class#method`. `pkg.Outer.Inner#method` becomes `pkg.Outer$Inner#method`, and a nested class without a method becomes its outer class. `pkg.*` becomes the package. A package requires at least one dot (`a.b`). Rust libtest filters (`mod::test`, trailing `::` like `local_ahp_tests::`, or single-segment `snake_case` like `contract`) and class filters disable sharding. bt refuses a regex, a list and another wildcard with exit 2, before the build.
- **A `--filter` class is a prefix.** It also runs the classes whose names start with it. A `Class#method` runs only the named method. The method is the exact name, so a `*` in it is no wildcard.
- **The `env` of a rule can change the filter.** A target that sets `JB_TEST_FILTER` in the `env` of its rule runs only the classes of its rule. A target that sets `JB_TEST_JUNIT5_FILTERS` in its rule drops a package filter.
- **Read the package from the `package` line of the file, not from its directory.** A class or a package that does not exist gives `NO TESTS`. A method that does not exist gives `NO TESTS`, and the cause names the `#method` filter.
- **`--lane <name>` alone runs the lane.** bt refuses `--lane` beside a selector.
- **`--changed` is the edit loop, `--affected` the gate.** `bt --changed` asks accio which test classes reach the changed Kotlin and Java declarations and runs those classes alone. For a changed Rust file it runs the test targets of its crate, without clippy, rustfmt and the dependent crates. It does not check a changed file of another language: a `note` line counts these files, and you run their test target by its label. The answer of accio is structural and can be partial, and a change outside a declaration is not analysed, so before a commit run `--lane <name> --affected` or `<pattern|dir>... --affected`: every test target that a changed path reaches since the merge base with `master` (or `--base <rev>`), by a bazel query. After a green run, the next `--changed` takes only what changed since; `--changed --base master` takes the whole change. A `--changed` run leaves out the slow targets that `--lane fast` leaves out, and the classes that run only under `tests.cmd`; a `note` line names them. A change without a test is `NOTHING CHANGED`, and a run that leaves out every test is `NOTHING RUN`, both with exit 0.
- **A cached result is not a new run.** For one target, the PASS line marks it `cached`. For several targets, the `cost` line of the digest counts the cached targets. Use `--no-cache` (or `--nocache_test_results`) to run a passed test again.
- **Live streaming for full test output.** With `--verbose` or `--test_output=all|streamed` (direct or after `--`), bt streams Bazel output line by line to stderr without the 256 KiB cap.
- **Class-time budget is advisory by default.** When a lane sets `classTimeBudget`, violations appear in the digest as `class-time budget (advisory)` and keep exit 0. Pass `--enforce-time-budget` to fail with exit 3.
- **The digest names the log of a failed run on its `log` line.** The logs of the last run are in `out/bazel-testlogs/<package>/<target>/`. A community target of the ultimate root is under `external/community+/`, and a sharded run adds `shard_<n>_of_<m>/`. The directory has `test.log`, `test.xml`, and `test.outputs/logs/idea.log` when the test writes one. The next run of the target writes over them. For a failed shard, bt keeps a copy in `out/bt-runs/<run>/`, and the digest names it on its `kept` line.
- **A compile error gives `BUILD FAILED`** with the first six errors of the compiler. The digest leaves out the warnings. A label or a pattern that Bazel cannot load gives `BUILD FAILED` with the error of Bazel, such as `no such package`. An error in a `BUILD.bazel` file can give `BUILD FAILED` with no error. bt then writes the last lines of the Bazel output to the stderr, and these can miss the error. Then run again with `--verbose`.

### bt options

| Option | Effect |
|--------|--------|
| `--filter <value>` | Runs one class, one `Class#method`, one dotted package, or one Rust libtest filter (alias: `--test_filter`). |
| `--runs <N>` | Runs each test N times without the test cache; the digest counts the failed runs of each test. |
| `--changed` | Runs the test classes that reach the changed Kotlin and Java declarations, by accio, and the Rust tests of the changed crates. Alone, without a selector. After a green run, only what changed since. |
| `--affected` | With `--lane` or with labels, target patterns, or directories: runs only the test targets that changed paths reach. |
| `--base <rev>` | With `--affected` or `--changed`: compares against the merge base of `HEAD` and `<rev>` (default `master`). |
| `--no-cache` | Runs the tests again when Bazel has a cached result (alias: `--nocache_test_results`). |
| `--test-env <NAME>` | Forwards a host environment variable into the test sandbox, repeatable (alias: `--test_env`). |
| `--test_output <mode>` | Sets Bazel `--test_output`: `summary`, `errors`, `all`, or `streamed`. `all` and `streamed` stream live to stderr. |
| `--unsharded` | Runs each target in one shard, regardless of `shard_count` (alias: `--shards 1`). |
| `--enforce-time-budget` | Exits 3 when a class exceeds a lane's `classTimeBudget`. |
| `--advice` | Shows the advice for the maintainer of a lane: the targets that want more shards, and the classes over the `classTimeBudget`. |
| `--verbose` | Streams Bazel output live to stderr, with the command line and the whole digest. |
| `--dry-run` | Prints the resolved labels, filter, and Bazel command (plus `--affected` query details). Runs nothing. |
| `--json` | Writes one JSON object to stdout and nothing else. |
| `--host <host>` | Runs the working tree, local changes included, on another machine of the user through `brd-host` of Branch Deck. The `brd-host` skill (`brd-host skill install`) gives the rules. |
| `-- --flaky_test_attempts=3` | Runs a failed test up to 3 times. `tests.cmd` uses `-Dintellij.build.test.attempt.count=3` for this. |
| `-- --test_arg=--jvm_flag=-Dkey=value` | Sets a system property in the test JVM. `tests.cmd` uses `-Dpass.key=value` for this. |
| `-- --test_arg=--jvm_flag=-Xmx8g` | Sets the heap of the test JVM. `tests.cmd` uses `-Dintellij.build.test.jvm.memory.options=-Xmx8g` for this. |

bt passes all arguments after `--` to Bazel without a change, and recognizes `--test_filter=...` and `--test_output=...` there to disable sharding and stream live output. `./community/tools/bt.cmd --help` is one screen, and `bt lanes` describes the lanes of each area. To attach a debugger, use `tests.cmd`. The section [Additional JVM options](#additional-jvm-options) shows the flags.

| Exit code | Meaning |
|-----------|---------|
| 0 | All tests passed. |
| 2 | Usage error, or bt refuses the module. |
| 3 | Tests failed. |
| 4 | Zero tests ran. |
| 5 | The build failed before the tests. |
| 6 | Infrastructure failure. |

### `bt build`

`bt build` runs `bazel build --config=bt -k` with the UI of bazel silenced and answers one digest: `BUILD OK`, or `BUILD FAILED` with the compile errors.

```bash
./community/tools/bt.cmd build //plugins/air/...
./community/tools/bt.cmd build //plugins/air/... --host studio
```

`bt build` exits 0 for a green build, 4 for `BUILD EMPTY`, 5 for a build failure, and 6 for an infrastructure failure.

### Rust tests and clippy

For Rust workspaces that Bazel builds, run tests and clippy with `bt.cmd` instead of `cargo test` or `cargo clippy`.
Bazel reuses the remote cache and the local disk cache. `cargo test` bypasses the Bazel cache and compiles a separate
`target/` directory in each `branch-deck` slot.

Pass one or more Bazel labels, subtrees, or directories to `bt.cmd`. To filter Rust tests, pass `--filter` (or native
`--test_filter`) with a libtest path (`proto::tests::case`), a module prefix with trailing `::` (`local_ahp_tests::`),
or a single-segment `snake_case` name (`contract`). Each form disables sharding. Add `--test_output=streamed` or
`--test_output=all` to stream live test output to stderr:

```bash
# Run all tests, clippy, and rustfmt targets of a Rust crate or workspace
./community/tools/bt.cmd //plugins/air/native/shared/air-core/...

# Run multiple targets in one call
./community/tools/bt.cmd //plugins/air/native/shared/air-core:air-core-test //plugins/air/native/shared/air-core:air-core-clippy //plugins/air/native/shared/air-core:air-core-rustfmt

# Run only affected Rust targets under one or more subtrees
./community/tools/bt.cmd //plugins/air/native/shared/air-core/... --affected

# Filter Rust test cases (disables sharding)
./community/tools/bt.cmd //plugins/air/native/shared/air-core:air-core-test --filter proto::tests::the_derived_id_matches_the_vectors_of_the_contract
./community/tools/bt.cmd //plugins/air/native/shared/air-core:air-core-test --filter local_ahp_tests::
./community/tools/bt.cmd //plugins/air/native/shared/air-core:air-core-test --filter contract

# Native Bazel flag spellings and live streaming
./community/tools/bt.cmd //plugins/air/native/shared/air-core:air-core-test --test_filter=contract --test_output=streamed
```

Use `cargo` only for tasks outside Bazel: `cargo fmt` to apply formatting, `manual` tests (such as Docker or sbx tests),
benchmarks, `Cargo.lock` updates, and Windows cross-clippy.

### When bt refuses the module

bt refuses a module whose tests do not run under Bazel yet, and a module without a test target. It exits with code 2 and prints the commands to run. Run the first command. For a module whose tests do not run under Bazel, it is the `tests.cmd` command:

```bash
./tests.cmd --module <module> --test <pattern>
```

- `--module` — the same module as for bt.
- `--test` — FQN, wildcard pattern, or FQN#methodName

```bash
# Single test class (FQN)
./tests.cmd --module intellij.cidr.compiler.custom.tests \
            --test com.intellij.cidr.compiler.custom.CidrCustomCompilerReadTest

# Wildcard pattern
./tests.cmd --module intellij.goland.tests \
            --test com.goide.comments.*Test

# Specific test method (wildcards cannot be used with #)
./tests.cmd --module intellij.cidr.compiler.custom.tests \
            --test com.intellij.cidr.compiler.custom.CidrCustomCompilerReadTest#testSingleDefine

# Several class patterns (semicolon-separated, not with #methodName)
./tests.cmd --module intellij.platform.buildScripts.tests \
            --test 'org.jetbrains.intellij.build.FileSetTest;org.jetbrains.intellij.build.ZipTest'
```

**Simple class names like `MyTest` do NOT work** — always use FQN or wildcard (`*MyTest`).

### Community tests

Use `community/tests.cmd` for tests that belong to community-only modules:

```bash
./community/tests.cmd --module <module> --test <pattern>
```

### API checks via Bazel

In an Ultimate checkout, run `ApiCheckTest` directly through its Bazel test target. For a focused check, pass one or more comma-separated module names:

```bash
./community/tools/bt.cmd //tests/ideaProjectStructure:projectStructureTests_test \
  --filter com.intellij.ideaProjectStructure.api.ApiCheckTest \
  -- --test_arg=--jvm_flag=-Dapi.dump.test.modules.to.check=<module>[,<module>...]
```

Omit `--test_arg` to check all modules. Do not use `bazel run` for this target: it streams noisy test output and does not provide Bazel's test summary.

### Product layout and packaging changes

When changing `ProductProperties`, `productImplementationModules`, product content descriptors, plugin/module-set packaging, or generated product layout XML, also run:

```bash
./community/tools/bt.cmd //build/tests/smoke:all-products-packaging_test
```

The target pins the one class `AllProductsPackagingTest` and is tagged `manual`, so no `--filter` is needed, and no lane or wildcard pattern runs it.

### Windows PowerShell note

When running `tests.cmd` from PowerShell, pass JVM `-D...` arguments via stop-parsing mode to avoid argument mangling:

```powershell
./tests.cmd --% --module <module> --test com.example.MyTest -Dintellij.build.test.attempt.count=3
```

Without `--%`, PowerShell can alter `-D...` arguments before they reach `tests.cmd`, which may lead to errors like `Could not find or load main class ...`.

## Separate Bazel Modules

Some parts of the repository are standalone Bazel modules and must not use `tests.cmd` or `community/tests.cmd`. The tests of a module that matches a pattern in the migrated list run only under Bazel. The migrated list is `community/build/bazel-migrated-test-modules.txt`, or `build/bazel-migrated-test-modules.txt` in a community checkout. `tests.cmd` refuses such a module with an error that names the pattern. Run the module with bt:

```bash
./community/tools/bt.cmd --module <module> --filter <FQN>
```

When you have the Bazel label of the target, `./community/tools/bt.cmd <label> --filter <FQN>` runs the same target.

### `community/platform/build-scripts/bazel`

- This directory is a separate Bazel module.
- Tests in this module **must be run via Bazel from that directory**.
- Use the command documented in `community/platform/build-scripts/bazel/README.md`:

```bash
cd community/platform/build-scripts/bazel
../../../../bazel.cmd test //:bazel-generator-integration-tests --test_output=all
```

- If a request touches files under `community/platform/build-scripts/bazel`, prefer that module-local `../../../../bazel.cmd test` flow for verification.

## How tests.cmd Works

`tests.cmd` is a cross-platform script (works on Windows/Linux/macOS)

**Troubleshooting test discovery:**
- Bazel incremental compilation works correctly — remote caches do NOT cause staleness, don't waste time on `./bazel.cmd clean`

## tests.cmd Parameters

`./tests.cmd --help` prints the usage. `--debug` debugs the JVM process of the build scripts.

### Additional JVM options

Extra `-D...` arguments are passed through as JVM flags to `org.jetbrains.intellij.build.TestingOptions`:

**`-Dintellij.build.test.attempt.count=<n>`**
- The number of attempts. From the second attempt, only the failed tests run again.
- Default: 1 (no retries)
- Use 3 for flaky tests

**`-Dintellij.build.test.jvm.memory.options=<options>`**
- Custom JVM memory options for the test process
- Example: `-Xmx8g` for 8GB heap

**`-Dpass.<property>=<value>`**
- Pass arbitrary system properties to the test JVM
- The `pass.` prefix is stripped, so `-Dpass.my.flag=true` becomes `-Dmy.flag=true` in the test JVM

**Debugging:** `-Dintellij.build.test.debug.enabled=true -Dintellij.build.test.debug.port=5005 -Dintellij.build.test.debug.suspend=true` — attach IDE debugger to port 5005.

## Troubleshooting

**Tests fail with OutOfMemoryError:**
- Increase heap size: `-Dintellij.build.test.jvm.memory.options=-Xmx8g`

**Bazel build fails before tests run:**
- Check module dependencies in `.iml` file
- Consult [module-dependencies](../plugin-modules/module-dependencies/GUIDE.md)

Read [references/testing-internals.md](references/testing-internals.md) when you debug the test discovery or the runner of `bt.cmd` or `tests.cmd`. Examples are a test that is not found, the wrong tests that run, a pattern that matches no class, and the bucketing.

## Writing Tests

Always read [Writing Tests](writing-tests/GUIDE.md) before you write a new test.

## Additional Resources

- [Running and Testing Documentation](../../../../docs/IntelliJ-Platform/2_Running-and-Testing)
- [Driver UI testing](../driver-ui-tests/SKILL.md)
