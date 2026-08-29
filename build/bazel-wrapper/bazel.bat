@echo off

setlocal

REM The link is the proof that this account can create a symbolic link.
if not defined TEAMCITY_VERSION if not exist "%LOCALAPPDATA%\JetBrains\monorepo-bazelisk\symlinks-enabled" (
  "%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -ExecutionPolicy Bypass ^
    -File "%~dp0..\enable-windows-symlink.ps1" >&2 || exit /b 1
)

set OUTER_BAZEL_REAL=%BAZEL_REAL%
set BAZEL_REAL=
set BAZELISK_SKIP_WRAPPER=
"%OUTER_BAZEL_REAL%" %*
exit /b %ERRORLEVEL%
