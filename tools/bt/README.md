# bt: the Bazel test wrapper

This Cargo workspace holds BT, the agent-facing wrapper over `bazel test` and `bazel build` that `community/tools/bt.cmd`
runs. Bazel
builds every crate through `rules_rs` (repository `@bt`, declared in `community/MODULE.bazel`), from the community
root and from the ultimate root. `cargo` serves the edit-test loop and rust-analyzer.

## The crate map

Run a test target from the ultimate root. From `community/`, drop the `@community` prefix.

| Crate | Content | Bazel test target |
|---|---|---|
| `crates/bt-core` | The areas of `bt.json` and their lane tables, selector resolution through accio, the suite catalog, the selection of `--affected`, the bazel command line, the shard advice, BEP and `test.xml` reading, and the exit codes of `bt`. `fake` is the in-memory runtime the tests share. | `@community//tools/bt/crates/bt-core:bt-core_test` |
| `crates/bt-junit` | The JUnit XML reader: a scanner that keeps the cases of a truncated `test.xml`, and the simple-name class pattern. | `@community//tools/bt/crates/bt-junit:bt-junit_test` |
| `crates/refusal` | The refusal of a person- or agent-facing CLI: a stable code, a message, the exit code, and the details as JSON text. It has no dependency, and each tool keeps its own exit codes. | `@community//tools/bt/crates/refusal:refusal_test` |
| `bins/bt` | The binary: the command line and the help, one invocation end to end, the text digest, the `--json` payload, and the process boundary. | `@community//tools/bt/bins/bt:bt_test` |

`bt_rust_crate` in `defs.bzl` declares each crate: its library or binary, its `<crate>_test` and its `<crate>-clippy`.
It binds `rust_tool_crate`, the shared macro core in `community/build/rust-tools/defs.bzl`, to the `@bt` hub. bt-core
takes the slash-path rules from `distpath` and the file listing of a checkout from `checkout-files`, two crates of the
distribution tools, through path dependencies. `_CROSS_MODULE_CRATES` in `defs.bzl` maps them to their targets in this
module, so Bazel builds each once.
`optimized_binary` of the core declares a shipped binary: one file, and always optimized. `defs.bzl` re-exports it for
the Air UI-lane workspace. The spec of a Rust tool workspace is `community/build/rust-tools/README.md`.

## The binaries

`BUILD.bazel` declares `:bt`, which `community/tools/bt.cmd` runs: `@community//tools/bt:bt` from an ultimate root and
`//tools/bt:bt` from a community root. `windows_clippy_tests` of the core declares the Windows targets.
`:bt-windows-x86_64` and `:bt-windows-arm64` are compile checks you build by hand (`manual`), and
`:clippy-windows-x86_64` and `:clippy-windows-arm64` lint the `cfg(windows)` code from a Unix host.

## Areas

`bt.json` at the checkout root names each area: a repo-relative directory, and the lane table of that directory.
`crates/bt-core/src/areas.rs` and `crates/bt-core/src/lanes.rs` give the two shapes. `--lane` reads the lane tables, a
flow or a suite selector reads the suite catalog of one area, and a module inside an area runs without the migrated
list. A checkout without `bt.json` has no area: a label, a pattern, a directory, a class and a module resolve, and a
flow or a suite selector refuses. The ultimate checkout names `plugins/air`, with its lane table
`plugins/air/tests/integration/lanes.json`.

## Affected runs

`--lane <name> --affected [--base <rev>]` runs the test targets of the lane that a change can break.
`crates/bt-core/src/affected_targets.rs` holds the rules. The change is each path that differs from the merge base of
HEAD and `master`, or of HEAD and `<rev>`: the commits after the merge base, the index, the work tree and each untracked
file that git does not ignore. A `git diff` of the two trees gives the commits, and one `git status` gives the local
changes. A run that reads the tree for the check record takes the local changes of that status. `--affected` takes no
selector and no `--filter`.

A path joins the selection by the first rule that answers:

1. `bt.json`, the lane table, a file of the Bazel configuration, and a path at or under `affected.toolchainPaths` of the
   lane table select the whole lane. The configuration is `MODULE.bazel`, a `*.MODULE.bazel`, `MODULE.bazel.lock`, a
   `.bazelrc` or `*.bazelrc`, `.bazelversion`, `.bazelignore`, `.bazeliskrc`, `REPO.bazel`, a `WORKSPACE`, a `.bzl`,
   `bazel.cmd`, and the manifests and lock files that a module extension reads: `Cargo.toml`, `Cargo.lock`,
   `package.json`, `pnpm-lock.yaml`, `pnpm-workspace.yaml` and `bun.lock`. A toolchain path holds the files that Bazel
   reads through a toolchain, which the query graph does not show.
2. A path under a directory of the `.bazelignore` of its repository reaches no sandboxed test. The repositories are the
   main one and each `local_path_override` of the root `MODULE.bazel`, by its module name: `community/` is `@community`.
3. A `BUILD.bazel` that came or went selects the whole lane, because files move between packages. A changed one gives
   the rules of its package and the file itself.
4. A path above which no `BUILD.bazel` is, up to the root of its repository, selects the whole lane.
5. A deleted file gives the rules of its package, because a glob of one of them held it.
6. Each other path is the source file label of its package.

One `bazel query --keep_going` answers the rest:
`rdeps(<lane patterns>, set(<labels>)) + set(<readers>) + attr(tags, 'no-sandbox|local', kind('.*_test', <lane patterns>))`.
It writes `--output=streamed_jsonproto` with the tags and the inputs of each rule. The expression goes through
`--query_file` and the answer through `--output_file`. Bazel skips the label of a file that no rule reads, and bt takes
that error. Each other error of the query, such as a `BUILD.bazel` that does not load, selects the whole lane, so the
test run shows it. A query that exits with another code than 0 or 3 is exit 6.

A selected target is a test rule under a pattern of the lane, without `manual`, and admitted by the
`--test_tag_filters` of the lane. The reverse edges of the answer give the changed paths of each target. A test that
runs outside the sandbox and never caches (`no-sandbox` or `local`, with `external` or `no-cache`) reads files that the
graph does not name. `affected.checkoutReaders` of the lane table names the globs of its inputs by its label: `*` inside
one segment, `**` for any segments. A changed path that a glob matches selects the target. Such a test without a row
runs on each change, so a missing row costs time and never misses a test. The libraries that the lane builds apart
(`buildsExcludedTestLibs`) build only when the change reaches them.

The test run names the labels through `--target_pattern_file=out/bt/affected-targets.txt`, so no list passes the command
line, and it passes `--skip_incompatible_explicit_targets`, because a named label of a target that is incompatible with
the host fails without it. Bazel takes a selected target whose inputs did not change from the cache. A `note` line names
the selection. A selection without a test target is exit 0 with the line `NOTHING AFFECTED`, and it runs no test.
`--dry-run` runs the query and no test: it prints each changed path with what it reaches, each target with its first
reason, the query and the test command. The `--json` payload has `affected`: the base, the merge base, the count of
the changed paths, the reason of a whole-lane run, and the selected labels.

A revision such as `master` or `HEAD` names another commit in a host slot of `brd-host`, so `--affected` there needs
`--base`. `bt --host` gives the host `--base <merge base>`, the merge base of HEAD and the base of the caller in this
checkout. It is an ancestor of HEAD, so the host has it.

## Classes

A class name or an FQN resolves in the whole repository, through the pinned accio of the checkout:
`community/tools/accio.cmd`, or `tools/accio.cmd` in a community checkout. bt never runs an accio of the PATH.
`crates/bt-core/src/selector.rs` resolves it, and `crates/bt-core/src/accio.rs` reads the answers.

1. The committed suite documents give the classes of the UI lanes. Such a class runs in the lane of its document.
2. `accio symbol <name> --kind class --limit 200` gives the other classes. A name with more classes than the limit is
   refused: pass the FQN.
3. `accio modules --paths <file>...` gives the module root of each class. The JPS module whose test source root holds
   the file owns the class. A class outside every test source root is no test class.
4. The test target and the module rule are the ones of `--module`, below, for the owner. The JUnit tags of the class
   come from its file. bt reads the file only when a test target of the module names a tag.
5. Two classes of one simple name are refused with both FQNs and their labels.

The filter is `<FQN>[#method]`. The runner finds an `@Nested` class only through its outer class, so a nested class
without a method runs through its outer class, and a `note` line says so. bt passes no `--no-build`, so accio builds
or refreshes its index by itself. bt sets `ACCIO_WAIT` to 1800 s, because the 90 s default of accio is too short for a
slot without an index under a high load. A failed call of accio is exit 6 with the code `accio_failed`. Its message
names the last lines of the stderr and of the stdout of accio, because accio writes its error to stdout.

A package is no selector, and neither is a JPS module name: both are dotted lower-case words. Run a package with
`--module <module> --filter <package>`.

## Shards

A test target runs in the shards of the `shard_count` of its `BUILD.bazel`, and a target without it runs in one shard.
bt runs one `bazel test` and passes no `--test_sharding_strategy`, so Bazel takes `explicit`. A class or a method
filter runs its target in one JVM (`--test_sharding_strategy=disabled`), also when the target declares a
`shard_count`. `--shards 1` and a lane that names one shard do the same. bt refuses `--shards` with a higher count, and
a lane table that names one. A `--test_sharding_strategy` after `--` wins over bt. With `forced=N` Bazel also shards
each Rust clippy target, whose runner does not report sharding, and fails it.

The JUnit runner never splits a top-level class. After a run without a test filter, a `shards` line of the digest names
each target whose class times of the run want more shards than it ran. A target wants one shard per 90 s, or per the
seconds of its heaviest top-level class when that class takes more, at most 8. The line names the shards and the
seconds of the run, and the `shard_count` to set in the `BUILD.bazel`. A target that passed gets the line only when
its seconds exceed 1.5 times 90 s per shard, so a target near the edge, or a loaded host, gives no line in each run.
The advice never names a lower count. bt changes no file for it. The `--json` payload lists the same targets in
`shardAdvice`. A run with a test filter gives no advice, because it times only some classes. An unsharded run, also
one with a `--test_sharding_strategy` after `--`, gives none either. `crates/bt-core/src/shard_advice.rs` gives the
rule.

A target whose shards are uneven gets another `shards` line. Its slowest shard takes more than 1.5 times an even
shard, which is its class seconds over its shards, or its heaviest top-level class when that class takes more. The line
names `bt shards --write <label>`. A target that wants more shards, or that has a shard timeout, gets only that line.

`bt shards --write <pattern>...` runs the test targets that the patterns name, as a bt run without a filter and
without the test cache (`--cache_test_results=no`), and records the shares of their heavy test classes. A pattern is a
label, `//pkg:all` or `//pkg/...`. Each shard runs again under one load, because a cached shard holds the times of
another run under another load. So a write costs the whole test time of its targets. The command reads only the
reports of its own run, so the shares belong to the tree of the checkout. It takes no `--filter`, no `--shards` and no
`--host`: each would give other shares, or put the files on another machine.

Each target of the run gets one line, in the order of the labels. A target that ran in more than one shard gets the
file `<target name>.class-weights.tsv` beside its `BUILD.bazel`, of the main repository or of `@community`. Its first
line names the label and the command, then one row per heavy top-level class follows, `<percent><TAB><binary class
name>`, sorted by the name. The percent has two decimals: the seconds of the class over the seconds of all classes of
the target in the run, rounded down, so the rows of a run sum to at most 100 percent. The entry and the leave of a row
compare the exact share. The file holds shares and no seconds, because the seconds of a class scale with the load of the
machine, by a factor of 6 between an idle host and a loaded lane. A nested class counts in its top-level class. A
class without a row gets its weight from the test plan, the rest of the 100 percent shared evenly, so the rows sum to
at most 100 percent.

A target whose classes took no time gets a `skip` line, and for a pattern one line counts the targets of one shard. A
target gets a `refuse` line when fewer shards reported than the `shard_<k>_of_<n>` of its report paths names, when a
shard came from the cache, when a shard wrote no report of the runner or timed out, when a class ran in two shards,
when it did not build, when its file on the disk is no valid table, and when the write fails. A failed test does not
stop the file, because its shard wrote its report, and the line says so. The command goes on after a refusal. Its exit
code is the code of the run, and at least 3 when a target was refused. A run that bazel ended without a verdict, such
as after an interrupt, refuses each target and writes no file.

A class enters at 2.5 % of an even shard: 2.5 / K percent for a run of K shards, about 2 s with shards of 90 s. The
threshold applies to the share before rounding, so a row can show less, such as 0.31 for 2.5 / 8. The share of a class varies between runs, and each change of the file reruns every shard of the target. So a write merges
the run with the rows of the file. A row keeps its value while the new share stays within a factor of 1.5 of it. A row
leaves when its class is not in the run, or when its share is below the entry share divided by 1.5. When the merged
rows sum to more than 100 %, every row comes from the run, and the line says so. A row of the file above 100.00, a
class of two rows, or rows that sum to more than 100.00 make the file no valid table. `--fresh` ignores the file and
takes each row from the run. The line names how many rows changed, entered and left against the file on the disk, also
with `--fresh`, and bt does not write a file whose text stays. For a new file the output names the line `class_weights = "<file name>"` to add to the `jps_test`
call. `--dry-run` runs the targets and writes nothing. `bins/bt/src/shards.rs` holds the command.

A run over many targets writes the Bazel profile `out/bt/profile.json.gz`. A run of one target writes no profile, so
the profile of the last run over many targets stays.

A shard that hits the Bazel timeout of its target is a shard timeout. The digest names the shard and the test where it
stopped, and that test is not a failure. The `--json` payload lists the shard in `shardTimeouts`. Such a target also
gets a `shards` line, without the margin, because its times are lower bounds: it wants one shard more than it ran, but
no more shards than its top-level classes. When one more shard cannot help, because the classes are no more than the
shards or one class fills a shard alone, the line says to raise the timeout or to split the class.

The digest of a test run ends with a `time` line: the build of bt by `bt.cmd` (`BT_SELF_BUILD_MS`, from the build
metrics of its `bazel build`), the two reads of the check record, and the bazel commands with the analysis phase that
bazel reports. A narrow cached run is almost all of that, so the line shows where its time went without a profile. A
part of 10 s or more gets a `note` line with its cause and what to do.

A test run whose build failed counts the tests that ran, names each target that did not build,
and keeps the output of bazel in `bazel-output.log` of a run directory under `out/bt-runs`, which a `bazel` line names.
A build error without a located diagnostic, such as a crash of the compiler, is the `ERROR:` line of the failed action:
the BUILD file, the kind of the action and its target, the exit code, and the first message of the action.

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
   variable, or with only `exclude-` options, is the main target. A target with another option runs a named subset,
   and it runs only when the module has no main target. A class whose declaration carries a JUnit `@Tag` runs in the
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

`--filter` takes an FQN, `FQN#method` or a package, as for a label. A package is a dotted name whose segments start
with a lower-case letter. The JUnit tags of the class of an FQN pick the target, as in step 2. bt passes a package as
`--test_filter` too, and the runner selects the classes of the package and of its sub-packages. A `--test_env` of
`JB_TEST_JUNIT5_FILTERS` would lose to the `env` of a target that pins the variable. A package keeps the shards of
the target. The JUnit runner reads `--test_filter` as one class name prefix or one `Class#method`, and it
reads the value only when the test JVM starts, after the build. So bt reads the value first, in `canonical_filter` of
`bt-core`. It changes a value with a clear meaning into the form of the runner, and a `note` line names the change:
`pkg.Class.method`, a simple `Class#method` (accio gives the FQN), `pkg.Outer.Inner`, and `pkg.*`. It refuses a regex, a
list and another wildcard with exit 2. For a NO TESTS run with `--filter`, the `hint` line of the digest names what the
filter selects, see `no_tests_hint`. The hint does not change the status or the exit code.

When the runner stops before its first test, Bazel writes only `exited with error code N`. The digest then adds the last
exception of the runner log and its frames.

## Builds

`bt build <pattern>...` runs `bazel build -k` over target patterns that start with `//` or `@`, with the UI of bazel
silenced. The digest is `BUILD OK`, or `BUILD FAILED` with the build errors and the targets that did not build. A
build error is a compile error, or the description of a loading or analysis failure in the BEP, such as `no such
package`. A `BUILD FAILED` test run names the same build errors, and it shows the tail of the bazel output on the
stderr when it has none. `bins/bt/src/build.rs` holds `bt build`. The exit code is 0, 5 for a build failure, or 6 for
any other exit of bazel.

Bazel exits 0 for a pattern under an ignored directory: it only warns, and it builds nothing for that pattern. So a
green build is `BUILD OK` only when the BEP names a completed target and bazel dropped no pattern. Otherwise the digest
is `BUILD EMPTY`, the exit code is 4, and the build records nothing. In the ultimate root, the root `.bazelignore`
lists `community`, so `//community/<rest>` runs as `@community//<rest>`, as a directory selector does. A test run maps
its label the same way. bt runs every pattern in the checkout root, whatever the working directory. A `//` pattern
whose directory is not in the checkout is refused with exit 2, and the message names the `@community` spelling when
the directory is under `community/`.
`--json`, `--dry-run`, `--verbose` and `--host` work as for a test run.

## The check record

A green run records the tree of the checkout that it saw, for `brd lease pick` of Branch Deck. A repository whose
`.branchdeck.toml` sets `pick_requires_check` in `[lease]` lands a lease only when a record names the tree of its HEAD.
bt is the only writer. `bins/bt/src/check.rs` holds the rules:

1. Only a linked work tree records, such as a lease of Branch Deck: its `.git` is a file. The main checkout pays one
   stat and records nothing, because no pick lands it. A host slot of `brd-host` records nothing either: the agent
   sets `BD_HOST_RUN` for its command, no pick lands the slot, and the client records the commit (rule 5).
2. The tree is `HEAD^{tree}` of a clean work tree. With local changes, it is the tree that `git add -A` would give,
   which `Runtime::checkout_tree` writes from a copy of the index. The index of the work tree stays as it was. An
   untracked nested checkout is left out, and a directory replaced by a symbolic link gives a warning and no record.
3. A local run reads the tree before its first bazel spawn and again after a green result. It records only when both
   are the same tree. A red run, a dry run and a run during which the files changed record nothing. Each read is one
   `git status` in the mode of `status.showUntrackedFiles`, because git uses the untracked cache of the index only for
   that mode. In the normal mode, `git ls-files --others` then lists the files of each untracked directory. The paths
   are the paths of `git status --untracked-files=all`. A status in the other mode walks each directory of the
   monorepo and takes minutes. The status reads and refreshes `bt-status-index-<size>-<mtime>`, a copy of the index in
   the git directory. The copy keeps the fsmonitor token and the untracked cache current, so a status takes about 1 s
   in the monorepo. The first status after a change of the index makes a new copy and takes longer.
4. A record of a tree with local changes names those paths on the stderr. The pick finds the record only for a commit
   of the same files, so commit or delete scratch files before the last check.
5. A `--host` run records the tree of the commit that the report of `brd-host` names as the one that ran, and the
   HEAD that the report names. That commit holds the local changes of the checkout, so rule 4 applies to it too.
6. A green `--affected` run records the tree, as each green run does. Its patterns are the patterns of the lane, then
   `--affected <merge base>`. A selection without a test target runs no test and records nothing.
7. The file is `bd-checks.jsonl` in the git directory (`git rev-parse --git-path bd-checks.jsonl`), so each linked work
   tree has its own. Each write replaces the file in one step. It keeps the last 100 records, one JSON object a line:

```json
{"schema":1,"tree":"<tree>","head":"<commit>","tool":"bt","command":"test","patterns":["//plugins/air/..."],"exit":0,"at":1793112160851}
```

`command` is `test` or `build`. `patterns` holds the target patterns of bazel, then `--filter <value>` for a test run
that took only some classes. For a `--host` run it holds the arguments of bt on the host, and that record also has
`"host":"<alias>"`. `at` is in milliseconds since the epoch. A raw
`./bazel.cmd` run records nothing, because `bazel.cmd` gives the process to bazelisk.

## Runs on another machine

`--host <alias>` runs the same command on another machine, such as `bt --host studio --lane fast`. The flag can stand
before or after the selector. `bins/bt/src/remote.rs` starts `brd-host` of Branch Deck, and the agent `brd-host serve`
on the host does the rest. bt finds `brd-host` on the PATH, else at `~/.local/bin/brd-host`, where `brd install` links
it. Without it, bt refuses with 6 and `host_not_installed`, and the message names `brd install`. The contract of
`brd-host` is `openspec/specs/cli/host/spec.md` of Branch Deck. No step of a run uses ssh. The command line is:

```sh
brd-host run <alias> --nice 0 --no-outputs --fetch out/bt-runs [--repo <path>] --report-fd 3 -- ./community/tools/bt.cmd <args>
```

1. `brd-host` writes HEAD and the local changes as one commit, untracked files included and ignored files left out.
   The index, the files and the refs of the checkout stay as they are, and no ref names the commit. A clean checkout
   ships HEAD itself.
2. `brd-host` sends the git objects that the host lacks, as a thin pack, to the main repository of the host.
   `--host-repo` or `BT_HOST_REPO` names that repository. Without them, the host file that `brd-host setup` writes
   names it.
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

## Links into the Air UI-lane workspace

The Air UI-lane workspace, `community/tools/vm`, links crates of this workspace through path
dependencies. `avl.bzl` there maps each such crate to its label in this module (`_CROSS_MODULE_CRATES`), so Bazel
builds it once. rules_rs reads the `[package]` and `[dependencies]` of such a crate without this workspace. The same
holds for a crate of this workspace that such a crate links, such as `refusal`. So each of these crates spells each
`[package]` field and each normal dependency inline. Keep the values equal to `[workspace.package]` and
`[workspace.dependencies]`.

That build links this workspace's `serde`, `serde_json` and `regex`, which are other crates than the ones the Air
workspace links. Cargo unifies them, so only Bazel shows the difference. A public API of a linked crate therefore
hands a value across as JSON text (`Refusal::details_json_text`, `Affected::to_json_text`, `LaneCount::to_json_text`),
and takes no `regex::Regex` and no `serde_json::Value` from its caller.

## Verification

```sh
cd community && ./bazel.cmd test //tools/bt/...
cd community && ./bazel.cmd test //build/rust-tools:duplicate-code_test   # no copy-paste clone in the Rust tools
cd community/tools/bt && cargo test && cargo clippy --all-targets
./bazel.cmd test @community//tools/bt/... @community//tools/vm/...    # from the ultimate root
```

The clippy tests run only from `community/`. The clippy aspect of rules_rust skips a target of an external
repository, and from the ultimate root this module is one. There the tests are incompatible, and `bazel test` reports
them as skipped.
