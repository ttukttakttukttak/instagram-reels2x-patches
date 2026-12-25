param(
    [string]$PikoTag = "v3.13.0",
    [string]$BundleName = "Instagram Reels 2x Patches",
    [string]$OutputVersion = "",
    [string]$RepoSlug = "ttukttakttukttak/instagram-reels2x-patches",
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$WorkDir = Join-Path $RootDir "work"
$DistDir = Join-Path $RootDir "dist"

function Resolve-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
        return $env:JAVA_HOME
    }

    $candidates = @()
    foreach ($base in @("C:\Program Files\Java", "C:\Program Files\Eclipse Adoptium", "C:\Program Files\Microsoft")) {
        if (Test-Path $base) {
            $candidates += Get-ChildItem -Directory $base -Filter "jdk-21*" -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending |
                Select-Object -ExpandProperty FullName
            $latest = Join-Path $base "latest"
            if (Test-Path $latest) { $candidates += $latest }
        }
    }

    foreach ($cand in $candidates) {
        if (Test-Path (Join-Path $cand "bin\java.exe")) {
            return $cand
        }
    }

    throw "Could not locate a valid JDK 21 installation. Current JAVA_HOME='$env:JAVA_HOME'"
}

function Resolve-AndroidSdk {
    $localProp = Join-Path $RootDir "local.properties"
    if (Test-Path $localProp) {
        $line = Select-String -Path $localProp -Pattern '^sdk\.dir\s*=' | Select-Object -First 1
        if ($line) {
            $raw = ($line.Line -split '=', 2)[1].Trim()
            $unescaped = $raw -replace '\\\\', '\' -replace '\\:', ':'
            if (Test-Path $unescaped) {
                return $unescaped
            }
        }
    }

    foreach ($cand in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk"))) {
        if ($cand -and (Test-Path $cand)) {
            return $cand
        }
    }

    throw "Android SDK not found. Set ANDROID_HOME or create local.properties with sdk.dir."
}

function Write-LocalProperties([string]$TargetDir, [string]$SdkDir) {
    $escaped = $SdkDir.Replace('\', '\\').Replace(':', '\:')
    Set-Content -Path (Join-Path $TargetDir "local.properties") -Value "sdk.dir=$escaped`n" -NoNewline
}

function Get-LatestM2Version([string]$GroupPath, [string]$Artifact, [string]$Fallback) {
    $dir = Join-Path $env:USERPROFILE ".m2\repository\$GroupPath\$Artifact"
    if (-not (Test-Path $dir)) { return $Fallback }
    $versions = Get-ChildItem -Directory $dir -ErrorAction SilentlyContinue |
        Where-Object { Test-Path (Join-Path $_.FullName "$Artifact-$($_.Name).pom") } |
        Select-Object -ExpandProperty Name |
        Sort-Object -Descending
    if ($versions) { return $versions[0] }
    return $Fallback
}

function Resolve-Python {
    # Prefer python / py -3 and avoid the Microsoft Store python3 stub.
    $pyCmd = Get-Command python -ErrorAction SilentlyContinue
    if ($pyCmd -and $pyCmd.Source -notmatch 'WindowsApps') {
        return @{ Exe = $pyCmd.Source; Args = @() }
    }
    $pyLauncher = Get-Command py -ErrorAction SilentlyContinue
    if ($pyLauncher) {
        return @{ Exe = $pyLauncher.Source; Args = @("-3") }
    }
    throw "Python 3 not found. Install Python 3 and ensure 'python' or 'py' is on PATH."
}

# 1. Normalize JAVA_HOME (handles JDK minor upgrades such as 21.0.11 -> 21.0.12) and Android SDK
$ResolvedJava = Resolve-JavaHome
if ($env:JAVA_HOME -ne $ResolvedJava) {
    Write-Host "==> Overriding stale JAVA_HOME ('$env:JAVA_HOME') -> '$ResolvedJava'"
    $env:JAVA_HOME = $ResolvedJava
}
$env:PATH = "$(Join-Path $ResolvedJava 'bin');$env:PATH"

$SdkDir = Resolve-AndroidSdk
$Python = Resolve-Python

Write-Host "==> Building Instagram Reels 2x Patches bundle (base=$PikoTag, name=$BundleName)"
Write-Host "    JAVA_HOME = $env:JAVA_HOME"
Write-Host "    SDK       = $SdkDir"

# 2. Clone official crimera/piko at $PikoTag
New-Item -ItemType Directory -Force -Path $WorkDir, $DistDir | Out-Null
$PikoDir = Join-Path $WorkDir "piko"
if (Test-Path $PikoDir) { Remove-Item -Recurse -Force $PikoDir }
git clone --depth 1 --branch $PikoTag https://github.com/crimera/piko.git $PikoDir
if ($LASTEXITCODE -ne 0) { throw "git clone crimera/piko ($PikoTag) failed" }

Write-LocalProperties -TargetDir $PikoDir -SdkDir $SdkDir

# 3. Build public crimera libraries into mavenLocal() when missing so CI and local builds
#    do not fail on non-owner GitHub Packages tokens (404 on crimera/* packages).
$HasToken = [bool]($env:GITHUB_TOKEN -or $env:GPR_KEY)

$PatchesGradle = Join-Path $PikoDir "patches\build.gradle.kts"
$BytecodeMatch = Select-String -Path $PatchesGradle -Pattern 'crimera:morphe-bytecode:([^"]+)"' | Select-Object -First 1
if (-not $BytecodeMatch) { throw "Could not determine morphe-bytecode version from $PatchesGradle" }
$BytecodeVer = $BytecodeMatch.Matches[0].Groups[1].Value

$M2Bytecode = Join-Path $env:USERPROFILE ".m2\repository\crimera\morphe-bytecode\$BytecodeVer\morphe-bytecode-$BytecodeVer.jar"
if (-not (Test-Path $M2Bytecode)) {
    Write-Host "==> Publishing crimera:morphe-bytecode:$BytecodeVer to mavenLocal..."
    $BcDir = Join-Path $WorkDir "morphe-bytecode"
    if (Test-Path $BcDir) { Remove-Item -Recurse -Force $BcDir }
    git clone --depth 1 --branch "v$BytecodeVer" https://github.com/crimera/morphe-bytecode.git $BcDir
    if ($LASTEXITCODE -ne 0) { throw "git clone morphe-bytecode v$BytecodeVer failed" }

    $BcSettings = Join-Path $BcDir "settings.gradle.kts"
    if ($HasToken) {
        $bcSettingsTxt = @"
rootProject.name = "morphe-bytecode"

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }

        val gprUser = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
        val gprKey = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/MorpheApp/registry")
            if (gprUser != null && gprKey != null) {
                credentials {
                    username = gprUser
                    password = gprKey
                }
            }
        }
    }
}
"@
        Set-Content $BcSettings $bcSettingsTxt -NoNewline
    } else {
        $bcSettingsTxt = @"
rootProject.name = "morphe-bytecode"

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }
    }
}
"@
        Set-Content $BcSettings $bcSettingsTxt -NoNewline

        $PatcherVer = Get-LatestM2Version "app\morphe" "morphe-patcher" "2.8.2"
        $PatchesLibVer = Get-LatestM2Version "app\morphe" "morphe-patches-library" "2.3.3"
        Write-Host "    Local app.morphe versions (morphe-bytecode): patcher=$PatcherVer, patches-lib=$PatchesLibVer"

        $BcBuild = Join-Path $BcDir "build.gradle.kts"
        $bbt = Get-Content $BcBuild -Raw
        $bbt = [regex]::Replace($bbt, 'api\("app\.morphe:morphe-patcher:[^"]+"\)', "api(`"app.morphe:morphe-patcher:$PatcherVer`")")
        $bbt = [regex]::Replace($bbt, 'api\("app\.morphe:morphe-patches-library:[^"]+"\)', "api(`"app.morphe:morphe-patches-library:$PatchesLibVer`")")
        Set-Content $BcBuild $bbt -NoNewline
    }

    Push-Location $BcDir
    try {
        & .\gradlew.bat publishToMavenLocal --no-daemon
        if ($LASTEXITCODE -ne 0) { throw "morphe-bytecode publishToMavenLocal failed" }
    } finally {
        Pop-Location
    }
    Remove-Item -Recurse -Force $BcDir
} else {
    Write-Host "==> Found crimera:morphe-bytecode:$BytecodeVer in mavenLocal."
}

$TomlPath = Join-Path $PikoDir "gradle\libs.versions.toml"
$PikoLibMatch = Select-String -Path $TomlPath -Pattern '^\s*piko-library\s*=\s*"([^"]+)"' | Select-Object -First 1
if (-not $PikoLibMatch) { throw "Could not determine piko-library version from $TomlPath" }
$PikoLibVer = $PikoLibMatch.Matches[0].Groups[1].Value

$M2PikoPatches = Join-Path $env:USERPROFILE ".m2\repository\app\crimera\piko-patches-library\$PikoLibVer\piko-patches-library-$PikoLibVer.jar"
$M2PikoExt = Join-Path $env:USERPROFILE ".m2\repository\app\crimera\piko-extension-library\$PikoLibVer\piko-extension-library-$PikoLibVer.aar"

if (-not (Test-Path $M2PikoPatches) -or -not (Test-Path $M2PikoExt)) {
    Write-Host "==> Publishing app.crimera:piko-patches-library:$PikoLibVer (+ :extension) to mavenLocal..."
    $PplDir = Join-Path $WorkDir "piko-patches-library"
    if (Test-Path $PplDir) { Remove-Item -Recurse -Force $PplDir }
    git clone --depth 1 --branch "v$PikoLibVer" https://github.com/crimera/piko-patches-library.git $PplDir
    if ($LASTEXITCODE -ne 0) { throw "git clone piko-patches-library v$PikoLibVer failed" }
    Write-LocalProperties -TargetDir $PplDir -SdkDir $SdkDir

    $PplSettings = Join-Path $PplDir "settings.gradle.kts"
    if ($HasToken) {
        $cleanPplSettings = @"
rootProject.name = "piko-patches-library"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

include(":extension")

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }

        val gprUser = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
        val gprKey = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/MorpheApp/registry")
            if (gprUser != null && gprKey != null) {
                credentials {
                    username = gprUser
                    password = gprKey
                }
            }
        }
    }
}
"@
        Set-Content $PplSettings $cleanPplSettings -NoNewline
    } else {
        $cleanPplSettings = @"
rootProject.name = "piko-patches-library"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

include(":extension")

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }
    }
}
"@
        Set-Content $PplSettings $cleanPplSettings -NoNewline

        $PatcherVer = Get-LatestM2Version "app\morphe" "morphe-patcher" "2.8.2"
        $PatchesLibVer = Get-LatestM2Version "app\morphe" "morphe-patches-library" "2.3.3"
        $ExtLibVer = Get-LatestM2Version "app\morphe" "morphe-extensions-library" "2.3.3"
        Write-Host "    Local app.morphe versions (piko-patches-library): patcher=$PatcherVer, patches-lib=$PatchesLibVer, ext-lib=$ExtLibVer"

        $PplBuild = Join-Path $PplDir "build.gradle.kts"
        $bt = Get-Content $PplBuild -Raw
        $bt = [regex]::Replace($bt, 'api\("app\.morphe:morphe-patcher:[^"]+"\)', "api(`"app.morphe:morphe-patcher:$PatcherVer`")")
        $bt = [regex]::Replace($bt, 'api\("app\.morphe:morphe-patches-library:[^"]+"\)', "api(`"app.morphe:morphe-patches-library:$PatchesLibVer`")")
        Set-Content $PplBuild $bt -NoNewline

        $PplExtBuild = Join-Path $PplDir "extension\build.gradle.kts"
        $ebt = Get-Content $PplExtBuild -Raw
        $ebt = [regex]::Replace($ebt, 'compileOnly\("app\.morphe:morphe-extensions-library:[^"]+"\)', "compileOnly(`"app.morphe:morphe-extensions-library:$ExtLibVer`")")
        $ebt = [regex]::Replace($ebt, 'testImplementation\("app\.morphe:morphe-extensions-library:[^"]+"\)', "testImplementation(`"app.morphe:morphe-extensions-library:$ExtLibVer`")")
        Set-Content $PplExtBuild $ebt -NoNewline
    }

    Push-Location $PplDir
    try {
        & .\gradlew.bat publishToMavenLocal :extension:publishToMavenLocal --no-daemon
        if ($LASTEXITCODE -ne 0) { throw "piko-patches-library publishToMavenLocal failed" }
    } finally {
        Pop-Location
    }
    # Remove clone so work/piko/settings.gradle.kts does not includeBuild it with mismatched AGP version.
    Remove-Item -Recurse -Force $PplDir
} else {
    Write-Host "==> Found app.crimera:piko-patches-library:$PikoLibVer in mavenLocal."
}

# Remove crimera/* GitHub Packages blocks; SettingsPlugin still registers mavenLocal, mavenCentral, google, jitpack, and MorpheApp/registry.
$PikoSettings = Join-Path $PikoDir "settings.gradle.kts"
$ps = Get-Content $PikoSettings -Raw
$ps = [regex]::Replace($ps, '(?s)dependencyResolutionManagement\s*\{\s*repositories\s*\{.*?\n\}\s*(?=\r?\nsettings\s*\{)', "dependencyResolutionManagement {`n    repositories {`n        mavenLocal()`n    }`n}`n")
Set-Content $PikoSettings $ps -NoNewline

# 4. Apply custom Lock Reels at 2x speed overlay
$OverlayScript = Join-Path $RootDir "scripts\apply_overlay.py"
& $Python.Exe @($Python.Args) $OverlayScript `
    --repo-root $RootDir `
    --piko-dir $PikoDir `
    --bundle-name $BundleName `
    --repo-slug $RepoSlug
if ($LASTEXITCODE -ne 0) { throw "apply_overlay.py failed" }

# 5. Test, lint, and build Android .mpp bundle
Push-Location $PikoDir
try {
    if (-not $SkipTests) {
        Write-Host "==> Running tests and linters..."
        & .\gradlew.bat :patches:test :extensions:instagram:testDebugUnitTest :patches:checkStringResources --no-daemon
        if ($LASTEXITCODE -ne 0) { throw "Tests or checkStringResources failed" }
    }

    Write-Host "==> Building Android .mpp bundle..."
    & .\gradlew.bat :patches:buildAndroid --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "buildAndroid failed" }

    if (-not $SkipTests) {
        Write-Host "==> Checking extension descriptors (report-only for upstream false positives)..."
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            $lintOut = & .\gradlew.bat :patches:checkExtensionDescriptors -PextensionDescriptorReportOnly --no-daemon 2>&1 |
                ForEach-Object { $_.ToString() }
            $lintExit = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $prevEap
        }
        $lintOut | ForEach-Object { Write-Host $_ }
        if ($lintExit -ne 0) { throw "checkExtensionDescriptors failed" }
        $overlayHits = $lintOut | Where-Object { $_ -match 'LockReels2xSpeedPatch|ReelsSpeed' }
        if ($overlayHits) {
            throw "Extension descriptor issues found in overlay:`n$($overlayHits -join "`n")"
        }
    }
} finally {
    Pop-Location
}

# 6. Copy .mpp to dist/, verify required entries, and generate SHA256SUMS.txt
$verLine = (Select-String -Path (Join-Path $PikoDir "gradle.properties") -Pattern '^version\s*=' | Select-Object -First 1).Line
$GradleVersion = ($verLine -split '=', 2)[1].Trim()
$FinalVersion = if ($OutputVersion) { $OutputVersion } else { $GradleVersion }
$BuiltMpp = Join-Path $PikoDir "patches\build\libs\patches-$GradleVersion.mpp"
if (-not (Test-Path $BuiltMpp)) { throw "Expected built bundle not found: $BuiltMpp" }

$OutMpp = Join-Path $DistDir "instagram-reels2x-allinone-$FinalVersion.mpp"
Copy-Item $BuiltMpp $OutMpp -Force

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($OutMpp)
try {
    $entrySet = [System.Collections.Generic.HashSet[string]]::new(
        [string[]]($zip.Entries | ForEach-Object { $_.FullName })
    )
} finally {
    $zip.Dispose()
}

foreach ($expected in @(
    "classes.dex",
    "extensions/instagram.mpe",
    "NOTICE",
    "licenses/material-color-utilities/LICENSE"
)) {
    if (-not $entrySet.Contains($expected)) {
        throw "Missing expected entry '$expected' in $OutMpp"
    }
}

$sha = (Get-FileHash $OutMpp -Algorithm SHA256).Hash.ToLower()
$size = (Get-Item $OutMpp).Length
"$sha  $(Split-Path -Leaf $OutMpp)" | Set-Content (Join-Path $DistDir "SHA256SUMS.txt")
Write-Host "==> Done: $OutMpp ($size bytes)"
Write-Host "    SHA256: $sha"
