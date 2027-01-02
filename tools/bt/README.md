# bt: the Bazel test wrapper

This Cargo workspace holds BT, the agent-facing wrapper over `bazel test` and `bazel build` that `community/tools/bt.cmd`
runs. Bazel
builds every crate through `rules_rs` (repository `@bt`, declared in `community/MODULE.bazel`), from the community
root and from the ultimate root. `cargo` serves the edit-test loop and rust-analyzer.

## The crate map

Run a test target from the ultimate root. From `community/`, drop the `@community` prefix.

| Crate | Content | Bazel test target |
|---|---|---|
| `crates/bt-core` | The areas of `bt.json` and their lane tables, selector resolution through accio, the selection of `--affected` and `--changed`, the bazel command line, the shard advice, BEP and `test.xml` reading, and the exit codes of `bt`. `fake` is the in-memory runtime the tests share. | `@community//tools/bt/crates/bt-core:bt-core_test` |
| `crates/bt-junit` | The JUnit XML reader: a scanner that keeps the cases of a truncated `test.xml`, and the simple-name class pattern. | `@community//tools/bt/crates/bt-junit:bt-junit_test` |
| `crates/refusal` | The refusal of a person- or agent-facing CLI: a stable code, a message, the exit code, and the details as JSON text. It has no dependency, and each tool keeps its own exit codes. | `@community//tools/bt/crates/refusal:refusal_test` |
| `bins/bt` | The binary: the command line and the help, one invocation end to end, the text digest, the `--json` payload, and the process boundary. | `@community//tools/bt/bins/bt:bt_test` |
| `bins/test-metadata` | The TeamCity step after `bazel test`: it reads each `test.xml` and prints the log link of each failed test and the code owners. | `@community//tools/bt/bins/test-metadata:test-metadata_test` |

`bt_rust_crate` in `defs.bzl` declares each crate: its library or binary, its `<crate>_test` and its `<crate>-clippy`.
It binds `rust_tool_crate`, the shared macro core in `community/build/rust-tools/defs.bzl`, to the `@bt` hub. bt-core
takes the slash-path rules from `distpath` of the distribution tools through a path dependency. `_CROSS_MODULE_CRATES`
in `defs.bzl` maps it to its target in this module, so Bazel builds it once.
`optimized_binary` of the core declares a shipped binary: one file, and always optimized. `defs.bzl` re-exports it for
the UI-lane workspace, `community/tools/vm`. The spec of a Rust tool workspace is `community/build/rust-tools/README.md`.

## The binaries

`BUILD.bazel` declares `:bt`, which `community/tools/bt.cmd` runs: `@community//tools/bt:bt` from an ultimate root and
`//tools/bt:bt` from a community root. On macOS, Linux, and Windows, the wrapper keeps a copy of the binary in the user
cache, keyed by the content of its sources and toolchain files (`polyglot_cached_build` in `polyglot-wrapper.sh` on
Unix, and `cached-build` in `polyglot-wrapper.cmd` with `polyglot-source-key.ps1` on Windows, storing `bt.exe` under
`%LOCALAPPDATA%\JetBrains\monorepo-tools\bt\<key>\bt.exe`). A call with a known key starts that copy with no Bazel, and
stores prune entries older than 7 days. Note 1 of `bt.cmd` names the paths of the key. `windows_clippy_tests` of the
core declares the Windows targets. `:test-metadata` is the step that `BazelTest` of the TeamCity DSL runs after the
tests with `bazel run`, from both roots. `:bt-windows-x86_64` and `:bt-windows-arm64` are compile checks you build by hand
(`manual`), and `:clippy-windows-x86_64` and `:clippy-windows-arm64` lint the `cfg(windows)` code from a Unix host.

## Selectors

A selector is a class name, `ClassName#method`, an FQN, a directory, a label or a pattern. One call takes several:
`bt FooTest BarTest`, `bt //a:test //b:test`, `bt //a/... //b/...`, `bt dir1 dir2`, or a mix. The classes of one test
target run in one JVM: bt passes them to the runner as `JB_TEST_FILTER`, `;`-separated, and disables the sharding of
the target. The classes of several `jps_test` targets share one `bazel test -k`, so Bazel builds and tests the targets in
parallel. One `--test_env` is global to a Bazel command, so `JB_TEST_FILTER_BY_TARGET` names the target of each class, and
the runner takes the classes of its `TEST_TARGET`. A target that the value does not name fails. The value is a part of the
cache key of each target of the run, so a new class runs all of them again. A `starter_test` starts an IDE, so its classes
run in a `bazel test` of their own after the shared one. The classes of each target also run on their own when the
list is too long for the command line, which on Windows takes 8191 characters. One digest holds every run. A run of several labels, patterns or directories passes `-k` and takes no filter. `wildcard_guards` applies
only when at least one selector is a pattern or a directory, so an explicit label keeps its tags.

`--runs <N>` runs each test N times, without the test cache (`--cache_test_results=no --runs_per_test=N`). The digest
has one failure per test with `failed k/N`, and the verdict is `FLAKY` with exit 3 when every failed test also passed.
A repeated run gives no shard advice and no class-time budget.

`bt` accepts native Bazel flag spellings directly: `--nocache_test_results` (alias of `--no-cache`), `--test_env` (alias
of `--test-env`), `--test_filter` (alias of `--filter`), `--test_output <mode>` (`summary`, `errors`, `all`, or
`streamed`), and `--unsharded` (preferred alias of `--shards 1`). Passthrough `-- --test_filter=...` also disables
sharding and suppresses `shard_advice`. Explicit `--test_output` (direct or passthrough) is forwarded without override.

## Output

The digest is for an agent that reads it whole: it stays within 40 lines and 4 KB. A longer digest keeps its first
lines, the verdict and the first failures, and its last block, the log, the kept run and the rerun; a `more` line
names `digest.txt` of the run directory under `out/bt-runs`, which holds the whole text. `--verbose`, `--json` and a
streamed run (`--test_output=all|streamed`) keep the whole digest. `--help` is one screen; `bt lanes` describes the
lanes of each area.

The stderr carries only what a reader acts on. The `> bazel …` echo comes with `--verbose` and `--dry-run`. The
`still running` heartbeat, every 30 s, comes when the stderr is a terminal, or with `BT_HEARTBEAT=1`. With `--verbose`
or `--test_output=all|streamed`, bt streams the output of bazel line by line to stderr without the 256 KiB buffer cap.
Of the lines of `brd-host` in a `--host` run, bt forwards a wait, a refusal, an error and the last lines of a failed
command.

The digest of a test run ends with a `time` line when a part took 10 s or more: the build of bt by `bt.cmd`
(`BT_SELF_BUILD_MS`, from the build metrics of its `bazel build`, absent when the cache of the wrapper had the binary),
and the bazel commands with the analysis phase that bazel reports. A part of 10 s or more gets a `note` line with its
cause and what to do. A short run has its duration on the first line.

A test run whose build failed counts the tests that ran, names each target that did not build, and keeps the output
of bazel in `bazel-output.log` of a run directory under `out/bt-runs`, which a `bazel` line names. A build error
without a located diagnostic, such as a crash of the compiler, is the `ERROR:` line of the failed action: the BUILD
file, the kind of the action and its target, the exit code, and the first message of the action.

The advice of a run is for the maintainer of a lane: the `shards` lines of the targets that want more shards, and the
`class-time budget (advisory)` line of a lane with a `classTimeBudget`. A run shows them with `--advice`, and in CI
(`TEAMCITY_VERSION` or `CI`). The `--json` payload lists the class-time budget violations in every run, and the shard
advice with `--advice`. Pass `--enforce-time-budget` to fail with exit 3 when a class exceeds its budget. The rules of
the shards and `bt shards --write` are in [docs/shards.md](docs/shards.md).

## CI

A TeamCity build runs its tests with the Bazel runner, because the runner imports the tests and the logs. bt helps it in
two steps:

- `bt ci-plan --parameter <name>` runs before the tests. It sets the parameter to `--local_test_jobs=<n>`, from the CPUs
  and the memory of the agent. `bins/bt/src/ci_plan.rs` holds the numbers.
- `test-metadata` runs after the tests. It names each class over the `classTimeBudget` of a lane in one warning of the
  build log, and never fails the build.

## Areas

`bt.json` at the checkout root names each area: a repo-relative directory, and the lane table of that directory.
`crates/bt-core/src/areas.rs` and `crates/bt-core/src/lanes.rs` give the two shapes. `--lane` reads the lane tables, and
a module inside an area runs without the migrated list. A checkout without `bt.json` has no area: a label, a pattern, a
directory, a class and a module resolve. A product joins bt through `bt.json` alone, and bt holds no name of an area.
`bt --help` names the lanes of each area that `bt.json` names, and `bt lanes` describes them.

## Affected runs

`--lane <name> --affected [--base <rev>]` and `<pattern|dir>... --affected [--base <rev>]` run only the test targets
that a change can break. `crates/bt-core/src/affected_targets.rs` holds the rules. The change is each path that differs
from the merge base of HEAD and `master`, or of HEAD and `<rev>`: the commits after the merge base, the index, the work
tree and each untracked file that git does not ignore. A `git diff` of the two trees gives the commits, and one `git
status` gives the local changes. When `master` was rebased, `git merge-base --fork-point` finds its earlier tip that
HEAD started from in the reflog, so the unpublished commits of `master` are not a part of the change. The status runs in
the mode of `status.showUntrackedFiles`, because git keeps the untracked cache of the index only for that mode. In the
normal mode, `git ls-files --others` then lists the files of each untracked directory. The status writes no index. `brd
lease get` hands out a lease whose index holds a current fsmonitor token and untracked cache, so the status takes about
1.4 s in the monorepo. For non-lane runs, the resolved labels form the query universe and `wildcard_guards` supplies tag
exclusions. `--affected` rejects class selectors, `--module`, and `--filter`.

A path joins the selection by the first rule that answers:

1. `bt.json` and the lane table (for a lane run), a file of the Bazel configuration, and a path at or under
   `affected.toolchainPaths` of the lane table select the whole scope. The configuration is `MODULE.bazel`, a
   `*.MODULE.bazel`, `MODULE.bazel.lock`, a `.bazelrc` or `*.bazelrc`, `.bazelversion`, `.bazelignore`, `.bazeliskrc`,
   `REPO.bazel`, a `WORKSPACE`, a `.bzl`, and the manifests and lock files that a module extension reads: `Cargo.toml`,
   `Cargo.lock`, `package.json`, `pnpm-lock.yaml`, `pnpm-workspace.yaml` and `bun.lock`. The bazel wrapper `bazel.cmd`
   is not configuration: it starts bazelisk, and `.bazelversion` names the Bazel version. A toolchain path holds the
   files that Bazel reads through a toolchain, which the query graph does not show.
2. A path under a directory of the `.bazelignore` of its repository reaches no sandboxed test. The repositories are the
   main one and each `local_path_override` of the root `MODULE.bazel`, by its module name: `community/` is `@community`.
3. A `BUILD.bazel` that came or went selects the whole scope, because files move between packages. A changed one gives
   the rules of its package and the file itself.
4. A path above which no `BUILD.bazel` is, up to the root of its repository, selects the whole scope.
5. A deleted file gives the rules of its package, because a glob of one of them held it.
6. Each other path is the source file label of its package.

One native `bazel query --keep_going --output=label` answers the rest. It intersects the admitted test targets of the
universe (`kind(".*_test", <universe>)` filtered by `--test_tag_filters` and excluding `manual`) with the union of:

- `rdeps(<admitted test targets>, set(<inputs>))` for the changed files and packages. The walk does not start from the
  whole universe, because Bazel downloads each external repository that it reaches,
- `set(<matched checkoutReaders>)` for declared readers whose globs match a changed path, and
- `attr(tags, ..., attr(tags, ..., kind(".*_test", <universe>)))` for unsandboxed and uncached (`no-sandbox|local` with
  `external|no-cache`) tests outside `affected.checkoutReaders`.

The expression goes through `--query_file` and the labels through `--output_file`. Bazel skips the label of a file that
no rule reads, and bt accepts that partial result (exit 3). Any other query error, such as a broken `BUILD.bazel`,
selects the whole scope so the test run shows it. Any exit code other than 0 or 3 is exit 6.

The test run passes the selected labels through `--target_pattern_file=out/bt/affected-targets.txt` and adds
`--skip_incompatible_explicit_targets`. Bazel takes a selected target whose inputs did not change from the cache. A
`note` line names the selection. A selection without a test target is exit 0 with `NOTHING AFFECTED`, and it runs no
test. `--dry-run` runs the query and no test: it prints the changed paths, the selected labels, the `bazel query`
command, and the test command. The `--json` payload has `affected`: the base, the merge base, the count of the changed
paths, the reason of a whole-scope run (`wholeLane`), and the selected labels.

A revision such as `master` or `HEAD` names another commit in a host slot of `brd-host`, so `--affected` there needs
`--base`. `bt --host` gives the host `--base <merge base>`, the merge base of HEAD and the base of the caller in this
checkout. It is an ancestor of HEAD, so the host has it.

## Changed runs

`--changed [--base <rev>]` runs the JVM test classes that reach the change and the Rust tests of the changed crates, for
the edit loop. `--affected` is the gate before a commit: it runs each test target that reads a changed path, whole, by a
bazel query. For the classes, `--changed` asks
`accio tests --changed --base <merge base>` which tests call a changed declaration, and runs those classes alone, in
the test target of each, as `bt <fqn> <fqn>...` does. `crates/bt-core/src/changed_tests.rs` holds the rules. The
change and the merge base are the ones of `--affected`.

accio names each test by its file and its declaration, without the FQN. One `accio symbol` call for the class names
gives the FQN of the class of each file, and the FQN resolves as a class selector does, so a class that several test
targets of one module run goes to the main one. accio names an abstract test class and not its subclasses, so
`accio implementations` gives the subclasses that run in its place.

For a changed `.rs` file, each test target of its crate runs whole. The crate is the nearest package above the file, when
that package has a Rust test. One `bazel query` over these packages, without `--keep_going`, names the targets and their
tags, and a package that does not load is exit 6 with the error of Bazel. Clippy and rustfmt targets do not run. The
tests of a crate that depends on a changed crate do not run either, and a `note` line says so: `--affected` runs them. The
Rust targets have a bazel run of their own, before the classes. The class list of the other run is an input of each test
action, so in one run each new list would take the Rust tests out of the cache. `crates/bt-core/src/crate_tests.rs` holds
the rules.

A change of another file, or of a `.rs` file without such a crate, is counted in a `note` line, and nothing checks it: run
the test target of that file by its label.

accio names only the JVM tests, so it reads only the changes of `.kt` and `.java` files. A change without one does not ask
accio. `accio tests` has no option for the languages of the changes, and without one it
walks the callers of each Rust, Starlark and JavaScript change too (JetBrains/accio#5279). So for a change of several
languages, bt gives `--base` a commit of its own: the `.kt` and `.java` files of the real base, and each other file as
in the work tree. It writes that commit as it writes the one of a green run, and no ref names it. The report and the
`--json` payload keep the real base. When git cannot write the commit, accio gets the real base and the run takes
longer.

After a green run, the next `--changed` takes only what changed since, and its `note` line says so. bt writes the work
tree as a commit before accio selects the tests, through a copy of the index, and untracked files are a part of it. An edit
during the run is then a change of the next run. When every test passed, the file `bt/changed-green` in the git directory
of the work tree names the commit. Its parent is the merge base, so a rebase makes the next run take the whole
change again. These runs keep the earlier state: a run that is not `PASS`, a run with a flag after `--`, which can narrow
its tests, and a run whose accio answer the time or a limit cut short. An answer that is partial only by the depth of the
walk is enough, because the earlier state would give the same answer again. Almost every answer is. `--base <rev>` turns
this off: `--changed --base master` runs the tests of the whole change. A run that leaves a class out names it once, and the
next run does not repeat it. No ref names the commit, so `git gc` can remove it after two weeks, and the next run then
takes the whole change.

The edit loop leaves out a slow target: one with a tag that a lane table excludes from broad runs, or with the tag
`manual`. These are the targets that `--lane fast` leaves out. A class that `bt <fqn>` refuses with exit 2, such as a class
of a module outside the migrated list, is left out too, and the other classes run. A `note` line names both. When the
run leaves out every test, the answer is `NOTHING RUN` with exit 0. The answer of accio is structural and can be partial: a change outside a
declaration is not analysed, and a walk stops at its depth. A partial answer is one `note` line with the first clauses
of the reason of accio. A change without a test is `NOTHING CHANGED` with exit 0. `--dry-run` prints the
classes of each target and the commands. The `--json` payload has `changed`: the base, the merge base, `green` for a run since the last green one, the count of
the changed paths, the classes, the Rust `targets`, the `skipped` targets, the `refused` classes, and the reason of a partial list. `--changed` stands alone: a selector, `--lane`,
`--module`, `--filter` and `--affected` beside it are refused. On a host, `bt --host` gives `--base <merge base>` as it
does for `--affected`.

## Classes

A class name or an FQN resolves in the whole repository, through the pinned accio of the checkout:
`community/tools/accio.cmd`, or `tools/accio.cmd` in a community checkout. bt never runs an accio of the PATH.
`crates/bt-core/src/selector.rs` resolves it, and `crates/bt-core/src/accio.rs` reads the answers.

1. `accio symbol <name> --kind class --limit 200` gives the classes. A name with more classes than the limit is refused:
   pass the FQN.
2. `accio modules --paths <file>...` gives the module root of each class. The JPS module whose test source root holds
   the file owns the class. A class outside every test source root is no test class.
3. The test target and the module rule are the ones of `--module`, below, for the owner. The JUnit tags of the class
   come from its file. bt reads the file only when a test target of the module names a tag.
4. Two classes of one simple name are refused with both FQNs and their labels.

The filter is `<FQN>[#method]`. The runner finds an `@Nested` class only through its outer class, so a nested class
without a method runs through its outer class, and a `note` line says so. bt passes no `--no-build`, so accio builds
or refreshes its index by itself. bt sets `ACCIO_WAIT` to 1800 s, because the 90 s default of accio is too short for a
slot without an index under a high load. A failed call of accio is exit 6 with the code `accio_failed`. Its message
names the last lines of the stderr and of the stdout of accio, because accio writes its error to stdout.

A package is no selector, and neither is a JPS module name: both are dotted lower-case words. Run a package with
`--module <module> --filter <package>`.

## Modules

`--module <jps module>` runs the test target of a JPS module. `crates/bt-core/src/modules.rs` resolves it. A test
target is a `jps_test`, or a `starter_test` of `//build:starter_test.bzl`, the macro that wraps `jps_test` for an IDE
Starter test. accio reads the rule kind from the text of the `BUILD.bazel`, not from `bazel query`.

1. `.idea/modules.xml` at the checkout root gives the directory of the module's `.iml`.
2. `accio modules --paths <dir>` gives the targets of the `BUILD.bazel` of that directory. The test target is the one
   whose `runtime_deps` name a library of the module or its `_test_lib`. A library belongs to the module when accio
   gives it the module: its `module_name`, or the `build <module>` section that the BUILD generator writes. One
   directory can hold several modules, so each module gets its own target, or none. accio gives only the keys of
   `env`, so bt reads the value of `JB_TEST_JUNIT5_FILTERS` from the text of the `BUILD.bazel`. A target without the
   variable, or with only `exclude-` options, is the main target. A target with another option, or with a class list in
   `JB_TEST_FILTER`, runs a named subset. It takes its own classes, and the other ones only when the module has no main
   target. A class whose declaration carries a JUnit `@Tag` runs in the
   target whose `include-tag` names that tag. A class whose tag only an `exclude-tag` of the main target names is
   refused with exit 6.
3. The label is `//<dir>:<name>`. In an ultimate root, a directory under `community/` gives
   `@community//<rest>:<name>`.

The module runs when the migrated list names it, or when an area owns its directory. The migrated list is
`community/build/bazel-migrated-test-modules.txt`, or `build/bazel-migrated-test-modules.txt` in a community
checkout. `tests.cmd` reads the same list. bt refuses every other module with exit 2 and the code
`module_not_migrated`. The message gives the `./tests.cmd --module <module> --test <FQN>` command, and it gives the
label for an explicit run. A module without a target of its own gets the code `module_without_test_target` and the same
`tests.cmd` command. When the `BUILD.bazel` declares exactly one main test target, this refusal also gives the
label of that target for an explicit run.

`--filter` (alias `--test_filter`) takes an FQN, `FQN#method`, a dotted package, or a Rust libtest filter (`mod::test`,
a trailing `::` prefix such as `local_ahp_tests::`, or a single-segment `snake_case` name such as `contract`). A package
requires at least one dot whose segments start with a lower-case letter. The JUnit tags of the class of an FQN pick the
target, as in step 2. bt passes a package as `--test_filter` too, and the runner selects the classes of the package and
of its sub-packages. A `--test_env` of `JB_TEST_JUNIT5_FILTERS` would lose to the `env` of a target that pins the
variable. A package keeps the shards of the target; class and libtest filters run unsharded. The JUnit runner reads
`--test_filter` as one class name prefix or one `Class#method`, and it reads the value only when the test JVM starts,
after the build. So bt reads the value first, in `canonical_filter` of `bt-core`. It changes a value with a clear
meaning into the form of the runner, and a `note` line names the change: `pkg.Class.method`, a simple `Class#method`
(accio gives the FQN), `pkg.Outer.Inner`, and `pkg.*`. It refuses a regex, a list and another wildcard with exit 2. For
a NO TESTS run with `--filter`, the `hint` line of the digest names what the filter selects, see `no_tests_hint`. The
hint does not change the status or the exit code.

When the runner stops before its first test, Bazel writes only `exited with error code N`. The digest then adds the last
exception of the runner log and its frames.

## Builds

`bt build <pattern>...` runs `bazel build --config=bt -k` over target patterns that start with `//` or `@`, reusing the
UI flags from `community/common.bazelrc`. The digest is `BUILD OK`, or `BUILD FAILED` with the build errors and the
targets that did not build. A
build error is a compile error, or the description of a loading or analysis failure in the BEP, such as `no such
package`. A `BUILD FAILED` test run names the same build errors, and it shows the tail of the bazel output on the
stderr when it has none. `bins/bt/src/build.rs` holds `bt build`. The exit code is 0, 5 for a build failure, or 6 for
any other exit of bazel.

Bazel exits 0 for a pattern under an ignored directory: it only warns, and it builds nothing for that pattern. So a
green build is `BUILD OK` only when the BEP names a completed target and bazel dropped no pattern. Otherwise the digest
is `BUILD EMPTY` and the exit code is 4. In the ultimate root, the root `.bazelignore`
lists `community`, so `//community/<rest>` runs as `@community//<rest>`, as a directory selector does. A test run maps
its label the same way. bt runs every pattern in the checkout root, whatever the working directory. A `//` pattern
whose directory is not in the checkout is refused with exit 2, and the message names the `@community` spelling when
the directory is under `community/`.
`--json`, `--dry-run`, `--verbose` and `--host` work as for a test run.

## Runs on another machine

`--host <alias>` runs the same command on another machine, such as `bt --host <alias> --lane <name>`. The flag can stand
before or after the selector. `bins/bt/src/remote.rs` starts `brd-host` of Branch Deck, and the agent `brd-host serve`
on the host does the rest. bt finds `brd-host` on the PATH, else at `~/.local/bin/brd-host`, where `brd install` links
it. Without it, bt refuses with 6 and `host_not_installed`, and the message names `brd install`. The contract of
`brd-host` is `openspec/specs/cli/host/spec.md` of Branch Deck. No step of a run uses ssh. The command line is:

```sh
brd-host run <alias> --nice 0 --no-outputs --fetch out/bt-runs --report-fd 3 -- ./community/tools/bt.cmd <args>
```

1. `brd-host` writes HEAD and the local changes as one commit, untracked files included and ignored files left out.
   The index, the files and the refs of the checkout stay as they are, and no ref names the commit. A clean checkout
   ships HEAD itself.
2. `brd-host` sends the git objects that the host lacks, as a thin pack, to the main repository of the host.
   The host file that `brd-host setup` writes names that repository.
3. The agent checks out the commit in a host slot, and runs `./community/tools/bt.cmd` there with the same arguments,
   less `--host`. Its stderr and the lines of `brd-host` stream here as they come. The stdout of `brd-host` is the
   digest or the `--json` payload, and bt reads it. `brd-host` writes one JSON report of the run to the descriptor 3:
   the exit code of the command, the commit, the fetched files, or a refusal code. The exit code of the command is the
   exit code here. A refusal of `brd-host` is 6, with the code `host_<code>` and the exit code of `brd-host` in the
   details (`{"brd_host_exit": 75}` when the command did not run). bt never runs the command locally after a
   refusal: `heavy_timeout` and `superseded` also exit 75, and their run belongs on the host.
4. The new run directories of `out/bt-runs` come back to `out/bt-runs` here, and the digest names each local copy.
5. The run lives on the agent, not on the connection, and `brd-host` follows it again after a lost connection.
   `brd-host` stays in the process group of bt, so Ctrl+C reaches it, and bt only waits. Ctrl+C cancels the run on the
   host and shows its output to the end. A second Ctrl+C leaves at once with 6, and with `--json` it writes the payload
   of an infrastructure outcome.
6. A host that has none of the commits near HEAD would need the whole history. `brd-host` refuses that, and bt
   passes the refusal on as `host_behind` with the message of `brd-host`.

### The host slots

The host lends each run a host slot of Branch Deck for that run only: the slot that this checkout used last, else the
one used longest ago, else the run waits in a queue, one line a minute. `brd-host` names the affinity of a checkout
from its path. The host keeps a fixed set of warm slots, so two checkouts never make it clone and nothing returns a
slot by hand.

## Links into the UI-lane workspace

The UI-lane workspace, `community/tools/vm`, links crates of this workspace through path
dependencies. `avl.bzl` there maps each such crate to its label in this module (`_CROSS_MODULE_CRATES`), so Bazel
builds it once. rules_rs reads the `[package]` and `[dependencies]` of such a crate without this workspace. The same
holds for a crate of this workspace that such a crate links, such as `refusal`. So each of these crates spells each
`[package]` field and each normal dependency inline. Keep the values equal to `[workspace.package]` and
`[workspace.dependencies]`.

That build links this workspace's `serde`, `serde_json` and `regex`, which are other crates than the ones the UI-lane
workspace links. Cargo unifies them, so only Bazel shows the difference. A public API of a linked crate therefore
hands a value across as JSON text (`Refusal::details_json_text`, `Affected::to_json_text`, `LaneCount::to_json_text`),
and takes no `regex::Regex` and no `serde_json::Value` from its caller.

## Verification

```sh
cd community && ./bazel.cmd test //tools/bt/...   # runs clippy tests (community as root Bazel module)
node --test community/tools/polyglot-wrapper.test.mjs
./community/tools/code-gates.cmd community/build/rust-tools   # no copy-paste clone in the Rust tools
cd community/tools/bt && cargo test && cargo clippy --all-targets
./community/tools/bt.cmd //community/tools/bt/... //community/tools/vm/crates/avl-affected/... //community/tools/vm/crates/avl-vm/... //community/tools/vm/crates/air-trace/...
```

The clippy tests run only from `community/` through `./bazel.cmd test`. In an ultimate checkout `bt.cmd` resolves the
ultimate root, where this module is an external repository and the clippy aspect of rules_rust skips its targets. There
the tests are incompatible, and `bazel test` reports them as skipped.
