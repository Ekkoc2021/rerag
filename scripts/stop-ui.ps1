# Stop only the ReRAG desktop launcher, not the Docker services.
[CmdletBinding(SupportsShouldProcess)]
param()
$ErrorActionPreference = 'Stop'
$listener = Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort 18180 -State Listen -ErrorAction SilentlyContinue
if (-not $listener) {
    Write-Host 'ReRAG desktop is not running.'
    exit 0
}
if (@($listener).Count -ne 1) { throw 'Multiple listeners detected. No changes made.' }
$proc = Get-CimInstance Win32_Process -Filter "ProcessId = $($listener.OwningProcess)"
if ($proc.Name -ne 'node.exe' -or $proc.CommandLine -notmatch '\s"?scripts[\\/]start-ui\.mjs"?( --open)?( --feedback| --live| --cluster| --ha| --learn)?( --offline)?$') {
    throw 'This port is not owned by the ReRAG launcher. No changes made.'
}
if (-not (Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort 18180 -State Listen -OwningProcess $proc.ProcessId)) {
    throw 'Listener changed. No changes made.'
}
if ($PSCmdlet.ShouldProcess("ReRAG listener on 127.0.0.1:18180 (PID $($proc.ProcessId))", 'Stop local workspace')) {
    Stop-Process -Id $proc.ProcessId -ErrorAction Stop
    Write-Host 'ReRAG desktop stopped. Remote services have not been changed.'
}
