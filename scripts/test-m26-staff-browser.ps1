[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$WslRuntimePrefix,
    [ValidateRange(1024, 65535)][int]$PgPort = 55561,
    [ValidateRange(1024, 65535)][int]$BackendPort = 18086,
    [ValidateRange(1024, 65535)][int]$NextPort = 3316,
    [ValidateRange(1024, 65535)][int]$TlsPort = 3446,
    [switch]$BackendSmoke
)

$ErrorActionPreference = 'Stop'
if ($WslRuntimePrefix -cnotmatch '^/(?:[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+$' -or
    $WslRuntimePrefix -match '(^|/)\.{1,2}(/|$)' -or
    @($PgPort, $BackendPort, $NextPort, $TlsPort | Sort-Object -Unique).Count -ne 4) {
    throw 'Use an absolute WSL runtime prefix and four distinct ports.'
}

$repo = Split-Path $PSScriptRoot -Parent
$frontend = Join-Path $repo 'frontend'
$backend = Join-Path $repo 'backend'
if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to the project JDK.' }
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
if (!(Test-Path -LiteralPath $java -PathType Leaf)) { throw 'JAVA_HOME must identify an installed JDK.' }
$runId = [guid]::NewGuid().ToString('N')
$evidence = (New-Item -ItemType Directory -Path (Join-Path ([IO.Path]::GetTempPath()) "base-ielts-m26-staff-$runId")).FullName
$database = "staff_demo_$runId"
$processes = [System.Collections.Generic.List[System.Diagnostics.Process]]::new()
$previous = @{}
$fixture = $null
$settingsFile = Join-Path $evidence 'fixture.env'
$keyFile = Join-Path $evidence 'private.key'

function Set-FixtureEnv([string]$name, [string]$value) {
    if (!$previous.ContainsKey($name)) {
        $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
    }
    [Environment]::SetEnvironmentVariable($name, $value, 'Process')
}

function Assert-Exit([string]$step) {
    if ($LASTEXITCODE -ne 0) { throw "$step exited $LASTEXITCODE. Evidence: $evidence" }
}

function Invoke-FixtureSql([string]$sql, [string]$target = $database) {
    $out = $sql | wsl.exe -d Ubuntu --exec "$fixture/runtime/bin/psql" -XqAt -v ON_ERROR_STOP=1 -h "$fixture/socket" -p $PgPort -U postgres -d $target
    Assert-Exit 'Fixture SQL'
    return $out
}

function Start-FixtureProcess([string]$command, [string[]]$arguments, [string]$directory, [string]$label) {
    $process = Start-Process -FilePath $command -ArgumentList $arguments -WorkingDirectory $directory -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $evidence "$label.stdout.log") -RedirectStandardError (Join-Path $evidence "$label.stderr.log")
    $processes.Add($process)
    return $process
}

function Wait-Http([string]$url, [System.Diagnostics.Process]$process, [int]$expected = 200) {
    for ($attempt = 0; $attempt -lt 90; $attempt++) {
        if ($process.HasExited) { throw "Fixture process exited $($process.ExitCode). Evidence: $evidence" }
        try {
            $response = Invoke-WebRequest -Uri $url -SkipCertificateCheck -SkipHttpErrorCheck -TimeoutSec 2
            if ($response.StatusCode -eq $expected) { return }
        } catch {
            Start-Sleep -Milliseconds 250
        }
        Start-Sleep -Milliseconds 250
    }
    throw "Fixture HTTP endpoint did not start. Evidence: $evidence"
}

function New-VerificationToken {
    $bytes = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $raw = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    $digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::ASCII.GetBytes($raw)))
    return @{ Raw = $raw; Digest = $digest }
}

try {
    Write-Host "Staff evidence directory: $evidence"
    foreach ($port in $PgPort, $BackendPort, $NextPort, $TlsPort) {
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $port)
        try { $listener.Start() } catch { throw "Dedicated fixture port $port is unavailable." } finally { $listener.Stop() }
    }

    $version = wsl.exe -d Ubuntu --exec "$WslRuntimePrefix/bin/postgres" --version
    Assert-Exit 'WSL PostgreSQL version'
    if ($version -cne 'postgres (PostgreSQL) 17.12') { throw 'PostgreSQL 17.12 is required.' }
    $fixture = wsl.exe -d Ubuntu --exec mktemp -d /tmp/base-ielts-pg1712-XXXXXXXX
    Assert-Exit 'Create private cluster directory'
    if ($fixture -cnotmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') { throw 'Unexpected cluster directory.' }
    wsl.exe -d Ubuntu --exec ln -s $WslRuntimePrefix "$fixture/runtime"
    Assert-Exit 'Attach PostgreSQL runtime'
    wsl.exe -d Ubuntu --exec mkdir -m 700 "$fixture/socket"
    Assert-Exit 'Create private socket directory'
    wsl.exe -d Ubuntu --exec "$fixture/runtime/bin/initdb" -D "$fixture/data" -U postgres --auth-local=trust --auth-host=scram-sha-256 --locale-provider=builtin --builtin-locale=C.UTF-8 --encoding=UTF8 |
        Set-Content (Join-Path $evidence 'postgres-init.log')
    Assert-Exit 'Initialize PostgreSQL'
    wsl.exe -d Ubuntu --exec "$fixture/runtime/bin/pg_ctl" -D "$fixture/data" -l "$fixture/server.log" -o "-h 127.0.0.1 -p $PgPort -k $fixture/socket" -w start
    Assert-Exit 'Start PostgreSQL'
    $identity = Invoke-FixtureSql "SELECT current_setting('server_version_num'),current_setting('data_directory'),current_setting('listen_addresses'),current_setting('port');" 'postgres'
    if ($identity -cne "170012|$fixture/data|127.0.0.1|$PgPort") { throw 'Fixture identity attestation failed.' }
    Write-Host "PostgreSQL: $identity Database: $database"
    Invoke-FixtureSql "CREATE DATABASE $database;" 'postgres'

    $credentials = @{}
    foreach ($role in 'runtime', 'migration', 'reader', 'writer', 'publisher') {
        $credentials[$role] = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
        Set-FixtureEnv "BASE_M26_$($role.ToUpperInvariant())_PASSWORD" $credentials[$role]
    }
    @(
        'BASE_DB_BOOTSTRAP_USER=postgres',
        "BASE_DB_NAME=$database",
        'BASE_DB_RUNTIME_USER=base_ielts_runtime',
        "BASE_DB_RUNTIME_PASSWORD=$($credentials.runtime)",
        'BASE_DB_MIGRATION_USER=base_ielts_migration',
        "BASE_DB_MIGRATION_PASSWORD=$($credentials.migration)"
    ) | Set-Content -LiteralPath $settingsFile
    try {
        & "$PSScriptRoot/initialize-dev-db.ps1" -SettingsFile $settingsFile -WslFixtureRoot $fixture -WslPort $PgPort
    } finally {
        Remove-Item -LiteralPath $settingsFile
    }

    Set-FixtureEnv BASE_M26_STAFF_FIXTURE 'true'
    Set-FixtureEnv BASE_M26_JDBC_URL "jdbc:postgresql://127.0.0.1:$($PgPort)/$database"
    Set-FixtureEnv BASE_M26_SERVER_PORT "$BackendPort"
    $dependencyFile = Join-Path $evidence 'dependency-classpath.txt'
    & "$backend/mvnw.cmd" -o -B -f "$backend/pom.xml" test-compile dependency:build-classpath "-Dmdep.outputFile=$dependencyFile" *> (Join-Path $evidence 'test-compile.log')
    Assert-Exit 'Compile fixture launcher'
    $classpath = "$backend/target/test-classes;$backend/target/classes;" + (Get-Content -Raw -LiteralPath $dependencyFile).Trim()
    $javaArguments = @('-cp', ('"' + $classpath + '"'), 'com.baseielts.fixture.StaffDemoServer')
    Set-FixtureEnv BASE_M26_MIGRATE_ONLY 'true'
    $migration = Start-FixtureProcess $java $javaArguments $backend 'migration'
    if (!$migration.WaitForExit(120000)) { throw 'Fixture migration timed out.' }
    if ($migration.ExitCode -ne 0) { throw "Fixture migration failed. Evidence: $evidence" }
    Set-FixtureEnv BASE_M26_MIGRATE_ONLY ''
    Set-FixtureEnv BASE_M26_MIGRATION_PASSWORD ''

    Invoke-FixtureSql @"
CREATE ROLE content_catalog_reader_owner NOLOGIN NOINHERIT;
CREATE ROLE content_catalog_writer_owner NOLOGIN NOINHERIT;
CREATE ROLE content_reading_reader_owner NOLOGIN NOINHERIT;
CREATE ROLE content_reading_writer_owner NOLOGIN NOINHERIT;
CREATE ROLE content_staff_reader LOGIN NOINHERIT PASSWORD '$($credentials.reader)';
CREATE ROLE content_author_writer LOGIN NOINHERIT PASSWORD '$($credentials.writer)';
CREATE ROLE content_publisher_writer LOGIN NOINHERIT PASSWORD '$($credentials.publisher)';
GRANT CONNECT ON DATABASE $database TO content_staff_reader, content_author_writer, content_publisher_writer;
"@
    foreach ($file in 'catalog-staff', 'reading-staff', 'exercise-passage-bridge', 'exercise-staff', 'publication-staff') {
        Invoke-FixtureSql (Get-Content -LiteralPath "$backend/src/test/postgresql/$file.sql" -Raw)
    }
    $server = Start-FixtureProcess $java $javaArguments $backend 'backend'
    Wait-Http "http://127.0.0.1:$BackendPort/api/v1/health" $server
    $anonymous = Invoke-WebRequest -Uri "http://127.0.0.1:$BackendPort/api/v1/teacher/courses" -SkipHttpErrorCheck -TimeoutSec 4
    if ($anonymous.StatusCode -ne 401) { throw 'Anonymous staff API smoke check failed.' }
    foreach ($role in 'runtime', 'reader', 'writer', 'publisher') {
        Set-FixtureEnv "BASE_M26_$($role.ToUpperInvariant())_PASSWORD" ''
    }
    if ($BackendSmoke) { return }

    Set-FixtureEnv BASE_STAFF_UI_FIXTURE ''
    Set-FixtureEnv BASE_BACKEND_ORIGIN "http://127.0.0.1:$BackendPort"
    npm.cmd --prefix $frontend run build -- --webpack *> (Join-Path $evidence 'frontend-build.log')
    Assert-Exit 'Build staff frontend'
    $nextArguments = @('node_modules/next/dist/bin/next', 'start', '-H', '127.0.0.1', '-p', "$NextPort")
    $defaultNext = Start-FixtureProcess 'node.exe' $nextArguments $frontend 'frontend-default'
    Wait-Http "http://127.0.0.1:$NextPort/" $defaultNext
    $disabled = Invoke-WebRequest -Uri "http://127.0.0.1:$NextPort/teacher" -SkipHttpErrorCheck -TimeoutSec 4
    if ($disabled.StatusCode -ne 404) { throw 'Staff workspace is reachable without fixture opt-in.' }
    Stop-Process -Id $defaultNext.Id
    if (!$defaultNext.WaitForExit(10000)) { throw 'Default staff route check did not shut down.' }
    Write-Host 'Default staff workspace returned HTTP 404.'

    $staff = "staff-$runId@identity-test.invalid"
    $otherStaff = "other-staff-$runId@identity-test.invalid"
    $learner = "learner-$runId@identity-test.invalid"
    $grantor = "grantor-$runId@identity-test.invalid"
    $staffToken = New-VerificationToken
    $otherStaffToken = New-VerificationToken
    $learnerToken = New-VerificationToken
    Invoke-FixtureSql @"
BEGIN;
INSERT INTO identity.users(canonical_email,display_name)
VALUES ('$staff','Staff Fixture'),('$otherStaff','Second Staff Fixture'),('$learner','Learner Fixture'),('$grantor','Fixture Grantor');
INSERT INTO identity.user_roles(user_id,role_id)
SELECT u.id,r.id FROM identity.users u JOIN identity.roles r
  ON (u.canonical_email IN ('$staff','$otherStaff') AND r.code='ADMIN')
  OR (u.canonical_email='$learner' AND r.code='LEARNER');
INSERT INTO content_catalog.content_capability_grants(grantee_id,grantor_id,capability)
SELECT a.id,b.id,c.capability::content_catalog.capability
FROM identity.users a CROSS JOIN identity.users b
CROSS JOIN (VALUES ('CONTENT_EDIT'),('CONTENT_PUBLISH')) c(capability)
WHERE a.canonical_email IN ('$staff','$otherStaff') AND b.canonical_email='$grantor';
INSERT INTO identity.verification_tokens(user_id,email_revision,token_digest,issued_at,expires_at)
SELECT id,email_revision,decode(CASE canonical_email WHEN '$staff' THEN '$($staffToken.Digest)'
       WHEN '$otherStaff' THEN '$($otherStaffToken.Digest)' ELSE '$($learnerToken.Digest)' END,'hex'),
       clock_timestamp(),clock_timestamp()+interval '15 minutes'
FROM identity.users WHERE canonical_email IN ('$staff','$otherStaff','$learner');
COMMIT;
"@
    Set-FixtureEnv BASE_M26_ARTIFACTS $evidence
    Set-FixtureEnv BASE_M26_TLS_PORT "$TlsPort"
    Set-FixtureEnv BASE_M26_NEXT_PORT "$NextPort"
    Set-FixtureEnv BASE_M26_BROWSER_ORIGIN "https://127.0.0.1:$TlsPort"

    Set-FixtureEnv BASE_STAFF_UI_FIXTURE 'true'
    $next = Start-FixtureProcess 'node.exe' $nextArguments $frontend 'frontend'
    Wait-Http "http://127.0.0.1:$NextPort/teacher" $next
    $opensslConfig = Join-Path $evidence 'openssl.cnf'
    "[req]`ndistinguished_name=dn`n[dn]" | Set-Content -LiteralPath $opensslConfig
    openssl.exe req -config $opensslConfig -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=127.0.0.1 -addext subjectAltName=IP:127.0.0.1 -keyout $keyFile -out (Join-Path $evidence 'certificate.pem') *> (Join-Path $evidence 'tls.log')
    Assert-Exit 'Generate fixture-only TLS certificate'
    $ingress = Start-FixtureProcess 'node.exe' @('staff-e2e/fixture-ingress.mjs') $frontend 'ingress'
    Wait-Http "https://127.0.0.1:$TlsPort/teacher" $ingress

    Set-FixtureEnv BASE_M26_STAFF_EMAIL $staff
    Set-FixtureEnv BASE_M26_OTHER_STAFF_EMAIL $otherStaff
    Set-FixtureEnv BASE_M26_LEARNER_EMAIL $learner
    Set-FixtureEnv BASE_M26_STAFF_TOKEN $staffToken.Raw
    Set-FixtureEnv BASE_M26_OTHER_STAFF_TOKEN $otherStaffToken.Raw
    Set-FixtureEnv BASE_M26_LEARNER_TOKEN $learnerToken.Raw
    Set-FixtureEnv BASE_M26_BROWSER_PASSWORD ('StaffFixture-' + [guid]::NewGuid().ToString('N'))
    Push-Location $frontend
    try {
        node.exe node_modules/@playwright/test/cli.js test --config playwright.staff.config.ts *> (Join-Path $evidence 'playwright.log')
        Assert-Exit 'Staff Edge acceptance'
    } finally { Pop-Location }
    Write-Host "Staff Edge acceptance completed. Evidence: $evidence"
} finally {
    foreach ($process in $processes) {
        if (!$process.HasExited) {
            Stop-Process -Id $process.Id
            if (!$process.WaitForExit(10000)) {
                Write-Warning "Fixture process $($process.Id) did not exit after stop."
            }
        }
    }
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
    foreach ($privateFile in $settingsFile, $keyFile) {
        if (Test-Path -LiteralPath $privateFile) { Remove-Item -LiteralPath $privateFile }
    }
    if ($fixture -cmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') {
        wsl.exe -d Ubuntu --exec test -f "$fixture/data/postmaster.pid"
        if ($LASTEXITCODE -eq 0) {
            wsl.exe -d Ubuntu --exec "$fixture/runtime/bin/pg_ctl" -D "$fixture/data" -m fast -w stop
            Assert-Exit 'Stop isolated PostgreSQL'
        }
    }
}
