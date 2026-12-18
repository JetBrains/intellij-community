:<<"::CMDLITERAL"
@ECHO OFF
GOTO :CMDSCRIPT
::CMDLITERAL

# `BT` - the Bazel test wrapper, running the Rust binary Bazel builds (`community/tools/bt`, one file, always
# optimized): `@community//tools/bt:bt` in an ultimate checkout, `//tools/bt:bt` in a community-only one.
#
# It lives in `community/tools` so that every tree of the monorepo runs it from one path, and so does its source,
# so both checkout layouts build it. `bt.json` at the checkout root names the areas and their lane tables.
#
# Same shape as `community/tools/vm.cmd`, with a cache in front of the build. Two rules change what a caller sees:
#
# 1. **A cache that the sources key.** The binary comes from the `polyglot_cached_build` step of
#    polyglot-wrapper.sh, and `bt_sources` below names the paths of the key. The key is the content of the files
#    that can change the binary: the BT workspace, the `distpath` crate that bt-core links and the files of its
#    workspace, the Rust tool rules, the patches of rules_rs and rules_rust, and the `MODULE.bazel`, `.bazelrc` and
#    `.bazelversion` files of each root. These select the Rust toolchain, the crate versions and the flags. A hit
#    starts the copy in the cache of the user with no Bazel. It takes no lock of the Bazel server of the checkout,
#    and it starts no cold server. A miss runs `bazel build`, and the event file of the build names the binary.
#    It is no `bazel run`, for the reason of note 1 of vm.cmd: a `bazel run` drops the analysis that the last build
#    made. A miss writes one line to stderr before the build. While stderr is a pipe, the line names the log that
#    keeps the build output, and the log reaches stderr when the build fails. So a broken MODULE.bazel stops BT
#    with its message. `BT_SELF_BUILD_MS` names the wall time of a miss, and a hit
#    unsets it. The key leaves out the C toolchain, the other files that the root `.bazelrc` imports, and the
#    `.bazelrc` of the user. A new file that the build of bt reads gets its path in `bt_sources`.
#
# 2. **`BT_BIN` overrides everything, checked before Bazel is consulted at all.** It names an explicit
#    binary and skips the build: a debugger attaching to it, a hand-built binary, or one binary held for the
#    whole of a comparison. Each wrapper of this directory has such a variable.

# A .cmd file has no shebang, so an ENOEXEC fallback picks the interpreter - dash on Ubuntu, bash on
# macOS. Pin it, as tests.cmd and vm.cmd do, rather than leaving the wrapper's behaviour to the caller.
[ -z "$BASH_VERSION" ] && exec /bin/bash "$0" "$@"

set -eu

case "$0" in
  */*) self_dir="${0%/*}" ;;
  *) self_dir="." ;;
esac
# The shared steps of the polyglot wrappers: the Git Bash hand-off, the override, the roots, the real path.
. "$self_dir/polyglot-wrapper.sh"
polyglot_hand_off_to_cmd "$0" "$@"

# `root` reaches the binary as BUILD_WORKSPACE_DIRECTORY, which is what every path BT builds is relative to.
polyglot_find_roots "$self_dir"
target="${label_prefix}tools/bt:bt"

# BUILD_WORKSPACE_DIRECTORY is how BT finds the checkout - a Bazel-built binary's own path is inside a Bazel
# output tree and says nothing about it, and the binary refuses rather than guessing. Any RUNFILES_* in the
# environment leaked from an outer invocation and would only mislead a runfiles lookup.
export BUILD_WORKSPACE_DIRECTORY="$root"
unset JAVA_RUNFILES RUNFILES_DIR RUNFILES_MANIFEST_FILE RUNFILES_MANIFEST_ONLY TEST_SRCDIR

# The override is checked before Bazel is consulted at all: naming a binary that is not there is a mistake
# worth reporting, not a reason to quietly build a different one.
polyglot_exec_override bt BT_BIN 6 "$@"

# Nothing of a build reaches stdout, which stays for the one payload a `--json` run writes. A failure of the build is
# infrastructure, which this wrapper reports as 6 - BT's own code for a run that said nothing about the tests.
#
# 6 is right *here* and wrong in vm.cmd, which uses 78 for the same class of failure. Both wrappers report
# their own infrastructure failure with a code the tool they launch cannot mistake for a verdict: BT defines
# 6 as `exit::INFRA`, which already means "the run said nothing", so wrapper and binary agree; the VM
# controller defines 6 as `Exit::TESTS_FAILED`, a red lane. **The asymmetry is deliberate; do not harmonize
# the two wrappers on one number.**
#
# The sources of the key (note 1), relative to the Community root. The globs pick up a new patch of the Rust rules;
# a glob without a match stays literal, so the key fails and each run builds.
bt_sources=(
  tools/bt
  build/dist-tools/crates/distpath build/dist-tools/Cargo.toml build/dist-tools/Cargo.lock
  build/dist-tools/.cargo build/dist-tools/BUILD.bazel build/dist-tools/defs.bzl
  build/rust-tools
  MODULE.bazel .bazelrc common.bazelrc .bazelversion
)
for patch in "$community_root"/build/rules_rs-*.patch "$community_root"/build/rules_rust-*.patch; do
  bt_sources+=("${patch#"$community_root"/}")
done
if [ "$root" != "$community_root" ]; then
  bt_sources+=(../MODULE.bazel ../.bazelrc ../.bazelversion)
fi
built_wall_ms=""
polyglot_cached_build bt "$target" 6 bt "${bt_sources[@]}"

# The digest of the run names the time of a build, so the wait of a narrow run is not a mystery. A hit has no build.
if [ -n "$built_wall_ms" ]; then
  export BT_SELF_BUILD_MS="$built_wall_ms"
else
  unset BT_SELF_BUILD_MS
fi
exec "$resolved" "$@"

:CMDSCRIPT

setlocal

REM BT_BIN is honored first, as in the POSIX half. Without it, the cached-build step of polyglot-wrapper.cmd keeps
REM a copy of bt.exe in %LOCALAPPDATA%\JetBrains\monorepo-tools\bt, keyed by the same sources as bt_sources in
REM the POSIX half. BT is a developer tool used on Windows, so every dependency of this target must support Windows.

call "%~dp0polyglot-wrapper.cmd"
set "TARGET=%LABEL_PREFIX%tools/bt:bt"

set "BUILD_WORKSPACE_DIRECTORY=%ROOT%"
set "JAVA_RUNFILES="
set "RUNFILES_DIR="
set "RUNFILES_MANIFEST_FILE="
set "RUNFILES_MANIFEST_ONLY="
set "TEST_SRCDIR="

REM shift does not rewrite %*, so the forwarded arguments are collected one at a time.
set "ARGS="
:PARSEARGS
if "%~1"=="" goto :PARSED
set "ARGS=%ARGS% %1"
shift
goto :PARSEARGS
:PARSED

if defined BT_BIN (
  if not exist "%BT_BIN%" (
    echo bt: BT_BIN is not an executable file: %BT_BIN% 1>&2
    exit /B 6
  )
  "%BT_BIN%"%ARGS%
  exit /B %ERRORLEVEL%
)

REM The sources of the key (note 1), relative to COMMUNITY_ROOT; matches bt_sources in the POSIX half.
set "BT_SOURCES=tools/bt build/dist-tools/crates/distpath build/dist-tools/Cargo.toml build/dist-tools/Cargo.lock build/dist-tools/.cargo build/dist-tools/BUILD.bazel build/dist-tools/defs.bzl build/rust-tools MODULE.bazel .bazelrc common.bazelrc .bazelversion build/rules_rs-*.patch build/rules_rust-*.patch"
if /I not "%ROOT%"=="%COMMUNITY_ROOT%" set "BT_SOURCES=%BT_SOURCES% ../MODULE.bazel ../.bazelrc ../.bazelversion"

set "BT_SELF_BUILD_MS="
call "%POLYGLOT_WRAPPER%" cached-build bt "%TARGET%" 6 bt.exe %BT_SOURCES%
if not "%ERRORLEVEL%"=="0" exit /B %ERRORLEVEL%

"%RESOLVED%"%ARGS%
exit /B %ERRORLEVEL%
