#!/bin/bash

# Usage: run_build_target.sh [--installers] <root> <build target> [--debug] [JVM options]
#
# With `--installers`, Bazel builds the inputs of the target before the JVM starts. So the script also gives Bazel the
# choice of the platforms and the steps, see build/installer_selection.bzl, and the values that the files of the
# installers state.
# run_build_target.ps1 is the twin of this script.

set -eu -o pipefail

installers=false
if [ "$1" == "--installers" ]; then
  installers=true
  shift
fi
root="$1"
build_target_name="$2"
shift
shift

host_os() {
  case "$(uname -s)" in
    Darwin) echo mac ;;
    Linux) echo linux ;;
    *) echo windows ;;
  esac
}

host_arch() {
  case "$(uname -m)" in
    arm64 | aarch64) echo aarch64 ;;
    *) echo x64 ;;
  esac
}

# See java_stub_template.txt on how bazel java wrapper works
args=()
target_os=""
target_arch=""
skip_steps=""
snaps=""
build_number=""
pyrefly_bundle="false"
for arg in "$@"; do
  if [ "$arg" == "--debug" ]; then
    args+=("--debug")
  else
    args+=("--jvm_flag=$arg")
  fi
  # The last value of a property wins, as in the JVM. BuildOptions reads the same values.
  case "$arg" in
    -Dintellij.build.target.os=*) target_os="$(printf '%s' "${arg#*=}" | tr '[:upper:]' '[:lower:]')" ;;
    -Dintellij.build.target.arch=*) target_arch="${arg#*=}" ;;
    -Dintellij.build.skip.build.steps=*) skip_steps="${arg#*=}" ;;
    -Dintellij.build.unix.snaps=*) snaps="${arg#*=}" ;;
    -Dbuild.number=*) build_number="${arg#*=}" ;;
    -Dpyrefly.bundle=*) pyrefly_bundle="${arg#*=}" ;;
  esac
done

command=(run)
if [ "$installers" == true ]; then
  if [ "$target_os" == "current" ]; then
    target_os="$(host_os)"
  fi
  if [ "$target_arch" == "current" ]; then
    target_arch="$(host_arch)"
  fi
  if [ -n "$target_os" ]; then
    command+=("--@community//build:installer_target_os=$target_os")
  fi
  if [ -n "$target_arch" ]; then
    command+=("--@community//build:installer_target_arch=$target_arch")
  fi
  if [ -n "$skip_steps" ]; then
    command+=("--@community//build:installer_skip_steps=$skip_steps")
  fi
  if [ -n "$snaps" ]; then
    command+=("--@community//build:installer_snaps=$snaps")
  fi
  # Without a number, Bazel makes a local distribution, whose application info states no build number.
  if [ -z "$build_number" ] && [ -f "$root/build.txt" ]; then
    build_number="$(tr -d '[:space:]' <"$root/build.txt")"
  fi
  if [ -n "$build_number" ]; then
    command+=("--ide_build_number=$build_number")
  fi
  # The JVM reads the same variable, so Bazel and the build scripts state one build date.
  export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-$(date +%s)}"
  command+=("--ide_build_date_in_seconds=$SOURCE_DATE_EPOCH")
  git_revision="$(git -C "$root" rev-parse HEAD 2>/dev/null || true)"
  if [ -n "$git_revision" ]; then
    command+=("--ide_git_revision=$git_revision")
  fi
  command+=("--@community//python/pluginCore:pyrefly_bundle=$pyrefly_bundle")
  if [[ ",$skip_steps," != *,broken_plugins_list,* ]]; then
    # Bazel does not download the list: it has no checksum, because the Marketplace changes it.
    broken_plugins="${BROKEN_PLUGINS_PROVIDED_AT:-}"
    if [ -z "$broken_plugins" ]; then
      mkdir -p "$root/out"
      broken_plugins="$(cd "$root" && pwd)/out/brokenPlugins.json"
      curl --fail --silent --show-error --location --retry 5 --output "$broken_plugins" https://plugins.jetbrains.com/files/brokenPlugins.json
    fi
    command+=("--repo_env=BROKEN_PLUGINS_PROVIDED_AT=$broken_plugins")
  fi
fi

cd "$root"
if [ ${#args[@]} -eq 0 ]; then
  exec /bin/bash "$root/bazel.cmd" "${command[@]}" "$build_target_name" --
else
  exec /bin/bash "$root/bazel.cmd" "${command[@]}" "$build_target_name" -- "${args[@]}"
fi
