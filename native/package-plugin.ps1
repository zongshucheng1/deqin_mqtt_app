param([string]$Destination)
$ErrorActionPreference = 'Stop'
$taskNativeRoot = $PSScriptRoot
$taskAar = Join-Path $taskNativeRoot 'host-runtime\build\outputs\aar\host-runtime-release.aar'
if (-not (Test-Path -LiteralPath $taskAar)) { throw 'Build :host-runtime:assembleRelease first.' }
$taskPlugin = Join-Path $taskNativeRoot 'uni_modules\deqin-host'
$taskLibs = Join-Path $taskPlugin 'utssdk\app-android\libs'
New-Item -ItemType Directory -Force -Path $taskLibs | Out-Null
Copy-Item -LiteralPath $taskAar -Destination (Join-Path $taskLibs 'deqin-host-runtime.aar') -Force
if ($Destination) {
    $taskDestinationFull = [IO.Path]::GetFullPath($Destination)
    New-Item -ItemType Directory -Force -Path $taskDestinationFull | Out-Null
    Copy-Item -LiteralPath $taskPlugin -Destination $taskDestinationFull -Recurse -Force
}
Get-FileHash -LiteralPath (Join-Path $taskLibs 'deqin-host-runtime.aar') -Algorithm SHA256
