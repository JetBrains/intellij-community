# The SHA-256 cache key of the source paths under $Root, in lowercase hex. Each path in $Paths is relative to $Root
# (a file, a directory, or a glob pattern such as `build/rules_rs-*.patch`). Any `target` directory is skipped.
# Missing literal paths, unmatched globs, or an empty file set answer nothing so the caller builds instead of using
# a stale cache entry. `polyglot_source_key` in polyglot-wrapper.sh is the POSIX equivalent.
#
# Cmdlets only (`Get-Item`, `Get-ChildItem`, `Get-FileHash`, `New-TemporaryFile`): works identically in Windows
# PowerShell 5.1 and PowerShell 7 (`pwsh`), and runs under Constrained Language Mode.
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Root,
    [Parameter(Mandatory = $true, ValueFromRemainingArguments = $true)][string[]]$Paths
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3.0

function Get-SourceFiles {
    param(
        [string]$DiskPath,
        [string]$LogicalPath
    )
    $item = Get-Item -LiteralPath $DiskPath -Force
    if (-not $item.PSIsContainer) {
        [PSCustomObject]@{ Key = $LogicalPath; FullName = $item.FullName }
        return
    }
    foreach ($child in Get-ChildItem -LiteralPath $item.FullName -Force) {
        if ($child.PSIsContainer -and $child.Name -eq 'target') {
            continue
        }
        $childLogical = "$LogicalPath/$($child.Name)"
        if ($child.PSIsContainer) {
            Get-SourceFiles -DiskPath $child.FullName -LogicalPath $childLogical
        } else {
            [PSCustomObject]@{ Key = $childLogical; FullName = $child.FullName }
        }
    }
}

$byKey = @{}

foreach ($rawPath in $Paths) {
    $norm = ($rawPath -replace '\\', '/').TrimEnd('/')
    if ([string]::IsNullOrEmpty($norm)) {
        exit 0
    }
    if ($norm.Contains('*') -or $norm.Contains('?')) {
        $matched = @(Get-Item -Path (Join-Path $Root $norm) -Force -ErrorAction SilentlyContinue)
        if ($matched.Count -eq 0) {
            exit 0
        }
        $slash = $norm.LastIndexOf('/')
        $parentPrefix = if ($slash -ge 0) { $norm.Substring(0, $slash) } else { '' }
        foreach ($entry in $matched) {
            $logical = if ($parentPrefix -ne '') { "$parentPrefix/$($entry.Name)" } else { $entry.Name }
            foreach ($file in Get-SourceFiles -DiskPath $entry.FullName -LogicalPath $logical) {
                $byKey[$file.Key] = $file.FullName
            }
        }
    } else {
        $disk = Join-Path $Root $norm
        if (-not (Test-Path -LiteralPath $disk)) {
            exit 0
        }
        foreach ($file in Get-SourceFiles -DiskPath $disk -LogicalPath $norm) {
            $byKey[$file.Key] = $file.FullName
        }
    }
}

if ($byKey.Count -eq 0) {
    exit 0
}

$sortedKeys = @($byKey.Keys | Sort-Object -CaseSensitive)
$manifest = foreach ($key in $sortedKeys) {
    $fileHash = (Get-FileHash -LiteralPath $byKey[$key] -Algorithm SHA256).Hash.ToLowerInvariant()
    "$key`t$fileHash"
}

$tmp = New-TemporaryFile
try {
    Set-Content -LiteralPath $tmp.FullName -Value $manifest -Encoding UTF8
    $finalHash = (Get-FileHash -LiteralPath $tmp.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Output $finalHash
} finally {
    Remove-Item -LiteralPath $tmp.FullName -Force -ErrorAction SilentlyContinue
}
