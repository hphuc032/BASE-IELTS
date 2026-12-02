[CmdletBinding(DefaultParameterSetName='Wsl')]
param(
    [Parameter(Mandatory,ParameterSetName='Wsl')][string]$PostgresRuntimeRoot,
    [Parameter(Mandatory,ParameterSetName='Docker')][switch]$Docker,
    [ValidateSet('fresh','upgrade')][string]$History = 'fresh',
    [ValidateRange(1024,65535)][int]$WslPort = 55571,
    [ValidateRange(1024,65535)][int]$NextPort = 3327,
    [ValidateRange(1024,65535)][int]$TlsPort = 3477,
    [ValidateRange(1024,65535)][int]$IdentityPort = 18097
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$frontend = Join-Path $root 'frontend'
$id = [guid]::NewGuid().ToString('N')
$artifacts = (New-Item -ItemType Directory -Path (Join-Path ([IO.Path]::GetTempPath()) "base-ielts-m27-edge-$id")).FullName
$fixtureDirectory = Join-Path $artifacts 'fixture'
$key = Join-Path $artifacts 'private.key'
$fixture = $null
$processes = [Collections.Generic.List[Diagnostics.Process]]::new()
$previous = @{}

function Start-LocalProcess([string]$command, [string[]]$arguments, [string]$directory, [string]$label) {
    $parameters = @{
        FilePath = $command
        ArgumentList = $arguments
        WorkingDirectory = $directory
        WindowStyle = 'Hidden'
        PassThru = $true
        RedirectStandardOutput = Join-Path $artifacts "$label.stdout.log"
        RedirectStandardError = Join-Path $artifacts "$label.stderr.log"
    }
    $process = Start-Process @parameters
    $processes.Add($process)
    return $process
}

function Set-FixtureEnvironment([string]$name, [string]$value) {
    if (!$previous.ContainsKey($name)) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
    [Environment]::SetEnvironmentVariable($name, $value, 'Process')
}

function Wait-LocalHttp([string]$url, [Diagnostics.Process]$process, [int]$status = 200) {
    for ($attempt = 0; $attempt -lt 80; $attempt++) {
        if ($process.HasExited) { throw "Fixture process exited $($process.ExitCode). Evidence: $artifacts" }
        try {
            $response = Invoke-WebRequest -Uri $url -SkipCertificateCheck -SkipHttpErrorCheck -TimeoutSec 2
            if ($response.StatusCode -eq $status) { return }
        } catch {
            # Startup may still be binding the private port.
        }
        Start-Sleep -Milliseconds 250
    }
    throw "Fixture did not return $status. Evidence: $artifacts"
}

try {
    if (!(Test-Path -LiteralPath (Join-Path $frontend 'node_modules/@playwright/test/cli.js') -PathType Leaf)) {
        throw 'Install the locked frontend dependencies first.'
    }
    if (@(@($WslPort, $NextPort, $TlsPort, $IdentityPort) | Sort-Object -Unique).Count -ne 4) {
        throw 'Use four distinct local ports.'
    }
    Write-Host "M2.7 evidence: $artifacts"
    $fixtureArguments = @(
        '-NoProfile', '-File', ('"' + (Join-Path $PSScriptRoot 'start-m27-public-fixture.ps1') + '"'),
        '-RunDirectory', ('"' + $fixtureDirectory + '"'), '-History', $History, '-IdentityPort', "$IdentityPort"
    )
    if ($Docker) { $fixtureArguments += '-Docker' }
    else { $fixtureArguments += @('-WslPort', "$WslPort", '-PostgresRuntimeRoot', $PostgresRuntimeRoot) }
    $fixture = Start-LocalProcess (Get-Command pwsh.exe).Source $fixtureArguments $root 'fixture'
    $readyFile = Join-Path $fixtureDirectory 'ready.json'
    for ($attempt = 0; $attempt -lt 160; $attempt++) {
        if (Test-Path -LiteralPath $readyFile -PathType Leaf) { break }
        if ($fixture.HasExited) { throw "Public fixture exited $($fixture.ExitCode). Evidence: $artifacts" }
        Start-Sleep -Seconds 1
    }
    if (!(Test-Path -LiteralPath $readyFile -PathType Leaf)) { throw "Public fixture readiness timed out. Evidence: $artifacts" }
    $ready = Get-Content -LiteralPath $readyFile -Raw | ConvertFrom-Json
    if ($ready.origin -cnotmatch '^http://127\.0\.0\.1:[1-9][0-9]{3,4}$' -or
        $ready.identityOrigin -cne "http://127.0.0.1:$IdentityPort") { throw 'Fixture returned invalid loopback origins.' }
    Set-FixtureEnvironment BASE_M27_PUBLIC_FIXTURE 'true'
    Set-FixtureEnvironment BASE_M27_ARTIFACTS $artifacts
    Set-FixtureEnvironment BASE_M27_TLS_PORT "$TlsPort"
    Set-FixtureEnvironment BASE_M27_NEXT_PORT "$NextPort"
    Set-FixtureEnvironment BASE_M27_IDENTITY_ORIGIN $ready.identityOrigin
    Set-FixtureEnvironment BASE_M27_BROWSER_ORIGIN "https://127.0.0.1:$TlsPort"
    Set-FixtureEnvironment BASE_STUDENT_FIXTURE_ORIGIN $ready.origin
    Set-FixtureEnvironment BASE_BACKEND_ORIGIN $ready.identityOrigin
    Set-FixtureEnvironment BASE_STUDENT_UI_FIXTURE ''

    npm.cmd --prefix $frontend run build -- --webpack *> (Join-Path $artifacts 'frontend-build.log')
    if ($LASTEXITCODE) { throw "Student fixture build exited $LASTEXITCODE. Evidence: $artifacts" }
    $nextArguments = @('node_modules/next/dist/bin/next', 'start', '-H', '127.0.0.1', '-p', "$NextPort")
    $default = Start-LocalProcess 'node.exe' $nextArguments $frontend 'frontend-default'
    Wait-LocalHttp "http://127.0.0.1:$NextPort/" $default
    Wait-LocalHttp "http://127.0.0.1:$NextPort/student" $default 404
    $defaultHomeResponse = Invoke-WebRequest -Uri "http://127.0.0.1:$NextPort/" -TimeoutSec 4
    if ($defaultHomeResponse.Content -match 'href="/student(?:/|")') { throw 'Student navigation was added to the default home.' }
    $disabledPublic = Invoke-WebRequest -Uri "http://127.0.0.1:$NextPort/api/v1/reading" -SkipHttpErrorCheck -TimeoutSec 4
    if ($disabledPublic.StatusCode -notin @(401,403,404)) { throw 'Default application public projection unexpectedly exposed.' }
    Stop-Process -Id $default.Id
    if (!$default.WaitForExit(10000)) { throw 'Default frontend did not stop.' }
    Write-Host 'Student route returned 404 with the fixture flag absent.'

    Set-FixtureEnvironment BASE_STUDENT_UI_FIXTURE 'true'
    $next = Start-LocalProcess 'node.exe' $nextArguments $frontend 'frontend'
    Wait-LocalHttp "http://127.0.0.1:$NextPort/student" $next
    $opensslConfig = Join-Path $artifacts 'openssl.cnf'
    @('[req]', 'distinguished_name=dn', '[dn]') | Set-Content -LiteralPath $opensslConfig
    openssl.exe req -config $opensslConfig -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=127.0.0.1 -addext subjectAltName=IP:127.0.0.1 -keyout $key -out (Join-Path $artifacts 'certificate.pem') *> (Join-Path $artifacts 'tls.log')
    if ($LASTEXITCODE) { throw "Fixture certificate generation failed. Evidence: $artifacts" }
    $ingress = Start-LocalProcess 'node.exe' @('student-e2e/fixture-ingress.mjs') $frontend 'ingress'
    Wait-LocalHttp "https://127.0.0.1:$TlsPort/student" $ingress

    Push-Location $frontend
    try {
        node.exe node_modules/@playwright/test/cli.js test --config playwright.student.config.ts *> (Join-Path $artifacts 'playwright.log')
        if ($LASTEXITCODE) { throw "Student Edge exited $LASTEXITCODE. Evidence: $artifacts" }
    } finally { Pop-Location }
    if ($ready.database -cnotmatch '^m25_public_(fresh|upgrade)_[a-f0-9]{32}$') {
        throw 'Invalid identity observer database.'
    }
    $pendingSql = @"
BEGIN READ ONLY;
SELECT status = 'PENDING' AND password_hash IS NULL AND verified_at IS NULL AND verification_method IS NULL
FROM identity.users WHERE canonical_email = 'student-fixture-pending@identity-test.invalid';
COMMIT;
"@
    if ($Docker) {
        if ($ready.fixtureKind -cne 'docker' -or $ready.container -cnotmatch '^base-ielts-staff-test-[a-f0-9]{32}$') {
            throw 'Invalid identity observer container.'
        }
        $pending = $pendingSql | docker exec -i $ready.container psql -XAtq -v ON_ERROR_STOP=1 -U postgres -d $ready.database
    } else {
        if ($ready.wslFixtureRoot -cnotmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$' -or $ready.wslPort -ne $WslPort) {
            throw 'Invalid identity observer WSL fixture.'
        }
        $psql = "$($ready.wslFixtureRoot)/runtime/bin/psql"
        $socket = "$($ready.wslFixtureRoot)/socket"
        $pending = $pendingSql | wsl.exe -d Ubuntu --exec $psql -h $socket -p $WslPort -XAtq -v ON_ERROR_STOP=1 -U postgres -d $ready.database
    }
    if ($LASTEXITCODE -or $pending -cne 't') { throw 'PENDING account state was not preserved.' }
    Write-Host 'PostgreSQL read-only observer confirmed the fixture account remains PENDING.'
    Write-Host "Student Edge passed. Evidence: $artifacts"
} finally {
    foreach ($process in $processes) {
        if ($process -eq $fixture -or $process.HasExited) { continue }
        Stop-Process -Id $process.Id
        if (!$process.WaitForExit(10000)) { Write-Warning "Fixture process $($process.Id) did not stop." }
    }
    if (Test-Path -LiteralPath $key) { Remove-Item -LiteralPath $key }
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
    if ($fixture -and !$fixture.HasExited -and (Test-Path -LiteralPath $fixtureDirectory -PathType Container)) {
        New-Item -ItemType File -Path (Join-Path $fixtureDirectory 'stop') -Force | Out-Null
        if (!$fixture.WaitForExit(30000)) { throw "Public fixture did not stop. Evidence: $artifacts" }
        if ($fixture.ExitCode) { throw "Public fixture exited $($fixture.ExitCode). Evidence: $artifacts" }
    }
}
