$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Join-Path $PSScriptRoot '..\native')
$gradle = if ($env:DEQIN_GRADLE_BAT) { $env:DEQIN_GRADLE_BAT } else { '.\gradlew.bat' }
& $gradle --offline --no-daemon '-Pkotlin.compiler.execution.strategy=in-process' ':host-runtime:testDebugUnitTest' ':host-runtime:assembleRelease'
if ($LASTEXITCODE -ne 0) { throw 'Native plugin checks/build failed.' }
$aar = 'host-runtime\build\outputs\aar\host-runtime-release.aar'
$plugin = 'uni_modules\deqin-host\utssdk\app-android'
foreach ($file in @('config.json','index.uts')) {
    if ((Get-FileHash -LiteralPath "$plugin\$file").Hash -ne (Get-FileHash -LiteralPath "..\src\$plugin\$file").Hash) {
        throw "Native UTS source out of sync: $file"
    }
}
foreach ($folder in @($plugin, "..\src\$plugin")) {
    Copy-Item -LiteralPath $aar -Destination "$folder\libs\deqin-host-runtime.aar" -Force
}
