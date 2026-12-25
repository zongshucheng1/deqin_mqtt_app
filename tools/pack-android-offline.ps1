# Trusted, credential-free DCloud offline project template. Its release signing
# configuration obtains credentials outside the source and build directories.
param([Parameter(Mandatory=$true)][string]$Context)
$ErrorActionPreference = 'Stop'
$job = Get-Content -LiteralPath $Context -Encoding UTF8 -Raw | ConvertFrom-Json
if (-not $env:DEQIN_SHELL_GRADLE) {
    throw 'Set DEQIN_SHELL_GRADLE.'
}
$template = if ($env:DEQIN_SHELL_TEMPLATE) { (Resolve-Path -LiteralPath $env:DEQIN_SHELL_TEMPLATE).Path } else { Join-Path $PSScriptRoot 'android-shell' }
$target = Join-Path (Split-Path -Parent $Context) 'android-shell'
New-Item -ItemType Directory -Path $target | Out-Null
$excluded = '(?i)(^|[\\/])(\.git|\.gradle|\.idea|\.kotlin|build|local\.properties|\.env[^\\/]*)([\\/]|$)|\.(jks|keystore|pem|key|p12|pfx)$'
foreach ($file in (Get-ChildItem -LiteralPath $template -Recurse -Force -File)) {
    $relative = $file.FullName.Substring($template.Length + 1)
    if ($relative -match $excluded -or $relative -match '^simpleDemo\\src\\main\\assets\\apps\\') { continue }
    if ($file.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { throw 'Template links are not supported.' }
    $dest = Join-Path $target $relative
    New-Item -ItemType Directory -Path (Split-Path -Parent $dest) -Force | Out-Null
    Copy-Item -LiteralPath $file.FullName -Destination $dest
}
$demo = Join-Path $target 'simpleDemo'
if (-not $env:DEQIN_SHELL_TEMPLATE) {
    $sdk = (Resolve-Path -LiteralPath $env:DEQIN_DCLOUD_DEMO).Path
    New-Item -ItemType Directory -Path "$demo\libs","$demo\src\main\assets\data","$demo\src\main\res\drawable" -Force | Out-Null
    foreach ($lib in @('android-gif-drawable-1.2.29.aar','breakpad-build-release.aar','lib.5plus.base-release.aar','oaid_sdk_1.0.25.aar','uniapp-v8-release.aar','utsplugin-release.aar')) {
        Copy-Item -LiteralPath "$sdk\libs\$lib" -Destination "$demo\libs\$lib"
    }
    foreach ($item in @('dcloud_control.xml','dcloud_error.html','dcloud_properties.xml')) {
        Copy-Item -LiteralPath "$sdk\src\main\assets\data\$item" -Destination "$demo\src\main\assets\data\$item"
    }
    $control = Join-Path $demo 'src\main\assets\data\dcloud_control.xml'
    [IO.File]::WriteAllText($control, ('<hbuilder><apps><app appid="' + $job.appId + '" appver=""/></apps></hbuilder>'), [Text.UTF8Encoding]::new($false))
    Copy-Item -LiteralPath "$sdk\src\main\res\values\styles.xml" -Destination "$demo\src\main\res\values\styles.xml"
}
$gradle = Join-Path $demo 'build.gradle'
$body = Get-Content -LiteralPath $gradle -Raw -Encoding UTF8
$code = '(?m)^(\s*versionCode\s+)\d+\s*$'
$name = '(?m)^(\s*versionName\s+)["''][0-9.]+["'']\s*$'
if ([regex]::Matches($body, $code).Count -ne 1 -or [regex]::Matches($body, $name).Count -ne 1) {
    throw 'Expected exactly one numeric versionCode and one quoted versionName in simpleDemo/build.gradle.'
}
$body = [regex]::Replace($body, $code, { param($match) $match.Groups[1].Value + $job.buildNo })
$body = [regex]::Replace($body, $name, ('$1"' + $job.versionName + '"'))
[IO.File]::WriteAllText($gradle, $body, [Text.UTF8Encoding]::new($false))
$assets = Join-Path $demo ('src\main\assets\apps\' + $job.appId)
New-Item -ItemType Directory -Path $assets -Force | Out-Null
Copy-Item -LiteralPath $job.www -Destination (Join-Path $assets 'www') -Recurse
# Keep provenance outside www. Sign once, after all assets are in place.
$metadata = Join-Path $demo 'src\main\assets\deqin'
New-Item -ItemType Directory -Path $metadata -Force | Out-Null
Copy-Item -LiteralPath $job.releaseInfo -Destination (Join-Path $metadata 'release.json') -Force
$bridge = Join-Path $demo 'src\main\java\uts\sdk\modules\deqinHost'
New-Item -ItemType Directory -Path $bridge -Force | Out-Null
Copy-Item -LiteralPath $job.bridge -Destination (Join-Path $bridge 'index.kt') -Force
Copy-Item -LiteralPath $job.aar -Destination (Join-Path $demo 'libs\deqin-host-runtime.aar') -Force
Copy-Item -LiteralPath (Join-Path $job.project 'src\assets\splash\hdpi.png') -Destination (Join-Path $demo 'src\main\res\drawable\splash.png') -Force
$icons = @{'drawable'=192;'drawable-mdpi'=48;'drawable-hdpi'=72;'drawable-xhdpi'=96;'drawable-xxhdpi'=144;'drawable-xxxhdpi'=192}
foreach ($folder in $icons.Keys) {
    $icon = Join-Path $job.project ("src\static\app-icons\logo-" + $icons[$folder] + ".png")
    $res = Join-Path $demo ("src\main\res\" + $folder)
    New-Item -ItemType Directory -Path $res -Force | Out-Null
    Copy-Item -LiteralPath $icon -Destination (Join-Path $res 'icon.png') -Force
}
Set-Location -LiteralPath $target
& $env:DEQIN_SHELL_GRADLE --offline --no-daemon ':simpleDemo:assembleRelease'
if ($LASTEXITCODE -ne 0) { throw 'Signed APK build failed.' }
Copy-Item -LiteralPath (Join-Path $demo 'build\outputs\apk\release\simpleDemo-release.apk') -Destination $job.output
