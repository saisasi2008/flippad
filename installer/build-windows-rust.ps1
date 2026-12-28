# Builds single-binary Rust FlipPad.exe and dist\<OutputBaseFilename>.exe (Inno Setup 6).
param(
    [string]$Version = "1.0.14",
    [string]$Target = "x86_64-pc-windows-msvc",
    [switch]$SkipBuild,
    [switch]$Locked,
    [switch]$AllowMissingIscc,
    [string]$ExePath = "",
    [string]$OutputBaseFilename = "FlipPad-Rust-Setup-x64",
    [string]$WdiExpectedSha256 = "",
    [string]$SignToolPath = "",
    [string]$SignCertThumbprint = "",
    [string]$TimestampUrl = "http://timestamp.digicert.com"
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$rustDir = Join-Path $repoRoot 'windows-companion-rs'
$stageDir = Join-Path $repoRoot 'stage-rust'
$distDir = Join-Path $repoRoot 'dist'

if ($Version -notmatch '^\d+\.\d+\.\d+$') {
    throw "Invalid -Version '$Version'. Expected semantic version X.Y.Z."
}
if (-not $OutputBaseFilename -or $OutputBaseFilename -notmatch '^[A-Za-z0-9._-]+$' -or $OutputBaseFilename -match '\.\.' -or $OutputBaseFilename.EndsWith('.exe', [StringComparison]::OrdinalIgnoreCase)) {
    throw "Invalid -OutputBaseFilename '$OutputBaseFilename'. Use [A-Za-z0-9._-] without '..', path separators, or .exe extension."
}

function Invoke-OptionalAuthenticodeSign {
    param([string]$FilePath)
    if (-not $SignToolPath -and -not $SignCertThumbprint) { return }
    $st = if ($SignToolPath) { $SignToolPath } else { (Get-Command signtool.exe -ErrorAction Stop).Source }
    if (-not (Test-Path -LiteralPath $st -PathType Leaf)) { throw "signtool.exe not found at '$st'." }
    if (-not $SignCertThumbprint) { throw "-SignCertThumbprint is required when -SignToolPath is specified." }
    & $st sign /fd SHA256 /sha1 $SignCertThumbprint /tr $TimestampUrl /td SHA256 $FilePath
    if ($LASTEXITCODE -ne 0) { throw "Authenticode signing failed for '$FilePath' (exit $LASTEXITCODE)." }
    Write-Host "  [OK] Signed $FilePath" -ForegroundColor Green
}

Write-Host "[FlipPad] Packaging Rust Windows companion v$Version ($Target)..." -ForegroundColor Cyan

# 1. Build Rust release binary unless -SkipBuild or explicit -ExePath is given
if (-not $ExePath) {
    if (-not $SkipBuild) {
        if (-not (Test-Path $rustDir)) {
            throw "Rust companion directory not found: $rustDir"
        }
        $cargoArgs = @('build', '--release', '--target', $Target)
        if ($Locked) { $cargoArgs += '--locked' }
        Write-Host "  [..] Running cargo $($cargoArgs -join ' ')" -ForegroundColor DarkGray
        Push-Location $rustDir
        try {
            & cargo @cargoArgs
            if ($LASTEXITCODE -ne 0) { throw "cargo build failed with exit code $LASTEXITCODE" }
        } finally {
            Pop-Location
        }
    }
    $ExePath = Join-Path $rustDir "target\$Target\release\FlipPad.exe"
}

if (-not (Test-Path -LiteralPath $ExePath -PathType Leaf)) {
    throw "FlipPad.exe not found at '$ExePath'. Build windows-companion-rs first or pass -ExePath."
}
$resolvedExe = (Resolve-Path -LiteralPath $ExePath).ProviderPath

# 2. Stage single FlipPad.exe into stage-rust\ (keeps legacy stage\ clean)
if (Test-Path $stageDir) { Remove-Item -Recurse -Force $stageDir }
New-Item -ItemType Directory -Force -Path $stageDir | Out-Null
New-Item -ItemType Directory -Force -Path $distDir | Out-Null

$stagedExe = Join-Path $stageDir 'FlipPad.exe'
Copy-Item -Force -LiteralPath $resolvedExe -Destination $stagedExe
Invoke-OptionalAuthenticodeSign -FilePath $stagedExe

$stagedWdi = Join-Path $stageDir 'wdi-simple.exe'
if (Test-Path -LiteralPath $stagedWdi -PathType Leaf) {
    if (-not $WdiExpectedSha256) {
        throw "Found wdi-simple.exe in stage-rust without -WdiExpectedSha256 verification hash."
    }
    $actualWdiHash = (Get-FileHash -LiteralPath $stagedWdi -Algorithm SHA256).Hash.ToLower()
    if ($actualWdiHash -ne $WdiExpectedSha256.Trim().ToLower()) {
        throw "wdi-simple.exe SHA-256 mismatch (actual=$actualWdiHash expected=$WdiExpectedSha256)."
    }
}

$exeBytes = (Get-Item -LiteralPath $stagedExe).Length
$exeMb = [math]::Round($exeBytes / 1MB, 2)
$exeHash = (Get-FileHash -LiteralPath $stagedExe -Algorithm SHA256).Hash.ToLower()
Write-Host "  [OK] Staged $stagedExe ($exeBytes bytes, $exeMb MB)" -ForegroundColor Green
Write-Host "       SHA-256: $exeHash" -ForegroundColor DarkGray

# 3. Compile Inno Setup 6 installer if ISCC.exe is installed
$isccCandidates = @(
    "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
    "$env:ProgramFiles\Inno Setup 6\ISCC.exe",
    "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe"
)
$iscc = $isccCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) {
    $isccCmd = Get-Command ISCC.exe -ErrorAction SilentlyContinue
    if ($isccCmd) { $iscc = $isccCmd.Source }
}

if ($iscc) {
    Write-Host "  [OK] Using Inno Setup compiler: $iscc" -ForegroundColor DarkGray
    & $iscc "/DAppVersion=$Version" "/DStageDir=$stageDir" "/DOutputBaseFilename=$OutputBaseFilename" "/O$distDir" (Join-Path $PSScriptRoot 'flippad-setup.iss')
    if ($LASTEXITCODE -ne 0) { throw "ISCC.exe failed with exit code $LASTEXITCODE" }
    $setupExe = Join-Path $distDir "$OutputBaseFilename.exe"
    Invoke-OptionalAuthenticodeSign -FilePath $setupExe
    $setupBytes = (Get-Item -LiteralPath $setupExe).Length
    $setupMb = [math]::Round($setupBytes / 1MB, 2)
    $setupHash = (Get-FileHash -LiteralPath $setupExe -Algorithm SHA256).Hash.ToLower()
    Write-Host "  [OK] Built $setupExe ($setupBytes bytes, $setupMb MB)" -ForegroundColor Green
    Write-Host "       SHA-256: $setupHash" -ForegroundColor DarkGray
    "$setupHash *$OutputBaseFilename.exe" | Set-Content -Path (Join-Path $distDir 'SHA256SUMS.txt') -Encoding ascii
} elseif ($AllowMissingIscc) {
    Write-Host "  [NOTE] Inno Setup 6 (ISCC.exe) not installed locally -- standalone app is ready in $stagedExe" -ForegroundColor Yellow
} else {
    throw "Inno Setup 6 (ISCC.exe) not found. Install Inno Setup 6 or pass -AllowMissingIscc."
}
