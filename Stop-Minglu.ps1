#requires -Version 5.1
param([switch]$KeepEmulator)
$ErrorActionPreference = 'Stop'
$base = $PSScriptRoot
if ((Split-Path $base -Leaf) -eq 'release_0.2.1' -and (Test-Path "$base\..\backend\scripts\local_server.py")) {
    $base = (Resolve-Path "$base\..").Path
}
$run = "$base\.run"
if (Test-Path "$run\backend.pid") {
    $number = [int](Get-Content "$run\backend.pid" -Raw)
    $p = Get-CimInstance Win32_Process -Filter "ProcessId=$number"
    if ($p -and $p.Name -eq 'python.exe' -and $p.CommandLine -match ' -m scripts\.local_server') {
        Set-Content "$run\stop-$number" -Value 'stop'
        Wait-Process -Id $number -Timeout 25 -ErrorAction SilentlyContinue
        if (Get-Process -Id $number -ErrorAction SilentlyContinue) { throw 'Backend is still shutting down.' }
        Write-Host 'Minglu backend stopped.'
    }
}
if (!$KeepEmulator -and (Test-Path "$run\owned-avd.txt")) {
    $sdk = @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT,"$env:LOCALAPPDATA\Android\Sdk","E:\program\Android\SDK") |
        Where-Object { $_ -and (Test-Path -LiteralPath "$_\platform-tools\adb.exe") } | Select-Object -First 1
    if ($sdk) {
        $adb = "$sdk\platform-tools\adb.exe"
        if (((& $adb devices) -match '^emulator-5580\s+device$') -and ((& $adb -s emulator-5580 shell cat /proc/sys/kernel/random/boot_id).Trim() -eq (Get-Content "$run\owned-avd.txt" -Raw).Trim())) {
            & $adb -s emulator-5580 emu kill
        }
    }
}
