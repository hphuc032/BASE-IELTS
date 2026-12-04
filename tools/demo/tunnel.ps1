#Requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [ValidateSet('Start', 'Stop', 'Status', 'Url', 'Health')] [string] $Action,
    [ValidateRange(1024, 65535)] [int] $FrontendPort = 3449,
    [string] $CloudflaredPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$runtime = Join-Path $PSScriptRoot 'runtime'
$statePath = Join-Path $runtime 'tunnel.json'
$originPath = Join-Path $runtime 'public-origin.txt'
$releaseHash = 'D0E5EA55D46D0D28E5B55029F5A960B08751594634EB75E43652AEEB0082BCBA'
$originPattern = '^https://[a-z0-9-]+\.trycloudflare\.com$'
$loopback = "http://127.0.0.1:$FrontendPort"

function Read-TunnelState {
    if (Test-Path -LiteralPath $statePath) {
        Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json
    }
}

function Get-OwnedTunnel($state) {
    if ($null -eq $state) { return }
    $process = Get-Process -Id $state.pid -ErrorAction SilentlyContinue
    if ($null -eq $process -or $process.HasExited) { return }
    if ($process.StartTime.ToUniversalTime().Ticks -ne $state.started -or $process.Path -ne $state.binary) { return }
    if ((Get-FileHash -LiteralPath $process.Path).Hash -ne $releaseHash) {
        throw 'Recorded tunnel executable no longer matches the approved binary.'
    }
    $process
}

function Clear-PublicOrigin {
    if (Test-Path -LiteralPath $originPath) { Remove-Item -LiteralPath $originPath }
}

function Assert-LocalNext {
    $listeners = @([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        Where-Object Port -eq $FrontendPort)
    if ($listeners.Count -eq 0 -or @($listeners | Where-Object { $_.Address.ToString() -ne '127.0.0.1' }).Count -gt 0) {
        throw 'The frontend port must have only a 127.0.0.1 listener.'
    }
    $reply = Invoke-WebRequest -Uri "$loopback/_demo/ready" -NoProxy -MaximumRedirection 0 -TimeoutSec 4
    if ($reply.StatusCode -ne 200 -or $reply.Content -cne 'base-ielts-local-tunnel-ready' -or
        $reply.Headers['Cache-Control'] -notcontains 'no-store') {
        throw 'The loopback service did not attest the Next.js Demo mode.'
    }
    $public = Invoke-WebRequest -Uri "$loopback/api/v1/public/courses?page=0&size=1" -NoProxy -MaximumRedirection 0 -TimeoutSec 5 -SkipHttpErrorCheck
    $staff = Invoke-WebRequest -Uri "$loopback/api/v1/teacher/courses" -NoProxy -MaximumRedirection 0 -TimeoutSec 5 -SkipHttpErrorCheck
    if ($public.StatusCode -ne 200 -or $public.Headers.ContainsKey('Set-Cookie') -or $staff.StatusCode -ne 401) {
        throw 'The loopback frontend did not verify signed public reads and anonymous Staff denial.'
    }
}

function Test-PublicNext([string] $origin) {
    if ($origin -cnotmatch $originPattern) { throw 'Missing or invalid Quick Tunnel origin.' }
    $student = Invoke-WebRequest -Uri "$origin/student" -MaximumRedirection 0 -TimeoutSec 5 -SkipHttpErrorCheck
    $private = Invoke-WebRequest -Uri "$origin/_demo/ready" -MaximumRedirection 0 -TimeoutSec 5 -SkipHttpErrorCheck
    Write-Verbose "HTTPS Student=$($student.StatusCode); internal readiness=$($private.StatusCode)"
    if ($student.StatusCode -ne 200 -or $private.StatusCode -ne 404) { return $false }
    foreach ($path in 'register', 'resend-verification', 'verify-email') {
        $probe = Invoke-WebRequest -Uri "$origin/api/v1/auth/$path" -Method Post -Headers @{ Origin = $origin } `
            -ContentType 'application/json' -Body '{}' -MaximumRedirection 0 -TimeoutSec 5 -SkipHttpErrorCheck
        Write-Verbose "HTTPS operator path $path status=$($probe.StatusCode)"
        if ($probe.StatusCode -ne 404 -or $probe.Headers.ContainsKey('Set-Cookie')) { return $false }
    }
    $true
}

if (!(Test-Path -LiteralPath $runtime)) {
    if ($Action -in 'Stop', 'Status') { 'STOPPED'; return }
    if ($Action -ne 'Start') { throw 'No managed tunnel is running.' }
    New-Item -ItemType Directory -Path $runtime | Out-Null
}

$lock = [IO.File]::Open((Join-Path $runtime 'tunnel.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
try {
    $state = Read-TunnelState
    $process = Get-OwnedTunnel $state
    switch ($Action) {
        'Status' {
            if ($null -eq $process) { 'STOPPED' } else { "RUNNING pid=$($process.Id)" }
        }
        'Url' {
            if ($null -eq $process -or $state.origin -cnotmatch $originPattern) { throw 'No verified tunnel URL is available.' }
            $state.origin
        }
        'Health' {
            if ($null -eq $process -or !(Test-PublicNext $state.origin)) { throw 'Public tunnel health check failed.' }
            'HEALTHY'
        }
        'Stop' {
            Clear-PublicOrigin
            if ($null -ne $process) {
                $process.Kill()
                if (!$process.WaitForExit(10000)) { throw 'The owned tunnel has not stopped.' }
            }
            if (Test-Path -LiteralPath $statePath) { Remove-Item -LiteralPath $statePath }
            'STOPPED'
        }
        'Start' {
            if ($null -ne $process) { throw 'A managed tunnel is already running.' }
            Clear-PublicOrigin
            if (!$CloudflaredPath) { throw 'Pass the verified Cloudflare 2026.12.0 Windows AMD64 executable with -CloudflaredPath.' }
            $binary = (Get-Item -LiteralPath $CloudflaredPath).FullName
            if ((Get-FileHash -LiteralPath $binary).Hash -ne $releaseHash) { throw 'Cloudflared SHA-256 mismatch.' }
            foreach ($directory in @($HOME, $env:USERPROFILE)) {
                foreach ($name in 'config.yml', 'config.yaml') {
                    if ($directory -and (Test-Path -LiteralPath (Join-Path $directory ".cloudflared/$name"))) {
                        throw 'Cloudflared has an existing default configuration. Preserve it and use a separate Windows account for Quick Tunnel.'
                    }
                }
            }
            Assert-LocalNext

            $runId = [guid]::NewGuid().ToString('N')
            $log = Join-Path $runtime "$runId.stderr.log"
            $originTemp = Join-Path $runtime "$runId.origin.tmp"
            $environment = @{}
            foreach ($entry in Get-ChildItem Env:) {
                if ($entry.Name -notin 'SystemRoot', 'WINDIR', 'TEMP', 'TMP', 'USERPROFILE', 'HOME', 'PATH', 'SystemDrive', 'HOMEDRIVE', 'HOMEPATH') {
                    $environment[$entry.Name] = $null
                }
            }
            try {
                $process = Start-Process -FilePath $binary -ArgumentList @('tunnel', '--no-autoupdate', '--metrics', '127.0.0.1:0', '--url', $loopback) `
                    -WorkingDirectory $runtime -WindowStyle Hidden -Environment $environment -PassThru `
                    -RedirectStandardError $log -RedirectStandardOutput (Join-Path $runtime "$runId.stdout.log")
                $state = @{ pid = $process.Id; started = $process.StartTime.ToUniversalTime().Ticks; binary = $binary; origin = $null }
                $state | ConvertTo-Json | Set-Content -LiteralPath $statePath
                $deadline = [DateTime]::UtcNow.AddSeconds(50)
                $origins = @()
                do {
                    if ($process.HasExited) { throw "Cloudflared exited early. Inspect the local log $log." }
                    if (Test-Path -LiteralPath $log) {
                        $stream = [IO.File]::Open($log, 'Open', 'Read', 'ReadWrite')
                        $reader = [IO.StreamReader]::new($stream)
                        try { $logText = $reader.ReadToEnd() } finally { $reader.Dispose() }
                        $origins = @([regex]::Matches($logText, 'https://[a-z0-9-]+\.trycloudflare\.com(?=\s|$)') |
                            ForEach-Object Value | Sort-Object -Unique)
                        if ($origins.Count -gt 1) { throw 'Cloudflared reported multiple Quick Tunnel origins.' }
                        if ($origins.Count -eq 1) { break }
                    }
                    Start-Sleep -Milliseconds 300
                } while ([DateTime]::UtcNow -lt $deadline)
                if ($origins.Count -ne 1) { throw "Cloudflared did not report a Quick Tunnel origin. Inspect the local log $log." }

                Set-Content -LiteralPath $originTemp -Value $origins[0] -NoNewline
                Move-Item -LiteralPath $originTemp -Destination $originPath
                $healthy = $false
                $deadline = [DateTime]::UtcNow.AddSeconds(75)
                do {
                    if ($process.HasExited) { throw 'Cloudflared stopped during HTTPS validation.' }
                    try { $healthy = Test-PublicNext $origins[0] } catch {
                        Write-Verbose "HTTPS health transport error: $($_.Exception.GetType().Name) $($_.Exception.Message)"
                        $healthy = $false
                    }
                    if (!$healthy) { Start-Sleep -Seconds 1 }
                } while (!$healthy -and [DateTime]::UtcNow -lt $deadline)
                if (!$healthy) { throw 'HTTPS failed to verify Student access and private operator route concealment.' }
                $state.origin = $origins[0]
                $state | ConvertTo-Json | Set-Content -LiteralPath $statePath
                $state.origin
            } catch {
                Clear-PublicOrigin
                if ($null -ne $process -and !$process.HasExited) {
                    $process.Kill()
                    if (!$process.WaitForExit(10000)) { throw 'Startup failed and the owned tunnel has not stopped.' }
                }
                if (Test-Path -LiteralPath $statePath) { Remove-Item -LiteralPath $statePath }
                if (Test-Path -LiteralPath $originTemp) { Remove-Item -LiteralPath $originTemp }
                throw
            }
        }
    }
} finally {
    $lock.Dispose()
}
