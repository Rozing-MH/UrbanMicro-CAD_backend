param([switch]$Stop, [switch]$NoOpen)

# Windows PowerShell 5.1 and PowerShell 7. Keep credentials out of the launcher.
$ErrorActionPreference = 'Stop'
$backend = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$root = Split-Path $backend -Parent
$frontend = Join-Path $root 'Frontend'
$runtime = Join-Path $root '.local\cloud'
$page = 'http://127.0.0.1:5177/login'
$health = 'http://127.0.0.1:58439/actuator/health'

function Test-CloudService([string]$Service) {
    try {
        if ($Service -eq 'api') {
            $r = Invoke-RestMethod -Uri $health -UseBasicParsing -TimeoutSec 6
            return ($r.status -eq 'UP' -and $r.components.cloudDatabase.status -eq 'UP')
        }
        $r = Invoke-WebRequest -Uri $page -UseBasicParsing -TimeoutSec 4
        return ($r.Headers['X-UrbanMicro-Dev'] -eq 'cloud' -and $r.Content.Contains('id="app"'))
    } catch { return $false }
}

function Stop-CloudService([string]$Service) {
    $file = Join-Path $runtime "$Service.json"
    if (!(Test-Path -LiteralPath $file)) { return }
    $record = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json
    $process = Get-Process -Id $record.id -ErrorAction SilentlyContinue
    if ($process -and $process.ProcessName -eq $record.name -and
        $process.StartTime.ToUniversalTime().Ticks.ToString() -eq $record.started) {
        Stop-Process -InputObject $process
        if (!$process.WaitForExit(8000)) { throw "$Service did not exit" }
        Write-Host "Stopped $Service"
    }
    Remove-Item -LiteralPath $file
}

function Start-CloudService([string]$Service, [string]$Exe, [string[]]$Arguments, [string]$Directory) {
    $port = if ($Service -eq 'api') { 58439 } else { 5177 }
    if (Test-CloudService $Service) {
        Write-Host "Reusing $Service on $port"
        return
    }
    if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
        throw "Port $port is occupied or cloud health failed. Check the running service."
    }
    if ($Service -eq 'api') {
        Write-Host 'Building the current backend...'
        Push-Location $backend
        try {
            & mvn.cmd -o -q '-DskipTests' package *> "$runtime\build.log"
            if ($LASTEXITCODE) { throw "Maven failed. See $runtime\build.log" }
            $jars = @(Get-ChildItem -Path 'target\urbanmicro-cad-backend-*.jar' -File)
            if ($jars.Count -ne 1) { throw 'Expected one backend JAR. Check Backend\target.' }
            Copy-Item -LiteralPath $jars[0].FullName -Destination "$runtime\cloud.jar" -Force
        } finally { Pop-Location }
    }
    $process = Start-Process -FilePath $Exe -ArgumentList $Arguments -WorkingDirectory $Directory -WindowStyle Hidden -PassThru -RedirectStandardOutput "$runtime\$Service.log" -RedirectStandardError "$runtime\$Service.err"
    try {
        @{id=$process.Id; name=$process.ProcessName; started=$process.StartTime.ToUniversalTime().Ticks.ToString()} |
            ConvertTo-Json | Set-Content -LiteralPath "$runtime\$Service.json" -Encoding ASCII
        $deadline = [DateTime]::UtcNow.AddSeconds(60)
        while (!$process.HasExited -and [DateTime]::UtcNow -lt $deadline) {
            Start-Sleep -Milliseconds 500
            if ((Test-CloudService $Service) -and !$process.HasExited) {
                Write-Host "$Service ready on $port"
                return
            }
        }
        throw "$Service failed to start. See $runtime\$Service.log and $Service.err"
    } catch {
        if (!$process.HasExited) { Stop-Process -InputObject $process }
        throw
    }
}

if (!(Test-Path -LiteralPath $runtime -PathType Container)) { throw 'Missing .local\cloud. No local database fallback.' }
$mutex = New-Object System.Threading.Mutex($false, 'Local\UrbanMicroCadCloudDev')
$locked = $false
try {
    try { $locked = $mutex.WaitOne(0) } catch [System.Threading.AbandonedMutexException] { $locked = $true }
    if (!$locked) { Write-Host 'Cloud launcher is already busy.'; return }
    if ($Stop) {
        Stop-CloudService 'web'
        Stop-CloudService 'api'
        return
    }
    foreach ($item in @("$runtime\root.crt","$runtime\connection.dpapi","$frontend\node_modules\vite\bin\vite.js")) {
        if (!(Test-Path -LiteralPath $item -PathType Leaf)) { throw "Missing $item" }
    }
    Start-CloudService 'api' 'java.exe' @('-jar', ('"' + $runtime + '\cloud.jar"'), '--spring.profiles.active=cloud') $backend
    Start-CloudService 'web' 'node.exe' @('node_modules\vite\bin\vite.js') $frontend
    Write-Host "Cloud database ready: $page"
    if (!$NoOpen) { Start-Process -FilePath $page -WindowStyle Normal }
} finally {
    if ($locked) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}
