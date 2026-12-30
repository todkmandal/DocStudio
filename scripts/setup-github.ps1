<#
.SYNOPSIS
  One-time GitHub repository bootstrap + first push for DocStudio.

.DESCRIPTION
  Creates the repository via the GitHub REST API, initialises git (if needed),
  commits the current workspace and pushes it to origin/main. The token is only
  used for the push URL and is not written into .git/config.

  Create a fine-grained or classic PAT with repo/workflow scope first:
    https://github.com/settings/tokens

.EXAMPLE
  $env:GITHUB_TOKEN = "ghp_..."
  .\scripts\setup-github.ps1

.EXAMPLE
  $env:GITHUB_TOKEN = "ghp_..."
  .\scripts\setup-github.ps1 -Owner todkmandal -Repo DocStudio -Private
#>
[CmdletBinding()]
param(
    [string]$Token = $(if ($env:GITHUB_TOKEN) { $env:GITHUB_TOKEN } else { $env:GH_TOKEN }),
    [string]$Owner = "todkmandal",
    [string]$Repo = "DocStudio",
    [string]$Branch = "main",
    [string]$CommitMessage = "chore: DocStudio app, PC agent and Cloudflare relay",
    [switch]$Private,
    [switch]$SkipCreateRepo
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$git = Get-Command git -ErrorAction SilentlyContinue
if (-not $git) { throw "git was not found on PATH. Install Git for Windows first." }
if (-not $Token) { throw "No GitHub token. Set `$env:GITHUB_TOKEN (PAT with repo + workflow scope) and re-run." }

$headers = @{
    Authorization          = "Bearer $Token"
    Accept                 = "application/vnd.github+json"
    "X-GitHub-Api-Version" = "2022-11-28"
    "User-Agent"           = "DocStudio-setup"
}

if (-not $SkipCreateRepo) {
    Write-Host "==> Ensuring GitHub repository $Owner/$Repo exists..." -ForegroundColor Cyan
    try {
        $existing = Invoke-RestMethod -Method Get -Uri "https://api.github.com/repos/$Owner/$Repo" -Headers $headers -TimeoutSec 30
        Write-Host "    Repository already exists: $($existing.html_url)"
    } catch {
        $status = $null
        if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
        if ($status -eq 404) {
            $payload = @{
                name        = $Repo
                description = "DocStudio - photo/document editing and accurate printing for cyber cafes and CSC shops"
                private     = [bool]$Private
                has_issues  = $true
                auto_init   = $false
            } | ConvertTo-Json -Compress
            $created = Invoke-RestMethod -Method Post -Uri "https://api.github.com/user/repos" -Headers $headers -ContentType "application/json" -Body $payload -TimeoutSec 30
            Write-Host "    Created $($created.html_url)" -ForegroundColor Green
        } else {
            throw "GitHub API returned $status while checking $Owner/$Repo. Check the token and owner. $($_.Exception.Message)"
        }
    }
}

Set-Location $root
# PowerShell 5.1 turns native stderr (e.g. git's CRLF warnings) into a
# terminating error when ErrorActionPreference is Stop. Keep it at Continue
# for git and check $LASTEXITCODE explicitly instead.
$ErrorActionPreference = "Continue"
if (-not (Test-Path (Join-Path $root ".git"))) {
    Write-Host "==> Initialising git repository on branch $Branch..." -ForegroundColor Cyan
    git init | Out-Null
    git checkout -b $Branch *> $null
    if ($LASTEXITCODE -ne 0) { git branch -M $Branch | Out-Null }
}
git symbolic-ref HEAD "refs/heads/$Branch" *> $null
git config user.name "DocStudio"
git config user.email "$Owner@users.noreply.github.com"

Write-Host "==> Staging and committing workspace..." -ForegroundColor Cyan
git add -A
if ($LASTEXITCODE -ne 0) { throw "git add failed." }
$staged = git diff --cached --name-only
if ($staged) {
    git commit -m $CommitMessage | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "git commit failed." }
} else {
    Write-Host "    Nothing new to commit."
}

Write-Host "==> Pushing $Branch to https://github.com/$Owner/$Repo ..." -ForegroundColor Cyan
$remotes = @(git remote)
if ($remotes -contains "origin") {
    git remote remove origin | Out-Null
}
git remote add origin "https://github.com/$Owner/$Repo.git"
if ($LASTEXITCODE -ne 0) { throw "git remote add failed." }
$pushUrl = "https://x-access-token:$Token@github.com/$Owner/$Repo.git"
git push $pushUrl "HEAD:$Branch" --force-with-lease
if ($LASTEXITCODE -ne 0) {
    # First push has no remote tracking ref, so retry as a plain push.
    git push $pushUrl "HEAD:$Branch"
    if ($LASTEXITCODE -ne 0) { throw "git push failed. Check that the token has repo + workflow scopes." }
}
git branch "--set-upstream-to=origin/$Branch" $Branch *> $null

$ErrorActionPreference = "Stop"

Write-Host ""
Write-Host "Pushed to https://github.com/$Owner/$Repo" -ForegroundColor Green
Write-Host ""
Write-Host "Next one-time steps (GitHub UI -> Settings -> Secrets and variables -> Actions):" -ForegroundColor Cyan
Write-Host "  Secrets:"
Write-Host "    CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID, CLOUDFLARE_KV_NAMESPACE_ID, RELAY_ADMIN_TOKEN"
Write-Host "    (optional) ANDROID_KEYSTORE_BASE64, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD"
Write-Host "  Variables:"
Write-Host "    RELAY_PUBLIC_URL = https://<your-worker>.<subdomain>.workers.dev"
Write-Host ""
Write-Host "Then create a release (builds APK + Windows/Linux PC agent + updates version.json):"
Write-Host "  git tag v0.3.0"
Write-Host "  git push origin v0.3.0"
Write-Host ""
Write-Host "Or run the Release workflow manually from the Actions tab (workflow_dispatch)."
Write-Host "If gh CLI is installed, secrets can also be set with: gh secret set NAME"
