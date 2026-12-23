# Builds every backend module in dependency order (Windows PowerShell):
#   1. common-cache-infrastructure  -> installed to ~/.m2
#   2. algotrade-security-starter   -> installed to ~/.m2
#   3. algotrade-email-starter      -> installed to ~/.m2
#   4. auth-service, broker-service, order-service, market-data-service -> runnable jars in <service>\target\
#
# Usage: .\scripts\build-all.ps1 [-SkipTests]
param([switch]$SkipTests)
# Success is judged by Maven's exit code: tools print harmless warnings on stderr,
# which Windows PowerShell 5.1 would otherwise turn into errors.
$ErrorActionPreference = 'Continue'

$root = Split-Path -Parent $PSScriptRoot
$mvnArgs = @('-q')
if ($SkipTests) { $mvnArgs += '-DskipTests' }

function Invoke-Module([string]$title, [string]$wrapper, [string]$pom, [string]$goal) {
    Write-Host ""
    Write-Host "==> $title"
    & $wrapper @mvnArgs -f $pom $goal
    if ($LASTEXITCODE -ne 0) { throw "$title failed (exit $LASTEXITCODE)" }
}

# common-cache has no wrapper of its own; reuse auth-service's
Invoke-Module 'common-cache-infrastructure (install)' "$root\auth-service\mvnw.cmd" "$root\common-cache-infrastructure\pom.xml" 'install'
Invoke-Module 'algotrade-security-starter (install)' "$root\algotrade-security-starter\mvnw.cmd" "$root\algotrade-security-starter\pom.xml" 'install'
Invoke-Module 'algotrade-email-starter (install)' "$root\algotrade-email-starter\mvnw.cmd" "$root\algotrade-email-starter\pom.xml" 'install'
Invoke-Module 'auth-service (package)' "$root\auth-service\mvnw.cmd" "$root\auth-service\pom.xml" 'package'
Invoke-Module 'broker-service (package)' "$root\broker-service\mvnw.cmd" "$root\broker-service\pom.xml" 'package'
Invoke-Module 'order-service (package)' "$root\order-service\mvnw.cmd" "$root\order-service\pom.xml" 'package'
Invoke-Module 'market-data-service (package)' "$root\market-data-service\mvnw.cmd" "$root\market-data-service\pom.xml" 'package'
Write-Host ""
Write-Host "Done. Jars:"
Get-ChildItem "$root\auth-service\target\*.jar", "$root\broker-service\target\*.jar", "$root\order-service\target\*.jar", "$root\market-data-service\target\*.jar" | ForEach-Object { $_.FullName }
