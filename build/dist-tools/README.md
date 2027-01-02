# dist-tools

This Cargo workspace holds the tools that build the split distribution. Each binary under `bins/` is one Bazel
tool. A crate under `crates/` exists when two tools share it, or when it is the frozen-bytes engine of one tool with its
own goldens. Code that one tool uses lives in that tool. Bazel builds every binary through `rules_rs`, and `cargo`
serves the edit-test loop and rust-analyzer.

The ultimate root holds only Bazel-only targets under `build/dist-tools` (`bins/zkm-scramble` and
`update_from_sources_config_test`). They have no `Cargo.toml` and build over `@dt` and the crates of this workspace.

The contracts are in the specs under `build/openspec/specs/` of the ultimate root. The explainer
[`from-an-iml-to-a-dist.md`](../../../build/docs/explainers/from-an-iml-to-a-dist.md#where-the-code-goes) names each tool by its Bazel label.
[Every dist tool is a Rust binary, and a crate boundary follows a re-key domain](../../../build/openspec/changes/archive/2026-10-01-every-dist-tool-is-a-rust-binary/design.md) records why the tools are Rust.
[Every dist tool is a Rust binary, and a crate boundary follows a re-key domain](../../../build/openspec/changes/archive/2026-10-01-every-dist-tool-is-a-rust-binary/design.md) records the crate rule
and the closure test.
[Every dist tool is a Rust binary, and a crate boundary follows a re-key domain](../../../build/openspec/changes/archive/2026-10-01-every-dist-tool-is-a-rust-binary/design.md) lists the JVM tools that a
distribution still runs. They are not in this workspace.

## The crate map

Run a test target from the ultimate root. From `community/`, drop the `@community` prefix.

A crate marked "Shared, not a distribution tool" serves the tools of other workspaces, and no distribution tool links
it. It stays here, because its users take their third-party crates from `@dt`. The identity of a distribution tool
states no package of such a crate.

| Crate | Content | Bazel test target |
|---|---|---|
| `crates/appinfo` | The application info: the descriptor XML round trip, the markers, the frontend merge, the reader of the facts that `product-info.json` states, and the version stamps of a published plugin. | `@community//build/dist-tools/crates/appinfo:appinfo_test` |
| `crates/checkout-files` | Shared, not a distribution tool. The files of a git checkout, as `git ls-files --cached --others --exclude-standard` lists them, without the `git` executable: the index reader and the walk. BT links it. Its `Cargo.toml` spells the `[package]` values inline, so a crate of another workspace can link it by path. | `@community//build/dist-tools/crates/checkout-files:checkout-files_test` |
| `crates/checksums` | The checksums of a file, the checksums of an installer with its published name, and the table of the jar checksums of a distribution. `bins/artifact-directory`, `bins/dist-installer` and `bins/sbom` link it. | `@community//build/dist-tools/crates/checksums:checksums_test` |
| `crates/cli` | The command line of every tool: the options `--key=value` and `--flag`, the positional arguments, the refusal of every other form, and the `ERROR:` line of a failure. | `@community//build/dist-tools/crates/cli:cli_test` |
| `crates/codesign` | The code signing client: the credentials, the retry logic, the transient error classifier, and the uninstaller signing. `crates/nativesign`, `crates/nsis`, `bins/archive-signer`, `bins/linux-archive`, and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/codesign:codesign_test` |
| `crates/component` | The component contract of the collector and the composer: the manifest, the types and the reader of the local layout, the core classpath order, the plugin classpath record, and the host paths. | `@community//build/dist-tools/crates/component:component_test` |
| `crates/distpath` | The slash-path rules: the path inside a distribution, the jar entry name, the link target, and the lexical path functions `clean`, `dir` and `join`. | `@community//build/dist-tools/crates/distpath:distpath_test` |
| `crates/docs-gate` | Shared, not a distribution tool. The docs gate of a docs site on the declared bun and OpenSpec CLI: the declared runtime, the run with a deadline, and the meaning of the sentinel and the exit code. The Rust tests of the docs sites link it. | `@community//build/dist-tools/crates/docs-gate:docs-gate_test` |
| `crates/filemeta` | The inventory JSON, the hash of a link target, and the directory creation with the mode 0755. | `@community//build/dist-tools/crates/filemeta:filemeta_test` |
| `crates/fscopy` | The copy that clones where the volume supports it, the mode helpers, and the path helpers. | `@community//build/dist-tools/crates/fscopy:fscopy_test` |
| `crates/helpplugin` | The offline help plugin builder: `plugin.xml` rendering, help asset and library packing, and zip output. `bins/help-plugin` and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/helpplugin:helpplugin_test` |
| `crates/homestage` | Zero-copy installer home planning and layout-checked export home resolution (`resolved-layout.json`). `bins/snap-archive` copies the planned home, because `mksquashfs` packs a directory. `bins/dist`, `bins/linux-archive` and `bins/snap-archive` link it. | `@community//build/dist-tools/crates/homestage:homestage_test` |
| `crates/jarpack` | The frozen-bytes engine of the packer: the jar reader and writer, the merge, the `__index__`, the reservation of the native entries of a library, and the plan of its native files. The descriptor writer reads library jars through its reader. | `@community//build/dist-tools/crates/jarpack:jarpack_test` |
| `crates/modulesources` | The places of the source files of a module in an archive: the package that each file states, and the prefix of a resource group. `bins/maven-artifacts` and `bins/sources-archive` link it. | `@community//build/dist-tools/crates/modulesources:modulesources_test` |
| `crates/nativeoverlay` | Signed native overlay reading, jar entry visiting, and jar rewriting (including unsigned native entries inside distribution jars and `__index__` rebuilds). `crates/nativesign`, `crates/pluginrepo`, and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/nativeoverlay:nativeoverlay_test` |
| `crates/nativesig` | The code signature of a native file: the Mach-O and PE readers, the signature state, and the fingerprint of the signer certificate. The native files tool and the installer checks link it. See [API.md](crates/nativesig/API.md). | `@community//build/dist-tools/crates/nativesig:nativesig_test` |
| `crates/nativesign` | The native file signing client, options, candidate pool and home selection, signed overlay writer, and home overlay materializer. `bins/native-files` and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/nativesign:nativesign_test` |
| `crates/nsis` | The Windows NSIS installer builder, NSISBI 3.12.2 single-exe streaming reader (rejecting external `.bin` archives), and parallel `CLZMAMT` / LZMA repacker. `bins/linux-archive` and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/nsis:nsis_test` |
| `crates/javaglob` | The `java.nio` glob subset that `archive-tree` and `dev_plugin` use. | `@community//build/dist-tools/crates/javaglob:javaglob_test` |
| `crates/prompt` | Shared, not a distribution tool. The terminal menus, questions and messages of `./build/dist.cmd update-ide`, over `cliclack`. Only `bins/dist` links it. | `@community//build/dist-tools/crates/prompt:prompt_test` |
| `crates/platform` | The platforms of a distribution, the `HOST_PLATFORMS` tokens, and every spelling of an OS and an architecture that the tools write. | `@community//build/dist-tools/crates/platform:platform_test` |
| `crates/pluginlayout` | The layout file of an `ij_plugin` target: where each content module goes, and the conventions of the `ij_plugin` rule. The descriptor writer writes it, and the packer and the collector read it. | `@community//build/dist-tools/crates/pluginlayout:pluginlayout_test` |
| `crates/pluginrepo` | The plugin repository writer: `plugins.xml`, bundle JSON, published plugin zips, block maps, keymaps, auto-upload lists, and signed native overlays. `bins/plugin-repository`, `bins/dist`, and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/pluginrepo:pluginrepo_test` |
| `crates/tararchive` | The deterministic `.tar.gz` archive writer and reader with parallel gzip compression. `bins/linux-archive` and `bins/dist-installer` link it. | `@community//build/dist-tools/crates/tararchive:tararchive_test` |
| `crates/test-plan` | Shared, not a distribution tool. The test plan of a test target: the class file reader, the test units, their weights, and the shard of each unit. The binary `bins/test-plan` links it, and BT can link it. Its `Cargo.toml` spells the `[package]` values inline, so a crate of another workspace can link it by path. | `@community//build/dist-tools/crates/test-plan:test-plan_test` |
| `crates/testkit` | The helpers that the tests of several crates share: the `testdata/` lookup, a temporary directory with a real path, an HTTP server of one test, the working directory of one test, the file, mode and link helpers, and the Mach-O and PE files of the signing tests with three real CMS signatures. Only `[dev-dependencies]` name it, so no tool links it. | `@community//build/dist-tools/crates/testkit:testkit_test` |
| `crates/trace` | The span API of the traced tools and the Jaeger span file of `--trace-file`. The API is written by hand, so no tool links the `tracing` crates. | `@community//build/dist-tools/crates/trace:trace_test` |
| `crates/xxh3` | The hash4j xxh3 hashes: the two hashes of the `__index__` keys, and the content hash of a file or a stream in blocks of 256 KiB. | `@community//build/dist-tools/crates/xxh3:xxh3_test` |
| `crates/ziparchive` | The parallel `.zip` archive writer, central-directory reader (with `crc32`), and entry comparison helpers. `bins/linux-archive`, `bins/dist-installer`, and `crates/nsis` link it. | `@community//build/dist-tools/crates/ziparchive:ziparchive_test` |
| `bins/archive-signer` | Signs one archive with `bins/codesign-client` through `crates/codesign`, such as the `.sit` file of a macOS distribution, or makes the GPG signature of a file. An action signs each new archive, so the tool is apart from `bins/native-files`, whose signed files a cache keeps. | `@community//build/dist-tools/bins/archive-signer:archive-signer_test` and `:archive-signer_cli_test` |
| `bins/archive-tree` | Extracts `.zip`, `.jar`, `.zip.zst`, and `.tar.gz` archives into a directory artifact with `filemeta` metadata for `dev_plugin`. | `@community//build/dist-tools/bins/archive-tree:archive-tree_test` |
| `bins/artifact-directory` | The installer artifact directory tool: writes built-in modules, third-party reports, and ZKM outputs under their published names. Its command `checksums` writes the `.sha256` and the `.sha512` of an installer under its published name. | `@community//build/dist-tools/bins/artifact-directory:artifact-directory_test` |
| `bins/checkout-files` | The command line of `crates/checkout-files`: it writes the files under the roots to stdout, each followed by a NUL byte. A test that reads the checkout runs it. | `@community//build/dist-tools/bins/checkout-files:checkout-files_test` and `:checkout-files_cli_test` |
| `bins/codesign-client` | The HTTPS client of the JetBrains signing service: it uploads one file with its `Content-Length`, waits for the task and downloads the signed file. `crates/codesign` runs it as a process, so no other tool links TLS. It takes the options of the public client that `crates/codesign` passes and refuses the other ones. | `@community//build/dist-tools/bins/codesign-client:codesign-client_test` and `:codesign-client_cli_test` |
| `bins/content-module-packer` | The packer and the inventory of each packed jar. | `@community//build/dist-tools/bins/content-module-packer:content-module-packer_test` |
| `bins/dist` | The developer CLI of `./build/dist.cmd`: `snapshot`, `trace`, `keys`, and `update-ide` (configured by `build/update-from-sources.json`). | `@community//build/dist-tools/bins/dist:dist_test` |
| `bins/dist-collector` | The collector: the inventory of a component and the plugin classpath record. | `@community//build/dist-tools/bins/dist-collector:dist-collector_test` |
| `bins/dist-installer` | The published 6-platform facade: junk-file, native-signature, archive-signature, class-file, and `jar-checksums` checks (with optional `--out` and `--format=json`), plus `plugin-repository-xml`, `blockmap`, `help-plugin`, `keymap-plugins`, `searchable-options`, `installer-jars`, `plugin-versions`, `tar-gz`, `zip-dir`, `nsis`, `check-nsis-zip`, `sign-native-jar`, and `sign-uninstaller`. See [API.md](bins/dist-installer/API.md). | `@community//build/dist-tools/bins/dist-installer:dist-installer_test` |
| `bins/dev-home` | The generation of a launch target: the home of real files outside the output base, the content-addressed store, and the garbage collection. The stub of a launch target and the IDE run handlers run it before the native launcher. | `@community//build/dist-tools/bins/dev-home:dev-home_test` |
| `bins/dist-composer` | The composer: the composition spec, the composition and its copy step, and the local layout writer. It also writes the plugin classpath file and the fingerprint. It checks the home placement, and it writes the executable list of a context plugin pool. | `@community//build/dist-tools/bins/dist-composer:dist-composer_test` |
| `bins/help-plugin` | The offline help plugin action tool. | `@community//build/dist-tools/bins/help-plugin:help-plugin_test` |
| `bins/linux-archive` | The Bazel-export archive and installer tool: zero-copy `resolved-layout.json` Linux `.tar.gz`, Windows/macOS `.zip`, `cross-platform-zip` (with signed-native jar deduplication), and Windows NSIS installers with launch-model reading and archive checks. | `@community//build/dist-tools/bins/linux-archive:linux-archive_test` |
| `bins/maven-artifacts` | The Maven artifacts of `maven_artifacts`: the coordinates of a module, the dependencies and the scopes of its POM, and the jars with the classes and the sources. With `--check`, it only finds the modules that no repository can have. | `@community//build/dist-tools/bins/maven-artifacts:maven-artifacts_test` |
| `bins/native-files` | The native files tool: the native files of one library jar for one platform, as a tree with its inventory for `content_module_jar`, or as an uncompressed ustar archive for `ij_plugin`, and the check of the skip rules of an `ij_plugin` library. With the signing options, it signs the macOS and the Windows files with the signing client first. Other forms sign the native entries of a library jar or of a set of candidates into an overlay, select the unsigned native files of a published plugin pool, and check the signer certificates of signed outputs against their pins. | `@community//build/dist-tools/bins/native-files:native-files_test` and `:native-files_cli_test` |
| `bins/notary-client` | The client of the Notary API of Apple: it submits a macOS archive and uploads it to the storage of Apple, and it waits for the decision and writes the log. Each part is a command, so another build can wait. It uploads at most 5 GiB, the limit of one request. | `@community//build/dist-tools/bins/notary-client:notary-client_test` |
| `bins/npm-extract` | Shared, not a distribution tool. The extraction of npm package tarballs into the package store directories of rules_js, with the strip and the exclude patterns of bsdtar, and with no change of the current directory. The rule of the GenUI renderer archive of Air runs it. | `@community//build/dist-tools/bins/npm-extract:npm-extract_test` |
| `bins/plugin-descriptor-writer` | The descriptor writer. | `@community//build/dist-tools/bins/plugin-descriptor-writer:plugin-descriptor-writer_test` and `:descriptor_rule_tests` |
| `bins/plugin-repository` | The published plugin repository action tool. | `@community//build/dist-tools/bins/plugin-repository:plugin-repository_test` |
| `bins/product-files` | The tool of `dist_product_files`. | `@community//build/dist-tools/bins/product-files:product-files_test` |
| `bins/runtime-layout` | The runtime layout tool. | `@community//build/dist-tools/bins/runtime-layout:runtime-layout_test` |
| `bins/sbom` | The software bill of materials of one distribution, as an SPDX 2.3 JSON document. A Bazel action runs it for each installer, and the macOS agent runs it for the `.dmg`. See [API.md](bins/sbom/API.md). | `@community//build/dist-tools/bins/sbom:sbom_test` |
| `bins/shared-index` | The shared index action tool for bundled plugin resources. | `@community//build/dist-tools/bins/shared-index:shared-index_test` |
| `bins/snap-archive` | The snap packages of `ide_linux_snap`: the copy of a home by its `resolved-layout.json`, `meta/snap.yaml` and the desktop entry, the call of `mksquashfs` with one block store for all snaps, and the check of a snap against the layout. `community/build/squashfs` builds `mksquashfs`. | `@community//build/dist-tools/bins/snap-archive:snap-archive_test` |
| `bins/sources-archive` | The archive of the open sources of `sources_archive`: the source files of the modules of the installer layouts, and the sources of libraries. | `@community//build/dist-tools/bins/sources-archive:sources-archive_test` |
| `bins/test-plan` | The plan tool of `jps_test` in `community/build/tests-options.bzl`: it reads the jars of a test target and writes its test plan. Its `testdata/fixtures.jar` is javac and kotlinc output of `fixtures/src`, and `fixtures/BUILD.bazel` states how to rebuild it. | `@community//build/dist-tools/bins/test-plan:test-plan_test` and `:test-plan_cli_test` |
| `bins/tool-identity` | The identity writer: the identity file of each distribution tool, from the facts, the files and the locked packages that `dist_tool` states. A `Cargo.lock` package that the tool does not link leaves the identity unchanged. | `@community//build/dist-tools/bins/tool-identity:tool-identity_test` |
| `bins/toolbox-feed` | The Toolbox feed of one build: it runs the feed generator of the Toolbox team on the installers, checks that a feed exists, and writes the install link and its page. A `toolbox_feed` target of the ultimate root runs it for an IDE or for its JetBrains Client. | `@community//build/dist-tools/bins/toolbox-feed:toolbox-feed_test` |
| `build/dist-tools/bins/zkm-scramble` | Bazel-only ZKM scramble binary in the ultimate root (no `Cargo.toml`). | `//build/dist-tools/bins/zkm-scramble:zkm-scramble_test` |

The `API.md` of a crate states its supported subset and the input that it refuses. Rustdoc states the public items.

## Kotlin and Rust boundary

Keep Kotlin build scripts as thin wrappers.
Put distribution logic and its tests in `community/build/dist-tools`.
This logic includes signing retries, caching, and archive or installer manipulation.
Invoke this logic via `dist-installer`.
Do not generate `.sh` or `.cmd` helper scripts.
Do not add heavy Kotlin unit tests for distribution primitives.

## The gates

A change to a tool must pass the tests and, when it can move a composed byte, the fingerprint and the snapshot diff.
Run the tests from the ultimate root, then the second command in `community/`.

```sh
./bazel.cmd test @community//build/dist-tools/... //build/dist-tools/...
cd community && ./bazel.cmd test //build/dist-tools/...
```

- The tests include the frozen jar digests in `crates/jarpack/src/tests/golden.rs`, the crate closure test of each action
  tool, and the `<crate>-clippy` test of every crate.
- The clippy tests of the community crates run only from `community/`. The clippy aspect of rules_rust skips a target
  of an external repository, and from the ultimate root this module is one. There the tests are incompatible, and
  `bazel test` reports them as skipped. The clippy tests of the ultimate tools run from the ultimate root.
- The fingerprint of `//build:idea_dist` and `./build/dist.cmd snapshot diff` guard a change of the composed
  bytes. The validation spec states them. Run them after a change that can move a composed byte:

```sh
./bazel.cmd build //build:idea_dist && cat out/bazel-bin/build/dist-products/idea/idea_dist.fingerprint
./build/dist.cmd snapshot take //build:idea_dist out/dist-snapshots/<name>.json
./build/dist.cmd snapshot diff out/dist-snapshots/<baseline>.json out/dist-snapshots/<name>.json
```

- A change of a tool that a rule test runs, such as the descriptor writer or the remainder packer, also passes
  `./bazel.cmd test @community//platform/build-scripts/bazel-rules:bazel_rules_tests`.
- Before a commit, run `cargo fmt --check` and `cargo clippy --all-targets` in this directory, and
  `bun community/build/rust-tools/sync.mjs --check` from the ultimate root.
- `./build/dist.cmd` runs `@community//build/dist-tools/bins/dist:dist_opt`, the binary built in `opt`. The unit test
  stays on the `rust_binary`.
- A launch target runs one tool of this workspace at start: `bins/dev-home:dev-home_opt`, the generation writer. Its
  stub runs it, and then the native launcher of the generation.

### The Windows gate

The CI only builds on Windows, so the Windows check runs from a macOS or Linux host. Run it after a change of
file-system code or of a `cfg(windows)` branch:

```sh
cd community && ./bazel.cmd test //build/dist-tools:clippy-windows-x86_64 //build/dist-tools:clippy-windows-arm64
RUSTC_BOOTSTRAP=1 cargo clippy -Zbuild-std=std,panic_abort --target x86_64-pc-windows-msvc --workspace --all-targets
```

- The two Bazel tests lint every binary of this workspace and every crate that it links, for each Windows platform.
  `./bazel.cmd test //build/dist-tools/...` in `community/` runs them too.
- Run the cargo command in this directory. It also lints the tests, which the Bazel tests do not.
- Both only check the code. They run no test on Windows.
- A test run on a Windows host stays possible, for a change that the path length can break. Run `cargo test
  --workspace` as a normal user, with Developer Mode on and `TMP` and `TEMP` at a directory of about 230 characters.
  Then every test path is longer than `MAX_PATH`. The known failures come from Unix modes, `/` separators, Unix-only
  tools, and link targets longer than `MAX_PATH` in the test fixtures.

### The crate closure test

Each action tool under `bins/` has the test `<bin>_closure_test`. It compares the crates that the tool links with
`closure.txt` of its package. A change to a crate changes the bytes of each tool that links it. Then Bazel reruns every
action of that tool, and the packer runs once per content-module jar. The test makes each new crate in a closure a
visible choice.

`closure.txt` lists the rustc crate names, one per line. It leaves out the proc macros, because the compiler runs them
and the tool does not link them. It also leaves out the host-only crates of `_HOST_CRATES` in `community/build/rust-tools/defs.bzl`, so one file
holds on macOS, Linux and Windows. A new dependency that only some hosts link adds its crates to `_HOST_CRATES`.
`cargo tree --target <triple>` shows the crates of each host.

After an intended change of a closure, regenerate the file in `community/`:

```sh
./bazel.cmd build //build/dist-tools/bins/<bin>:<bin>_closure
cp out/bazel-bin/build/dist-tools/bins/<bin>/<bin>_closure.txt build/dist-tools/bins/<bin>/closure.txt
```

## The subset rule

A tool supports only the input that the repository produces. It refuses all other input with an error that names the
input. So a shape that no producer writes has no code here, and it cannot pass in silence.

## Cargo beside Bazel

- Run `cargo test`, `cargo clippy` and `cargo fmt` in this directory. Cargo finds `.cargo/config.toml` from the
  current directory: `--manifest-path` from another directory builds into `target/` of the workspace.
- `.cargo/config.toml` puts the cargo output in `community/out/cargo-target/dist-tools`.
  Git and Bazel ignore that directory.
- Two cargo runs on one target directory wait for its lock. Set `CARGO_TARGET_DIR` to another directory under `out/`
  for a second run at the same time.
- `[workspace.lints]` of `Cargo.toml`, `rustfmt.toml` and `clippy.toml` are copies of the
  sources in [`community/build/rust-tools`](../rust-tools/README.md), the shared configuration of the Rust tool
  workspaces. Edit a source there, then run `bun community/build/rust-tools/sync.mjs`.
- `rustfmt.toml` sets the width to 140 columns. Format with `cargo fmt` before a commit.
- Bazel applies the lint table through `@dt` and `:lints`, and the `<crate>-clippy` test of each crate fails on any
  clippy warning. `cargo clippy --all-targets` shows the same findings in the edit loop. A site-local exception is
  `#[expect(lint, reason = "...")]`.
- A module `<module>.rs` ends with `#[cfg(test)] mod tests;`, and its tests are in `<module>/tests.rs`. The tests of
  `lib.rs` or `main.rs` are in `src/tests.rs`. The tests that run a binary as a process are in `tests/cli.rs`. A test
  file has at most 1500 lines, and a larger one splits by topic, see the tests section of the Rust code style skill.
- A fixture of one crate, such as the jar writers and the frozen digests of `jarpack`, is a submodule of `src/tests.rs`
  in `src/tests/<fixture>.rs`. A `src/test_support.rs` holds the fakes of the types of one crate, such as its
  manifests, its requests or its source bindings. The helpers that the tests of several crates share are in
  `crates/testkit`.
- A test reads `testdata/` through `testkit::testdata_dir`: from `DT_TESTDATA_DIR` under Bazel, and from the run-time
  `CARGO_MANIFEST_DIR` under `cargo test`. The process wrapper of rules_rust refuses `env!("CARGO_MANIFEST_DIR")`.
- A test that reads the `testdata/` of another crate adds that crate's `<name>_testdata` filegroup to `test_data` of
  `dist_rust_crate`.
- A new crate or binary goes into `members` of `Cargo.toml`. Then run `cargo build` to update `Cargo.lock`.

### After a change of `Cargo.lock`

`community/MODULE.bazel` generates the crate hub `@dt` from `Cargo.toml`, `Cargo.lock` and `.cargo/config.toml` of
this directory. The hub also resolves the triples `aarch64-unknown-linux-musl` and `x86_64-unknown-linux-musl`, where
no distribution tool runs. The guest agent of `community/tools/vm` links `fscopy` for both, and the closure checks of
`vm` and `air-trace` analyze `distpath` for x86_64. After a change of `Cargo.lock`, update the Bazel
lockfiles of both roots:

```sh
cd community && ./bazel.cmd build --nobuild --lockfile_mode=update //build/dist-tools/...
cd .. && ./bazel.cmd build --nobuild --lockfile_mode=update @community//build/dist-tools/... //build/dist-tools/...
```

The extension watches only the workspace `Cargo.toml` and `Cargo.lock`. A dependency that moves between
`[dev-dependencies]` and `[dependencies]` inside a member manifest leaves `Cargo.lock` unchanged, so `@dt` keeps the
old split until the workspace `Cargo.toml` changes. Touch it (a comment line is enough) and run the two commands again.

### Bazel-only targets in the ultimate root

- `build/dist-tools` has no `Cargo.toml` or `Cargo.lock`. Bazel builds its targets (`bins/zkm-scramble` and
  `update_from_sources_config_test`) over `@dt` and `@community//build/dist-tools:lints`, so each crate has one copy.
- List a dependency in `deps` of `BUILD.bazel`, and a dev-dependency in `test_deps`.
- Name a community crate by its label, such as `@community//build/dist-tools/crates/jarpack`.
- Name a third-party crate with `dt_crate()` of `@community//build/dist-tools:defs.bzl`. A community crate must
  depend on it with the same version requirement, or `@dt` does not have it.

## Profile the packer

One packer action packs one jar. This command gives the recipe of each action as its expanded command line:

```sh
./bazel.cmd aquery --output=text --include_param_files 'mnemonic("PackContentModuleJar", //... + @community//...)'
```

Copy the recipe of one action into a flag file, and change its `output=`, `metadata-file=` and `trace-file=` paths so
that the run does not write into `bazel-out`. Then run the packer from the exec root under a sampling profiler. The
measurement rules are in `build/AGENTS.md` of the ultimate root.
