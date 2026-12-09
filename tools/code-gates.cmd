:<<"::CMDLITERAL"
@ECHO OFF
GOTO :CMDSCRIPT
::CMDLITERAL

# `code-gates.cmd <system> [--changed [--base <commit>] | --unused | --check | --index]` - the code gates of a system
# with no lock of Bazel: the copy-paste check by default, the copy-paste check of the change of the checkout with
# `--changed`, the unused check with `--unused`, and the accio check of `.accio/rules.toml` with `--check`. `--index`
# builds the accio index that CI gives to the accio tests, in the `ACCIO_HOME` of the build.
# `<system>` is the directory of a `.jscpd.json`, relative to the checkout root, such as `plugins/air`.
#
# It starts the runner of the Bazel tests of `code_gates` (`community/tools/jscpd-test`) on its command line, so the
# cases and their failures are those of the tests on CI. The module documentation of `src/cli.rs` describes the run.
# The runner starts jscpd through `jscpd.cmd` and accio through `accio.cmd`, and each needs no Bazel when its path is
# in the cache of the user.
#
# The runner comes from the `polyglot_cached_build` step of `polyglot-wrapper.sh`: the key is the content of every
# source of the runner, and a hit starts the copy in the cache of the user with no Bazel. A Bazel test holds the lock
# of the Bazel server of its checkout for the whole run, and an accio check can run for minutes. A toolchain change
# in `MODULE.bazel` is not in the key; it cannot change the answer of a check.
#
# `CODE_GATES_BIN` names an explicit runner and skips the cache and Bazel. A failure of the wrapper exits 78, as a
# failure of the runner to check anything does.

# A .cmd file has no shebang, so an ENOEXEC fallback picks the interpreter. Pin bash, as `bt.cmd` does.
[ -z "$BASH_VERSION" ] && exec /bin/bash "$0" "$@"

set -eu

case "$0" in
  */*) self_dir="${0%/*}" ;;
  *) self_dir="." ;;
esac
. "$self_dir/polyglot-wrapper.sh"
polyglot_hand_off_to_cmd "$0" "$@"
polyglot_find_roots "$self_dir"

# The runner finds the checkout through BUILD_WORKSPACE_DIRECTORY. The variables of the Bazel rules would select the
# mode of a test, and the runfiles variables of an outer invocation would only mislead.
export BUILD_WORKSPACE_DIRECTORY="$root"
unset JAVA_RUNFILES RUNFILES_DIR RUNFILES_MANIFEST_FILE RUNFILES_MANIFEST_ONLY TEST_SRCDIR JSCPD_TEST_CONFIG \
  ACCIO_UNUSED_TEST_ACCIO ACCIO_CHECK_TEST_ACCIO

polyglot_exec_override code-gates CODE_GATES_BIN 78 "$@"
polyglot_cached_build code-gates "${label_prefix}tools/jscpd-test:runner" 78 runner \
  tools/jscpd-test build/dist-tools/crates/checkout-files build/dist-tools/crates/fscopy \
  build/dist-tools/Cargo.lock build/rust-tools
exec "$resolved" "$@"

:CMDSCRIPT

setlocal

REM The same runner and the same mode as the POSIX half. CMD has no `find` and no `cksum` for the key of the sources,
REM so this half builds on each run through the `build` step of polyglot-wrapper.cmd, as bt.cmd does. The lock of
REM Bazel lasts for the build only, not for the check.

call "%~dp0polyglot-wrapper.cmd"
set "TARGET=%LABEL_PREFIX%tools/jscpd-test:runner"

set "BUILD_WORKSPACE_DIRECTORY=%ROOT%"
set "JAVA_RUNFILES="
set "RUNFILES_DIR="
set "RUNFILES_MANIFEST_FILE="
set "RUNFILES_MANIFEST_ONLY="
set "TEST_SRCDIR="
set "JSCPD_TEST_CONFIG="
set "ACCIO_UNUSED_TEST_ACCIO="
set "ACCIO_CHECK_TEST_ACCIO="

REM `shift` does not rewrite %*, so the forwarded arguments are collected one at a time.
set "ARGS="
:PARSEARGS
if "%~1"=="" goto :PARSED
set "ARGS=%ARGS% %1"
shift
goto :PARSEARGS
:PARSED

if not defined CODE_GATES_BIN goto :NOOVERRIDE
if not exist "%CODE_GATES_BIN%" goto :BADOVERRIDE
"%CODE_GATES_BIN%"%ARGS%
exit /B %ERRORLEVEL%
:NOOVERRIDE

call "%POLYGLOT_WRAPPER%" build code-gates "%TARGET%" 78 runner.exe log
if not "%ERRORLEVEL%"=="0" exit /B %ERRORLEVEL%

"%RESOLVED%"%ARGS%
exit /B %ERRORLEVEL%

:BADOVERRIDE
echo code-gates: CODE_GATES_BIN is not an executable file: %CODE_GATES_BIN% 1>&2
exit /B 78
