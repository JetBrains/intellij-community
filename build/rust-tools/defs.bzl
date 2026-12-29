"""The shared Bazel rules of the Rust tool workspaces. `README.md` is the spec that names what each workspace has.

The crate macro of a workspace is a thin binding of `rust_tool_crate`. Starlark cannot load a file by a name that is
known only at run time, so the `defs.bzl` of the workspace loads the functions of its crate hub and passes them in
through `rust_tool_hub`.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@bazel_skylib//rules:diff_test.bzl", "diff_test")
load("@rules_rs//rs:rust_binary.bzl", "rust_binary")
load("@rules_rs//rs:rust_library.bzl", "rust_library")
load("@rules_rs//rs:rust_test.bzl", "rust_test")
load("@rules_rust//rust:defs.bzl", "rust_clippy_test", "rust_common")

# No public file exports `LintsInfo`; rules_rs `cargo_lints.bzl` loads it from here too.
load("@rules_rust//rust/private:providers.bzl", "LintsInfo")
load(":rust_test_junit.bzl", "without_optimized_test_rustc_flags")

# The `target_compatible_with` of a target that a Windows host must not build or run.
NOT_ON_WINDOWS = select({
    "@platforms//os:windows": ["@platforms//:incompatible"],
    "//conditions:default": [],
})

def _rust_lints_as_errors_impl(ctx):
    cargo = ctx.attr.cargo[LintsInfo]
    return [LintsInfo(
        rustc_lint_flags = cargo.rustc_lint_flags,
        rustc_lint_files = cargo.rustc_lint_files,
        clippy_lint_flags = cargo.clippy_lint_flags + ["-Dwarnings"],
        clippy_lint_files = cargo.clippy_lint_files,
        rustdoc_lint_flags = cargo.rustdoc_lint_flags,
        rustdoc_lint_files = cargo.rustdoc_lint_files,
    )]

rust_lints_as_errors = rule(
    doc = """The lint policy of a Cargo workspace, with every clippy warning an error.

    rules_rust passes `-Dwarnings` to clippy only when no `lint_config` gives a flag, so the policy of
    `[workspace.lints]` alone would turn clippy's warnings into a passing, cached test. The flag is added here
    rather than through `--@rules_rust//rust/settings:clippy_flag`, which is repository-wide. rustc gets the
    policy as it is: `community/common.bazelrc` already makes a rustc warning an error, and `deny` lints such as
    `unsafe_op_in_unsafe_fn` fail it on their own.

    Pass the result as `lint_config` of every `rust_library`, `rust_binary` and `rust_test` of the workspace, and
    name those targets in a `rust_clippy_test`.""",
    implementation = _rust_lints_as_errors_impl,
    attrs = {
        "cargo": attr.label(
            doc = "The `workspace_cargo_lints` target of the crate hub: `[workspace.lints]` as rules_rs renders it.",
            mandatory = True,
            providers = [LintsInfo],
        ),
    },
)

# The rendered `[workspace.lints]` of the community workspaces: the distribution tools (`@dt`), BT (`@bt`) and the Air
# UI-lane controller (`@avl`). A `Label` resolves each hub through the repository mapping of this module, so the
# ultimate root can name them too.
COMMUNITY_WORKSPACE_LINTS = [
    Label("@dt//:workspace_cargo_lints"),
    Label("@bt//:workspace_cargo_lints"),
    Label("@avl//:workspace_cargo_lints"),
]

_LINT_FIELDS = ["rustc_lint_flags", "clippy_lint_flags", "rustdoc_lint_flags"]

def _rust_lints_equal_check_impl(ctx):
    first = ctx.attr.targets[0]
    for target in ctx.attr.targets[1:]:
        for field in _LINT_FIELDS:
            if getattr(first[LintsInfo], field) != getattr(target[LintsInfo], field):
                fail("{} and {} differ in {}. Run `bun community/build/rust-tools/sync.mjs`.".format(first.label, target.label, field))
    marker = ctx.actions.declare_file(ctx.label.name + ".ok")
    ctx.actions.write(marker, "")
    return [DefaultInfo(files = depset([marker]))]

rust_lints_equal_check = rule(
    doc = """Fails the analysis when two rendered `[workspace.lints]` tables differ.

    Each Cargo workspace carries a copy of `lints.toml`, because Cargo inherits `[lints]` inside one workspace only.
    `sync.mjs --check` compares the copies as text. This rule compares what Bazel reads: the `workspace_cargo_lints`
    target of each crate hub. A `bazel build` of it is the check; it writes an empty marker file.""",
    implementation = _rust_lints_equal_check_impl,
    attrs = {
        "targets": attr.label_list(
            doc = "The `workspace_cargo_lints` targets to compare, two or more.",
            mandatory = True,
            providers = [LintsInfo],
        ),
    },
)

def rust_tool_hub(aliases, all_crate_deps, crate_name, edition, lint_config, workspace_lints, dep_data = None):
    """Binds `rust_tool_crate` to one crate hub of rules_rs.

    The first five arguments are the functions of the same name in `@<hub>//:defs.bzl`.

    Args:
      aliases: `aliases` of the hub.
      all_crate_deps: `all_crate_deps` of the hub.
      crate_name: `crate_name` of the hub.
      edition: `edition` of the hub.
      lint_config: `lint_config` of the hub.
      workspace_lints: what the hub names as the `lint_config` of a crate with `[lints] workspace = true`, such as
        `"@dt//:workspace_cargo_lints"`.
      dep_data: `DEP_DATA` of `@<hub>//:data.bzl`. Only `cross_module_crates` of `rust_tool_crate` reads it.

    Returns:
      The hub, for `rust_tool_crate`.
    """
    return struct(
        aliases = aliases,
        all_crate_deps = all_crate_deps,
        crate_name = crate_name,
        edition = edition,
        lint_config = lint_config,
        workspace_lints = workspace_lints,
        dep_data = dep_data,
    )

def _cross_module(dep, cross_module_crates):
    # A hub names a crate of another workspace `@<hub>//<package name>-<version>` (or `@<hub>//:<package name>-<version>`).
    repo, separator, target = dep.partition("//")
    if not separator or not repo.startswith("@") or "/" in target:
        return dep
    target = target.removeprefix(":").partition(":")[0]
    return cross_module_crates.get(target.rpartition("-")[0], dep)

def _cross_module_deps(dep_data, kinds, cross_module_crates, as_labels = False):
    """What `all_crate_deps` of a hub returns for `kinds` of `dep_data`, with `cross_module_crates` substituted.

    That function returns a list plus a `select`, which a macro cannot rewrite, so the merge is done here from the
    `DEP_DATA` entry. A dependency every platform shares stays out of the `select`, because a label in both fails.
    With `as_labels`, each dependency and each platform condition is a `Label` of this module, for a caller in another
    module.
    """
    resolve = Label if as_labels else (lambda dep: dep)
    shared = {}
    by_platform = {}
    for kind in kinds:
        for dep in dep_data.get(kind, []):
            shared[_cross_module(dep, cross_module_crates)] = True
        for platform, deps in dep_data.get(kind + "_by_platform", {}).items():
            branch = by_platform.setdefault(platform, {})
            for dep in deps:
                branch[_cross_module(dep, cross_module_crates)] = True
    branches = {}
    for platform, deps in sorted(by_platform.items()):
        only_here = sorted([dep for dep in deps if dep not in shared])
        if only_here:
            branches[resolve(platform)] = [resolve(dep) for dep in only_here]
    shared_deps = [resolve(dep) for dep in sorted(shared)]
    if not branches:
        return shared_deps
    branches["//conditions:default"] = []
    return shared_deps + select(branches)

def rust_tool_test_deps(hub, package, cross_module_crates):
    """The dependencies that the unit test of the crate in `package` adds to those of the crate.

    A package of another module needs them to run the unit test of the crate again with `crate =`, for example with
    data that only that module has. Each dependency is a `Label` of this module, so it resolves in the module of the
    hub, and a crate of `cross_module_crates` replaces its hub copy as it does in `rust_tool_crate`.

    Args:
      hub: the hub of `rust_tool_hub`, with its `dep_data`.
      package: the package of the crate, such as `tools/vm/crates/air-trace`.
      cross_module_crates: the crates of another workspace, as `rust_tool_crate` takes them.
    """
    return _cross_module_deps(hub.dep_data[package], ["dev_deps"], cross_module_crates, as_labels = True)

_PLATFORMS = "//command_line_option:platforms"

# The crates that a platform-conditional dependency adds on some hosts only. `cargo tree --target <triple>` over the
# triples of a hub lists them. The crate closure test and the tool identity leave them out, so one `closure.txt` and one
# identity hold on every host.
_HOST_CRATES = [
    "bitflags",
    "errno",
    "libc",
    "linux_raw_sys",
    "nix",
    "rustix",
    "winapi_util",
    "windows_link",
    "windows_sys",
    "xattr",
]

def _closure_platform_transition_impl(settings, attr):
    return {_PLATFORMS: [str(attr.platform)] if attr.platform else settings[_PLATFORMS]}

_closure_platform_transition = transition(
    implementation = _closure_platform_transition_impl,
    inputs = [_PLATFORMS],
    outputs = [_PLATFORMS],
)

def _crate_closure_impl(ctx):
    # `transitive_crates` holds the crates that the binary links, and each proc macro that one of them uses directly.
    # A proc macro runs in the compiler and is not linked, so the closure leaves it out.
    names = {
        crate.name: None
        for crate in ctx.attr.binary[0][rust_common.dep_info].transitive_crates.to_list()
        if "proc-macro" not in (crate.type, crate.wrapped_crate_type) and crate.name not in _HOST_CRATES
    }
    out = ctx.actions.declare_file(ctx.label.name + ".txt")
    ctx.actions.write(out, "".join([crate + "\n" for crate in sorted(names)]))
    return [DefaultInfo(files = depset([out]))]

rust_crate_closure = rule(
    doc = """Writes `<name>.txt`: the rustc names of the crates that `binary` links, sorted, one per line.

    The file leaves out the proc macros and the host-only crates of `_HOST_CRATES`. The rule reads the crates from the
    analysis of the binary, so it compiles nothing, also for another `platform`.
    """,
    implementation = _crate_closure_impl,
    attrs = {
        "binary": attr.label(
            doc = "The `rust_binary` of an action tool.",
            mandatory = True,
            providers = [rust_common.dep_info],
            cfg = _closure_platform_transition,
        ),
        "platform": attr.label(
            doc = "The platform whose closure the file holds; the host's when unset. A binary whose dependencies " +
                  "differ by platform in more crates than `_HOST_CRATES` names needs one, so that one file holds on " +
                  "every host.",
        ),
        "_allowlist_function_transition": attr.label(
            default = "@bazel_tools//tools/allowlists/function_transition_allowlist",
        ),
    },
)

# The Starlark sources of the rules that compile a crate, its build script and its proc macros, and the pin of the rules_rust
# archive. They include rules_rs, the patched rules_rust and every file that they load. A version or a patch of rules_rs
# changes them.
_RULES_RS_SOURCES = [
    Label("@rules_rs//rs:cargo_build_script"),
    Label("@rules_rs//rs:rules_rust"),
    Label("@rules_rs//rs:rust_binary"),
    Label("@rules_rs//rs:rust_library"),
    Label("@rules_rs//rs:rust_proc_macro"),
]

_EXEC_LTO = Label("//build/rust-tools:exec_lto")
_EXEC_LTO_THIN = Label("//build/rust-tools:exec_lto_thin")
_EXEC_LTO_FAT = Label("//build/rust-tools:exec_lto_fat")

_EXEC_LTO_RUSTC_FLAGS = select({
    _EXEC_LTO_THIN: ["-Clto=thin"],
    _EXEC_LTO_FAT: ["-Clto=fat"],
    "//conditions:default": [],
})

# The attributes of `rust_tool_identity_inputs`. A rule that writes a tool identity adds them to its own attributes.
RUST_TOOL_IDENTITY_ATTRS = {
    "_exec_lto": attr.label(default = _EXEC_LTO, providers = [BuildSettingInfo]),
    "_rules_rs_sources": attr.label_list(default = _RULES_RS_SOURCES),
}

# The toolchain of `rust_tool_identity_inputs`.
RUST_TOOLCHAIN_TYPE = Label("@rules_rust//rust:toolchain_type")

# More crates than a tool closure holds, so the walk below ends.
_MAX_CRATE_WALK = 10000

def rust_tool_identity_inputs(ctx, binary):
    """Returns the facts, the files and the locked crates of the identity of a Rust binary, as `struct(facts, files, locked)`.

    The identity is equal on every host and changes when a build of the binary can change. It states each crate that
    the binary links and each proc macro with its own crates, except the host-only crates of `_HOST_CRATES`: the name,
    the type, the edition and the label. Each file is a source or a compile data file of such a crate, with its short
    path as the name. The facts also state the version, the compilation mode options, the LTO mode and the extra flags
    of the Rust toolchain. The files also hold the Starlark sources of rules_rs. `locked` holds the rustc name of each
    crate of the walk and of each host-only crate, sorted, for the packages of `Cargo.lock` that pin them. The caller
    adds the files that pin the features of a crate, such as `Cargo.toml` of the workspace.

    Args:
      ctx: the context of a rule with `RUST_TOOL_IDENTITY_ATTRS` and the toolchain `RUST_TOOLCHAIN_TYPE`.
      binary: the target of the `rust_binary`.
    """
    seen = {}
    crates = []
    pending = [binary[rust_common.crate_info]] + binary[rust_common.dep_info].transitive_crates.to_list()
    for _ in range(_MAX_CRATE_WALK):
        if not pending:
            break
        crate = pending.pop()
        key = (str(crate.owner), crate.name, crate.type)
        if key in seen or crate.name in _HOST_CRATES:
            continue
        seen[key] = None
        crates.append(crate)
        for variant in crate.deps.to_list() + crate.proc_macro_deps.to_list():
            if variant.crate_info:
                pending.append(variant.crate_info)
            if variant.dep_info:
                pending.extend(variant.dep_info.transitive_crates.to_list())
    if pending:
        fail("%s: the crate walk did not end within %d steps" % (binary.label, _MAX_CRATE_WALK))

    facts = []
    files = {}
    for crate in sorted(crates, key = lambda crate: (str(crate.owner), crate.name, crate.type)):
        facts.append("crate %s %s %s %s" % (crate.name, crate.type, crate.edition, crate.owner))
        for file in crate.srcs.to_list() + crate.compile_data.to_list():
            files[file.short_path] = file
    for target in ctx.attr._rules_rs_sources:
        for file in target[DefaultInfo].files.to_list():
            files[file.short_path] = file

    toolchain = ctx.toolchains[RUST_TOOLCHAIN_TYPE]
    mode = ctx.var["COMPILATION_MODE"]
    exec_lto = ctx.attr._exec_lto[BuildSettingInfo].value
    lto_mode = exec_lto if toolchain.lto.mode == "manual" and exec_lto else toolchain.lto.mode
    facts.append("rustc %s" % toolchain.version)
    facts.append("compilation mode %s %s" % (mode, toolchain.compilation_mode_opts[mode]))
    facts.append("lto %s" % lto_mode)
    facts.append("extra rustc flags %s" % toolchain.extra_rustc_flags)
    facts.append("extra exec rustc flags %s" % toolchain.extra_exec_rustc_flags)
    locked = {crate.name: None for crate in crates} | {crate: None for crate in _HOST_CRATES}
    return struct(facts = facts, files = [files[name] for name in sorted(files)], locked = sorted(locked.keys()))

_RUSTFMT_TOOLCHAIN_TYPE = Label("@rules_rust//rust/rustfmt:toolchain_type")

def _rust_fmt_test_impl(ctx):
    rustfmt = ctx.toolchains[_RUSTFMT_TOOLCHAIN_TYPE]
    marker = ctx.actions.declare_file(ctx.label.name + ".rustfmt.ok")
    args = ctx.actions.args()
    args.add("--touch-file", marker)
    args.add("--")
    args.add(rustfmt.rustfmt)
    args.add("--check")
    args.add("--config-path", ctx.file._config)

    # Each file of the crate is an argument, so rustfmt reads no `mod` file by itself. Such a file can be outside the
    # inputs, as a `#[path]` module of another package is.
    args.add("--config", "skip_children=true")
    args.add_all(ctx.files.srcs)
    ctx.actions.run(
        executable = ctx.toolchains[RUST_TOOLCHAIN_TYPE].process_wrapper,
        inputs = ctx.files.srcs + [ctx.file._config],
        outputs = [marker],
        tools = [rustfmt.all_files],
        arguments = [args],
        mnemonic = "Rustfmt",
        progress_message = "Rustfmt %{label}",
        toolchain = _RUSTFMT_TOOLCHAIN_TYPE,
    )

    # The check is the action above. The test only makes `bazel test` build the marker.
    if ctx.target_platform_has_constraint(ctx.attr._windows[platform_common.ConstraintValueInfo]):
        runner = ctx.actions.declare_file(ctx.label.name + ".bat")
        ctx.actions.write(runner, "@exit /b 0\r\n", is_executable = True)
    else:
        runner = ctx.actions.declare_file(ctx.label.name + ".sh")
        ctx.actions.write(runner, "#!/bin/sh\nexit 0\n", is_executable = True)
    return [DefaultInfo(executable = runner, files = depset([runner]), runfiles = ctx.runfiles([marker]))]

rust_fmt_test = rule(
    doc = """Fails when `rustfmt --check` with `rustfmt.toml` of rust-tools finds a diff in a Rust file of `srcs`.

    The rustfmt is the one of the Rust toolchain of Bazel, so the check does not depend on the cargo of the host. The
    edition is the one of `rustfmt.toml`, the edition of every workspace. A crate of an older edition that only Bazel
    builds is thus formatted as the workspaces are. The check is a build action, as in a `rust_clippy_test`. A file
    with a diff fails the build of the test, and the action output shows the diff.

    The rule is not the `rustfmt_test` of rules_rust. Its aspect skips a target of an external repository, and from
    the ultimate root a community crate is one. The test would then pass with no check, and `BT --lane fast` runs the
    community crates from there. This rule reads files, not targets, so it checks a crate from both roots. It also
    checks each file once, and a file that no target lists, such as an example.""",
    implementation = _rust_fmt_test_impl,
    test = True,
    attrs = {
        "srcs": attr.label_list(doc = "The Rust files to check.", allow_files = [".rs"], mandatory = True),
        "_config": attr.label(allow_single_file = True, default = Label("//build/rust-tools:rustfmt.toml")),
        "_windows": attr.label(default = Label("@platforms//os:windows")),
    },
    toolchains = [RUST_TOOLCHAIN_TYPE, _RUSTFMT_TOOLCHAIN_TYPE],
)

def rust_tool_crate(
        name,
        hub,
        lints,
        clippy_config = None,
        bins_prefix = None,
        cross_module_crates = {},
        test_data = [],
        compile_data = [],
        data = [],
        native_deps = [],
        testdata_env = None,
        closure = False,
        closure_platform = None,
        integration_tests = True,
        rustc_env = {},
        rustc_flags = None,
        target_compatible_with = None,
        library_tags = [],
        clippy_on_windows = True,
        visibility = ["//visibility:public"],
        test_rule = None,
        test_suffix = "_test",
        test_crate_suffix = "",
        test_env = {},
        test_env_inherit = None,
        test_size = None,
        test_tags = [],
        integration_test_data = [],
        integration_test_own_data = {},
        integration_test_env = {},
        integration_test_dirs = {},
        integration_test_tags = {},
        rustfmt = True,
        tags = []):
    """Declares one crate of a Rust tool workspace, its tests, and the clippy test over all of them.

    The hub supplies the crate name, the edition and the dependencies from `Cargo.toml` and `Cargo.lock`. A crate whose
    package starts with `bins_prefix` is a `rust_binary` with `src/main.rs`. When the hub has `dep_data`, a package
    without `src/lib.rs` is a binary crate too, as Cargo has it. Any other crate is a `rust_library` with `src/lib.rs`.
    When the hub has `dep_data`, such a library crate also gets a `rust_binary` per binary of its `Cargo.toml`, as Cargo
    builds a package with both `src/lib.rs` and `src/main.rs` or a `[[bin]]` table. The targets:

    - `<name>`: the library or the binary. A binary crate with one `[[bin]]` in `dep_data` names its binary target and
      its crate after that binary instead, as Cargo names the executable.
    - `<bin>-bin` per binary of a library crate. The binary is `src/main.rs` or the `[[bin]]` path alone, and it links
      the library.
    - `<name><test_suffix>`: the unit test, `<name>_test` by default.
    - `<name>_<stem>_test` per `tests/<stem>.rs`, when `integration_tests` is set. The separators are the first
      character of `test_suffix`, so `-test` gives `<name>-<stem>-test`. Such a file is a Cargo integration test of
      `test_rule`, with the test attributes of the unit test. It gets the dependencies and the dev-dependencies of the
      crate, the library of a library crate, and the binaries as data. The run-time
      `CARGO_BIN_EXE_<binary>` holds the path of each binary, by the name of the binary: the binary target of a binary
      crate, and each `[[bin]]` of a library crate. Under Bazel, the path is relative to the start directory of the
      test. A test must make it absolute before it runs the binary in another directory.
    - `<name>_testdata`, when `testdata_env` is set: a filegroup of `testdata/`, for the tests of another crate.
    - `<bin>_closure` and `<bin>_closure_test`, when `closure` is set. The first writes the crates that the binary
      links, and the test compares them with `closure.txt` of the package. `<bin>` is the binary target of a binary
      crate, and the one binary of a library crate.
    - `<name>-clippy`: clippy over the crate, its binaries and its tests. It runs only when this module is the main
      repository.
    - `<name>-rustfmt`, when `rustfmt` is set: the `rust_fmt_test` over every Rust file of the package except
      `testdata/`.

    Args:
      name: the directory name. The hub names a local crate by its package label.
      hub: the crate hub, from `rust_tool_hub`.
      lints: the `rust_lints_as_errors` target of the workspace. Every target gets it as `lint_config`.
      clippy_config: the `clippy.toml` copy of the workspace, for a workspace whose copy has the added bans of
        `clippyAdditions` of `sync.mjs`. Every target gets it, so its clippy reads the bans that cargo reads. When
        unset, the clippy aspect reads the `clippy.toml` that `.bazelrc` names.
      bins_prefix: the package prefix of the binaries, such as `"build/dist-tools/bins/"`. When unset, every
        crate is a library.
      cross_module_crates: `{package name: label}` of the crates of another workspace that the crate links through a
        path dependency. The hub would build such a crate a second time, without the lint policy. The label names the
        target of the module that builds it already. It needs `dep_data` of the hub.
      test_data: more run-time data of the unit test, such as the `<name>_testdata` filegroup of another crate.
      compile_data: the files that the crate reads at compile time (`include_str!`). Its unit test gets them as
        run-time data too.
      data: the run-time data of the library or the binary, such as a binary that it starts. The data is in the
        runfiles of the binary and of each target that depends on the crate.
      native_deps: the C libraries that the crate links, which a `build.rs` of the crate builds under cargo. Bazel runs
        no build script of a crate of the workspace.
      testdata_env: the environment variable that gives a test the path of `testdata/`. The test also gets
        `testdata/` as compile data and as run-time data.
      closure: pins the crate closure of an action tool in `closure.txt`. Only a binary crate, or a library crate
        with one binary, can have it.
      closure_platform: the `platform` of `rust_crate_closure`, for a binary whose dependencies differ by host.
      integration_tests: declares a test per `tests/*.rs`.
      rustc_env: the compile-time environment (`option_env!`) of the library or the binary. Its unit test takes it
        from the crate.
      rustc_flags: the `rustc_flags` of the library or the binary, such as a `select` of linker arguments for one OS.
      target_compatible_with: the constraints of the tests, the binaries and the clippy test. The library carries
        none, because a `rust_binary` lists its dependencies as `proc_macro_deps` too, and Bazel analyzes those in
        the exec configuration. A constrained library would then refuse a cross build on a host that it excludes. Use
        `library_tags = ["manual"]` instead, so that `//...` does not build the library there.
      library_tags: the tags of the library.
      clippy_on_windows: when false, `<name>-clippy` is incompatible with a Windows host. The workspace then lints its
        `cfg(windows)` code only through `windows_clippy_tests`, from a macOS or Linux host.
      visibility: the visibility of the library and the binaries.
      test_rule: the rule or the macro of the unit test, with the arguments of `rust_test`. `rust_test` when unset.
      test_suffix: the unit test is `<name><test_suffix>`.
      test_crate_suffix: the suffix that `test_rule` adds to the name of the `rust_test` that it declares inside, such
        as `"_libtest"` of a wrapper that runs the test binary. Clippy lints that `rust_test`.
      test_env: the run-time environment of the unit test, such as an `$(rlocationpath ...)`.
      test_env_inherit: the variables that the unit test takes from the environment of `bazel test`.
      test_size: the Bazel size of the unit test.
      test_tags: the tags of the unit test.
      integration_test_data: more run-time data of each integration test, such as a library that the binary loads.
      integration_test_own_data: `{stem: data}` of the run-time data that one integration test alone reads, such as the
        sources that a guard checks. A change of such a file runs only that test again.
      integration_test_env: the run-time environment of each integration test, such as an `$(rootpath ...)` of
        `integration_test_data`.
      integration_test_dirs: `{stem: folder}` of more integration tests, the `[[test]]` tables of `Cargo.toml` whose
        root is `<folder>/main.rs` outside `tests/`. Each one is `<name>_<stem>_test` with all the Rust files of
        `<folder>`, as a test of `tests/` is.
      integration_test_tags: `{stem: tags}` of the integration tests whose tags are not `test_tags`, such as a tag
        that keeps a long test out of a default run. The test still gets `tags`.
      rustfmt: declares `<name>-rustfmt`. A workspace turns it off only until its code is rustfmt-clean.
      tags: the tags of every test above: the unit test, each integration test, the closure test, the clippy test and
        the rustfmt test. The unit test and each integration test get `test_tags` too.
    """
    package = native.package_name()
    if not hub.crate_name():
        fail("Add {} to the members of `Cargo.toml`, then run `cargo build` to update `Cargo.lock`.".format(package))

    # Every crate follows the workspace policy. A crate without `[lints] workspace = true` would build under Bazel with
    # no lints at all, and cargo would still lint it, so the two would disagree unnoticed.
    if hub.lint_config() != hub.workspace_lints:
        fail("{}: Cargo.toml needs `[lints] workspace = true`".format(package))

    aliases = hub.aliases()
    if cross_module_crates:
        if hub.dep_data == None:
            fail("{}: `cross_module_crates` needs `dep_data` in `rust_tool_hub`".format(package))
        dep_data = hub.dep_data[package]
        deps = _cross_module_deps(dep_data, ["deps"], cross_module_crates)
        test_deps = _cross_module_deps(dep_data, ["dev_deps"], cross_module_crates)
        integration_test_deps = _cross_module_deps(dep_data, ["deps", "dev_deps"], cross_module_crates)
        aliases = {_cross_module(dep, cross_module_crates): alias for dep, alias in aliases.items()}
    else:
        deps = hub.all_crate_deps(normal = True)
        test_deps = hub.all_crate_deps(normal_dev = True)
        integration_test_deps = hub.all_crate_deps(normal = True, normal_dev = True)
    if native_deps:
        deps = deps + native_deps
        integration_test_deps = integration_test_deps + native_deps

    is_binary = bins_prefix != None and package.startswith(bins_prefix)
    binaries = {}
    if hub.dep_data != None:
        binaries = hub.dep_data[package]["binaries"]
        if not native.glob(["src/lib.rs"], allow_empty = True):
            is_binary = True
    crate_target = name
    crate_name = hub.crate_name()
    if is_binary:
        if len(binaries) == 1:
            crate_target = binaries.keys()[0]
            crate_name = crate_target.replace("-", "_")
        binaries = {}

    _rust_tool_targets(
        name = name,
        crate_target = crate_target,
        is_binary = is_binary,
        crate_attrs = {"aliases": aliases, "crate_name": crate_name, "edition": hub.edition()} | (
            {"rustc_flags": rustc_flags} if rustc_flags != None else {}
        ),
        lints = lints,
        clippy_config = clippy_config,
        deps = deps,
        test_deps = test_deps,
        integration_test_deps = integration_test_deps,
        compile_data = compile_data,
        data = data,
        test_data = test_data,
        testdata_env = testdata_env,
        closure = closure,
        closure_platform = closure_platform,
        integration_tests = integration_tests,
        binaries = binaries,
        rustc_env = rustc_env,
        target_compatible_with = target_compatible_with,
        library_tags = library_tags,
        clippy_on_windows = clippy_on_windows,
        visibility = visibility,
        test_rule = test_rule,
        test_suffix = test_suffix,
        test_crate_suffix = test_crate_suffix,
        test_env = test_env,
        test_env_inherit = test_env_inherit,
        test_size = test_size,
        test_tags = test_tags,
        integration_test_data = integration_test_data,
        integration_test_own_data = integration_test_own_data,
        integration_test_env = integration_test_env,
        integration_test_dirs = integration_test_dirs,
        integration_test_tags = integration_test_tags,
        rustfmt = rustfmt,
        tags = tags,
    )

def rust_tool_integration_tests(integration_test_dirs = {}):
    """The integration tests of the crate of this package, as `{stem: srcs}`. The first file of `srcs` is the root.

    A test is `tests/<stem>.rs`, or `tests/<stem>/main.rs` with its modules in `tests/<stem>/`, as Cargo finds them.
    Each entry `{stem: folder}` of `integration_test_dirs` adds the test `<folder>/main.rs` with all the Rust files of
    `<folder>`. `rust_tool_crate` declares the test `<name>_<stem>_test` for each entry.

    Args:
      integration_test_dirs: the integration tests outside `tests/`, see `rust_tool_crate`.
    """
    package = native.package_name()
    tests = {test.removeprefix("tests/").removesuffix(".rs"): [test] for test in native.glob(["tests/*.rs"], allow_empty = True)}
    for root in native.glob(["tests/*/main.rs"], allow_empty = True):
        stem = root.removeprefix("tests/").removesuffix("/main.rs")
        if stem in tests:
            fail("{}: tests/{}.rs and tests/{}/main.rs are the same test.".format(package, stem, stem))
        tests[stem] = [root] + [src for src in native.glob(["tests/{}/**/*.rs".format(stem)]) if src != root]
    for stem, folder in integration_test_dirs.items():
        if stem in tests:
            fail("{}: the test {} of {}/ has the name of a test of tests/.".format(package, stem, folder))
        root = folder + "/main.rs"
        tests[stem] = [root] + [src for src in native.glob(["{}/**/*.rs".format(folder)]) if src != root]
    return tests

def rust_tool_binary(
        name,
        deps,
        lints,
        edition,
        test_deps = [],
        testdata_env = None,
        test_data = [],
        test_env = {},
        rustc_flags = None,
        tags = [],
        test_rule = None,
        test_crate_suffix = ""):
    """Declares one binary of a Rust tool workspace that Bazel builds without a crate hub, its unit test, and its clippy.

    Bazel does not read `Cargo.toml` of such a workspace, so `deps` repeats `[dependencies]` of the crate, and
    `test_deps` repeats `[dev-dependencies]`. The unit test gets `deps` from the binary, and `test_deps` in addition.
    The targets are `<name>` with `src/main.rs`, `<name>_test`, `<name>-clippy`, `<name>-rustfmt`, and
    `<name>_testdata` when `testdata_env` is set. `rust_tool_crate` describes each.

    Args:
      name: the directory name.
      deps: the dependencies of the binary.
      lints: the `rust_lints_as_errors` target. Every target gets it as `lint_config`.
      edition: the Rust edition of the crate.
      test_deps: the dependencies of the unit test only.
      testdata_env: the environment variable that gives the test the path of `testdata/`.
      test_data: more run-time data of the unit test, such as a test file of another package.
      test_env: more environment of the unit test, such as the `$(rootpath)` of a file of `test_data`.
      rustc_flags: the `rustc_flags` of the binary, such as a `select` of linker arguments for one OS.
      tags: the tags of every test: `<name>_test`, `<name>-clippy` and `<name>-rustfmt`.
      test_rule: the rule or the macro of the unit test, as `rust_tool_crate` takes it.
      test_crate_suffix: the suffix of the `rust_test` that `test_rule` declares, as `rust_tool_crate` takes it.
    """
    _rust_tool_targets(
        name = name,
        is_binary = True,
        crate_attrs = {"edition": edition} | ({"rustc_flags": rustc_flags} if rustc_flags != None else {}),
        lints = lints,
        deps = deps,
        test_deps = test_deps,
        integration_test_deps = [],
        compile_data = [],
        test_data = test_data,
        testdata_env = testdata_env,
        test_env = test_env,
        closure = False,
        integration_tests = False,
        tags = tags,
        test_rule = test_rule,
        test_crate_suffix = test_crate_suffix,
    )

def _rust_tool_targets(
        name,
        is_binary,
        crate_attrs,
        lints,
        deps,
        test_deps,
        integration_test_deps,
        compile_data,
        test_data,
        testdata_env,
        closure,
        integration_tests,
        crate_target = None,
        clippy_config = None,
        closure_platform = None,
        binaries = {},
        data = [],
        rustc_env = {},
        target_compatible_with = None,
        library_tags = [],
        clippy_on_windows = True,
        visibility = ["//visibility:public"],
        test_rule = None,
        test_suffix = "_test",
        test_crate_suffix = "",
        test_env = {},
        test_env_inherit = None,
        test_size = None,
        test_tags = [],
        integration_test_data = [],
        integration_test_own_data = {},
        integration_test_env = {},
        integration_test_dirs = {},
        integration_test_tags = {},
        rustfmt = True,
        tags = []):
    package = native.package_name()
    repo = native.repo_name()
    crate_target = crate_target or name

    # Every Rust file of the package, for the rustfmt test. A glob stops at a subpackage, so each crate declares its own.
    native.filegroup(
        name = name + "_sources",
        srcs = native.glob(["**/*.rs"], exclude = ["testdata/**"]),
        visibility = ["//visibility:public"],
    )

    # An argument that the caller left unset stays out of the call, so that a target renders as it did before the
    # argument existed.
    srcs = native.glob(["src/**/*.rs"])
    clippy_attrs = {"clippy_config": clippy_config} if clippy_config != None else {}
    tag_attrs = {"tags": tags} if tags else {}
    crate_extra = dict(clippy_attrs)
    if binaries:
        srcs = [src for src in srcs if src not in binaries.values()]
    if data:
        crate_extra["data"] = data
    if rustc_env:
        crate_extra["rustc_env"] = rustc_env
    if library_tags and not is_binary:
        crate_extra["tags"] = library_tags
    if is_binary:
        crate_extra["rustc_flags"] = (
            crate_attrs["rustc_flags"] + _EXEC_LTO_RUSTC_FLAGS if "rustc_flags" in crate_attrs else _EXEC_LTO_RUSTC_FLAGS
        )
        if target_compatible_with != None:
            crate_extra["target_compatible_with"] = target_compatible_with
    (rust_binary if is_binary else rust_library)(
        name = crate_target,
        srcs = srcs,
        compile_data = compile_data,
        deps = deps,
        lint_config = lints,
        visibility = visibility,
        **(crate_attrs | crate_extra)
    )

    binary_attrs = clippy_attrs | ({"target_compatible_with": target_compatible_with} if target_compatible_with != None else {})
    binary_names = []
    for binary, main in sorted(binaries.items()):
        binary_names.append(binary + "-bin")
        rust_binary(
            name = binary + "-bin",
            binary_name = binary,
            crate_name = binary.replace("-", "_"),
            crate_root = main,
            srcs = [main],
            aliases = crate_attrs["aliases"],
            deps = [":" + crate_target] + deps,
            edition = crate_attrs["edition"],
            lint_config = lints,
            rustc_flags = _EXEC_LTO_RUSTC_FLAGS,
            visibility = visibility,
            **binary_attrs
        )

    if closure:
        if is_binary:
            closure_name, closure_binary = crate_target, ":" + crate_target
        elif len(binaries) == 1:
            closure_name, closure_binary = binaries.keys()[0], ":" + binary_names[0]
        else:
            fail("{}: only a binary crate, or a library crate with one binary, has a crate closure test.".format(package))
        closure_attrs = {"platform": closure_platform} if closure_platform else {}
        rust_crate_closure(name = closure_name + "_closure", binary = closure_binary, **closure_attrs)
        diff_test(
            name = closure_name + "_closure_test",
            file1 = ":" + closure_name + "_closure",
            file2 = "closure.txt",
            failure_message = ("The crates that {name} links differ from closure.txt. If the change is intended, run " +
                               "`./bazel.cmd build //{package}:{name}_closure` in the root of this module and copy " +
                               "{name}_closure.txt over closure.txt.").format(name = closure_name, package = package),
            **tag_attrs
        )

    # rules_rust sets the run-time `CARGO_MANIFEST_DIR` to `external/<repo>/<package>`, and the runfiles do not have that
    # path when this module is not the root. Thus a test reads `testdata/` from `testdata_env`. Under `cargo test`, it
    # reads the run-time `CARGO_MANIFEST_DIR`. The process wrapper of rules_rust refuses `env!("CARGO_MANIFEST_DIR")`.
    # A test that uses `include_str!` gets `testdata/` as compile data too.
    testdata = []
    env = {}
    if testdata_env:
        testdata = native.glob(["testdata/**"], allow_empty = True)
        native.filegroup(name = name + "_testdata", srcs = testdata, visibility = ["//visibility:public"])
        env = {testdata_env: ("../{}/".format(repo) if repo else "") + package + "/testdata"}

    # A `rust_test` does not take `lint_config` from its `crate`, so it is passed again.
    test_extra = dict(clippy_attrs)
    if test_env_inherit != None:
        test_extra["env_inherit"] = test_env_inherit
    if test_size:
        test_extra["size"] = test_size
    if tags or test_tags:
        test_extra["tags"] = tags + test_tags
    if target_compatible_with != None:
        test_extra["target_compatible_with"] = target_compatible_with
    test_name = name + test_suffix
    (test_rule or rust_test)(
        name = test_name,
        crate = ":" + crate_target,
        compile_data = compile_data + testdata,
        data = compile_data + testdata + test_data,
        deps = test_deps,
        env = env | test_env,
        lint_config = lints,
        **test_extra
    )

    integration_test_names = []
    if integration_tests:
        tests = rust_tool_integration_tests(integration_test_dirs)
        for stem in integration_test_own_data:
            if stem not in tests:
                fail("{}: `integration_test_own_data` names the test {}, which tests/ does not have.".format(package, stem))

        # A test of a library links the library, as Cargo does.
        library = [] if is_binary else [":" + crate_target]

        # The binaries a process test runs, by the name `CARGO_BIN_EXE_` takes: the crate itself, or each binary of
        # a library crate.
        under_test = {crate_target: crate_target} if is_binary else {binary: binary + "-bin" for binary in sorted(binaries)}
        integration_attrs = {key: value for key, value in crate_attrs.items() if key != "crate_name"}
        separator = test_suffix[0]
        for stem, test_srcs in sorted(tests.items()):
            test_name = name + separator + stem + test_suffix
            integration_test_names.append(test_name)
            root = {"crate_root": test_srcs[0]} if len(test_srcs) > 1 or test_srcs[0].endswith("/main.rs") else {}
            stem_tags = {"tags": tags + integration_test_tags[stem]} if stem in integration_test_tags else {}
            (test_rule or rust_test)(
                name = test_name,
                srcs = test_srcs,
                compile_data = compile_data + testdata,
                data = [":" + target for target in under_test.values()] + compile_data + testdata + integration_test_data + integration_test_own_data.get(stem, []),
                deps = integration_test_deps + library,
                env = env | integration_test_env | {"CARGO_BIN_EXE_" + binary: "$(rootpath :{})".format(target) for binary, target in under_test.items()},
                lint_config = lints,
                **(integration_attrs | test_extra | root | stem_tags)
            )

    # Clippy over this crate only: each crate it depends on has its own `-clippy`. The clippy aspect of rules_rust skips
    # a target of an external repository, and from the ultimate root a community crate is one. So the test runs only
    # when this module is the main repository. Elsewhere it is incompatible, and `bazel test` reports it as skipped
    # rather than as a pass that checked nothing.
    clippy_compatible = ["@platforms//:incompatible"] if repo else []
    if target_compatible_with != None:
        clippy_compatible = target_compatible_with + clippy_compatible
    if not clippy_on_windows:
        clippy_compatible = NOT_ON_WINDOWS + clippy_compatible
    rust_clippy_test(
        name = name + "-clippy",
        size = "small",
        targets = [":" + crate_target, ":" + name + test_suffix + test_crate_suffix] + [":" + target for target in binary_names] +
                  [":" + test_name + test_crate_suffix for test_name in integration_test_names],
        target_compatible_with = clippy_compatible,
        **tag_attrs
    )

    # rustfmt over every Rust file of the package, the tests and the examples included, from both roots.
    if rustfmt:
        rust_fmt_test(
            name = name + "-rustfmt",
            size = "small",
            srcs = [":" + name + "_sources"],
            **tag_attrs
        )

_COMPILATION_MODE = "//command_line_option:compilation_mode"
_EXTRA_RUSTC_FLAGS = str(Label("@rules_rust//rust/settings:extra_rustc_flags"))
_FEATURES = "//command_line_option:features"
_LTO = str(Label("@rules_rust//rust/settings:lto"))

# The features of the cc toolchain that select the static MSVC C runtime for a configuration. The patch of rules_rust
# `rules_rust-msvc-crt-transition.patch` then gives each crate of it `-Ctarget-feature=+crt-static`.
_STATIC_MSVC_CRT_FEATURES = ["static_link_msvcrt", "-dynamic_link_msvcrt"]

def _optimized_transition_impl(settings, attr):
    features = settings[_FEATURES]
    if attr.static_msvc_crt and attr.platform and attr.platform.name.endswith("-windows-msvc"):
        features = features + [feature for feature in _STATIC_MSVC_CRT_FEATURES if feature not in features]
    extra_rustc_flags = without_optimized_test_rustc_flags(settings[_EXTRA_RUSTC_FLAGS])
    if attr.lto == "fat" and "-Ccodegen-units=1" not in extra_rustc_flags:
        extra_rustc_flags = extra_rustc_flags + ["-Ccodegen-units=1"]
    return {
        _COMPILATION_MODE: "opt",
        _PLATFORMS: [str(attr.platform)] if attr.platform else settings[_PLATFORMS],
        _LTO: attr.lto,
        _EXTRA_RUSTC_FLAGS: extra_rustc_flags,
        _FEATURES: features,
    }

# A shipped binary is always optimized. `bazel run` and a lane's runfiles build in fastbuild, which for Rust is
# `-Copt-level=0` for every crate and every dependency: the hashing, the zip deflate, the WebP stills and the X11 frame
# copies would then run ten times slower or worse. In the data of an `optimized` `rust_test_junit` the binary drops the
# flags of that test, so it builds as it does outside the test.
_optimized_transition = transition(
    implementation = _optimized_transition_impl,
    inputs = [_PLATFORMS, _EXTRA_RUSTC_FLAGS, _FEATURES],
    outputs = [_COMPILATION_MODE, _PLATFORMS, _LTO, _EXTRA_RUSTC_FLAGS, _FEATURES],
)

def _optimized_binary_impl(ctx):
    binary = ctx.attr.binary[0][DefaultInfo]
    executable = binary.files_to_run.executable
    extension = "." + executable.extension if executable.extension else ""
    path = ctx.label.name + "/" + ctx.attr.binary_name if ctx.attr.binary_name else ctx.label.name
    output = ctx.actions.declare_file(path + extension)
    ctx.actions.symlink(output = output, target_file = executable, is_executable = True)
    return [DefaultInfo(
        executable = output,
        files = depset([output]),
        runfiles = ctx.runfiles([output]).merge(binary.default_runfiles),
    )]

optimized_binary = rule(
    doc = """One shipped binary, optimized with LTO, for the host or for one named platform.

    Its only file is the binary. The wrappers (their build event file, or `bazel run --script_path`), `$(rlocationpath)`
    (`ui_lane_ide.bzl`), the controller's `cquery ... [0]` for the guest agent, and `bazel-build-run.cmd` each need
    exactly one. The test of the
    binary stays on the `rust_binary` in the configuration of the build. The Air UI-lane workspace loads this rule as
    `avl_binary`.""",
    implementation = _optimized_binary_impl,
    executable = True,
    attrs = {
        "binary": attr.label(mandatory = True, executable = True, cfg = _optimized_transition),
        "binary_name": attr.string(
            doc = "The file name of the binary, without the extension. When set, the file is `<name>/<binary_name>`, " +
                  "so that a wrapper runs the binary under its own name. When unset, the file is `<name>`.",
        ),
        "lto": attr.string(
            default = "fat",
            values = ["fat", "thin", "off", "unspecified"],
            doc = "The `@rules_rust//rust/settings:lto` mode of the binary. `fat` also sets `-Ccodegen-units=1`.",
        ),
        "platform": attr.label(doc = "The platform to build for; the host's when unset."),
        "static_msvc_crt": attr.bool(
            doc = "Links the MSVC C runtime statically when `platform` is a Windows MSVC platform, so the binary needs " +
                  "no Visual C++ Redistributable on the machine that runs it.",
        ),
        "_allowlist_function_transition": attr.label(
            default = "@bazel_tools//tools/allowlists/function_transition_allowlist",
        ),
    },
)

_WINDOWS_PLATFORMS = {
    "arm64": "@rules_rs//rs/platforms:aarch64-pc-windows-msvc",
    "x86_64": "@rules_rs//rs/platforms:x86_64-pc-windows-msvc",
}

# The statically linked Linux platforms: a binary that runs inside a Linux guest of any distribution.
LINUX_MUSL_PLATFORMS = {
    "arm64": "@rules_rs//rs/platforms:aarch64-unknown-linux-musl",
    "x86_64": "@rules_rs//rs/platforms:x86_64-unknown-linux-musl",
}

_PIPELINED_COMPILATION = str(Label("@rules_rust//rust/settings:pipelined_compilation"))

def _metadata_transition_impl(_settings, _attr):
    return {_PIPELINED_COMPILATION: True}

_metadata_transition = transition(
    implementation = _metadata_transition_impl,
    inputs = [],
    outputs = [_PIPELINED_COMPILATION],
)

def _metadata_clippy_test_impl(ctx):
    return ctx.super()

# `rust_clippy_test` over dependencies that rustc does not compile to machine code. The clippy action reads the metadata
# of a dependency when the crate gives it, and `pipelined_compilation` declares an action that writes the metadata
# alone. No action of the test reads the full library, so Bazel builds none.
_metadata_clippy_test = rule(
    implementation = _metadata_clippy_test_impl,
    parent = rust_clippy_test,
    cfg = _metadata_transition,
)

def platform_clippy_tests(os, platforms, targets, target_compatible_with = [], arch_tags = {}):
    """Declares `clippy-<os>-<arch>` per entry of `platforms`: clippy over `targets` and the crates they link.

    A host compiles only the `cfg` code of its own platform. These tests lint the code of another platform from the
    host, one test per platform. They only check, so they need no linker for the platform. They also run only when this
    module is the main repository, because the clippy aspect skips a target of an external repository.

    Args:
      os: the platform name in the test names, such as `"linux"`.
      platforms: `{arch: platform}`, such as `LINUX_MUSL_PLATFORMS`.
      targets: the binaries and the libraries to lint, with the crates that they link.
      target_compatible_with: the constraints of the tests, such as `NOT_ON_WINDOWS`.
      arch_tags: `{arch: tags}`, the tags of the test of an architecture. An architecture without an entry has no tag.
    """
    for arch, platform in platforms.items():
        _metadata_clippy_test(
            name = "clippy-{}-{}".format(os, arch),
            size = "small",
            platform = platform,
            tags = arch_tags.get(arch, []),
            target_compatible_with = target_compatible_with + (["@platforms//:incompatible"] if native.repo_name() else []),
            targets = targets,
            transitive = True,
        )

def windows_clippy_tests(targets, compile_checks = {}, arch_tags = {}):
    """Declares `clippy-windows-x86_64` and `clippy-windows-arm64`: clippy over `targets` and the crates they link.

    A macOS or Linux host never compiles the `cfg(windows)` code. These tests lint it from such a host, one test per
    Windows platform, through `platform_clippy_tests`. A Windows host lints that code in the `<crate>-clippy` tests, so
    there these tests are incompatible.

    Args:
      targets: the binaries and the libraries to lint, with the crates that they link.
      compile_checks: `{name: binary}`. Each entry declares `<name>-windows-x86_64` and `<name>-windows-arm64`: the
        binary, optimized for that platform. They are compile checks that a person builds by hand (`manual`).
      arch_tags: the tags of the clippy tests, see `platform_clippy_tests`.
    """
    for arch, platform in _WINDOWS_PLATFORMS.items():
        for name, binary in compile_checks.items():
            optimized_binary(
                name = "{}-windows-{}".format(name, arch),
                binary = binary,
                platform = platform,
                tags = ["manual"],
            )
    platform_clippy_tests("windows", _WINDOWS_PLATFORMS, targets, NOT_ON_WINDOWS, arch_tags)
