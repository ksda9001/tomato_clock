# Windows PowerShell 7. Builds and signs a private arm64 APK without embedding any model credentials.
[CmdletBinding()]
param(
    [ValidateSet('Release','Debug','Test')][string] $Mode = 'Release',
    [string] $FlutterRoot = "$env:USERPROFILE\flutter_sdk_cache\attention\flutter",
    [string] $Sdk = "$env:LOCALAPPDATA\Android\Sdk",
    [int] $Workers = 5
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path $PSScriptRoot -Parent
$env:ANDROID_HOME = $Sdk
$LocalPnpm = "$env:USERPROFILE\flutter_sdk_cache\attention\pnpm\node_modules\.bin"
$env:PATH = "$FlutterRoot\bin;$LocalPnpm;$Sdk\platform-tools;$env:PATH"
$env:CI = 'true'
function Assert-AttentionCommand([string]$Name) {
    if ($LASTEXITCODE -ne 0) { throw "$Name failed with exit code $LASTEXITCODE" }
}
function Get-AttentionSigningKey {
    $Directory = Join-Path $env:USERPROFILE '.android\attention-signing'
    New-Item -ItemType Directory -Force -Path $Directory | Out-Null
    $Key = Join-Path $Directory 'attention.p12'
    $PasswordFile = Join-Path $Directory 'password.dpapi'
    if ((Test-Path $Key) -ne (Test-Path $PasswordFile)) {
        throw "Signing files incomplete. Restore the original signing pair under $Directory before building an update."
    }
    if (!(Test-Path $Key)) {
        $bytes = [byte[]]::new(32)
        [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
        $env:ATTENTION_LOCAL_STORE_PASS = [Convert]::ToBase64String($bytes)
        try {
            $protected = ConvertTo-SecureString -String $env:ATTENTION_LOCAL_STORE_PASS -AsPlainText -Force
            $protected | ConvertFrom-SecureString | Set-Content -LiteralPath $PasswordFile -Encoding ascii
            & keytool.exe -genkeypair -keystore $Key -storetype PKCS12 -alias attention -storepass:env ATTENTION_LOCAL_STORE_PASS -keypass:env ATTENTION_LOCAL_STORE_PASS -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Attention Local Android'
            Assert-AttentionCommand 'keytool'
        } finally {
            Remove-Item Env:ATTENTION_LOCAL_STORE_PASS -ErrorAction SilentlyContinue
        }
    }
    $protected = Get-Content -LiteralPath $PasswordFile -Raw | ForEach-Object { ConvertTo-SecureString $_.Trim() }
    $env:ORG_GRADLE_PROJECT_OMNI_RELEASE_STORE_FILE = $Key
    $env:ORG_GRADLE_PROJECT_OMNI_RELEASE_KEY_ALIAS = 'attention'
    $env:ORG_GRADLE_PROJECT_OMNI_RELEASE_STORE_PWD = [Net.NetworkCredential]::new('', $protected).Password
    $env:ORG_GRADLE_PROJECT_OMNI_RELEASE_KEY_PWD = $env:ORG_GRADLE_PROJECT_OMNI_RELEASE_STORE_PWD
}
Push-Location $Root
try {
    Push-Location 'ui'
    try {
        & flutter.bat pub get
        Assert-AttentionCommand 'Flutter dependency setup'
        if ($Mode -eq 'Test') {
            & flutter.bat test --no-pub test/features/home/attention_page_test.dart test/widgets/omni_page_route_test.dart test/widgets/omni_open_container_test.dart test/core/router/go_router_config_test.dart
            Assert-AttentionCommand 'Flutter tests'
        }
    } finally { Pop-Location }
    $flags = @('-Ptarget=lib/main_standard.dart','-Ptarget-platform=android-arm64',
        '-POOB_BUNDLE_LLMTHU_PROVIDER=0','-POMNIBOT_IMAGE_API_KEY=',"--max-workers=$Workers",'--console=plain')
    if ($Mode -eq 'Test') {
        & .\gradlew.bat ':app:testDevelopStandardDebugUnitTest' @flags '--tests' 'cn.com.omnimind.bot.attention.*' '--tests' 'cn.com.omnimind.bot.mcp.AndroidDeviceMcpServerTest' '--tests' 'cn.com.omnimind.bot.agent.WorkspaceScheduledTaskContractTest'
        Assert-AttentionCommand 'Android tests'
        return
    }
    if ($Mode -eq 'Release') {
        Get-AttentionSigningKey
        & .\gradlew.bat ':app:assembleProductionStandardRelease' @flags
        $variant = 'productionStandard\release'
    } else {
        & .\gradlew.bat ':app:assembleDevelopStandardDebug' @flags
        $variant = 'developStandard\debug'
    }
    Assert-AttentionCommand 'Android build'
    $apk = Get-ChildItem -Path "app\build\outputs\apk\$variant" -Filter '*.apk' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (!$apk) { throw 'Gradle did not emit an APK.' }
    & "$Sdk\build-tools\37.0.0\apksigner.bat" verify --verbose $apk.FullName
    Assert-AttentionCommand 'APK signature verification'
    New-Item -ItemType Directory -Force -Path 'outputs' | Out-Null
    $target = "outputs\LiuXin-arm64-$Mode.apk"
    Copy-Item -LiteralPath $apk.FullName -Destination $target
    $hash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash
    "$hash  $(Split-Path $target -Leaf)" | Set-Content -LiteralPath "$target.sha256" -Encoding ascii
    Copy-Item -LiteralPath 'scripts\Install-LiuXin.cmd' -Destination 'outputs'
    Get-FileHash -LiteralPath $target -Algorithm SHA256 | Format-List
} finally {
    if ($Mode -eq 'Release') {
        foreach ($name in @('STORE_PWD','STORE_FILE','KEY_ALIAS','KEY_PWD')) {
            Remove-Item "Env:ORG_GRADLE_PROJECT_OMNI_RELEASE_$name" -ErrorAction SilentlyContinue
        }
    }
    Pop-Location
}
