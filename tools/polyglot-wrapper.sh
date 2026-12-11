# The shared bash half of a polyglot `.cmd` wrapper in this directory: `bt.cmd`, `vm.cmd`, `trace.cmd`,
# `bazel-build-run.cmd`, `jscpd.cmd` and `code-gates.cmd`, and `tools/openspec.cmd` of the Ultimate root. Each wrapper
# starts a binary that Bazel provides, and each file holds a bash half and a CMD half. This file holds the seven steps
# the bash halves share. `polyglot-wrapper.cmd` holds the three steps the CMD halves share. A wrapper sources this file after its bash
# pin:
#
#   case "$0" in */*) self_dir="${0%/*}" ;; *) self_dir="." ;; esac
#   . "$self_dir/polyglot-wrapper.sh"
#   polyglot_hand_off_to_cmd "$0" "$@"
#   polyglot_find_roots "$self_dir"
#   polyglot_exec_override vm AIR_VM_BIN 78 "$@"
#   polyglot_build_binary vm "$target" 78 vm log
#   exec "$resolved" "$@"
#
# `polyglot_real_path` is the fifth step. `polyglot_build_binary` calls it, and `jscpd.cmd` calls it on its own.
# `polyglot_user_cache` is the sixth step. It is the one bash source of the path of the monorepo-tools cache, so
# `tool-wrapper.sh`, `accio.cmd`, `kotlin.cmd` and `tools/jbdu.cmd` of the Ultimate root also source this file.
# `polyglot_cached_build` is the seventh step: `polyglot_build_binary` behind a cache that the sources key.
#
# The pin stays in the wrapper. It must run first, and it is the one line that every shell must accept.
# `accio.cmd`, `kotlin.cmd` and `tools/jbdu.cmd` have no pin, so dash or zsh can source this file. Thus the file must
# parse under dash: no array. A step that one of them calls must also run under dash and zsh.
# This file sets no shell option. The wrapper owns `set -eu`.

# On Windows a `.cmd` that Git Bash spawns runs its CMD half: MSYS passes the file to `cmd /c`. An explicit
# `bash <wrapper>` runs this bash half instead, and `bazel.cmd` has no bash half for Windows. Hand over to the CMD
# half of the same file, so Windows has one code path. `//c` is the Git Bash spelling of `/c`: MSYS turns one
# leading slash into a path, and leaves a doubled slash alone. `call` keeps the exit code of an `exit /B` inside a
# block, and it keeps a path with a space whole; the implicit `cmd /c` of MSYS loses both. `cygpath -aw` makes a
# relative `$1` an absolute Windows path. The argument conversion stays on, so a `/tmp/x` argument reaches the
# Windows binary as a Windows path. Cygwin is not handled: it converts no path, so `//c` would reach cmd as written.
polyglot_hand_off_to_cmd() {
  case "$(uname -s)" in
    MINGW* | MSYS*) ;;
    *) return 0 ;;
  esac
  local script="$1"
  shift
  exec cmd.exe //c call "$(cygpath -aw "$script")" "$@"
}

# `$2` names the variable that holds an explicit binary. When the variable is set, that binary runs in place of the
# one Bazel provides, and nothing else of the wrapper runs. A value that is not an executable file is a mistake worth
# a message, not a reason to build a different binary. `$3` is the exit code of the wrapper for that mistake.
polyglot_exec_override() {
  local name="$1" variable="$2" code="$3"
  shift 3
  local binary="${!variable:-}"
  [ -n "$binary" ] || return 0
  if [ ! -x "$binary" ]; then
    echo "$name: $variable is not an executable file: $binary" >&2
    exit "$code"
  fi
  exec "$binary" "$@"
}

# The Community root is the parent of `$1`, this directory, in both layouts. Its parent is the checkout root only in
# an Ultimate checkout, where `community/` is this very directory's parent. The last test rules out an unrelated
# `community` directory next to a Community checkout. `label_prefix` is `//` in a Community checkout and
# `@community//` in an Ultimate one, where the community sources are the Bazel module `community`.
polyglot_find_roots() {
  community_root="$(cd -- "$1/.." && pwd)"
  local parent
  parent="$(cd -- "$community_root/.." && pwd)"
  root="$community_root"
  label_prefix="//"
  if [ -f "$parent/MODULE.bazel" ] && [ -f "$parent/bazel.cmd" ] && [ -d "$parent/community" ] &&
     [ "$(cd -- "$parent/community" && pwd)" = "$community_root" ]; then
    root="$parent"
    label_prefix="@community//"
  fi
}

# Sets `user_cache` to the folder `$1` in the cache of the monorepo tools of the user, or to the cache itself when `$1`
# is empty. `tool-wrapper.sh` keeps each downloaded tool there, and every checkout of the user reads it. Thus a new
# worktree finds a path that another checkout resolved, and spawns no Bazel. The step reads no `XDG_CACHE_HOME`.
# Without HOME (LOCALAPPDATA on Windows), the step sets `user_cache` to the empty string and returns 1. The caller
# decides what that means.
#
# `$OSTYPE` selects the path, so on macOS and Linux the step starts no process. Dash does not set `OSTYPE`. There
# the step tests for `~/Library/Caches`, as `accio.cmd` did, so a Linux home with that folder gets the macOS path.
# Git Bash gets `LOCALAPPDATA` in its own form through `cygpath -u`, which starts a process on Windows only.
polyglot_user_cache() {
  user_cache=""
  local base
  case "${OSTYPE:-}" in
    msys* | cygwin*)
      base="${LOCALAPPDATA:-}"
      [ -n "$base" ] || return 1
      if command -v cygpath >/dev/null 2>&1; then
        base="$(cygpath -u "$base")"
      fi
      base="$base/JetBrains/monorepo-tools"
      ;;
    *)
      [ -n "${HOME:-}" ] || return 1
      case "${OSTYPE:-}" in
        darwin*) base="$HOME/Library/Caches/JetBrains/monorepo-tools" ;;
        "")
          if [ -d "$HOME/Library/Caches" ]; then
            base="$HOME/Library/Caches/JetBrains/monorepo-tools"
          else
            base="$HOME/.cache/JetBrains/monorepo-tools"
          fi
          ;;
        *) base="$HOME/.cache/JetBrains/monorepo-tools" ;;
      esac
      ;;
  esac
  user_cache="$base${1:+/$1}"
}

# A path under the output base is a symlink to the real file, and the real file stays valid after
# `bazel clean --expunge`. Where `readlink -f` is unavailable, the unresolved path still works.
polyglot_real_path() {
  readlink -f "$1" 2>/dev/null || printf '%s' "$1"
}

# The local file with the base name `$2` that the build event file `$1` names. The build names its top-level outputs
# in `namedSetOfFiles` records, one JSON record per line, and `--nobuild_event_json_file_path_conversion` makes every
# URI `file://<path>`. An event file that names no such file answers the empty string.
# `polyglot-built-file.ps1` is the same reader for the CMD halves.
polyglot_built_file() {
  awk -v name="$2" '{
    line = $0
    while (match(line, /"uri":"file:\/\/[^"]*"/)) {
      uri = substr(line, RSTART + 14, RLENGTH - 15)
      line = substr(line, RSTART + RLENGTH)
      count = split(uri, parts, "/")
      if (parts[count] == name) found = uri
    }
  } END { print found }' "$1"
}

# The `bazel build` of `polyglot_build_binary`: the target `$2`, with the build event file `$1`. A function and not an
# array, so this file parses under dash.
polyglot_bazel_build() {
  (cd "$root" && ./bazel.cmd build --config=bt "--build_event_json_file=$1" --nobuild_event_json_file_path_conversion "$2")
}

# Builds `$2`, the Bazel target of the wrapper `$1`, and sets `resolved` to the executable it made, whose base name is
# `$4`. It sets `built_wall_ms` to the wall time of the build in milliseconds, as the build event file names it in
# `buildMetrics`, or to the empty string when the file names none. A failed build or a missing executable prints its message and exits with `$3`, the infrastructure code of the
# wrapper. `$5` says where the build output goes: `stderr` (the default) sends it to stderr as it comes, and `log`
# keeps it in a file while stderr is a pipe and shows it only when the build fails. Note 6 of vm.cmd says why.
#
# A `bazel build`, not a `bazel run`. On 2026-10-10 each `bazel run --script_path` of a wrapper label ended with a
# deletion of 430,000 to 487,000 Skyframe nodes, and the next lane build analyzed the whole graph again (7.5 to 23 s).
# The build names its outputs in the build event file, which `polyglot_built_file` reads. `--config=bt`
# (`community/common.bazelrc`) keeps the progress and result lines of Bazel short, and nothing of the build reaches
# stdout, which a wrapper may answer on. Every call of this step builds: the binary comes from working-copy sources,
# and the build is the freshness guarantee (note 1 of vm.cmd). `polyglot_cached_build` puts a cache in front of it.
#
# A non-empty `$6` is a line that the step writes to stderr before the build. When the output goes to the log file,
# the line also names the log file.
polyglot_build_binary() {
  local name="$1" target="$2" code="$3" basename="$4" output="${5:-stderr}" announce="${6:-}"
  mkdir -p "$root/out/air"
  local events="$root/out/air/$name.events.$$.json"
  local build_log="$root/out/air/$name.build.$$.log"
  if [ "$output" = log ] && [ ! -t 2 ]; then
    [ -z "$announce" ] || echo "$name: $announce (the output goes to $build_log)" >&2
    if ! polyglot_bazel_build "$events" "$target" >"$build_log" 2>&1; then
      cat "$build_log" >&2
      rm -f "$events" "$build_log"
      echo "$name: could not build $target; see the bazel output above" >&2
      exit "$code"
    fi
    rm -f "$build_log"
  else
    [ -z "$announce" ] || echo "$name: $announce" >&2
    if ! polyglot_bazel_build "$events" "$target" >&2; then
      rm -f "$events"
      echo "$name: could not build $target; see the bazel output above" >&2
      exit "$code"
    fi
  fi
  resolved="$(polyglot_built_file "$events" "$basename")"
  built_wall_ms="$(awk 'match($0, /"wallTimeInMs":"?[0-9]+/) {
    millis = substr($0, RSTART, RLENGTH)
    gsub(/[^0-9]/, "", millis)
    print millis
    exit
  }' "$events")"
  rm -f "$events"
  resolved="$(polyglot_real_path "$resolved")"
  if [ ! -x "$resolved" ]; then
    echo "$name: could not resolve $basename from $target (got '$resolved')" >&2
    exit "$code"
  fi
}

# The SHA-256 of stdin in hex, then the rest of the line of the program: `sha256sum`, or `shasum -a 256` where
# `sha256sum` is missing. It returns 1 when neither program exists.
polyglot_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256
  else
    return 1
  fi
}

# The key of the files under `$@`, paths relative to the Community root: the SHA-256 of their sorted paths and their
# contents, in hex (`polyglot_sha256`). A `target` directory is left out. The key answers the empty string when a path
# is missing, when no SHA-256 program exists, or when a step fails, and the caller then builds.
polyglot_source_key() {
  local files key path
  for path in "$@"; do
    [ -e "$community_root/$path" ] || return 0
  done
  files="$(cd "$community_root" && find "$@" -name target -prune -o -type f -print | LC_ALL=C sort)" || return 0
  [ -n "$files" ] || return 0
  key="$(cd "$community_root" && { printf '%s\n' "$files"; printf '%s\n' "$files" | tr '\n' '\0' | xargs -0 cat; } |
    polyglot_sha256)" || return 0
  key="${key%% *}"
  case "$key" in
    "" | *[!0-9a-f]*) return 0 ;;
  esac
  printf '%s' "$key"
}

# Sets `resolved` to the executable of `$2`, the Bazel target of the wrapper `$1`, with the base name `$4`, and takes
# no lock of Bazel when the cache holds it. `$3` is the infrastructure code of the wrapper. The other arguments name
# every source of the binary, as paths relative to the Community root.
#
# The key is that of `polyglot_source_key`, so an edit, a new file and a checkout of other sources each give a new
# key, committed or not. The entry is a copy of the executable in the cache of the monorepo tools of the user, under
# the key and the host. Thus another checkout with the same sources, a lease too, starts it with no Bazel, and a
# `bazel clean` does not remove it. A miss builds through `polyglot_build_binary`, which holds the lock of the Bazel
# server of the checkout for the build only. The step keeps the build only when the key after the build is the key
# before it, so a source that changes during the build does not get the binary of other sources.
#
# A source that the arguments do not name is not in the key, so a wrapper names every file that can change the answer
# of its binary. `bt.cmd` names the toolchain files too (its note 1).
#
# A hit sets the time of its entry to now. A store removes each entry of the wrapper with no hit and no store for 7
# days, so the edits of the sources do not fill the cache. A miss writes one line to stderr before the build, so a
# caller knows why it waits.
polyglot_cached_build() {
  local name="$1" target="$2" code="$3" basename="$4"
  shift 4
  local key entry=""
  key="$(polyglot_source_key "$@")"
  if [ -n "$key" ] && polyglot_user_cache "$name"; then
    entry="$user_cache/$key-${OSTYPE:-sh}-${HOSTTYPE:-host}/$basename"
    if [ -x "$entry" ]; then
      touch -c "${entry%/*}" 2>/dev/null || true
      resolved="$entry"
      return 0
    fi
  fi
  polyglot_build_binary "$name" "$target" "$code" "$basename" log "no cached $name for these sources, building $target"
  [ -n "$entry" ] || return 0
  [ "$(polyglot_source_key "$@")" = "$key" ] || return 0
  if mkdir -p "${entry%/*}" && cp "$resolved" "$entry.$$" && mv -f "$entry.$$" "$entry"; then
    resolved="$entry"
    find "$user_cache" -mindepth 1 -maxdepth 1 -type d -mtime +7 -exec rm -rf {} + 2>/dev/null || true
  else
    rm -f "$entry.$$"
  fi
}
