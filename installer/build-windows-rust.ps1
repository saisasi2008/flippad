# Builds single-binary Rust FlipPad.exe and dist\<OutputBaseFilename>.exe (Inno Setup 6).
param(
    [string]$Version = "1.0.12",
    [string]$Target = "x86_64-pc-windows-msvc",
    [switch]$SkipBuild,
    [string]$ExePath = "",
    [string]$OutputBaseFilename = "FlipPad-Rust-Setup-x64"
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$rustDir = Join-Path $repoRoot 'windows-companion-rs'
$stageDir = Join-Path $repoRoot 'stage-rust'
$distDir = Join-Path $repoRoot 'dist'

if (-not $OutputBaseFilename -or $OutputBaseFilename -match '[\\/]' -or $OutputBaseFilename.EndsWith('.exe', [StringComparison]::OrdinalIgnoreCase)) {
    throw "Invalid -OutputBaseFilename '$OutputBaseFilename'. Provide a base filename without path separators or .exe extension."
}

Write-Host "[FlipPad] Packaging Rust Windows companion v$Version ($Target)..." -ForegroundColor Cyan

# 1. Build Rust release binary unless -SkipBuild or explicit -ExePath is given
if (-not $ExePath) {
    if (-not $SkipBuild) {
        if (-not (Test-Path $rustDir)) {
            throw "Rust companion directory not found: $rustDir"
        }
        Write-Host "  [..] Running cargo build --release --target $Target" -ForegroundColor DarkGray
        Push-Location $rustDir
        try {
            & cargo build --release --target $Target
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
    & $iscc /Q "/DRustBuild=1" "/DAppVersion=$Version" "/DStageDir=$stageDir" "/DOutputBaseFilename=$OutputBaseFilename" "/O$distDir" (Join-Path $PSScriptRoot 'flippad-setup.iss')
    if ($LASTEXITCODE -ne 0) { throw "ISCC.exe failed with exit code $LASTEXITCODE" }
    $setupExe = Join-Path $distDir "$OutputBaseFilename.exe"
    $setupBytes = (Get-Item -LiteralPath $setupExe).Length
    $setupMb = [math]::Round($setupBytes / 1MB, 2)
    $setupHash = (Get-FileHash -LiteralPath $setupExe -Algorithm SHA256).Hash.ToLower()
    Write-Host "  [OK] Built $setupExe ($setupBytes bytes, $setupMb MB)" -ForegroundColor Green
    Write-Host "       SHA-256: $setupHash" -ForegroundColor DarkGray
} else {
    Write-Host "  [NOTE] Inno Setup 6 (ISCC.exe) not installed locally -- standalone app is ready in $stagedExe" -ForegroundColor Yellow
}
