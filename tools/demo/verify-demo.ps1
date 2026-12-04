#Requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $StateDirectory,
    [switch] $Headed
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$origin = & (Join-Path $PSScriptRoot 'tunnel.ps1') -Action Url
& (Join-Path $PSScriptRoot 'tunnel.ps1') -Action Health | Out-Null
$backend = Join-Path $PSScriptRoot 'invoke-demo-backend.ps1'
$status = & $backend -Action Status -StateDirectory $StateDirectory | ConvertFrom-Json
if (!$status.AccountsReady -or !$status.Backend -or !$status.PostgreSQL) { throw 'The owned Demo stack and synthetic accounts must be ready.' }
$accounts = Import-Clixml -LiteralPath (Join-Path $StateDirectory 'demo-accounts.xml')
$frontend = Join-Path (Resolve-Path (Join-Path $PSScriptRoot '../..')) 'frontend'
$evidence = Join-Path $PSScriptRoot ('runtime/edge-' + [guid]::NewGuid().ToString('N'))
$variables = @{
    BASE_G02_E2E_ORIGIN = $origin
    BASE_G02_E2E_ARTIFACTS = $evidence
    BASE_M26_STAFF_EMAIL = 'staff@local-demo.invalid'
    BASE_G02_STUDENT_1_EMAIL = 'student-one@local-demo.invalid'
    BASE_G02_STUDENT_2_EMAIL = 'student-two@local-demo.invalid'
}
foreach ($entry in @{ BASE_M26_BROWSER_PASSWORD = 'BASE_M26_STAFF_EMAIL';
        BASE_G02_STUDENT_1_PASSWORD = 'BASE_G02_STUDENT_1_EMAIL'; BASE_G02_STUDENT_2_PASSWORD = 'BASE_G02_STUDENT_2_EMAIL' }.GetEnumerator()) {
    $password = $accounts[$variables[$entry.Value]]
    if ($password -isnot [securestring]) { throw 'The expected Windows-protected synthetic credential is unavailable.' }
    $variables[$entry.Key] = [Net.NetworkCredential]::new('', $password).Password
}
$node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$arguments = @('node_modules/@playwright/test/cli.js', 'test', '-c', 'playwright.g02-demo.config.ts')
if ($Headed) { $arguments += '--headed' }
$previous = @{}
Push-Location $frontend
try {
    foreach ($name in $variables.Keys) {
        $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $variables[$name], 'Process')
    }
    & $node @arguments
    if ($LASTEXITCODE -ne 0) { throw "Public Demo Edge acceptance exited $LASTEXITCODE." }
} finally {
    foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    Pop-Location
}
