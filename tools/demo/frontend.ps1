#Requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [ValidateSet('Build', 'Start', 'Stop', 'Status')] [string] $Action,
    [ValidateRange(1024, 65535)] [int] $FrontendPort = 3449,
    [ValidateRange(1024, 65535)] [int] $BackendPort = 18090,
    [ValidatePattern('^[a-zA-Z0-9_-]{1,40}$')] [string] $GatewayKeyId = 'demo'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$frontend = Join-Path (Resolve-Path (Join-Path $PSScriptRoot '../..')) 'frontend'
$runtime = Join-Path $PSScriptRoot 'runtime'
$statePath = Join-Path $runtime 'frontend.json'
$ready = "http://127.0.0.1:$FrontendPort/_demo/ready"

function Get-DemoEnvironment {
    $environment = @{}
    foreach ($entry in Get-ChildItem Env:) {
        if ($entry.Name -match '^(BASE_|NEXT_|NODE_|SPRING_|JAVA_|JDK_|PG|JDBC_|CLOUDFLARE_|TUNNEL_|RENDER_|NETLIFY_|SUPABASE_|NEON_)') {
            $environment[$entry.Name] = $null
        }
    }
    $environment.BASE_G02_LOCAL_TUNNEL = 'true'
    $environment.BASE_G02_TUNNEL_ORIGIN_FILE = Join-Path $runtime 'public-origin.txt'
    $environment.BASE_G02_FRONTEND_ORIGIN = "http://127.0.0.1:$FrontendPort"
    $environment.BASE_BACKEND_ORIGIN = "http://127.0.0.1:$BackendPort"
    $environment.BASE_STAFF_UI_FIXTURE = 'true'
    $environment.BASE_STUDENT_UI_FIXTURE = 'true'
    $environment.NEXT_TELEMETRY_DISABLED = '1'
    $environment
}

function Get-OwnedFrontend {
    if (!(Test-Path -LiteralPath $statePath)) { return }
    $state = Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json
    $child = Get-Process -Id $state.pid -ErrorAction SilentlyContinue
    if ($null -eq $child -or $child.HasExited) { return }
    if ($child.StartTime.ToUniversalTime().Ticks -ne $state.started) { return }
    if ($child.Path -ne $state.executable) { throw 'The recorded frontend process does not match its executable. Process state retained.' }
    $child
}

function Test-OccupiedFrontendPort {
    [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $FrontendPort
}

New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$lock = [IO.File]::Open((Join-Path $runtime 'frontend.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
try {
    $child = Get-OwnedFrontend
    if ($Action -eq 'Status') {
        if ($null -ne $child) { "RUNNING pid=$($child.Id)" }
        elseif (Test-OccupiedFrontendPort) { 'UNMANAGED LISTENER' }
        else { 'STOPPED' }
        return
    }
    if ($Action -eq 'Stop') {
        if ((Test-Path -LiteralPath (Join-Path $runtime 'public-origin.txt'))) {
            throw 'Stop the managed tunnel before stopping the frontend.'
        }
        if ($null -ne $child) {
            $child.Kill()
            if (!$child.WaitForExit(10000)) { throw 'The owned frontend has not stopped.' }
        }
        if (Test-OccupiedFrontendPort) { throw 'The frontend port still has an unmanaged listener. No additional process was stopped.' }
        if (Test-Path -LiteralPath $statePath) { Remove-Item -LiteralPath $statePath }
        'STOPPED'
        return
    }
    if ($null -ne $child) { throw 'A managed frontend is already running.' }
    if (@(Get-ChildItem -LiteralPath $frontend -Force -Filter '.env*' | Where-Object Name -ne '.env.example').Count -gt 0) {
        throw 'Use a dedicated Demo checkout without frontend .env files.'
    }
    $node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
    if (!(Test-Path -LiteralPath (Join-Path $frontend 'node_modules/next/dist/bin/next'))) {
        throw 'Install the locked frontend dependencies before running the Demo frontend.'
    }

    $environment = Get-DemoEnvironment
    $runId = [guid]::NewGuid().ToString('N')
    $stdout = Join-Path $runtime "$runId.frontend.log"
    $stderr = Join-Path $runtime "$runId.frontend-error.log"
    if ($Action -eq 'Build') {
        $build = Start-Process -FilePath $node -ArgumentList @('node_modules/next/dist/bin/next', 'build', '--webpack') `
            -WorkingDirectory $frontend -WindowStyle Hidden -Environment $environment -PassThru -Wait `
            -RedirectStandardOutput $stdout -RedirectStandardError $stderr
        if ($build.ExitCode -ne 0) { throw "Demo build failed with exit $($build.ExitCode). Inspect $stdout and $stderr." }
        "BUILT $stdout"
        return
    }

    if ($env:BASE_GATEWAY_KEY_HEX -cnotmatch '^[a-f0-9]{64}$') { throw 'A 32-byte hex demo gateway key must be supplied in BASE_GATEWAY_KEY_HEX.' }
    if (Test-OccupiedFrontendPort) {
        throw 'The requested frontend port already has a listener.'
    }
    $environment.BASE_GATEWAY_KEY_ID = $GatewayKeyId
    $environment.BASE_GATEWAY_KEY_HEX = $env:BASE_GATEWAY_KEY_HEX
    try {
        $child = Start-Process -FilePath $node -ArgumentList @('node_modules/next/dist/bin/next', 'start', '-H', '127.0.0.1', '-p', $FrontendPort) `
            -WorkingDirectory $frontend -WindowStyle Hidden -Environment $environment -PassThru `
            -RedirectStandardOutput $stdout -RedirectStandardError $stderr
        @{ pid = $child.Id; started = $child.StartTime.ToUniversalTime().Ticks; executable = $node } |
            ConvertTo-Json | Set-Content -LiteralPath $statePath
        $deadline = [DateTime]::UtcNow.AddSeconds(25)
        do {
            if ($child.HasExited) { throw "Next.js exited. Inspect $stdout and $stderr." }
            $reply = $null
            try { $reply = Invoke-WebRequest -Uri $ready -NoProxy -MaximumRedirection 0 -TimeoutSec 2 } catch { }
            if ($null -ne $reply -and $reply.StatusCode -eq 200 -and $reply.Content -ceq 'base-ielts-local-tunnel-ready') {
                "STAFF http://127.0.0.1:$FrontendPort/teacher"
                "STUDENT http://127.0.0.1:$FrontendPort/student"
                return
            }
            Start-Sleep -Milliseconds 400
        } while ([DateTime]::UtcNow -lt $deadline)
        throw "Next.js did not attest Demo readiness. Inspect $stdout and $stderr."
    } catch {
        if ($null -ne $child -and !$child.HasExited) {
            $child.Kill()
            if (!$child.WaitForExit(10000)) { throw 'Startup failed and the owned frontend has not stopped.' }
        }
        if (Test-Path -LiteralPath $statePath) { Remove-Item -LiteralPath $statePath }
        throw
    }
} finally {
    $lock.Dispose()
}
