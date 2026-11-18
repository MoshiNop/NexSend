# Registers or uninstalls "Send with NexSend" in Windows Explorer for files and folders
# (HKCU per-user registry; no elevation required unless -ConfigureFirewall is passed).
param(
    [string]$ExecutablePath = "",
    [switch]$ConfigureFirewall,
    [switch]$Uninstall
)

$ErrorActionPreference = "Stop"

if ($Uninstall) {
    foreach ($targetClass in @("*", "Directory")) {
        $shellKey = "HKCU:\Software\Classes\$targetClass\shell\NexSend"
        if (Test-Path -LiteralPath $shellKey) {
            Remove-Item -LiteralPath $shellKey -Recurse -Force
        }
    }

    $runKey = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Run"
    if (Test-Path -LiteralPath $runKey) {
        Remove-ItemProperty -LiteralPath $runKey -Name "NexSend" -ErrorAction SilentlyContinue
    }

    if ($ConfigureFirewall) {
        netsh advfirewall firewall delete rule name="NexSend Local Sharing" | Out-Null
        if ($LASTEXITCODE -ne 0) {
            Write-Warning "Could not remove Windows Firewall rule (exit code $LASTEXITCODE). Re-run as Administrator if a rule remains."
        }
    }

    Write-Host "NexSend Explorer context menu integration uninstalled."
    exit 0
}

if ([string]::IsNullOrWhiteSpace($ExecutablePath)) {
    $candidates = @(
        "$env:LOCALAPPDATA\Programs\NexSend\NexSend.exe",
        "$env:LOCALAPPDATA\NexSend\NexSend.exe",
        "$env:ProgramFiles\NexSend\NexSend.exe",
        "${env:ProgramFiles(x86)}\NexSend\NexSend.exe",
        "$env:LOCALAPPDATA\Programs\NexSend\nexsend-desktop.exe",
        "$env:LOCALAPPDATA\NexSend\nexsend-desktop.exe",
        "$env:ProgramFiles\NexSend\nexsend-desktop.exe",
        (Join-Path $PSScriptRoot "NexSend.exe"),
        (Join-Path $PSScriptRoot "nexsend-desktop.exe"),
        (Join-Path $PSScriptRoot "..\..\NexSend.exe"),
        (Join-Path $PSScriptRoot "..\..\nexsend-desktop.exe")
    )
    $matched = $candidates | Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
    if ([string]::IsNullOrWhiteSpace($matched)) {
        throw "Could not locate NexSend.exe or nexsend-desktop.exe (NSIS, MSI, or portable). Pass -ExecutablePath '<full-path-to-exe>'."
    }
    $ExecutablePath = (Resolve-Path -LiteralPath $matched).Path
} else {
    if (-not (Test-Path -LiteralPath $ExecutablePath)) {
        throw "NexSend executable not found at '$ExecutablePath'."
    }
    $ExecutablePath = (Resolve-Path -LiteralPath $ExecutablePath).Path
}

foreach ($targetClass in @("*", "Directory")) {
    $shellKey = "HKCU:\Software\Classes\$targetClass\shell\NexSend"
    $cmdKey = "$shellKey\command"
    New-Item -Path $cmdKey -Force | Out-Null
    Set-ItemProperty -Path $shellKey -Name "(Default)" -Value "Send with NexSend"
    Set-ItemProperty -Path $shellKey -Name "Icon" -Value "`"$ExecutablePath`",0"
    Set-ItemProperty -Path $shellKey -Name "MultiSelectModel" -Value "Player"
    Set-ItemProperty -Path $cmdKey -Name "(Default)" -Value "`"$ExecutablePath`" --send `"%1`""
}

if ($ConfigureFirewall) {
    netsh advfirewall firewall delete rule name="NexSend Local Sharing" *> $null
    netsh advfirewall firewall add rule `
        name="NexSend Local Sharing" `
        dir=in action=allow `
        program="$ExecutablePath" `
        enable=yes profile=private | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to register Windows Firewall rule for NexSend (netsh exit code $LASTEXITCODE). Re-run PowerShell as Administrator when using -ConfigureFirewall."
    }
}

Write-Host "NexSend Explorer integration installed for $ExecutablePath"
