@ECHO OFF
REM The shared steps of the CMD half of a polyglot wrapper in this directory. polyglot-wrapper.sh lists the wrappers
REM and holds the design. This file has four steps, and the first argument picks one:
REM
REM   call "%~dp0polyglot-wrapper.cmd"
REM     sets four variables in the caller:
REM       COMMUNITY_ROOT    the parent of this directory, in both layouts
REM       ROOT              the checkout root: COMMUNITY_ROOT, or its parent in an Ultimate checkout
REM       LABEL_PREFIX      `//` in a Community checkout, `@community//` in an Ultimate one
REM       POLYGLOT_WRAPPER  the path of this file, for the `build` step below. A caller runs that step after
REM                         its argument loop, and `shift` has moved %0 by then, so `%~dp0` of the caller
REM                         is no longer this directory.
REM
REM   call "%POLYGLOT_WRAPPER%" build <name> <target> <code> <basename> [log]
REM     builds <target>, the Bazel target of the wrapper <name>, and sets RESOLVED in the caller to the executable
REM     it made, whose base name is <basename> (with `.exe`). A failed build, a failed reader or a missing executable
REM     prints its message and exits with <code>, the infrastructure code of the wrapper, so the caller checks
REM     ERRORLEVEL. With `log`, the build output goes to a log file and reaches stderr only when the build fails
REM     (note 6 of vm.cmd); without it, the output goes to stderr as it comes. The bash step logs only when stderr
REM     is a pipe; CMD has no test for that, so `log` here applies on a console too. The steps are those of
REM     `polyglot_build_binary` in polyglot-wrapper.sh: a `bazel build` and not a `bazel run`, for the Skyframe
REM     deletion that the bash step names, and the path of the binary from the build event file, which
REM     polyglot-built-file.ps1 reads.
REM
REM   call "%POLYGLOT_WRAPPER%" user-cache <folder>
REM     sets USER_CACHE in the caller to <folder> in the cache of the monorepo tools of the user,
REM     `%LOCALAPPDATA%\JetBrains\monorepo-tools`. tool-wrapper.cmd keeps each downloaded tool there, and every
REM     checkout of the user reads it. Without LOCALAPPDATA, the step clears USER_CACHE and exits with 1. The step
REM     is `polyglot_user_cache` of polyglot-wrapper.sh.
REM
REM   call "%POLYGLOT_WRAPPER%" cached-build <name> <target> <code> <basename> <source>...
REM     puts a source-keyed cache in front of `build`: computes the SHA-256 of <source>... relative to COMMUNITY_ROOT
REM     through polyglot-source-key.ps1 and stores `<basename>` at `%LOCALAPPDATA%\JetBrains\monorepo-tools\<name>\<key>\<basename>`.
REM     A hit sets RESOLVED and skips Bazel. A miss builds with `log`, verifies the key did not change during the build,
REM     places the copy atomically, and prunes entries older than 7 days. The step is `polyglot_cached_build` of
REM     polyglot-wrapper.sh.
REM
REM No `setlocal` here, so the variables reach the caller. A caller runs the first step before its argument loop,
REM because `shift` also moves %0. The `build` step needs ROOT and so runs after the first step.
REM `%~dp0` ends with a backslash, so `%~dp0..` is the parent of this directory, and `%%~fd` resolves the `..`, which
REM makes the identity test comparable. A `goto` chain rather than a nested `if (...)` block: plain expansion reads a
REM stale value inside a block.

if /I "%~1"=="build" goto :BUILD
if /I "%~1"=="user-cache" goto :USERCACHE
if /I "%~1"=="cached-build" goto :CACHEDBUILD

set "POLYGLOT_WRAPPER=%~f0"
for %%d in ("%~dp0..") do set "COMMUNITY_ROOT=%%~fd"
for %%d in ("%COMMUNITY_ROOT%\..") do set "POLYGLOT_PARENT=%%~fd"
for %%d in ("%POLYGLOT_PARENT%\community") do set "POLYGLOT_PARENT_COMMUNITY=%%~fd"
set "ROOT=%COMMUNITY_ROOT%"
set "LABEL_PREFIX=//"
if not exist "%POLYGLOT_PARENT%\MODULE.bazel" goto :DONE
if not exist "%POLYGLOT_PARENT%\bazel.cmd" goto :DONE
if not exist "%POLYGLOT_PARENT_COMMUNITY%\" goto :DONE
if /I not "%POLYGLOT_PARENT_COMMUNITY%"=="%COMMUNITY_ROOT%" goto :DONE
set "ROOT=%POLYGLOT_PARENT%"
set "LABEL_PREFIX=@community//"
:DONE
set "POLYGLOT_PARENT="
set "POLYGLOT_PARENT_COMMUNITY="
exit /B 0

:USERCACHE
set "USER_CACHE="
if not defined LOCALAPPDATA exit /B 1
set "USER_CACHE=%LOCALAPPDATA%\JetBrains\monorepo-tools\%~2"
exit /B 0

:BUILD
set "POLYGLOT_NAME=%~2"
set "POLYGLOT_TARGET=%~3"
set "POLYGLOT_CODE=%~4"
set "POLYGLOT_BASENAME=%~5"
set "POLYGLOT_OUTPUT=%~6"
set "RESOLVED="
if not exist "%ROOT%\out\%POLYGLOT_NAME%" mkdir "%ROOT%\out\%POLYGLOT_NAME%"
REM One %RANDOM% read, reused: two reads give two different names.
set "POLYGLOT_STAMP=%RANDOM%"
set "POLYGLOT_EVENTS=%ROOT%\out\%POLYGLOT_NAME%\events.%POLYGLOT_STAMP%.json"
set "POLYGLOT_LOG=%ROOT%\out\%POLYGLOT_NAME%\build.%POLYGLOT_STAMP%.log"
set "POLYGLOT_PATH=%ROOT%\out\%POLYGLOT_NAME%\path.%POLYGLOT_STAMP%.txt"
REM `--config=bt` (`community/common.bazelrc`) keeps the progress and result lines of Bazel short, and nothing of the
REM build reaches stdout, which a wrapper may answer on.
pushd "%ROOT%"
if /I "%POLYGLOT_OUTPUT%"=="log" goto :BUILDLOG
call "%ROOT%\bazel.cmd" build --config=bt --build_event_json_file="%POLYGLOT_EVENTS%" --nobuild_event_json_file_path_conversion "%POLYGLOT_TARGET%" 1>&2
set "POLYGLOT_STATUS=%ERRORLEVEL%"
popd
goto :BUILT
:BUILDLOG
call "%ROOT%\bazel.cmd" build --config=bt --build_event_json_file="%POLYGLOT_EVENTS%" --nobuild_event_json_file_path_conversion "%POLYGLOT_TARGET%" >"%POLYGLOT_LOG%" 2>&1
set "POLYGLOT_STATUS=%ERRORLEVEL%"
popd
if not "%POLYGLOT_STATUS%"=="0" type "%POLYGLOT_LOG%" 1>&2
del /q "%POLYGLOT_LOG%"
:BUILT
if not "%POLYGLOT_STATUS%"=="0" goto :BUILDFAILED

REM The reader writes the path, or an empty line, to a file. A `for /f` over a backquoted command would have to carry
REM the quotes of two paths through `cmd /c`, which strips a leading quote under its own rules.
"%SystemRoot%\system32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%~dp0polyglot-built-file.ps1" "%POLYGLOT_EVENTS%" "%POLYGLOT_BASENAME%" >"%POLYGLOT_PATH%"
set "POLYGLOT_STATUS=%ERRORLEVEL%"
set /p RESOLVED=<"%POLYGLOT_PATH%"
del /q "%POLYGLOT_EVENTS%" "%POLYGLOT_PATH%"
if not "%POLYGLOT_STATUS%"=="0" goto :READERFAILED
if not defined RESOLVED goto :RESOLVEFAILED
if not exist "%RESOLVED%" goto :RESOLVEFAILED
goto :BUILDCLEANUP

REM A failure keeps the POLYGLOT_* variables, because the caller exits with the code at once.
:BUILDFAILED
if exist "%POLYGLOT_EVENTS%" del /q "%POLYGLOT_EVENTS%"
echo %POLYGLOT_NAME%: could not build %POLYGLOT_TARGET%; see the bazel output above 1>&2
exit /B %POLYGLOT_CODE%

REM The reader itself failed: no PowerShell at its path, a language mode that refuses the script, or a URI that is
REM not one. Its own error is on stderr above this line.
:READERFAILED
echo %POLYGLOT_NAME%: could not read the build event file of %POLYGLOT_TARGET%; see the PowerShell output above 1>&2
exit /B %POLYGLOT_CODE%

:RESOLVEFAILED
echo %POLYGLOT_NAME%: could not resolve %POLYGLOT_BASENAME% from %POLYGLOT_TARGET% ^(got '%RESOLVED%'^) 1>&2
exit /B %POLYGLOT_CODE%

:BUILDCLEANUP
set "POLYGLOT_NAME="
set "POLYGLOT_TARGET="
set "POLYGLOT_CODE="
set "POLYGLOT_BASENAME="
set "POLYGLOT_OUTPUT="
set "POLYGLOT_STAMP="
set "POLYGLOT_EVENTS="
set "POLYGLOT_LOG="
set "POLYGLOT_PATH="
set "POLYGLOT_STATUS="
exit /B 0

:CACHEDBUILD
REM Save %~dp0 before `shift` moves %0. Uses POLYGLOT_CACHE_* variables so calling the `build` step below cannot
REM overwrite or clear them.
set "POLYGLOT_CACHE_DIR=%~dp0"
set "POLYGLOT_CACHE_NAME=%~2"
set "POLYGLOT_CACHE_TARGET=%~3"
set "POLYGLOT_CACHE_CODE=%~4"
set "POLYGLOT_CACHE_BASENAME=%~5"
set "RESOLVED="
set "POLYGLOT_CACHE_SOURCES="
shift
shift
shift
shift
shift
:CACHEDSOURCES
if "%~1"=="" goto :CACHEDSOURCESDONE
set "POLYGLOT_CACHE_SOURCES=%POLYGLOT_CACHE_SOURCES% %1"
shift
goto :CACHEDSOURCES
:CACHEDSOURCESDONE

if not exist "%ROOT%\out\%POLYGLOT_CACHE_NAME%" mkdir "%ROOT%\out\%POLYGLOT_CACHE_NAME%"
set "POLYGLOT_CACHE_KEY="
set "POLYGLOT_CACHE_ENTRY_DIR="
set "POLYGLOT_CACHE_ENTRY="
if not defined LOCALAPPDATA goto :CACHEDMISS
set "USER_CACHE=%LOCALAPPDATA%\JetBrains\monorepo-tools\%POLYGLOT_CACHE_NAME%"
set "POLYGLOT_CACHE_KEY_FILE=%ROOT%\out\%POLYGLOT_CACHE_NAME%\key.%RANDOM%.txt"
"%SystemRoot%\system32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%POLYGLOT_CACHE_DIR%polyglot-source-key.ps1" "%COMMUNITY_ROOT%"%POLYGLOT_CACHE_SOURCES% >"%POLYGLOT_CACHE_KEY_FILE%" 2>nul
set "POLYGLOT_CACHE_STATUS=%ERRORLEVEL%"
if "%POLYGLOT_CACHE_STATUS%"=="0" if exist "%POLYGLOT_CACHE_KEY_FILE%" set /p POLYGLOT_CACHE_KEY=<"%POLYGLOT_CACHE_KEY_FILE%"
if exist "%POLYGLOT_CACHE_KEY_FILE%" del /q "%POLYGLOT_CACHE_KEY_FILE%"
if not defined POLYGLOT_CACHE_KEY goto :CACHEDMISS

set "POLYGLOT_CACHE_ENTRY_DIR=%USER_CACHE%\%POLYGLOT_CACHE_KEY%"
set "POLYGLOT_CACHE_ENTRY=%POLYGLOT_CACHE_ENTRY_DIR%\%POLYGLOT_CACHE_BASENAME%"
if not exist "%POLYGLOT_CACHE_ENTRY%" goto :CACHEDMISS
REM Touch a sidecar file rather than the running executable so Windows file locking cannot reject it.
type nul >"%POLYGLOT_CACHE_ENTRY_DIR%\.last-used" 2>nul
set "RESOLVED=%POLYGLOT_CACHE_ENTRY%"
goto :CACHEDCLEANUP

:CACHEDMISS
echo %POLYGLOT_CACHE_NAME%: no cached %POLYGLOT_CACHE_NAME% for these sources, building %POLYGLOT_CACHE_TARGET% 1>&2
call "%POLYGLOT_CACHE_DIR%polyglot-wrapper.cmd" build "%POLYGLOT_CACHE_NAME%" "%POLYGLOT_CACHE_TARGET%" "%POLYGLOT_CACHE_CODE%" "%POLYGLOT_CACHE_BASENAME%" log
set "POLYGLOT_CACHE_STATUS=%ERRORLEVEL%"
if not "%POLYGLOT_CACHE_STATUS%"=="0" exit /B %POLYGLOT_CACHE_STATUS%
if not defined POLYGLOT_CACHE_KEY goto :CACHEDCLEANUP

set "POLYGLOT_CACHE_KEY2="
set "POLYGLOT_CACHE_KEY_FILE=%ROOT%\out\%POLYGLOT_CACHE_NAME%\key2.%RANDOM%.txt"
"%SystemRoot%\system32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%POLYGLOT_CACHE_DIR%polyglot-source-key.ps1" "%COMMUNITY_ROOT%"%POLYGLOT_CACHE_SOURCES% >"%POLYGLOT_CACHE_KEY_FILE%" 2>nul
set "POLYGLOT_CACHE_STATUS=%ERRORLEVEL%"
if "%POLYGLOT_CACHE_STATUS%"=="0" if exist "%POLYGLOT_CACHE_KEY_FILE%" set /p POLYGLOT_CACHE_KEY2=<"%POLYGLOT_CACHE_KEY_FILE%"
if exist "%POLYGLOT_CACHE_KEY_FILE%" del /q "%POLYGLOT_CACHE_KEY_FILE%"
if /I not "%POLYGLOT_CACHE_KEY2%"=="%POLYGLOT_CACHE_KEY%" goto :CACHEDCLEANUP

if not exist "%POLYGLOT_CACHE_ENTRY_DIR%" mkdir "%POLYGLOT_CACHE_ENTRY_DIR%" 2>nul
set "POLYGLOT_CACHE_TMP=%POLYGLOT_CACHE_ENTRY%.%RANDOM%.tmp"
copy /y /b "%RESOLVED%" "%POLYGLOT_CACHE_TMP%" >nul 2>&1
if not "%ERRORLEVEL%"=="0" goto :CACHEDSKIPSTORE
if not exist "%POLYGLOT_CACHE_ENTRY%" move /y "%POLYGLOT_CACHE_TMP%" "%POLYGLOT_CACHE_ENTRY%" >nul 2>&1
if exist "%POLYGLOT_CACHE_TMP%" del /q "%POLYGLOT_CACHE_TMP%" >nul 2>&1
if not exist "%POLYGLOT_CACHE_ENTRY%" goto :CACHEDCLEANUP
type nul >"%POLYGLOT_CACHE_ENTRY_DIR%\.last-used" 2>nul
set "RESOLVED=%POLYGLOT_CACHE_ENTRY%"
"%SystemRoot%\system32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "$c=(Get-Date).AddDays(-7); Get-ChildItem -LiteralPath $env:USER_CACHE -Directory -ErrorAction SilentlyContinue | Where-Object { $_.FullName -ne $env:POLYGLOT_CACHE_ENTRY_DIR -and $_.LastWriteTime -lt $c -and (-not (Test-Path (Join-Path $_.FullName '.last-used')) -or (Get-Item (Join-Path $_.FullName '.last-used')).LastWriteTime -lt $c) } | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue" >nul 2>&1
goto :CACHEDCLEANUP

:CACHEDSKIPSTORE
if exist "%POLYGLOT_CACHE_TMP%" del /q "%POLYGLOT_CACHE_TMP%" >nul 2>&1

:CACHEDCLEANUP
set "POLYGLOT_CACHE_DIR="
set "POLYGLOT_CACHE_NAME="
set "POLYGLOT_CACHE_TARGET="
set "POLYGLOT_CACHE_CODE="
set "POLYGLOT_CACHE_BASENAME="
set "POLYGLOT_CACHE_SOURCES="
set "POLYGLOT_CACHE_KEY="
set "POLYGLOT_CACHE_KEY2="
set "POLYGLOT_CACHE_KEY_FILE="
set "POLYGLOT_CACHE_ENTRY_DIR="
set "POLYGLOT_CACHE_ENTRY="
set "POLYGLOT_CACHE_TMP="
set "POLYGLOT_CACHE_STATUS="
exit /B 0
