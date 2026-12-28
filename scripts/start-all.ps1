# Starts every service on this machine, in order, each once it is ready; -Stop ends the ones it started.
#   .\scripts\start-all.ps1            build first with .\scripts\build-all.ps1 (-SkipTests for a quick one)
#   .\scripts\start-all.ps1 -Stop
# A service that already runs (from the IDE) is left alone. Settings come from each service's .env.
# Logs: <service>\target\run.log
param([switch]$Stop)

$root = Split-Path $PSScriptRoot -Parent
$services = @(                                     # name, port, most heap; market-data keeps the instrument lists in memory
    @('auth-service', 8081, '256m'), @('broker-service', 8082, '256m'), @('execution-gateway', 8085, '128m'),
    @('market-data-service', 8084, '700m'), @('order-service', 8083, '384m'),
    @('notification-service', 8086, '192m'), @('news-service', 8087, '192m'))

function Test-Port([int]$port) {
    $client = New-Object Net.Sockets.TcpClient
    try { $client.Connect('localhost', $port); $true } catch { $false } finally { $client.Dispose() }
}

if ($Stop) {
    foreach ($service in $services) {
        $file = Join-Path $root "$($service[0])\target\run.pid"
        if (-not (Test-Path $file)) { continue }
        $running = Get-Process -Id (Get-Content $file) -ErrorAction SilentlyContinue
        if ($running -and $running.ProcessName -like 'java*') { Stop-Process -InputObject $running; "$($service[0]) stopped" }
        Remove-Item $file
    }
    exit 0
}

if (-not (Test-Port 5432)) { Write-Error 'PostgreSQL is not running on port 5432.'; exit 1 }
if (-not (Test-Port 6379) -and (Get-Command wsl -ErrorAction SilentlyContinue)) {
    # Redis in WSL ends when no WSL program is open: this one keeps it.
    Start-Process wsl -ArgumentList '-e', 'sleep', 'infinity' -WindowStyle Hidden
    for ($i = 0; $i -lt 20 -and -not (Test-Port 6379); $i++) { Start-Sleep 1 }
}
if (-not (Test-Port 6379)) { Write-Error 'Redis is not running on port 6379.'; exit 1 }

$failed = 0
foreach ($service in $services) {
    $name, $port, $heap = $service
    $folder = Join-Path $root $name
    if (Test-Port $port) { "$name already runs on $port (restart it to read changed settings)"; continue }
    $jar = Get-ChildItem "$folder\target\$name-*.jar" -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $jar) { "$name has no build: run scripts\build-all.ps1"; $failed++; continue }
    $java = Start-Process java -WorkingDirectory $folder -WindowStyle Hidden -PassThru `
        -ArgumentList "-Xmx$heap", '-XX:+UseSerialGC', '-jar', "target\$($jar.Name)" `
        -RedirectStandardOutput "$folder\target\run.log" -RedirectStandardError "$folder\target\run-errors.log"
    Set-Content "$folder\target\run.pid" $java.Id
    $ready = $false
    for ($i = 0; $i -lt 90 -and -not $ready -and -not $java.HasExited; $i++) {
        Start-Sleep 1
        try { $ready = (Invoke-WebRequest "http://localhost:$port/actuator/health/readiness" -UseBasicParsing -TimeoutSec 5).StatusCode -eq 200 } catch { }
    }
    if ($ready) { "$name ready on $port" } else { "$name did not start: see $name\target\run.log"; $failed++ }
}
exit $failed
