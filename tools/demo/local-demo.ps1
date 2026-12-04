#Requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [ValidateSet('Build', 'Start', 'Status', 'Stop', 'Seed', 'Backup', 'Restore', 'Reset')] [string] $Action,
    [string] $StateDirectory,
    [ValidateRange(1024, 65535)] [int] $FrontendPort = 3449,
    [ValidateRange(1024, 65535)] [int] $BackendPort = 18090,
    [ValidateRange(1024, 65535)] [int] $DatabasePort = 55596,
    [string] $Runtime,
    [string] $BackupFile,
    [string] $ConfirmReset
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$frontend = Join-Path $PSScriptRoot 'frontend.ps1'
$backend = Join-Path $PSScriptRoot 'invoke-demo-backend.ps1'
$tunnel = Join-Path $PSScriptRoot 'tunnel.ps1'
$frontendArguments = @{ FrontendPort = $FrontendPort; BackendPort = $BackendPort; GatewayKeyId = 'demo' }

function Wait-SignedDemo {
    $url = "http://127.0.0.1:$FrontendPort/api/v1/public/courses?page=0&size=1"
    $deadline = [DateTime]::UtcNow.AddSeconds(65)
    do {
        $reply = Invoke-WebRequest -Uri $url -NoProxy -TimeoutSec 5 -MaximumRedirection 0 -SkipHttpErrorCheck
        if ($reply.StatusCode -eq 200 -and !$reply.Headers.ContainsKey('Set-Cookie')) { return }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "The signed local projector did not become ready after startup. Last status $($reply.StatusCode)."
}

if ($Action -eq 'Build') {
    & $frontend -Action Build @frontendArguments
    return
}
if (@($FrontendPort, $BackendPort, $DatabasePort | Sort-Object -Unique).Count -ne 3) {
    throw 'Frontend, backend and PostgreSQL must use distinct local ports.'
}
if (!$StateDirectory -or ![IO.Path]::IsPathFullyQualified($StateDirectory)) { throw 'Pass an absolute -StateDirectory outside the repository.' }
if (!(Test-Path -LiteralPath $backend)) { throw 'The pinned G02 Demo backend launcher is missing from this checkout.' }
$backendArguments = @{ StateDirectory = $StateDirectory; BackendPort = $BackendPort; DatabasePort = $DatabasePort; GatewayKeyId = 'demo' }
if ($Runtime) { $backendArguments.Runtime = $Runtime }

switch ($Action) {
    'Start' {
        if ((& $frontend -Action Status) -ne 'STOPPED' -or (& $tunnel -Action Status) -ne 'STOPPED') {
            throw 'Stop the existing managed frontend and tunnel before starting a new Demo stack.'
        }
        $previousKey = $env:BASE_GATEWAY_KEY_HEX
        $env:BASE_GATEWAY_KEY_HEX = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
        try {
            & $backend -Action Start @backendArguments
            try {
                & $frontend -Action Start @frontendArguments
                Wait-SignedDemo
            } catch {
                $startupFailure = $_
                try { & $frontend -Action Stop @frontendArguments } finally { & $backend -Action Stop @backendArguments }
                throw $startupFailure
            }
        } finally {
            $env:BASE_GATEWAY_KEY_HEX = $previousKey
        }
    }
    'Stop' {
        & $tunnel -Action Stop
        try { & $frontend -Action Stop @frontendArguments } finally { & $backend -Action Stop @backendArguments }
    }
    'Status' {
        'Tunnel'; & $tunnel -Action Status
        'Frontend'; & $frontend -Action Status @frontendArguments
        'Backend and PostgreSQL'; & $backend -Action Status @backendArguments
    }
    default {
        if ((& $tunnel -Action Status) -ne 'STOPPED') { throw 'Stop the public tunnel before operating on the Demo database.' }
        if ($Action -in 'Backup', 'Restore') {
            if (!$BackupFile -or ![IO.Path]::IsPathFullyQualified($BackupFile)) { throw 'Provide an absolute -BackupFile outside the repository.' }
            $backendArguments.BackupFile = $BackupFile
        }
        if ($Action -eq 'Reset') {
            if (!$ConfirmReset) { throw 'Pass the exact attested Demo database name with -ConfirmReset.' }
            $backendArguments.ConfirmReset = $ConfirmReset
        }
        & $backend -Action $Action @backendArguments
    }
}
