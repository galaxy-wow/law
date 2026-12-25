#requires -Version 5.1
# DeepSeek configuration is read by the backend, never passed as command arguments.
[CmdletBinding()]
param(
    [string]$Model,
    [switch]$AccountsOnly,
    [string]$Serial = $env:ANDROID_SERIAL,
    [switch]$Install,
    [string]$Avd,
    [switch]$NoAdb
)
$ErrorActionPreference = 'Stop'

function Test-MingluPython {
    param([string]$Program, [string[]]$Options)
    $ErrorActionPreference = 'Continue'
    & $Program @Options -c 'import sys; sys.exit(0 if (3,11) <= sys.version_info[:2] <= (3,13) else 1)' *> $null
    return ($LASTEXITCODE -eq 0)
}

function Initialize-MingluPython {
    param([string]$Python)
    if (-not (Test-Path -LiteralPath $Python -PathType Leaf)) {
        if (Test-Path -LiteralPath '.venv02') {
            throw 'backend\.venv02 exists but is not a Windows venv. Move it aside and rerun.'
        }
        $launcher = Get-Command py.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        $program = $null
        $options = @()
        $portable = Get-ChildItem "$base\.check\py\cpython-3.12*\python.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($portable) { $program = $portable.FullName }
        if (!$program -and $launcher) {
            foreach ($version in @('-3.12', '-3.11')) {
                if (Test-MingluPython $launcher.Source @($version)) {
                    $program = $launcher.Source
                    $options = @($version)
                    break
                }
            }
        }
        if (-not $program) {
            $exe = Get-Command python.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($exe -and (Test-MingluPython $exe.Source @())) { $program = $exe.Source }
        }
        if (-not $program) {
            throw 'Install Python 3.12 with the Windows py launcher, reopen PowerShell and retry.'
        }
        Write-Host 'Creating backend\.venv02 ...'
        & $program @options -m venv .venv02
        if ($LASTEXITCODE -ne 0) { throw 'Failed to create backend\.venv02.' }
    }
    if (-not (Test-MingluPython $Python @())) {
        throw 'This backend\.venv02 is unusable. Move it aside, install Python 3.12 and retry.'
    }
    $pyVersion = & $Python -c 'import sys;print(sys.version.split()[0])'
    $mark = '.venv02\.minglu-deps'
    $fingerprint = $pyVersion + '-' + [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash([IO.File]::ReadAllBytes((Resolve-Path requirements.txt).Path))).Replace('-', '')
    if ((Test-Path -LiteralPath $mark) -and ((Get-Content -LiteralPath $mark -Raw).Trim() -eq $fingerprint)) {
        & $Python -m pip check *> $null
        if ($LASTEXITCODE -eq 0) { return }
    }
    Write-Host 'Installing backend dependencies. First run needs access to Python packages ...'
    & $Python -m pip install --disable-pip-version-check --no-input -r requirements.txt *> $null
    if ($LASTEXITCODE -ne 0) { throw 'Install failed. Check your Python package index and network, then retry.' }
    & $Python -m pip check *> $null
    if ($LASTEXITCODE -ne 0) { throw 'Dependency conflict. Check backend\.venv02 with python -m pip check.' }
    Set-Content -LiteralPath $mark -Encoding Ascii -Value $fingerprint
}

function Connect-MingluDevice {
    $sdk = @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT,"$env:LOCALAPPDATA\Android\Sdk","E:\program\Android\SDK") |
        Where-Object { $_ -and (Test-Path -LiteralPath "$_\platform-tools\adb.exe") } | Select-Object -First 1
    if (-not $sdk) { throw 'Set ANDROID_HOME to your Android SDK directory.' }
    $adb = "$sdk\platform-tools\adb.exe"
    $emu = "$sdk\emulator\emulator.exe"
    $target = if ($Serial) { $Serial } else { 'emulator-5580' }
    if (!$Serial) {
        $connected = @(& $adb devices | Where-Object {$_ -match '^\S+\s+device$'} | ForEach-Object { ($_ -split '\s+')[0] })
        if ($connected.Count -eq 1) { $target = $connected[0] }
        elseif ($connected.Count -gt 1 -and $connected -notcontains $target) { throw 'Select a device with -Serial.' }
    }
    if ($target -notmatch '^[\w.:-]+$') { throw 'Check device serial.' }
    $list = & $adb devices
    if (-not ($list -match ('^'+[regex]::Escape($target)+'\s+device$'))) {
        if ($target -ne 'emulator-5580') { throw 'Requested device is not ready.' }
        if (Test-Path "$base\.check\avd\Minglu.ini") { $env:ANDROID_AVD_HOME = "$base\.check\avd" }
        $avds = @(& $emu -list-avds)
        if (!$Avd) { if ($avds -contains 'Minglu') { $Avd = 'Minglu' } elseif ($avds.Count -eq 1) { $Avd = $avds[0] } }
        if (!$Avd -or $Avd -notmatch '^[\w.-]+$' -or $avds -notcontains $Avd) { throw 'Create an AVD in Android Studio or pass -Avd NAME.' }
        $launched = Start-Process -PassThru -FilePath $emu -ArgumentList "-avd $Avd -port 5580 -no-snapshot -no-boot-anim -memory 4096 -cores 4 -gpu host" -WindowStyle Normal
    }
    $ready = $false
    for ($i=0; $i -lt 150; $i++) {
        if ((& $adb devices) -match ('^'+[regex]::Escape($target)+'\s+device$')) {
            if ((& $adb -s $target shell getprop sys.boot_completed) -eq '1') { $ready = $true; break }
        }
        Start-Sleep 1
    }
    if (!$ready) { throw 'Android boot timeout.' }
    & $adb -s $target reverse tcp:8000 tcp:8000
    if ($LASTEXITCODE) { throw 'ADB reverse failed.' }
    if ($launched) {
        $boot = (& $adb -s $target shell cat /proc/sys/kernel/random/boot_id).Trim()
        if ($boot -match '^[0-9a-f-]{36}$') { Set-Content -Encoding ASCII "$run\owned-avd.txt" $boot }
    }
    $apk = "$base\android\app\build\outputs\apk\debug\app-debug.apk"
    if (!(Test-Path "$base\android\gradlew.bat")) { $apk = "$PSScriptRoot\minglu-0.2.1-preview.apk" }
    else {
        $env:ANDROID_HOME = $sdk
        $env:GRADLE_OPTS += ' "-Dhttp.nonProxyHosts=localhost|127.*|dl.google.com|repo.maven.apache.org|plugins.gradle.org|maven.aliyun.com"'
        $rebuild = !(Test-Path $apk)
        if (!$rebuild) {
            $when = (Get-Item $apk).LastWriteTime
            $rebuild = [bool](Get-ChildItem "$base\android" -Recurse -File -Include *.gradle,*.kt,*.xml,*.properties,*.java |
                Where-Object { $_.FullName -notmatch '\\(build|\.gradle|\.idea|liveTest|test|androidTest)\\' -and $_.LastWriteTime -gt $when } | Select-Object -First 1)
            $metadata = Join-Path (Split-Path $apk) 'output-metadata.json'
            if (!(Test-Path $metadata) -or !(Select-String -Path $metadata -Pattern 'com\.minglu\.assistant\.preview' -Quiet)) { $rebuild = $true }
        }
        if ($rebuild) {
            Push-Location "$base\android"
            try {
                & .\gradlew.bat --no-daemon -PmingluSeparate=true :app:assembleDebug
                if ($LASTEXITCODE) { throw 'Preview build failed.' }
            } finally { Pop-Location }
        }
    }
    if (!(Test-Path $apk)) { throw 'Missing preview APK.' }
    $package = 'com.minglu.assistant.preview'
    $hash = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash([IO.File]::ReadAllBytes($apk))).Replace('-', '').ToLowerInvariant()
    $installed = @(& $adb -s $target shell pm path $package | Where-Object {$_ -match '^package:'})
    $current = ''
    if ($installed.Count -gt 0 -and $installed[0] -match '^package:(/data/app/[A-Za-z0-9_./=~-]+/base.apk)$') {
        $current = (& $adb -s $target shell sha256sum $Matches[1]) -split '\s+' | Select-Object -First 1
    }
    if ($Install -or $hash -ne $current) {
        & $adb -s $target install -r $apk
        if ($LASTEXITCODE) { throw 'Install failed. Existing data was not removed.' }
    }
    & $adb -s $target shell am start -W -n "$package/com.minglu.assistant.MainActivity"
    if ($LASTEXITCODE) { throw 'Could not open preview.' }
}

$base = $PSScriptRoot
if ((Split-Path $base -Leaf) -eq 'release_0.2.1' -and (Test-Path "$base\..\backend\scripts\local_server.py")) {
    $base = (Resolve-Path "$base\..").Path
}
$run = Join-Path $base '.run'
[IO.Directory]::CreateDirectory($run) | Out-Null
$env:PYTHONUTF8 = '1'
Push-Location "$base\backend"
try {
    $python = "$base\backend\.venv02\Scripts\python.exe"
    Initialize-MingluPython $python
    if ($Model) {
        if ($Model -notin @("deepseek-flash","deepseek-v4-pro")) { throw "Unsupported DeepSeek model" }
        $env:MINGLU_MODEL = $Model
    }
    if ($AccountsOnly) { $env:MINGLU_ACCOUNTS_ONLY = '1' }
    function Get-MingluHealth {
        $req = [Net.WebRequest]::Create('http://127.0.0.1:8000/health')
        $req.Proxy = $null
        $req.AllowAutoRedirect = $false
        $req.Timeout = 1500
        try {
            $resp = $req.GetResponse()
            try { return (ConvertFrom-Json ([IO.StreamReader]::new($resp.GetResponseStream()).ReadToEnd())) }
            finally { $resp.Dispose() }
        } catch { return $null }
    }
    $health = Get-MingluHealth
    if (!$health) {
        Start-Process -FilePath $python -WorkingDirectory "$base\backend" -ArgumentList '-m scripts.local_server' -WindowStyle Hidden -RedirectStandardError "$run\server.log"
        for ($i=0; $i -lt 40; $i++) {
            Start-Sleep -Milliseconds 500
            $health = Get-MingluHealth
            if ($health) { break }
        }
    }
    if (!$health -or $health.version -ne '0.2.1' -or $health.status -ne 'ok' -or !$health.database -or
        !$health.accounts -or $health.vendor -ne 'DeepSeek' -or !(Test-Path "$run\backend.pid")) {
        throw 'Check port 8000 or stop the previous project instance.'
    }
    if (!$health.configured) { Write-Warning 'AI unavailable. Check backend\.env and restart. Accounts remain available.' }
    if (($Model -and $Model -ne $health.model) -or ($AccountsOnly -and $health.configured)) { throw 'Stop Minglu before changing settings.' }
    Write-Host "Minglu http://127.0.0.1:8000  Accounts OK  DeepSeek $($health.model) configured=$($health.configured)"
    if (!$NoAdb) { Connect-MingluDevice }
} finally { Pop-Location }
