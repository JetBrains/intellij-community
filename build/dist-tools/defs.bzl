"""Declares one crate of the distribution tools, the Cargo workspace in this directory."""

load("@dt//:defs.bzl", "aliases", "all_crate_deps", "crate_name", "edition", "lint_config")
load("//build/rust-tools:defs.bzl", "optimized_binary", "rust_tool_crate", "rust_tool_hub")
load("//build/rust-tools:rust_test_junit.bzl", "rust_test_junit")

# The lint policy of every crate: `[workspace.lints]` of `Cargo.toml` as `@dt` renders it, plus `-Dwarnings` for
# clippy. `BUILD.bazel` of this package declares it. A `Label` resolves in this repository when the ultimate root
# loads this file.
_LINTS = Label("//build/dist-tools:lints")

# The tag that the Bazel smoke check of Patronus selects. Every test of a crate carries it, so a Safe Push runs them.
SMOKE_TAGS = ["ultimate-smoke"]

# The rule of each unit and integration test, and the suffix of the `rust_test` that it declares. The smoke check gives
# every test `--test_arg=--jvm_flag=...`, which libtest refuses. The wrapper of `rust_test_junit` drops that argument.
SMOKE_TEST_RULE = rust_test_junit
SMOKE_TEST_CRATE_SUFFIX = "_libtest"

_HUB = rust_tool_hub(
    aliases = aliases,
    all_crate_deps = all_crate_deps,
    crate_name = crate_name,
    edition = edition,
    lint_config = lint_config,
    workspace_lints = "@dt//:workspace_cargo_lints",
)

def dist_rust_crate(name, compile_data = [], test_data = [], test_env = {}, closure = False, rustc_flags = None):
    """Declares the crate `<name>` of this workspace with `rust_tool_crate` of `community/build/rust-tools/defs.bzl`.

    The targets are the library or the binary, `<name>_test`, a test `<name>_<stem>_test` per `tests/<stem>.rs` of a
    binary, the filegroup `<name>_testdata`, and `<name>-clippy`. A crate under `bins/` is a binary. A test reads
    `testdata/` from `DT_TESTDATA_DIR` under Bazel, and from the run-time `CARGO_MANIFEST_DIR` under `cargo test`.
    Every test carries `SMOKE_TAGS`, and each unit and integration test runs through `SMOKE_TEST_RULE`.

    Args:
      name: the directory name. `@dt` names a local crate by its package label.
      compile_data: the files that the crate reads at compile time (`include_bytes!`).
      test_data: more run-time data of the unit test, such as the `<name>_testdata` filegroup of another crate.
      test_env: extra environment variables of the unit test.
      closure: pins the crate closure of an action tool in `closure.txt`. The README states how to regenerate it.
      rustc_flags: extra `rustc_flags` of the crate, such as Windows linker flags.
    """
    rust_tool_crate(
        name = name,
        hub = _HUB,
        lints = _LINTS,
        bins_prefix = "build/dist-tools/bins/",
        compile_data = compile_data,
        test_data = test_data,
        testdata_env = "DT_TESTDATA_DIR",
        closure = closure,
        rustc_flags = rustc_flags,
        tags = SMOKE_TAGS,
        test_rule = SMOKE_TEST_RULE,
        test_crate_suffix = SMOKE_TEST_CRATE_SUFFIX,
        test_env = test_env,
    )

# The platforms of the published `dist-tools` archive, by their directory in it. One host cross-builds them all. A Linux
# binary links musl statically, so it runs on the glibc of any build agent.
DIST_TOOLS_PLATFORMS = {
    "Linux-AArch64": "@rules_rs//rs/platforms:aarch64-unknown-linux-musl",
    "Linux-X86_64": "@rules_rs//rs/platforms:x86_64-unknown-linux-musl",
    "Windows-AArch64": "@rules_rs//rs/platforms:aarch64-pc-windows-msvc",
    "Windows-X86_64": "@rules_rs//rs/platforms:x86_64-pc-windows-msvc",
    "macOS-AArch64": "@rules_rs//rs/platforms:aarch64-apple-darwin",
    "macOS-X86_64": "@rules_rs//rs/platforms:x86_64-apple-darwin",
}

def dist_tools_archive_binaries(name, visibility = []):
    """Declares the binary of each platform of the `dist-tools` archive, as `<OS>-<arch>/<name>[.exe]` of the package.

    A Windows binary links the C runtime statically. The targets have the names of `DIST_TOOLS_PLATFORMS`.

    Args:
      name: the binary target of the package.
      visibility: the packages outside `dist-tools` that use a binary.
    """
    for directory, platform in DIST_TOOLS_PLATFORMS.items():
        optimized_binary(
            name = directory,
            binary = ":" + name,
            binary_name = name,
            platform = platform,
            static_msvc_crt = True,
            tags = ["manual"],
            visibility = ["//build/dist-tools:__subpackages__"] + visibility,
        )

def dt_crate(name):
    """Returns the label of the third-party crate `name` in `@dt`, for a Rust target of the ultimate root.

    The ultimate root cannot import `@dt` with `use_repo`. The rules_rs extension reports the import as indirect, and
    `bazel mod tidy` removes it. A label here resolves `@dt` through the repository mapping of this module.

    Args:
      name: the crate name, such as `serde`. A community crate must depend on it, or `@dt` does not have it.
    """
    return Label("@dt//:" + name)
