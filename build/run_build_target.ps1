# Usage: run_build_target.ps1 [-installers] <root> <build target> [--debug] [JVM options]
#
# With `-installers`, Bazel builds the inputs of the target before the JVM starts. So the script also gives Bazel the
# choice of the platforms and the steps, see build/installer_selection.bzl, and the values that the files of the
# installers state.
# run_build_target.sh is the twin of this script.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# The script has no `param` block: with one, PowerShell takes `--debug` as its common parameter `-Debug`.
$rest = @($args)
$installers = $rest.Count -gt 0 -and $rest[0] -eq '-installers'
if ($installers) {
  $rest = @($rest | Select-Object -Skip 1)
}
if ($rest.Count -lt 2) {
  throw 'Usage: run_build_target.ps1 [-installers] <root> <build target> [--debug] [JVM options]'
}
$root = $rest[0]
$buildTarget = $rest[1]
$rest = @($rest | Select-Object -Skip 2)

# See how Bazel java wrapper works
# Here we pass arguments to it in the following way:
# - "--debug" becomes "--debug"
# - everything else becomes "--jvm_flag=<value>"
$launcherArgs = @()
# The last value of a property wins, as in the JVM. BuildOptions reads the same values.
$properties = @{}
foreach ($arg in $rest) {
  if ($arg -eq '--debug') {
    $launcherArgs += '--debug'
  } else {
    $launcherArgs += "--jvm_flag=$arg"
  }
  if ($arg -match '^-D([^=]+)=(.*)$') {
    $properties[$Matches[1]] = $Matches[2]
  }
}

$bazelFlags = @()
if ($installers) {
  $targetOs = "$($properties['intellij.build.target.os'])".ToLowerInvariant()
  if ($targetOs -eq 'current') {
    $targetOs = 'windows'
  }
  $targetArch = "$($properties['intellij.build.target.arch'])"
  if ($targetArch -eq 'current') {
    $hostArch = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture
    $targetArch = if ("$hostArch" -eq 'Arm64') { 'aarch64' } else { 'x64' }
  }
  # The JVM reads the same variable, so Bazel and the build scripts state one build date.
  if (-not $env:SOURCE_DATE_EPOCH) {
    $env:SOURCE_DATE_EPOCH = "$([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())"
  }
  $gitRevision = ''
  if (Get-Command git -ErrorAction SilentlyContinue) {
    # Windows PowerShell makes an error of a native command that writes to a redirected stderr
    $ErrorActionPreference = 'Continue'
    $gitRevision = "$(& git -C $root rev-parse HEAD 2>$null)"
    if ($LASTEXITCODE -ne 0) {
      $gitRevision = ''
    }
    $ErrorActionPreference = 'Stop'
  }
  # Without a number, Bazel makes a local distribution, whose application info states no build number.
  $buildNumber = "$($properties['build.number'])"
  $buildNumberFile = Join-Path $root 'build.txt'
  if (-not $buildNumber -and (Test-Path $buildNumberFile)) {
    $buildNumber = (Get-Content -Raw $buildNumberFile).Trim()
  }
  $skipSteps = "$($properties['intellij.build.skip.build.steps'])"
  $pyreflyBundle = if ($properties['pyrefly.bundle']) { $properties['pyrefly.bundle'] } else { 'false' }
  $brokenPlugins = ''
  if ($skipSteps.Split(',') -notcontains 'broken_plugins_list') {
    # Bazel does not download the list: it has no checksum, because the Marketplace changes it.
    $brokenPluginsFile = $env:BROKEN_PLUGINS_PROVIDED_AT
    if (-not $brokenPluginsFile) {
      $outDir = Join-Path (Resolve-Path $root).Path 'out'
      New-Item -ItemType Directory -Force $outDir | Out-Null
      $brokenPluginsFile = Join-Path $outDir 'brokenPlugins.json'
      [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
      Invoke-WebRequest -UseBasicParsing -Uri 'https://plugins.jetbrains.com/files/brokenPlugins.json' -OutFile $brokenPluginsFile
    }
    $brokenPlugins = "BROKEN_PLUGINS_PROVIDED_AT=$($brokenPluginsFile.Replace('\', '/'))"
  }
  $flags = @(
    @('--@community//build:installer_target_os', $targetOs),
    @('--@community//build:installer_target_arch', $targetArch),
    @('--@community//build:installer_skip_steps', $skipSteps),
    @('--@community//build:installer_snaps', "$($properties['intellij.build.unix.snaps'])"),
    @('--ide_build_number', $buildNumber),
    @('--ide_build_date_in_seconds', $env:SOURCE_DATE_EPOCH),
    @('--ide_git_revision', $gitRevision),
    @('--@community//python/pluginCore:pyrefly_bundle', $pyreflyBundle),
    @('--repo_env', $brokenPlugins)
  )
  foreach ($flag in $flags) {
    if ($flag[1] -ne '') {
      $bazelFlags += "$($flag[0])=$($flag[1])"
    }
  }
}

Push-Location $root
try {
  & (Join-Path $root 'bazel.cmd') run @bazelFlags $buildTarget -- @launcherArgs
  $exitCode = $LASTEXITCODE
} finally {
  Pop-Location
}

exit $exitCode
