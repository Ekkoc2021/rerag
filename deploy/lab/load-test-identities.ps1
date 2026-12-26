# Dot-source in a disposable PowerShell terminal for the authorized lab operator only.
param([string]$LabHost = "rerag-lab")
$accounts = ssh -o StrictHostKeyChecking=yes -T $LabHost "sudo -n cat /etc/rerag/demo/lab.users"
if ($LASTEXITCODE -ne 0) { throw "Could not load the ReRAG test identities" }
foreach ($line in $accounts) {
    $pair = $line.Split("=",2)
    if ($pair.Length -ne 2 -or $pair[0] -notmatch '^[a-z]+$' -or $pair[1] -notmatch '^[0-9a-f]{64}$') {
        throw "Unexpected format for a ReRAG test identity"
    }
    [Environment]::SetEnvironmentVariable("RERAG_TOKEN_" + $pair[0].ToUpperInvariant(), $pair[1], "Process")
}
Remove-Variable accounts, line, pair
Write-Host "ReRAG test identities are available to this terminal. Close it to clear them."
