param([switch]$ShowToken)
$ErrorActionPreference = "Stop"

# Start ORBIT backend and the read-only AMarkets MT5 bridge.
# One API token is created per Windows user and reused across every restart.
if (-not (Get-Command py -ErrorAction SilentlyContinue)) {
    throw "Python Launcher (py) is missing. Install 64-bit Python 3.11 and enable the Python Launcher."
}
$pythonVersion = & py -3.11 --version 2>&1
if ($LASTEXITCODE -ne 0) { throw "Python 3.11 was not found. Install 64-bit Python 3.11 because MetaTrader5 requires it." }

$root = Split-Path -Parent $PSScriptRoot
$backendDir = Join-Path $root "backend"
$bridgeDir = $PSScriptRoot
$venvDir = Join-Path $bridgeDir ".venv"
$python = Join-Path $venvDir "Scripts\python.exe"
Write-Host "Using $pythonVersion"
if (-not (Test-Path $python)) {
    & py -3.11 -m venv $venvDir
    if ($LASTEXITCODE -ne 0) { throw "Could not create the local Python environment." }
}

# Repair an incomplete virtual environment before attempting dependency installs.
# This does not touch the persistent API token stored under LOCALAPPDATA.
& $python -m pip --version 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    Write-Warning "The local Python environment has no working pip. Repairing it..."
    & $python -m ensurepip --upgrade
    if ($LASTEXITCODE -ne 0) {
        Write-Warning "ensurepip could not repair this environment. Recreating only the project's .venv..."
        if (Test-Path $venvDir) { Remove-Item -Path $venvDir -Recurse -Force }
        & py -3.11 -m venv $venvDir
        if ($LASTEXITCODE -ne 0) { throw "Could not recreate the local Python environment." }
        & $python -m ensurepip --upgrade
        if ($LASTEXITCODE -ne 0) { throw "Python could not bootstrap pip. Repair/reinstall 64-bit Python 3.11 with pip enabled, then run this launcher again." }
    }
}
& $python -m pip install --upgrade pip
if ($LASTEXITCODE -ne 0) { throw "Could not prepare pip in the local Python environment." }

Write-Host "Installing/checking ORBIT backend dependencies..."
& $python -m pip install -r (Join-Path $backendDir "requirements.txt")
if ($LASTEXITCODE -ne 0) { throw "Backend dependency installation failed." }
Write-Host "Installing/checking MT5 bridge dependencies..."
& $python -m pip install -r (Join-Path $bridgeDir "requirements.txt")
if ($LASTEXITCODE -ne 0) { throw "MT5 bridge dependency installation failed." }

# Never launch a second backend with a different token on the same port.
$listener = Get-NetTCPConnection -LocalPort 8000 -State Listen -ErrorAction SilentlyContinue
if ($listener) {
    try {
        $health = Invoke-RestMethod -Uri "http://127.0.0.1:8000/health" -TimeoutSec 3
        if ($health.app -ne "ORBIT TRADE AI") { throw "Port 8000 is occupied by a different service. Stop it before continuing." }
        throw "An ORBIT backend is already running. Stop it before rerunning this launcher."
    } catch {
        if ($_.Exception.Message -like "Port 8000 is occupied*" -or $_.Exception.Message -like "An ORBIT backend is already running*") { throw }
        throw "Port 8000 has a listener but its service could not be verified. Stop it before continuing."
    }
}

# Keep the token outside the project and restrict access to this Windows account.
$orbitStateDir = Join-Path $env:LOCALAPPDATA "ORBIT-TRADE-AI"
$tokenPath = Join-Path $orbitStateDir "api_token.txt"
if (-not (Test-Path $orbitStateDir)) { New-Item -ItemType Directory -Path $orbitStateDir -Force | Out-Null }
$currentSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$directoryGrant = "*{0}:(OI)(CI)F" -f $currentSid
& icacls.exe $orbitStateDir /inheritance:r /grant:r $directoryGrant | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not secure the ORBIT token directory permissions." }

$apiToken = ""
$createdNewToken = $false
if (Test-Path $tokenPath) {
    $apiToken = (Get-Content -Path $tokenPath -Raw -ErrorAction Stop).Trim()
    if ($apiToken -notmatch '^[0-9a-f]{64}$') {
        throw "The saved ORBIT API token file exists but is invalid. It was NOT replaced. Restore the original file or explicitly recover the token before continuing."
    }
    $fileGrant = "*{0}:F" -f $currentSid
    & icacls.exe $tokenPath /inheritance:r /grant:r $fileGrant | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Could not secure the saved ORBIT API token permissions." }
    Write-Host "Reusing the saved ORBIT API token. It will not change on restart."
} else {
    $tokenBytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($tokenBytes) } finally { $rng.Dispose() }
    $apiToken = ([BitConverter]::ToString($tokenBytes)).Replace("-", "").ToLowerInvariant()
    $temporaryTokenPath = Join-Path $orbitStateDir "api_token.$PID.tmp"
    Set-Content -Path $temporaryTokenPath -Value $apiToken -NoNewline -Encoding ascii
    $fileGrant = "*{0}:F" -f $currentSid
    & icacls.exe $temporaryTokenPath /inheritance:r /grant:r $fileGrant | Out-Null
    if ($LASTEXITCODE -ne 0) {
        Remove-Item -Path $temporaryTokenPath -Force -ErrorAction SilentlyContinue
        throw "Could not secure the newly generated ORBIT API token."
    }
    Move-Item -Path $temporaryTokenPath -Destination $tokenPath
    $createdNewToken = $true
    Write-Host "Created and securely saved the first ORBIT API token for this Windows user."
}


$env:MARKET_DATA_MODE = "amarkets_mt5"
$env:ORBIT_ENV = "development"
$env:ORBIT_API_TOKEN = $apiToken
$env:ORBIT_BACKEND_URL = "http://127.0.0.1:8000"

Write-Host "Starting the authenticated ORBIT backend (single worker)..."
Start-Process -FilePath $python -ArgumentList @("-m","uvicorn","app.main:app","--host","0.0.0.0","--port","8000") -WorkingDirectory $backendDir
$healthy = $false
for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Seconds 1
    try {
        $health = Invoke-RestMethod -Uri "http://127.0.0.1:8000/health" -TimeoutSec 2
        if ($health.app -eq "ORBIT TRADE AI" -and $health.auth_required -eq $true -and $health.market_data_mode -eq "AMARKETS_MT5") { $healthy = $true; break }
    } catch { }
}
if (-not $healthy) { throw "Authenticated backend did not become healthy. Check the backend console and port 8000." }

Write-Host "Starting the read-only AMarkets MT5 bridge..."
Start-Process -FilePath $python -ArgumentList @("run_bridge.py") -WorkingDirectory $bridgeDir
Write-Host ""
Write-Host "ORBIT backend health: http://127.0.0.1:8000/health"
Write-Host "API docs:              http://127.0.0.1:8000/docs"
Write-Host "Backend mode:          $($health.market_data_mode)"
Write-Host ""
Write-Host "Saved API token is reused automatically; enter it in the Android app only once."
Write-Host "For Android on this same trusted Wi-Fi, set the app server URL to:"
Get-NetIPAddress -AddressFamily IPv4 |
    Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" -and $_.PrefixOrigin -ne "WellKnown" } |
    Select-Object -ExpandProperty IPAddress -Unique |
    ForEach-Object { Write-Host "  http://$($_):8000" }
Write-Host ""
Write-Warning "Use only a trusted private Wi-Fi. HTTP does not encrypt traffic; do not use public Wi-Fi or expose port 8000 to the internet."
Write-Host "The MT5 terminal must be installed, open, logged in to AMarkets, and connected."
Write-Host "The bridge is read-only; it does not place or modify trades."

Write-Host ""
Write-Host "============================================================"
Write-Host " YOUR ORBIT API TOKEN (unchanged across restarts)"
Write-Host " Copy the 64-character value below into the Android app:"
Write-Host $apiToken
Write-Host "============================================================"
Write-Host ""
