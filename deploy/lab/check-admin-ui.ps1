# Only use against the authenticated, loopback-forwarded ReRAG pilot.
[CmdletBinding()]
param(
    [string]$LabHost = 'ekko@192.168.1.8',
    [ValidateSet('read','qa','publishing','approval','directory','vectors','extended','agents','quality','quality60','qualityReview','all')]
    [string]$Suite = 'read',
    [switch]$Desktop,
    [switch]$RankExample
)
$ErrorActionPreference = 'Stop'
if ($LabHost -notmatch '^[\w.]+@[\w.-]+$') { throw 'Invalid SSH target' }
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$pin = Join-Path $root '.m2/rerag-lab-known-hosts'
$sshOptions = @('-T', '-o', 'StrictHostKeyChecking=yes', '-o', 'ConnectTimeout=10')
if ((Test-Path -LiteralPath $pin) -and $LabHost.EndsWith('@192.168.1.8')) {
    $sshOptions += @('-o', "UserKnownHostsFile=$pin")
}
$flags = @()
if ($RankExample) {
    if (-not $Desktop -or $Suite -ne 'read') { throw 'Use -RankExample with -Desktop and the default suite.' }
    $flags += '--rank-example'
}
if ($Desktop) {
    $entry = 'http://127.0.0.1:18180/admin/index.html'
    $expected = 'http://127.0.0.1:18181/admin/index.html'
    $request = [System.Net.WebRequest]::Create($entry)
    $request.AllowAutoRedirect = $false
    $request.Timeout = 5000
    $response = $request.GetResponse()
    try {
        if ([int]$response.StatusCode -ne 302 -or $response.Headers['Location'] -ne $expected) {
            throw 'Desktop preview unavailable. Build the admin UI and restart the desktop launcher.'
        }
    } finally { $response.Dispose() }
    $flags += '--desktop'
}
if ($Suite -ne 'read') { $flags += '--exercise' }
if ($Suite -notin @('read','all')) { $flags += "--only=$Suite" }
$command = "sudo -n grep -E '^(curator|learner|editor|approver|auditor)=' /etc/rerag/demo/lab.users"
Push-Location $root
try {
    ssh.exe @sshOptions $LabHost $command | node rerag-admin/tests/live.mjs @flags
    if ($LASTEXITCODE -ne 0) { throw 'Administration browser checks failed' }
} finally {
    Pop-Location
}
