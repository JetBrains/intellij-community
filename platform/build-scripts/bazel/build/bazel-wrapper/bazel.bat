@echo off

setlocal

if "%RUN_WITHOUT_ULTIMATE_ROOT%"=="true" goto skip_auth
REM Provide packages.jetbrains.team credentials for Bazel in .netrc
set ULTIMATE_ROOT=%~dp0..\..\..\..\..\..
set AUTHORIZER=%ULTIMATE_ROOT%\build\private-packages-auth\authorizer.cmd
REM The script will be missing if run from community repository
if exist "%AUTHORIZER%" call "%AUTHORIZER%"
if errorlevel 1 exit /b %ERRORLEVEL%
:skip_auth

REM The link is the proof that this account can create a symbolic link.
if not defined TEAMCITY_VERSION if not exist "%LOCALAPPDATA%\JetBrains\monorepo-bazelisk\symlinks-enabled" (
  "%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -ExecutionPolicy Bypass ^
    -File "%~dp0..\..\..\..\..\build\enable-windows-symlink.ps1" >&2 || exit /b 1
)

REM Temporary. Without core.symlinks=true, git writes each tracked link as a text file.
if not defined TEAMCITY_VERSION (
  git -C "%~dp0." config --type bool --default false --get core.symlinks | findstr false >nul && git -C "%~dp0." config --local core.symlinks true 2>nul
)

set BAZEL_SH=C:\do-not-use-bash-under-windows\bash.exe

set OUTER_BAZEL_REAL=%BAZEL_REAL%
set BAZEL_REAL=
set BAZELISK_SKIP_WRAPPER=
"%OUTER_BAZEL_REAL%" %*
exit /b %ERRORLEVEL%
