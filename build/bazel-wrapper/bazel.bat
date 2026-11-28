@echo off

setlocal

REM The link is the proof that this account can create a symbolic link.
if not defined TEAMCITY_VERSION if not exist "%LOCALAPPDATA%\JetBrains\monorepo-bazelisk\symlinks-enabled" (
  "%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -ExecutionPolicy Bypass ^
    -File "%~dp0..\enable-windows-symlink.ps1" >&2 || exit /b 1
)

REM Temporary. Without core.symlinks=true, git writes each tracked link as a text file.
if not defined TEAMCITY_VERSION (
  git -C "%~dp0." config --type bool --default false --get core.symlinks | findstr false >nul && git -C "%~dp0." config --local core.symlinks true 2>nul
)

set OUTER_BAZEL_REAL=%BAZEL_REAL%
set BAZEL_REAL=
set BAZELISK_SKIP_WRAPPER=
"%OUTER_BAZEL_REAL%" %*
exit /b %ERRORLEVEL%
