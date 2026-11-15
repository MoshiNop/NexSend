# Registers "Send with NexSend" in Windows Explorer for files and folders (current user, no admin required for registry)
param(
    [string]$ExecutablePath = "",
    [switch]$ConfigureFirewall
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($ExecutablePath)) {
    $candidates = @(
        "$env:LOCALAPPDATA\NexSend\NexSend.exe",
        "$env:ProgramFiles\NexSend\NexSend.exe",
        "$env:LOCALAPPDATA\NexSend\nexsend-desktop.exe",
        "$env:ProgramFiles\NexSend\nexsend-desktop.exe"
    )
    $ExecutablePath = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
    if ([string]::IsNullOrWhiteSpace($ExecutablePath)) {
        throw "Could not locate NexSend.exe or nexsend-desktop.exe. Pass -ExecutablePath '<full-path-to-exe>'."
    }
} elseif (-not (Test-Path $ExecutablePath)) {
    throw "NexSend executable not found at '$ExecutablePath'."
}

foreach ($targetClass in @("*", "Directory")) {
    $shellKey = "HKCU:\Software\Classes\$targetClass\shell\NexSend"
    $cmdKey = "$shellKey\command"
    New-Item -Path $cmdKey -Force | Out-Null
    Set-ItemProperty -Path $shellKey -Name "(Default)" -Value "Send with NexSend"
    Set-ItemProperty -Path $shellKey -Name "Icon" -Value "`"$ExecutablePath`",0"
    Set-ItemProperty -Path $cmdKey -Name "(Default)" -Value "`"$ExecutablePath`" --send `"%1`""
}

if ($ConfigureFirewall) {
    netsh advfirewall firewall add rule `
        name="NexSend Local Sharing" `
        dir=in action=allow `
        program="$ExecutablePath" `
        enable=yes profile=private
}

Write-Host "NexSend Explorer integration installed for $ExecutablePath"
