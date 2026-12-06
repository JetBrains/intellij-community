# rust-tools

The shared configuration of the Rust tool workspaces, and the spec of what each workspace has. All six Cargo workspaces
follow it.

| Workspace | Crate hub | Crate macro |
|---|---|---|
| `community/build/dist-tools`: the distribution tools | `@dt` | `dist_rust_crate` |
| `build/dist-tools`: the ultimate distribution tools | the crates of `@dt` | `dist_rust_binary` |
| `community/tools/bt`: BT | `@bt` | `bt_rust_crate` |
| `community/tools/vm`: the Air UI-lane tooling | `@avl` | `avl_crate` |
| `docs/ij-void/portal-server`: the server of the docs portal | none | none |
| `plugins/air/native`: the Air session supervisor, the library `air-ide` of the IDE, `air-core`, `air-acp` and `air-host` | `@air` | `air_session_crate`, `air_library_crate`, `air_ide_crate` |

## The files here

- `lints.toml`: the lint policy, the source of the two `[workspace.lints]` tables. Every `allow` has a one-line
  reason.
- `rustfmt.toml`: the format, with the repository width of 140 columns.
- `clippy.toml`: the banned methods, each with its replacement.
- `clippy-preserve-order.toml`: the banned removals of a `serde_json::Map` for a workspace that turns on the feature
  `preserve_order` of `serde_json`. With the feature, `Map::remove` moves the last key into the place of the removed
  key. Without it, the map has no `shift_remove`, so only a workspace that `clippyAdditions` names takes the file.
- `clippy-air.toml`: the bans of the Air native workspace, such as a direct `Mutex::lock`.
- `clippy-sans-io.toml`: the banned calls and types of a sans-IO core crate: the file system, the network, the
  processes, the threads and the clock. Only the crate copies of `clippyCrateCopies` take the file.
- `sync.mjs`: writes the tables into every workspace `Cargo.toml` of `manifestPaths`, and writes a copy of
  `rustfmt.toml` and `clippy.toml` into the directory of each such manifest. The copy of `clippy.toml` of a workspace
  that `clippyAdditions` names also gets the bans of its added sources. Each crate directory of `clippyCrateCopies`
  gets a copy of `clippy.toml` with the bans of the workspace copy and of its own added sources. clippy reads the
  nearest `clippy.toml`, so such a crate copy replaces the workspace copy for its crate. The first line of a copy names
  its sources. `--check` names a copy that differs or is missing, and writes nothing. A manifest outside the checkout
  is skipped with a note, and so is a copy that `skippedCopies` names, with its reason. `--render` writes one copy of a
  workspace to a file that it names, for a Bazel test that compares the copy with it.
- `defs.bzl`: the lint rules and the macro core. `rust_lints_as_errors` appends `-Dwarnings` to the clippy flags of a
  rendered table. `rust_lints_equal_check` fails when two crate hubs render different tables. The macro core is the
  next section.
- `rust_test_junit.bzl`: `rust_test_junit` declares a `rust_test` and a test target that runs it through a wrapper
  binary. libtest writes no JUnit report, so the wrapper writes one test case per test to `XML_OUTPUT_FILE`. The
  `wrapper` argument names the binary. A workspace gives the rule to the macro core as its test rule. The
  `junit_class` argument gives every case one class name and names each case by the last segment of its test name, so
  a Rust test that replaces a JUnit test keeps the TeamCity history of its cases.
  The `optimized` argument builds the test, the wrapper and their dependencies with `OPTIMIZED_TEST_RUSTC_FLAGS`:
  `-Copt-level=1` with the debug assertions and the overflow checks. `optimized_binary` drops these flags, so a shipped
  binary in the data of such a test builds as it does outside it.
  `rust_test_junit_run` declares one more test target over the `rust_test` of a `rust_test_junit`, with its own
  `args`, so a module split of the wrapper puts the tests of one binary into two targets that build it once.
- `libtest-junit-wrapper/`: the default wrapper binary, a `rust_tool_binary` over the crates of `@dt`. Its `e2e/`
  test runs a fixture with two failed tests and compares the report with `expected-report.xml`. The arguments
  `--wrapper-include-module=<module>` and `--wrapper-exclude-module=<module>` of a target are the options of the
  wrapper, which never reach libtest. With one of them, the wrapper lists the tests, keeps those in the module or those
  outside it, applies `--test_filter`, `--exact` and `--skip` as libtest does, shards the rest, and runs them by their
  exact names. A module is a segment of the module path of a test name. A sharded run chooses its tests the same way,
  so a positional filter of the target runs each test in one shard only. The repeatable argument
  `--wrapper-class-for-module=<module>=<class>` gives the tests of a module their own class. One target then runs the
  tests of several JUnit classes in one process, and the report holds one suite for each class.
- `.jscpd.json`: the jscpd configuration of the copy-paste gate over the community workspaces: BT, the Air UI-lane
  tooling, the distribution tools, this directory and `community/tools/jscpd-test`. The thresholds are those of
  the Air gate, 50 tokens and 5 lines, and there is no baseline.

Cargo inherits `[lints]` inside one workspace only. There is no include across workspaces, and rules_rs reads the
tables from the workspace `Cargo.toml`, not from `.cargo/config.toml`. rustfmt and clippy also find `rustfmt.toml` and
`clippy.toml` only in the crate directory and its parents. So each workspace carries copies, and `sync.mjs` keeps them
equal to the sources.

## What every Rust tool workspace has

1. The two lint tables between the marker lines of `sync.mjs` in the workspace `Cargo.toml`.
2. `[lints] workspace = true` in every member `Cargo.toml`. The crate macro fails without it.
3. The synced `rustfmt.toml` and `clippy.toml` in the workspace directory.
4. A crate hub with `generate_lint_config = True` on its `crate.from_cargo` tag. The hub then renders
   `@<hub>//:workspace_cargo_lints`.
5. `rust_lints_as_errors(name = "lints", cargo = "@<hub>//:workspace_cargo_lints")` in the workspace package. Every
   `rust_library`, `rust_binary` and `rust_test` gets it as `lint_config`.
6. One `<crate>-clippy` test per crate, over the crate and its tests, and one `<crate>-rustfmt` test per crate. The
   rustfmt test runs `rustfmt --check` of the Bazel toolchain with `rustfmt.toml` here over every Rust file of the
   package, the tests included. It runs from both roots.
7. A Windows clippy target set: `windows_clippy_tests` over the binaries, one test per Windows platform, run from a
   macOS or Linux host. It lints the `cfg(windows)` code that the host never compiles.
8. A closure test for every Bazel action tool: `<bin>_closure_test` compares the crates that the tool links with its
   `closure.txt`. `rust_tool_crate` declares it with `closure = True`.
9. A `README.md` with the crate map and the gates.
10. An `API.md` for each crate under the subset rule, with a table of the input that the crate refuses.
11. No copy-paste clone. `//build/rust-tools:duplicate-code_test`, a `jscpd_test` of `community/tools/jscpd-test`,
    scans every crate of a hub that `rust_tool_sources` names, through the `<crate>_sources` filegroup of the macro
    core. Remove a clone by an extraction: a shared helper, a table test, a shared fake. A copy that must stay gets
    the clone markers of jscpd, `// jscpd:ignore-start <reason>` and `// jscpd:ignore-end`, and the reason names the
    kept copy and why it stays, in three words or more. A layout change that only hides a clone below the threshold
    does not remove it.
12. No dead code, off for now. `//build/rust-tools:rust-tools-unused-code_test`, the `accio_unused_test` that
    `code_gates` declares beside item 11, runs `accio unused` over the same directories of the checkout, without the
    generated libaom headers of `community/tools/vm/aom/config`. It fails on each declaration that nothing uses. Delete
    it, or keep it with `#[expect(dead_code, reason = "<why it stays>")]`, which accio leaves out. The test is
    incompatible until `--//tools/jscpd-test:unused` turns it on.

### Where each workspace stands

| Workspace | Gaps |
|---|---|
| distribution tools | None. |
| BT | None. BT has no Bazel action tool, so it has no closure test. |
| Air UI-lane tooling | None. |
| Air session supervisor | None. No crate is a Bazel action tool, so none has a closure test. `air-ide` is a `cdylib`, which `rust_tool_crate` does not declare, so `air_ide_crate` declares its library, test, clippy test and rustfmt test with the functions of the hub. Item 11 scans the community workspaces only, so the copy-paste gate of this workspace is `//plugins/air:air-duplicate-code_test`. |
| portal server | Items 4 to 8, and item 11, because the gate scans only the community workspaces. The portal Dockerfile builds the server with cargo, and Bazel does not build it. The gates are `cargo fmt --check`, `cargo clippy --all-targets` and `cargo test` in its directory, and `sync.mjs --check`. |

## The Bazel macro core

`defs.bzl` declares the targets of every crate, so the workspaces do not each carry a copy. The doc string of each
declaration states its arguments.

- `rust_tool_hub` binds the core to one crate hub. Starlark cannot load a file by a name that is known only at run
  time, so the `defs.bzl` of a workspace loads the functions of its hub and passes them in.
- `rust_tool_crate` declares one crate: the library or the binary, a `<bin>-bin` per binary of a library crate, its
  unit test, an integration test per `tests/*.rs`, the `testdata/` filegroup, the closure test, `<crate>-clippy`, and
  `<crate>-rustfmt`. A workspace can give it another test rule, such as a wrapper that writes a JUnit report, which
  the integration tests use too, the run-time data and environment of the integration tests, and the constraints of a
  crate that some hosts do not build. With the `dep_data` of its hub, a package without `src/lib.rs` is a binary
  crate, named after its one `[[bin]]`.
- `rust_tool_binary` declares one binary of a workspace that Bazel builds without a hub, from explicit dependencies.
- `rust_crate_closure` writes the crate closure of a binary, for the host or for one platform. `_HOST_CRATES` lists the
  crates that it leaves out. A binary whose dependencies differ by host in more crates names a platform, so that one
  `closure.txt` holds on every host.
- `rust_tool_identity_inputs` returns the facts and the files of the identity of a binary: each linked crate and each
  proc macro, their sources, the Rust toolchain and the rules_rs sources. It leaves out `_HOST_CRATES`, so one identity
  holds on every host. It also returns the crates whose `Cargo.lock` packages pin the binary: the crates of the walk
  and `_HOST_CRATES`. `dist_tool` writes the identity of each distribution tool from it, with only those packages of
  `Cargo.lock`.
- `optimized_binary` gives one shipped binary in `opt`, for the host or for one platform. The test stays on the
  `rust_binary` of the build configuration.
- `platform_clippy_tests` declares `clippy-<os>-<arch>` per platform, such as the Linux platforms of
  `LINUX_MUSL_PLATFORMS`. `windows_clippy_tests` declares `clippy-windows-x86_64` and `clippy-windows-arm64` with it,
  and optional compile checks.
- `rust_fmt_test` fails when a Rust file is not rustfmt-clean. It reads files, not targets: the clippy aspect skips
  an external target, but this test checks a community crate from the ultimate root too. A package that the macro
  core does not declare, such as `libtest-junit-wrapper/e2e`, declares the test itself.
- `NOT_ON_WINDOWS` is the `target_compatible_with` of a target that a Windows host does not build.

Each workspace keeps a thin binding with its own signature:

| Binding | Binds | Passes |
|---|---|---|
| `dist_rust_crate(name, test_data, closure)` | `rust_tool_crate` | the `@dt` hub, `:lints`, `bins_prefix = "build/dist-tools/bins/"`, `testdata_env = "DT_TESTDATA_DIR"`, `SMOKE_TAGS` as `tags`, `rust_test_junit` as the test rule with `_libtest` |
| `bt_rust_crate(name, compile_data)` | `rust_tool_crate` | the `@bt` hub with its `DEP_DATA`, `:lints`, `bins_prefix = "tools/bt/bins/"`, `checkout-files` and `distpath` as `cross_module_crates` |
| `dist_rust_binary(name, deps, test_deps)` | `rust_tool_binary` | the community `:lints`, `edition = "2024"`, `testdata_env = "DT_TESTDATA_DIR"`, `SMOKE_TAGS` as `tags`, `rust_test_junit` as the test rule with `_libtest`, and on Windows the manifest linker arguments as `rustc_flags` |
| `avl_crate(portable, closure, compile_data, test_data, test_env, test_size, test_tags, visibility)` | `rust_tool_crate` | the `@avl` hub with its `DEP_DATA`, `:lints`, the BT crates, `checkout-files`, `distpath`, `fscopy` and `dev-launch` as `cross_module_crates`, `rust_test_junit` as the test rule with `-test`, `AVL_PACKAGE` and `AVL_REPO` as `rustc_env`, `NOT_ON_WINDOWS` for a crate that is not portable, and the closure for x86_64 Linux |

## The checks

```sh
bun community/build/rust-tools/sync.mjs --check            # exit 1 when a copy differs or is missing
node --test community/build/rust-tools/sync.test.mjs
cd community && ./bazel.cmd test //build/rust-tools/...     # the equal tables of the hubs, and no copy-paste clone
./community/tools/jscpd.cmd -c community/build/rust-tools/.jscpd.json --reporters ai --exit-code 1   # the same scan
./bazel.cmd test //build/dist-tools:lints_equal_test     # the same tables from the ultimate root
cargo fmt --check && cargo clippy --all-targets             # in each workspace directory of manifestPaths
cd community && ./bazel.cmd test $(./bazel.cmd query 'kind(rust_fmt_test, //...)')   # every rustfmt test
```

The Windows check of a workspace is `bazel test` of its `windows_clippy_tests` targets, plus a cross-target cargo
clippy. The cargo command lints the tests too, which the Bazel targets do not:

```sh
RUSTC_BOOTSTRAP=1 cargo clippy -Zbuild-std=std,panic_abort --target x86_64-pc-windows-msvc --workspace --all-targets
```

Both only check the code. They run no test on Windows, and the CI only builds there.

Run `sync.mjs` after an edit of a source file here, then run the checks. The Cargo edit-test loop is
`cargo clippy --all-targets` in the workspace directory. Bazel runs the same policy through the `<crate>-clippy` tests
of each workspace.

`rust_lints_equal_check` compares what Bazel reads, the rendered tables of the hubs. `sync.mjs --check` compares the
text of the copies. `lints_equal_test` wraps each check in a `build_test`, so a `bazel test --build_tests_only` run
analyzes it too.

`community/.bazelrc` gives `clippy.toml` to the Bazel clippy aspect of the community root, and the root `.bazelrc` of
the ultimate root gives it the same file. So the bans apply under Bazel to every clippy test of the Rust tool
workspaces, and under cargo to every workspace that has the copy. The aspect does not read the added sources of
`clippyAdditions`. So a workspace with added sources gives its copy to `rust_tool_crate` as `clippy_config`, and
its clippy tests read the bans that cargo reads. Bazel then reads a copy, not the sources. So such a workspace also
has a `diff_test` of its copy against the output of `sync.mjs --render`, which reads `:copy_sources`. The test
fails when a person edits a source and does not run `sync.mjs`. `//plugins/air/native:clippy-copy_test` is the test
of the Air native workspace. A crate with a crate copy gives that copy as `clippy_config`, and its package has the
same test of that copy.

## How a workspace joins

1. Put the two marker lines from `sync.mjs` into the workspace `Cargo.toml` where the tables belong, add the
   manifest to `manifestPaths`, and run the script. It writes the tables, `rustfmt.toml` and `clippy.toml`. A workspace
   that cannot take a copy yet names it in `skippedCopies`, with the reason. The change that writes the copy removes
   the entry.
2. Give every member `Cargo.toml` a `[lints]` table with `workspace = true`.
3. Set `generate_lint_config = True` on the `crate.from_cargo` tag of the workspace hub.
4. Declare `rust_lints_as_errors(name = "lints", cargo = "@<hub>//:workspace_cargo_lints")` in the workspace
   package. Bind `rust_tool_crate` to the hub in the workspace `defs.bzl` with `rust_tool_hub`, and pass `:lints`.
   `community/tools/bt/defs.bzl` shows the pattern. Declare `windows_clippy_tests` over the binaries in the workspace
   package.
5. Run the clippy tests of a community workspace from `community/`. The clippy aspect of rules_rust skips a target
   of an external repository, and a `rust_clippy_test` over such targets passes without a check. A crate of the
   community module is external from the ultimate root. So the core marks each clippy test incompatible when
   `native.repo_name()` is not empty, and `bazel test` reports a skip and not a pass.
6. Add `@<hub>//:workspace_cargo_lints` to the targets of a `rust_lints_equal_check`. A community hub goes into
   `COMMUNITY_WORKSPACE_LINTS` of `defs.bzl`. An ultimate hub goes into `//build/dist-tools:lints_equal_check` of
   the ultimate root.
7. Run `cargo fmt` once over the workspace, in a commit without other changes.
8. Add the `DEP_DATA` of the hub to `rust_tool_sources` of `duplicate-code_test` in `BUILD.bazel`, and the workspace
   directory to `path` of `.jscpd.json`. Remove the clones that the test then finds.

## The idioms

The [Rust Code Style](../../.agents/skills/rust-code-style/SKILL.md) skill states how the code of a workspace is
written: the error model and the command line by audience, the crate rule, the test layout, and the versions.

## The rules of the table

- `clippy::pedantic` is on as a group. A pedantic lint the workspaces do not follow gets an `allow` with a
  one-line reason in `lints.toml`.
- `nursery` and `restriction` are opted into lint by lint. The groups change between releases, the Bazel
  toolchain and a local cargo can differ by a few lints, and an unknown lint name under `-Dwarnings` fails the build.
- A site-local exception is `#[expect(lint, reason = "...")]`, never a bare `#[allow]`:
  `allow_attributes_without_reason` is on.
- A site that needs a banned method of `clippy.toml` says why with
  `#[expect(clippy::disallowed_methods, reason = "...")]`.
- A ban that only some workspaces can follow goes into an added source of `clippyAdditions`, not into `clippy.toml`.
  An added source holds its `disallowed-methods` array and comments only. `sync.mjs` refuses any other line.
