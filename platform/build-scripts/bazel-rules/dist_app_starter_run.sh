#!/bin/sh
# Runs one app starter of an IDE home with its native launcher, see `dist_app_starter_run.bzl`.
#
# Usage: dist_app_starter_run.sh <launcher> <output> [<JVM option>...] -- <command> [<argument>...]
#
# An argument `@OUT@` becomes the absolute path of <output>. The IDE gets a new home, config, system, log, plugins and
# temporary directory below a work directory, and the script removes the work directory at the end. On Linux, the IDE
# gets a fontconfig file that names only the fonts of the JBR of the home, and the libraries that
# DIST_APP_STARTER_LIBRARIES names. On a failure, the script prints the IDE log to the error stream.
set -eu

launcher="$PWD/$1"
output="$PWD/$2"
shift 2

work=$(mktemp -d "${TMPDIR:-/tmp}/app-starter.XXXXXX")
# A process that the IDE started can outlive it and write to the work directory during the removal. The result of the run
# does not depend on the removal, so a directory that stays is only a warning.
remove_work() {
  for _ in 1 2 3 4 5; do
    if rm -rf "$work" 2>/dev/null; then
      return 0
    fi
    sleep 1
  done
  echo "dist_app_starter_run.sh: cannot remove $work" >&2
}
trap remove_work EXIT
mkdir "$work/home" "$work/tmp" "$work/config" "$work/system" "$work/log" "$work/plugins"

options="-Djava.awt.headless=true -Didea.builtin.server.disabled=true -Duser.home=$work/home -Djava.io.tmpdir=$work/tmp"
options="$options -Didea.config.path=$work/config -Didea.system.path=$work/system -Didea.log.path=$work/log"
options="$options -Didea.plugins.path=$work/plugins"
while [ "$#" -gt 0 ] && [ "$1" != "--" ]; do
  options="$options $1"
  shift
done
if [ "$#" -lt 2 ]; then
  echo "dist_app_starter_run.sh: no command after --" >&2
  exit 2
fi
shift

command="$1"
shift
for argument in "$@"; do
  shift
  if [ "$argument" = "@OUT@" ]; then
    set -- "$@" "$output"
  else
    set -- "$@" "$argument"
  fi
done

# On Linux, the JBR finds fonts through fontconfig. A build agent can have no font and no fontconfig library. So the IDE
# reads only the fonts of the JBR of the home, and the libraries of DIST_APP_STARTER_LIBRARIES (paths relative to
# DIST_APP_STARTER_LIBRARIES_DIR, or to the home without it) come before the libraries of the host. Then the run does not
# depend on the fonts of the host.
if [ "$(uname -s)" = Linux ]; then
  home="${launcher%/bin/*}"
  mkdir "$work/fontconfig"
  cat > "$work/fontconfig/fonts.conf" <<EOF
<?xml version="1.0"?>
<!DOCTYPE fontconfig SYSTEM "fonts.dtd">
<fontconfig>
  <dir>$home/jbr/lib/fonts</dir>
  <cachedir>$work/fontconfig/cache</cachedir>
</fontconfig>
EOF
  export FONTCONFIG_FILE="$work/fontconfig/fonts.conf"
  if [ -n "${DIST_APP_STARTER_LIBRARIES:-}" ]; then
    libraries_dir="$home"
    if [ -n "${DIST_APP_STARTER_LIBRARIES_DIR:-}" ]; then
      libraries_dir="$PWD/$DIST_APP_STARTER_LIBRARIES_DIR"
    fi
    mkdir "$work/lib"
    for library in $DIST_APP_STARTER_LIBRARIES; do
      ln -s "$libraries_dir/$library" "$work/lib/"
    done
    export LD_LIBRARY_PATH="$work/lib"
  fi
fi

status=0
HOME="$work/home" TMPDIR="$work/tmp" IJ_JAVA_OPTIONS="$options" "$launcher" "$command" "$@" || status=$?
if [ "$status" -ne 0 ]; then
  echo "dist_app_starter_run.sh: '$command' failed with exit code $status, the IDE log follows" >&2
  cat "$work/log/idea.log" >&2 2>/dev/null || true
  exit "$status"
fi
