:<<"::CMDLITERAL"
@ECHO OFF
GOTO :CMDSCRIPT
::CMDLITERAL

# IMPORTANT: Read community/tools/tool-wrapper.design.md before making ANY modifications to this file.

# accio wrapper - Unix section
# Downloads and executes accio with version pinning and checksum verification.
# The archives are the assets of a GitHub release of JetBrains/accio, mirrored to intellij-build-dependencies.
# The cache redirector cannot read the internal GitHub repository, so the mirror is necessary.
# An accio on the PATH wins over the pin when its version is at or above the pin, or when --version marks a (source) build:
# a developer build stays the one in use.
# An older one gets one note on stderr, and the pinned accio runs. A cache file holds the version of the accio on the PATH.
# It stays valid while it is newer than the binary and the directory of the binary, so a normal call starts no extra process.
# ACCIO_WRAPPER_ACTIVE stops a loop when that accio is this wrapper.
#
# To bump the pin:
#   1. gh release download v<version> -R JetBrains/accio -p 'accio-*', then shasum -a 256 -c each .sha256 asset.
#   2. Make sure that the mirror has the six archives in accio/<version>-<short sha>/ of intellij-build-dependencies.
#      <short sha> is the first 7 characters of the commit of the tag v<version>. A HEAD request to each TOOL_URL_* gives 200.
#      UnifiedIdeMinimaPublish (ijplatform_master_UnifiedIdeMinimaPublish) mirrors them to Space and GCS on each v* tag.
#      A build waits 45 minutes for the release assets and then fails. TeamCity starts it again up to 6 times.
#      If the release has its assets but the mirror is missing, and no build runs or waits for a retry, mirror only accio:
#        teamcity run start ijplatform_master_UnifiedIdeMinimaPublish --branch refs/tags/v<version> \
#          -P minima.publish=false -P accio.publish=true -P minima.bump=false --watch
#      This run does not publish minima and does not change minimaVersion.
#   3. Change TOOL_VERSION, ACCIO_ARCHIVE_VERSION and the checksums in both sections. The .sha256 assets hold them.
#   4. Copy the body of skill/SKILL.md of the tag v<version> into community/.agents/skills/accio/SKILL.md.
#      Keep the description, the line on the accio.cmd path and the section "In this repository" there.
#   5. Copy TOOL_VERSION, ACCIO_ARCHIVE_VERSION and the macOS and Linux checksums into
#      plugins/air/tests/tools/accio/accio.MODULE.bazel, the pin of the ui-light lane of the Air UI tests.
#
# IMPORTANT: After updating TOOL_VERSION or checksums, you MUST run:
#   ACCIO_WRAPPER_ACTIVE=1 TOOL_VERIFY_ALL_PLATFORMS=1 ./community/tools/accio.cmd
# to verify all platform checksums before committing.
# Without ACCIO_WRAPPER_ACTIVE=1, a newer or (source) accio on the PATH runs instead, and nothing is verified.

set -eu

TOOL_VERSION="0.109.0-991009f"
ACCIO_ARCHIVE_VERSION="v0.109.0"

# Exit code 0 when version $1 is at or above version $2 (major.minor.patch). An unparsable version is older.
accio_at_least() {
  accio_a="$1"
  accio_b="$2"
  for _ in 1 2 3; do
    accio_x="${accio_a%%.*}"
    accio_y="${accio_b%%.*}"
    case "$accio_x" in ''|*[!0-9]*) return 1 ;; esac
    case "$accio_y" in ''|*[!0-9]*) return 1 ;; esac
    if [ "$accio_x" -gt "$accio_y" ]; then return 0; fi
    if [ "$accio_x" -lt "$accio_y" ]; then return 1; fi
    case "$accio_a" in *.*) accio_a="${accio_a#*.}" ;; *) accio_a= ;; esac
    case "$accio_b" in *.*) accio_b="${accio_b#*.}" ;; *) accio_b= ;; esac
  done
  return 0
}

if [ -z "${ACCIO_WRAPPER_ACTIVE:-}" ] && accio_local="$(command -v accio 2>/dev/null)"; then
  accio_pin="${TOOL_VERSION%%-*}"
  # `polyglot_user_cache` names the folder and starts no process. Without HOME there is no cache file, and accio probes.
  case "$0" in */*) accio_dir="${0%/*}" ;; *) accio_dir=. ;; esac
  . "$accio_dir/polyglot-wrapper.sh"
  accio_cache=
  if polyglot_user_cache accio; then accio_cache="$user_cache/path-version"; fi
  accio_version=
  accio_probed=
  if [ -n "$accio_cache" ] \
    && read -r accio_cached_fmt accio_cached_version accio_cached_path 2>/dev/null < "$accio_cache" \
    && [ "$accio_cached_fmt" = v2 ] \
    && [ "$accio_cached_path" = "$accio_local" ] \
    && [ "$accio_cache" -nt "$accio_local" ] \
    && [ "$accio_cache" -nt "${accio_local%/*}" ]; then
    accio_version="$accio_cached_version"
  else
    accio_probed=1
    accio_version="$(ACCIO_WRAPPER_ACTIVE=1 "$accio_local" --version </dev/null 2>/dev/null)" || accio_version=
    accio_nl='
'
    accio_version="${accio_version%%"$accio_nl"*}"
    case "$accio_version" in
      "accio "?*" (source)"|"accio "?*" (source) "*) accio_version=source ;;
      "accio "?*) accio_version="${accio_version#accio }"; accio_version="${accio_version%% *}"; accio_version="${accio_version%%-*}" ;;
      *) accio_version= ;;
    esac
    if [ -z "$accio_version" ]; then accio_version=none; fi
    if [ -n "$accio_cache" ]; then
      { mkdir -p "${accio_cache%/*}" && printf 'v2 %s %s\n' "$accio_version" "$accio_local" > "$accio_cache.$$" \
        && mv -f "$accio_cache.$$" "$accio_cache"; } 2>/dev/null || rm -f "$accio_cache.$$" 2>/dev/null || true
    fi
  fi
  if [ "$accio_version" = source ] || accio_at_least "$accio_version" "$accio_pin"; then
    export ACCIO_WRAPPER_ACTIVE=1
    exec "$accio_local" "$@"
  fi
  if [ -n "$accio_probed" ]; then
    echo "accio: $accio_local is $accio_version, older than the pin $accio_pin; the pinned accio runs${accio_cache:+ (cache $accio_cache)}" >&2
  fi
fi

# accio configuration
export TOOL_NAME="accio"
export TOOL_VERSION

# SHA-256 checksums for each platform
export TOOL_CHECKSUM_LINUX_X64="bf183ace40c2edce9efe3d45ec0d7823937ae9c869f51da1ebfad2223b7e337c"
export TOOL_CHECKSUM_LINUX_ARM64="df8234d99b54b9d8c2e082470b299fec91be04a9a5c7169c768a2a8bd025213c"
export TOOL_CHECKSUM_WINDOWS_X64="25f18cda6c23699666247f75300a4de8beff43e5387562a5af8ce4d87e90b84a"
export TOOL_CHECKSUM_WINDOWS_ARM64="4872112bac594c92cc12f279f43472d91d2a5f18e631c8858f59956df7a65c6b"
export TOOL_CHECKSUM_MACOS_X64="2a4f34c0ab96f1cbc33967b075e6fce80874968bb6ce091cba07c74acb3df798"
export TOOL_CHECKSUM_MACOS_ARM64="fa2d411132117134887814ff18161ef899d272bd469145d4e75e78fcb9714437"

# Download URLs (intellij-build-dependencies through the cache redirector)
base="https://cache-redirector.jetbrains.com/files/ij/intellij-build-dependencies/accio/${TOOL_VERSION}/accio-${ACCIO_ARCHIVE_VERSION}"
export TOOL_URL_LINUX_X64="${base}-linux-x86_64.tar.gz"
export TOOL_URL_LINUX_ARM64="${base}-linux-aarch64.tar.gz"
export TOOL_URL_WINDOWS_X64="${base}-windows-x86_64.zip"
export TOOL_URL_WINDOWS_ARM64="${base}-windows-aarch64.zip"
export TOOL_URL_MACOS_X64="${base}-macos-x86_64.tar.gz"
export TOOL_URL_MACOS_ARM64="${base}-macos-aarch64.tar.gz"

# Binary path within extracted archive
export TOOL_BINARY_UNIX="accio"
export TOOL_BINARY_WINDOWS="accio.exe"

# Invoke wrapper
root="$(cd "$(dirname "$0")"; pwd)"
exec "$root/tool-wrapper.sh" "$@"

:CMDSCRIPT

setlocal

REM IMPORTANT: Read community\tools\tool-wrapper.design.md before making ANY modifications to this file.

REM accio wrapper - Windows section
REM IMPORTANT: After updating TOOL_VERSION or checksums, you MUST run:
REM   set TOOL_VERIFY_ALL_PLATFORMS=1 && community\tools\accio.cmd
REM to verify all platform checksums before committing.

set "TOOL_VERSION=0.109.0-991009f"
set "ACCIO_ARCHIVE_VERSION=v0.109.0"

REM An accio.exe on the PATH wins over the pin when its version is at or above the pin, or when --version marks a (source) build.
REM A cache file holds its version by path, size and time, so a normal call starts no extra process.
REM Only cmd builtins and goto: a ( ) block breaks on a path with (x86).
if defined ACCIO_WRAPPER_ACTIVE goto :ACCIO_PINNED
set "ACCIO_WRAPPER_ACTIVE=1"
set "ACCIO_LOCAL="
for %%I in (accio.exe) do set "ACCIO_LOCAL=%%~$PATH:I"
if not defined ACCIO_LOCAL goto :ACCIO_PINNED
for %%F in ("%ACCIO_LOCAL%") do set "ACCIO_STAMP=%%~zF;%%~tF"
set "ACCIO_CACHE="
if defined LOCALAPPDATA set "ACCIO_CACHE=%LOCALAPPDATA%\JetBrains\monorepo-tools\accio\path-version"
set "ACCIO_VERSION="
set "ACCIO_PROBED="
if not defined ACCIO_CACHE goto :ACCIO_PROBE
if not exist "%ACCIO_CACHE%" goto :ACCIO_PROBE
for /f "usebackq tokens=1-4* delims=;" %%a in ("%ACCIO_CACHE%") do if "%%a"=="v2" if "%%e"=="%ACCIO_LOCAL%" if "%%c;%%d"=="%ACCIO_STAMP%" set "ACCIO_VERSION=%%b"
if defined ACCIO_VERSION goto :ACCIO_COMPARE

:ACCIO_PROBE
set "ACCIO_PROBED=1"
set "ACCIO_VERSION=none"
for /f "tokens=1,2,3" %%a in ('call "%ACCIO_LOCAL%" --version ^<nul 2^>nul') do if "%%a"=="accio" set "ACCIO_VERSION=%%b" & if "%%c"=="(source)" set "ACCIO_VERSION=source"
if not defined ACCIO_CACHE goto :ACCIO_COMPARE
for %%D in ("%ACCIO_CACHE%") do if not exist "%%~dpD" mkdir "%%~dpD" 2>nul
2>nul >"%ACCIO_CACHE%.tmp" echo v2;%ACCIO_VERSION%;%ACCIO_STAMP%;%ACCIO_LOCAL%
move /y "%ACCIO_CACHE%.tmp" "%ACCIO_CACHE%" >nul 2>nul

:ACCIO_COMPARE
if "%ACCIO_VERSION%"=="source" goto :ACCIO_RUN_LOCAL
REM Compare major.minor.patch. An unparsable version is older.
set "ACCIO_A1="
set "ACCIO_A2="
set "ACCIO_A3="
for /f "tokens=1-3 delims=.-" %%a in ("%ACCIO_VERSION%") do set "ACCIO_A1=%%a" & set "ACCIO_A2=%%b" & set "ACCIO_A3=%%c"
for /f "tokens=1-3 delims=.-" %%a in ("%TOOL_VERSION%") do set "ACCIO_B1=%%a" & set "ACCIO_B2=%%b" & set "ACCIO_B3=%%c"
if not defined ACCIO_A3 goto :ACCIO_OLDER
for /f "delims=0123456789" %%c in ("%ACCIO_A1%%ACCIO_A2%%ACCIO_A3%x") do if not "%%c"=="x" goto :ACCIO_OLDER
if %ACCIO_A1% GTR %ACCIO_B1% goto :ACCIO_RUN_LOCAL
if %ACCIO_A1% LSS %ACCIO_B1% goto :ACCIO_OLDER
if %ACCIO_A2% GTR %ACCIO_B2% goto :ACCIO_RUN_LOCAL
if %ACCIO_A2% LSS %ACCIO_B2% goto :ACCIO_OLDER
if %ACCIO_A3% LSS %ACCIO_B3% goto :ACCIO_OLDER

:ACCIO_RUN_LOCAL
"%ACCIO_LOCAL%" %*
exit /B %ERRORLEVEL%

:ACCIO_OLDER
if defined ACCIO_PROBED echo accio: %ACCIO_LOCAL% is %ACCIO_VERSION%, older than the pin %ACCIO_B1%.%ACCIO_B2%.%ACCIO_B3%; the pinned accio runs (cache %ACCIO_CACHE%) 1>&2
:ACCIO_PINNED

REM accio configuration
set "TOOL_NAME=accio"

REM SHA-256 checksums for each platform
set "TOOL_CHECKSUM_LINUX_X64=bf183ace40c2edce9efe3d45ec0d7823937ae9c869f51da1ebfad2223b7e337c"
set "TOOL_CHECKSUM_LINUX_ARM64=df8234d99b54b9d8c2e082470b299fec91be04a9a5c7169c768a2a8bd025213c"
set "TOOL_CHECKSUM_WINDOWS_X64=25f18cda6c23699666247f75300a4de8beff43e5387562a5af8ce4d87e90b84a"
set "TOOL_CHECKSUM_WINDOWS_ARM64=4872112bac594c92cc12f279f43472d91d2a5f18e631c8858f59956df7a65c6b"
set "TOOL_CHECKSUM_MACOS_X64=2a4f34c0ab96f1cbc33967b075e6fce80874968bb6ce091cba07c74acb3df798"
set "TOOL_CHECKSUM_MACOS_ARM64=fa2d411132117134887814ff18161ef899d272bd469145d4e75e78fcb9714437"

REM Download URLs (intellij-build-dependencies through the cache redirector)
set "ACCIO_BASE_URL=https://cache-redirector.jetbrains.com/files/ij/intellij-build-dependencies/accio/%TOOL_VERSION%/accio-%ACCIO_ARCHIVE_VERSION%"
set "TOOL_URL_LINUX_X64=%ACCIO_BASE_URL%-linux-x86_64.tar.gz"
set "TOOL_URL_LINUX_ARM64=%ACCIO_BASE_URL%-linux-aarch64.tar.gz"
set "TOOL_URL_WINDOWS_X64=%ACCIO_BASE_URL%-windows-x86_64.zip"
set "TOOL_URL_WINDOWS_ARM64=%ACCIO_BASE_URL%-windows-aarch64.zip"
set "TOOL_URL_MACOS_X64=%ACCIO_BASE_URL%-macos-x86_64.tar.gz"
set "TOOL_URL_MACOS_ARM64=%ACCIO_BASE_URL%-macos-aarch64.tar.gz"

REM Binary path within extracted archive
set "TOOL_BINARY_UNIX=accio"
set "TOOL_BINARY_WINDOWS=accio.exe"

REM Invoke wrapper
call "%~dp0tool-wrapper.cmd" %*
exit /B %ERRORLEVEL%
