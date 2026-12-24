[CmdletBinding()]
param(
    [ValidateSet('dev', 'release')][string]$Variant = 'release',
    [switch]$UseExistingBundle,
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    if (!(Test-Path -LiteralPath 'android/local.properties')) {
        $sdk = $env:ANDROID_HOME
        if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
        if (!$sdk -and $env:LOCALAPPDATA) { $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
        if (!$sdk -or !(Test-Path -LiteralPath "$sdk/platforms")) {
            throw 'Set ANDROID_HOME to the Android SDK'
        }
        $sdk = $sdk.Replace('\', '/')
        [IO.File]::WriteAllText("$PWD/android/local.properties", "sdk.dir=$sdk`n", [Text.UTF8Encoding]::new($false))
    }
    if (!(Test-Path -LiteralPath 'node_modules/react-native/cli.js')) {
        throw 'Missing JS dependencies. Run npm ci first.'
    }
    $task = if ($Variant -eq 'dev') { 'packagePluginDebug' } else { 'packagePluginRelease' }
    $options = @('--console=plain', '--max-workers=3')
    if ($UseExistingBundle) { $options += '-PuseExistingBundle' }
    if ($Offline) { $options += '--offline' }
    & .\android\gradlew.bat -p android ":app:$task" @options
    if ($LASTEXITCODE) { throw "Gradle failed ($LASTEXITCODE)" }
    $artifact = "build/outputs/DocuCraft-$Variant.snplg"
    if (!(Get-Item -LiteralPath $artifact).Length) { throw "Missing $artifact" }
    Write-Output $artifact
} finally {
    Pop-Location
}
