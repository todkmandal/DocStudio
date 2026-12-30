# Builds the DocStudio PC agent for Windows and Linux (64-bit, static).
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File agent\build.ps1
#   powershell -ExecutionPolicy Bypass -File agent\build.ps1 -OutputDir C:\builds
param(
    [string]$OutputDir = (Join-Path $PSScriptRoot "dist")
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command go -ErrorAction SilentlyContinue)) {
    $fallback = Join-Path $env:LOCALAPPDATA "Programs\docstudio-tools\go\bin"
    if (Test-Path (Join-Path $fallback "go.exe")) {
        $env:Path = "$fallback;$env:Path"
    }
}
if (-not (Get-Command go -ErrorAction SilentlyContinue)) {
    throw "Go toolchain not found. Install Go 1.24+ from https://go.dev/dl/ and retry."
}

Push-Location $PSScriptRoot
try {
    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
    $env:CGO_ENABLED = "0"
    $targets = @(
        @{ OS = "windows"; Arch = "amd64"; Name = "docstudio-agent-windows-amd64.exe" },
        @{ OS = "linux";   Arch = "amd64"; Name = "docstudio-agent-linux-amd64" }
    )
    foreach ($target in $targets) {
        $env:GOOS = $target.OS
        $env:GOARCH = $target.Arch
        $out = Join-Path $OutputDir $target.Name
        Write-Host "Building $($target.OS)/$($target.Arch) -> $out"
        & go build -trimpath -ldflags "-s -w" -o $out ./cmd/docstudio-agent
        if ($LASTEXITCODE -ne 0) {
            throw "go build failed for $($target.OS)/$($target.Arch)"
        }
    }
    Write-Host "Done:"
    Get-ChildItem $OutputDir | Where-Object { -not $_.PSIsContainer } |
        Select-Object Name, Length | Format-Table -AutoSize | Out-String | Write-Host
} finally {
    Pop-Location
}
