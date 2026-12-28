# Builds every backend module (Windows PowerShell): first the shared libraries, installed to ~/.m2 in this
# order, then the services, each to a runnable jar in <service>\target\.
#
# Usage: .\scripts\build-all.ps1 [-SkipTests]
param([switch]$SkipTests)
# Success is judged by Maven's exit code: tools print harmless warnings on stderr,
# which Windows PowerShell 5.1 would otherwise turn into errors.
$ErrorActionPreference = 'Continue'

$libraries = 'common-cache-infrastructure', 'algotrade-security-starter', 'algotrade-email-starter'
$services = 'auth-service', 'broker-service', 'order-service', 'market-data-service', 'execution-gateway', 'notification-service', 'news-service'

$root = Split-Path -Parent $PSScriptRoot
$mvnArgs = @('-q')
if ($SkipTests) { $mvnArgs += '-DskipTests' }

function Invoke-Build([string]$module, [string]$goal) {
    Write-Host ""
    Write-Host "==> $module ($goal)"
    $wrapper = "$root\$module\mvnw.cmd"
    if (-not (Test-Path $wrapper)) { $wrapper = "$root\auth-service\mvnw.cmd" }   # common-cache has no wrapper of its own
    & $wrapper @mvnArgs -f "$root\$module\pom.xml" $goal
    if ($LASTEXITCODE -ne 0) { throw "$module failed (exit $LASTEXITCODE)" }
}

foreach ($module in $libraries) { Invoke-Build $module 'install' }
foreach ($module in $services) { Invoke-Build $module 'package' }

Write-Host ""
Write-Host "Done. Jars:"
foreach ($module in $services) { Get-ChildItem "$root\$module\target\*.jar" | ForEach-Object { $_.FullName } }
