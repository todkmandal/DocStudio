<#
.SYNOPSIS
  One-time Cloudflare relay setup for DocStudio (Windows PowerShell 5.1+).

.DESCRIPTION
  Automates the manual steps from relay/README.md:
    1. verifies Wrangler login
    2. creates the R2 bucket (docstudio-relay-files)
    3. creates the KV namespace (SHOPS_KV) and writes its id into relay/wrangler.toml
    4. stores RELAY_ADMIN_TOKEN as a Worker secret
    5. deploys the Worker + PWA and discovers the *.workers.dev URL
    6. writes RELAY_PUBLIC_URL into relay/wrangler.toml and redeploys if needed
    7. optionally provisions the first shop and saves shop-credentials.json

  Requirements: Node.js 20+ (npx), a Cloudflare account, and `npx wrangler login`
  (run once interactively) or CLOUDFLARE_API_TOKEN + CLOUDFLARE_ACCOUNT_ID in the
  environment.

.EXAMPLE
  npx wrangler login
  .\scripts\setup-cloudflare.ps1 -AdminToken (New-Guid).Guid -ShopName "Sharma Digital Seva"
#>
[CmdletBinding()]
param(
    [string]$AdminToken = $env:RELAY_ADMIN_TOKEN,
    [string]$PublicUrl = $env:RELAY_PUBLIC_URL,
    [string]$KvNamespaceId = $env:CLOUDFLARE_KV_NAMESPACE_ID,
    [string]$ShopName = "My Shop",
    [switch]$SkipDeploy,
    [switch]$SkipShop
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$relayDir = Join-Path $root "relay"
$tomlPath = Join-Path $relayDir "wrangler.toml"

if (-not (Test-Path $tomlPath)) { throw "wrangler.toml not found at $tomlPath" }

$npx = Get-Command npx.cmd -ErrorAction SilentlyContinue
if (-not $npx) { $npx = Get-Command npx -ErrorAction SilentlyContinue }
if (-not $npx) { throw "npx was not found. Install Node.js 20+ from https://nodejs.org and reopen PowerShell." }
$npxPath = $npx.Source

function Invoke-Wrangler {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$WranglerArgs)
    & $npxPath --yes wrangler@4 @WranglerArgs
    return $LASTEXITCODE
}

Set-Location $relayDir

Write-Host "==> Checking Wrangler login..." -ForegroundColor Cyan
$savedPref = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $npxPath --yes wrangler@4 whoami *> $null
$whoamiExit = $LASTEXITCODE
$ErrorActionPreference = $savedPref
if ($whoamiExit -ne 0) {
    throw "Wrangler is not logged in. Run 'npx wrangler@4 login' in relay/ (or set CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID), then rerun this script."
}

if (-not $AdminToken) {
    $secure = Read-Host "RELAY_ADMIN_TOKEN (long random secret; press Enter to generate one)" -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $AdminToken = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
    if (-not $AdminToken) {
        $bytes = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        $AdminToken = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
        Write-Host "Generated a new admin token. Save it somewhere safe: $AdminToken" -ForegroundColor Yellow
    }
}

Write-Host "==> Creating R2 bucket docstudio-relay-files (ok if it already exists)..." -ForegroundColor Cyan
$ErrorActionPreference = "Continue"
$r2Out = & $npxPath --yes wrangler@4 r2 bucket create docstudio-relay-files 2>&1 | ForEach-Object { "$_" }
$ErrorActionPreference = $savedPref
$r2Text = $r2Out -join "`n"
$r2Out | ForEach-Object { Write-Host "    $_" }
if ($r2Text -match '10042' -or $r2Text -match 'enable R2') {
    throw "R2 is not enabled for this Cloudflare account. Open https://dash.cloudflare.com/ -> R2 Object Storage -> Enable R2 (add a payment method if asked; the free tier is 10 GB), then rerun this script."
}

$lifecyclePath = Join-Path $relayDir "r2-lifecycle.json"
if (Test-Path $lifecyclePath) {
    Write-Host "==> Applying R2 lifecycle backstop (delete shops/ objects after 1 day)..." -ForegroundColor Cyan
    $ErrorActionPreference = "Continue"
    & $npxPath --yes wrangler@4 r2 bucket lifecycle set docstudio-relay-files --file $lifecyclePath --force 2>&1 | ForEach-Object { Write-Host "    $_" }
    $lifecycleExit = $LASTEXITCODE
    $ErrorActionPreference = $savedPref
    if ($lifecycleExit -ne 0) {
        Write-Host "    Could not apply the R2 lifecycle rule automatically; add it in the dashboard (prefix shops/, delete after 1 day)." -ForegroundColor Yellow
    }
}

if (-not $KvNamespaceId) {
    Write-Host "==> Looking up existing KV namespace SHOPS_KV..." -ForegroundColor Cyan
    $ErrorActionPreference = "Continue"
    $kvListRaw = & $npxPath --yes wrangler@4 kv namespace list 2>$null | Out-String
    $ErrorActionPreference = $savedPref
    try {
        $kvStart = $kvListRaw.IndexOf("[")
        if ($kvStart -ge 0) {
            $kvJson = $kvListRaw.Substring($kvStart) | ConvertFrom-Json
            $existingKv = $kvJson | Where-Object { $_.title -eq "SHOPS_KV" } | Select-Object -First 1
            if ($existingKv -and $existingKv.id) {
                $KvNamespaceId = $existingKv.id
                Write-Host "    Using existing KV namespace: $KvNamespaceId"
            }
        }
    } catch {
        Write-Host "    Could not parse existing KV list; will try creating it." -ForegroundColor Yellow
    }
}
if (-not $KvNamespaceId) {
    Write-Host "==> Creating KV namespace SHOPS_KV..." -ForegroundColor Cyan
    $ErrorActionPreference = "Continue"
    $kvOut = & $npxPath --yes wrangler@4 kv namespace create SHOPS_KV 2>&1 | ForEach-Object { "$_" }
    $ErrorActionPreference = $savedPref
    $kvText = $kvOut -join "`n"
    Write-Host $kvText
    $match = [regex]::Match($kvText, '([0-9a-fA-F]{32})')
    if ($match.Success) {
        $KvNamespaceId = $match.Groups[1].Value
    } else {
        Write-Host "Could not read the KV namespace id from Wrangler's output." -ForegroundColor Yellow
        Write-Host "Run 'npx wrangler@4 kv namespace list' and re-run this script with -KvNamespaceId <id>." -ForegroundColor Yellow
        throw "KV namespace id required"
    }
}

Write-Host "==> Writing KV namespace id and public URL into relay/wrangler.toml..." -ForegroundColor Cyan
$toml = Get-Content $tomlPath -Raw
$kvPattern = '(?s)(binding\s*=\s*"SHOPS_KV".*?id\s*=\s*")[^"]*(")'
$toml = [regex]::Replace($toml, $kvPattern, { param($m) $m.Groups[1].Value + $KvNamespaceId + $m.Groups[2].Value })
if ($PublicUrl) {
    $cleanUrl = $PublicUrl.Trim().TrimEnd('/')
    $urlPattern = '(?m)(^\s*RELAY_PUBLIC_URL\s*=\s*")[^"]*(")'
    $toml = [regex]::Replace($toml, $urlPattern, { param($m) $m.Groups[1].Value + $cleanUrl + $m.Groups[2].Value })
}
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($tomlPath, $toml, $utf8NoBom)
Write-Host "    KV namespace id: $KvNamespaceId"

Write-Host "==> Storing RELAY_ADMIN_TOKEN as a Worker secret..." -ForegroundColor Cyan
$AdminToken | & $npxPath --yes wrangler@4 secret put RELAY_ADMIN_TOKEN
if ($LASTEXITCODE -ne 0) { throw "wrangler secret put failed. Check your login/API token permissions." }

if (-not $SkipDeploy) {
    Write-Host "==> Deploying Worker + PWA..." -ForegroundColor Cyan
    $ErrorActionPreference = "Continue"
    $deployOut = & $npxPath --yes wrangler@4 deploy 2>&1 | ForEach-Object { "$_" }
    $deployExit = $LASTEXITCODE
    $ErrorActionPreference = $savedPref
    $deployText = $deployOut -join "`n"
    Write-Host $deployText
    if ($deployExit -ne 0) { throw "wrangler deploy failed." }

    if (-not $PublicUrl) {
        $urlMatch = [regex]::Match($deployText, 'https://[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+\.workers\.dev')
        if ($urlMatch.Success) {
            $PublicUrl = $urlMatch.Value.TrimEnd('/')
            Write-Host "==> Discovered public URL: $PublicUrl" -ForegroundColor Cyan
            $urlPattern = '(?m)(^\s*RELAY_PUBLIC_URL\s*=\s*")[^"]*(")'
            $toml = Get-Content $tomlPath -Raw
            $toml = [regex]::Replace($toml, $urlPattern, { param($m) $m.Groups[1].Value + $PublicUrl + $m.Groups[2].Value })
            [System.IO.File]::WriteAllText($tomlPath, $toml, $utf8NoBom)
            Write-Host "==> Redeploying with RELAY_PUBLIC_URL=$PublicUrl ..." -ForegroundColor Cyan
            & $npxPath --yes wrangler@4 deploy
            if ($LASTEXITCODE -ne 0) { throw "Second wrangler deploy failed." }
        } else {
            Write-Host "Could not detect the workers.dev URL. Set [vars] RELAY_PUBLIC_URL in relay/wrangler.toml manually and redeploy." -ForegroundColor Yellow
        }
    }
}

if ($PublicUrl -and -not $SkipShop -and -not $SkipDeploy) {
    Write-Host "==> Checking relay health at $PublicUrl ..." -ForegroundColor Cyan
    try {
        $ping = Invoke-RestMethod -Method Get -Uri ($PublicUrl.TrimEnd('/') + "/api/v1/ping") -TimeoutSec 20
        Write-Host ("    Relay is up: protocol {0}, version {1}" -f $ping.protocol, $ping.version)
    } catch {
        Write-Host "    Could not reach /api/v1/ping yet (new workers.dev URLs can take a minute). $($_.Exception.Message)" -ForegroundColor Yellow
    }

    Write-Host "==> Provisioning first shop '$ShopName'..." -ForegroundColor Cyan
    $headers = @{ Authorization = "Bearer $AdminToken" }
    $body = @{ name = $ShopName } | ConvertTo-Json -Compress
    try {
        $shop = Invoke-RestMethod -Method Post -Uri ($PublicUrl.TrimEnd('/') + "/api/v1/shops") -Headers $headers -ContentType "application/json" -Body $body -TimeoutSec 30
        $credPath = Join-Path $relayDir "shop-credentials.json"
        $shop | ConvertTo-Json -Depth 8 | Set-Content -Path $credPath -Encoding UTF8
        Write-Host ""
        Write-Host "Shop provisioned. Credentials saved to relay/shop-credentials.json (git-ignored - keep private):" -ForegroundColor Green
        Write-Host ("    Shop ID:       {0}" -f $shop.shop.id)
        Write-Host ("    Agent token:   {0}" -f $shop.shop.agentToken)
        Write-Host ("    Intake code:   {0}" -f $shop.shop.intakeCode)
        Write-Host ("    Intake link:   {0}" -f $shop.shop.intakeUrl)
    } catch {
        Write-Host "Could not provision the shop: $($_.Exception.Message)" -ForegroundColor Yellow
        Write-Host "Retry later with: Invoke-RestMethod -Method Post -Uri $PublicUrl/api/v1/shops -Headers @{Authorization='Bearer <admin token>'} -ContentType 'application/json' -Body '{\"name\":\"$ShopName\"}'"
    }
}

Write-Host ""
Write-Host "Next steps:" -ForegroundColor Green
Write-Host "  1. Start the PC agent with relay polling:"
Write-Host "       docstudio-agent-windows-amd64.exe -token <pairing-token> -relay-url $PublicUrl -relay-shop <SHOP_ID> -relay-token <AGENT_TOKEN>"
if (-not $AdminToken) { Write-Host "  2. Store the admin token securely; it is only needed for provisioning shops." }
Write-Host "  3. In the Android app open Settings -> Shop setup -> Online and paste the intake link to pair."
Write-Host "  4. Verify the R2 lifecycle rule (prefix shops/, delete after 1 day) in the dashboard under R2 -> docstudio-relay-files -> Settings -> Object lifecycle rules."
