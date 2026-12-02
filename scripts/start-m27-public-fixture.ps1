[CmdletBinding(DefaultParameterSetName = 'Wsl')]
param(
    [Parameter(Mandatory, ParameterSetName = 'Docker')][switch]$Docker,
    [Parameter(Mandatory)][string]$RunDirectory,
    [Parameter(Mandatory, ParameterSetName = 'Wsl')][ValidateRange(1024,65535)][int]$WslPort,
    [Parameter(Mandatory, ParameterSetName = 'Wsl')][ValidatePattern('^/home/[a-z][a-z0-9_-]*/\.cache/base-ielts-m25-final-[A-Za-z0-9]{8}/runtime$')]
    [string]$PostgresRuntimeRoot,
    [ValidateSet('fresh', 'upgrade')][string]$History = 'fresh',
    [ValidateRange(1024,65535)][int]$IdentityPort
)

$ErrorActionPreference = 'Stop'
$backend = Join-Path (Split-Path $PSScriptRoot) 'backend'
$run = [IO.Path]::GetFullPath($RunDirectory)
if (Test-Path -LiteralPath $run) { throw 'Use a new dedicated M2.7 run directory.' }
if ($IdentityPort -and $IdentityPort -eq $WslPort) { throw 'Use different PostgreSQL and identity ports.' }
New-Item -ItemType Directory -Path $run | Out-Null
$stop = Join-Path $run 'stop'
$settings = Join-Path $run 'fixture.env'
$database = "m25_public_$($History)_$([Guid]::NewGuid().ToString('N'))"
$ownerPassword = [Guid]::NewGuid().ToString('N')
$migratorPassword = [Guid]::NewGuid().ToString('N')
$runtimePassword = [Guid]::NewGuid().ToString('N')
$readerPassword = [Guid]::NewGuid().ToString('N')
$postgresPort = $WslPort
$dockerAddress = $null
$container = $null
$ownedContainer = $false
$fixtureRoot = $null
$public = $null
$identity = $null

function Invoke-FixturePsql {
    if ($Docker) {
        $input | docker exec -i $container psql -X -v ON_ERROR_STOP=1 -U postgres @args
    } else {
        $input | wsl.exe -d Ubuntu -- "$fixtureRoot/runtime/bin/psql" -h "$fixtureRoot/socket" -p $WslPort -X -v ON_ERROR_STOP=1 -U postgres @args
    }
    if ($LASTEXITCODE -ne 0) { throw "Fixture psql exited $LASTEXITCODE." }
}

function Invoke-Maven([string[]]$Arguments, [string]$Log) {
    Push-Location $backend
    try {
        & '.\mvnw.cmd' -o -B @Arguments *> $Log
        if ($LASTEXITCODE -ne 0) { throw "Fixture Maven exited $LASTEXITCODE. See $Log." }
    } finally { Pop-Location }
}

function Start-OwnedService([string]$Program, [string[]]$Arguments, [hashtable]$Environment, [string]$Name) {
    $Environment.JAVA_TOOL_OPTIONS = $null
    $Environment.JDK_JAVA_OPTIONS = $null
    $Environment._JAVA_OPTIONS = $null
    $options = @{
        FilePath = $Program
        ArgumentList = $Arguments
        Environment = $Environment
        WorkingDirectory = $backend
        WindowStyle = 'Hidden'
        PassThru = $true
        RedirectStandardOutput = Join-Path $run "$Name.stdout.log"
        RedirectStandardError = Join-Path $run "$Name.stderr.log"
    }
    Start-Process @options
}

function Find-PublicOrigin {
    $log = Join-Path $run 'public.stdout.log'
    $deadline = [DateTime]::UtcNow.AddSeconds(120)
    while ([DateTime]::UtcNow -lt $deadline -and !$public.HasExited -and !(Test-Path -LiteralPath $stop)) {
        if (Test-Path -LiteralPath $log) {
            $ready = Select-String -LiteralPath $log -Pattern '^M2\.7 PUBLIC FIXTURE READY (http://127\.0\.0\.1:[1-9][0-9]{0,4})$' |
                Select-Object -Last 1
            if ($ready) { return $ready.Matches[0].Groups[1].Value }
        }
        Start-Sleep -Milliseconds 200
    }
    throw 'M2.7 public Tomcat did not report readiness. See public.stdout.log and public.stderr.log.'
}

function Wait-ForIdentity([string]$Origin) {
    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    while ([DateTime]::UtcNow -lt $deadline -and !$identity.HasExited -and !(Test-Path -LiteralPath $stop)) {
        try {
            $health = Invoke-RestMethod -Uri "$Origin/api/v1/health" -ConnectionTimeoutSeconds 1 -OperationTimeoutSeconds 2
            $owner = Get-NetTCPConnection -LocalAddress '127.0.0.1' -LocalPort $IdentityPort -State Listen -ErrorAction SilentlyContinue
            if ($health.status -eq 'UP' -and $owner.OwningProcess -contains $identity.Id) { return }
        } catch {}
        Start-Sleep -Milliseconds 200
    }
    throw 'M2.7 identity server did not report readiness. See identity.stdout.log and identity.stderr.log.'
}

$bootstrap = @'
set -eu
umask 077
test "$("$1/bin/postgres" --version)" = "postgres (PostgreSQL) 17.12"
root=$(mktemp -d /tmp/base-ielts-pg1712-XXXXXXXX)
ln -s "$1" "$root/runtime"
mkdir "$root/socket"
trap 'if test -f "$root/data/postmaster.pid"; then "$root/runtime/bin/pg_ctl" -D "$root/data" -m fast -w stop >&2; fi' EXIT
"$root/runtime/bin/initdb" --pgdata="$root/data" --username=postgres --encoding=UTF8 --locale-provider=builtin --builtin-locale=C.UTF-8 --auth-local=trust --auth-host=reject >"$root/init.log"
printf '%s\n' 'local all all trust' 'host all all 127.0.0.1/32 scram-sha-256' >"$root/data/pg_hba.conf"
options="-h 127.0.0.1 -k $root/socket -p $2 -c log_min_error_statement=panic -c log_parameter_max_length_on_error=0"
"$root/runtime/bin/pg_ctl" -D "$root/data" -l "$root/server.log" -o "$options" -w start >&2
printf '%s\n' "$root"
trap - EXIT
exit 0
'@

try {
    if ($Docker) {
        $endpoint = docker context inspect --format '{{.Endpoints.docker.Host}}'
        if ($LASTEXITCODE -ne 0 -or $endpoint -isnot [string] -or
            $endpoint -cnotmatch '^npipe:////\./pipe/(dockerDesktopLinuxEngine|docker_engine)$' -or
            ($env:DOCKER_HOST -and $env:DOCKER_HOST -cne $endpoint)) {
            throw 'M2.7 requires a local Windows Docker Engine endpoint.'
        }
        $image = 'sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7'
        $container = 'base-ielts-staff-test-' + [Guid]::NewGuid().ToString('N')
        $previousPassword = $env:POSTGRES_PASSWORD
        try {
            $env:POSTGRES_PASSWORD = $ownerPassword
            docker run --pull never --rm -d --name $container --tmpfs /var/lib/postgresql/data --publish 127.0.0.1::5432 --env POSTGRES_PASSWORD $image | Out-Null
            if ($LASTEXITCODE -ne 0) { throw 'Dedicated pinned PostgreSQL Docker startup failed.' }
            $ownedContainer = $true
        } finally { $env:POSTGRES_PASSWORD = $previousPassword }
        $healthy = $false
        for ($attempt = 0; $attempt -lt 60; $attempt++) {
            docker exec $container pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
            if ($LASTEXITCODE -eq 0) { $healthy = $true; break }
            Start-Sleep -Milliseconds 300
        }
        if (!$healthy) { throw 'Dedicated Docker PostgreSQL did not accept connections.' }
        $version = Invoke-FixturePsql -Atq -d postgres -c 'show server_version_num'
        if ($version -cne '170012') { throw 'Dedicated Docker fixture must run PostgreSQL 17.12.' }
        $map = docker port $container 5432/tcp
        if ($LASTEXITCODE -ne 0 -or $map -isnot [string] -or $map -cnotmatch '^127\.0\.0\.1:([1-9][0-9]{0,4})$') {
            throw 'Dedicated Docker fixture port must be published on IPv4 loopback only.'
        }
        $postgresPort = [int]$Matches[1]
        $dockerAddress = docker inspect --format '{{.NetworkSettings.Networks.bridge.IPAddress}}' $container
        if ($LASTEXITCODE -ne 0 -or $dockerAddress -isnot [string] -or $dockerAddress -cnotmatch '^\d{1,3}(\.\d{1,3}){3}$') {
            throw 'Dedicated Docker fixture address could not be attested.'
        }
        Write-Output "M2.7 PostgreSQL 17.12 container $container port $postgresPort database $database."
    } else {
        $lf = [string][char]10
        $shell = $bootstrap.Replace(([string][char]13 + $lf), $lf) + $lf
        $candidate = $shell | wsl.exe -d Ubuntu -- bash -s -- $PostgresRuntimeRoot $WslPort
        if ($LASTEXITCODE -ne 0 -or $candidate -isnot [string] -or $candidate -cnotmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') {
            throw 'Dedicated PostgreSQL 17.12 WSL fixture startup failed.'
        }
        $fixtureRoot = $candidate
        $fingerprint = Invoke-FixturePsql -Atq -d postgres -c "select current_setting('server_version_num') || '|' || current_setting('data_directory') || '|' || current_setting('listen_addresses') || '|' || current_setting('port')"
        if ($fingerprint -cne "170012|$fixtureRoot/data|127.0.0.1|$WslPort") {
            throw 'Dedicated PostgreSQL fixture identity did not match.'
        }
        "ALTER ROLE postgres PASSWORD '$ownerPassword';" | Invoke-FixturePsql -q -d postgres
        Write-Output "M2.7 PostgreSQL 17.12 fixture $fixtureRoot port $WslPort database $database."
    }
    if ($IdentityPort -eq $postgresPort) { throw 'Use different PostgreSQL and identity ports.' }
    $jdbc = "jdbc:postgresql://127.0.0.1:$($postgresPort)/$database"
    $probe = [Net.Sockets.TcpClient]::new()
    try {
        $probe.Connect([Net.IPAddress]::Loopback, $postgresPort)
    } catch {
        throw "The dedicated $($PSCmdlet.ParameterSetName) PostgreSQL fixture is unreachable on Windows loopback port $postgresPort."
    } finally { $probe.Dispose() }
    "CREATE ROLE content_public_projection_owner NOLOGIN NOINHERIT; CREATE ROLE content_public_reader LOGIN NOINHERIT PASSWORD '$readerPassword';" |
        Invoke-FixturePsql -q -d postgres
    Invoke-FixturePsql -q -d postgres -c "CREATE DATABASE $database"

    @"
BASE_DB_BOOTSTRAP_USER=postgres
BASE_DB_NAME=$database
BASE_DB_RUNTIME_USER=base_ielts_runtime
BASE_DB_RUNTIME_PASSWORD=$runtimePassword
BASE_DB_MIGRATION_USER=base_ielts_migration
BASE_DB_MIGRATION_PASSWORD=$migratorPassword
"@ | Set-Content -LiteralPath $settings
    try {
        $fixtureTarget = if ($Docker) { @{ FixtureContainer = $container } } else { @{ WslFixtureRoot = $fixtureRoot; WslPort = $WslPort } }
        & (Join-Path $PSScriptRoot 'initialize-dev-db.ps1') -SettingsFile $settings @fixtureTarget
    } finally {
        Remove-Item -LiteralPath $settings
    }

    $migrationEnvironment = @{
        BASE_TEST_M25_PUBLIC_MODE = $History
        BASE_TEST_M25_PUBLIC_URL = $jdbc
        BASE_TEST_M25_OWNER_PASSWORD = $ownerPassword
        BASE_TEST_M25_MIGRATION_PASSWORD = $migratorPassword
    }
    $saved = @{}
    try {
        foreach ($name in $migrationEnvironment.Keys) {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
            [Environment]::SetEnvironmentVariable($name, $migrationEnvironment[$name], 'Process')
        }
        Invoke-Maven @('-Dtest=PublicProjectionFixtureMigrationTest', 'test') (Join-Path $run 'migration.log')
    } finally {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
    }

    foreach ($seed in @('m25-public-grants.sql', 'm25-public-data.sql')) {
        Get-Content -Raw -LiteralPath (Join-Path $backend "src/test/postgresql/$seed") | Invoke-FixturePsql -q -d $database
    }

    if ($IdentityPort) {
        if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to the project JDK.' }
        $java = Join-Path $env:JAVA_HOME 'bin/java.exe'
        if (!(Test-Path -LiteralPath $java -PathType Leaf)) { throw 'JAVA_HOME must identify an installed JDK.' }
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $IdentityPort)
        try { $listener.Start() } catch { throw 'The requested identity port is unavailable.' } finally { $listener.Stop() }
        Invoke-Maven @('-DskipTests', 'package') (Join-Path $run 'identity-package.log')
        $jar = Join-Path $backend 'target/identity-foundation-0.1.0-SNAPSHOT.jar'
        $identityEnvironment = @{
            SPRING_CONFIG_LOCATION = 'classpath:/application.yaml'
            SPRING_PROFILES_ACTIVE = 'test'
            SPRING_APPLICATION_JSON = $null
            SPRING_APPLICATION_ADMIN_ENABLED = 'false'
            SPRING_FLYWAY_ENABLED = 'false'
            SPRING_DATASOURCE_URL = $jdbc
            SPRING_DATASOURCE_USERNAME = 'base_ielts_runtime'
            SPRING_DATASOURCE_PASSWORD = $runtimePassword
            SERVER_ADDRESS = '127.0.0.1'
            SERVER_PORT = "$IdentityPort"
            BASE_IDENTITY_ENABLED = 'true'
            BASE_IDENTITY_VERIFICATION_CAPTURE = 'true'
            BASE_CATALOG_ENABLED = 'false'
            BASE_READING_ENABLED = 'false'
            BASE_EXERCISE_ENABLED = 'false'
            BASE_PUBLICATION_ENABLED = 'false'
        }
        $identity = Start-OwnedService $java @('-jar', ('"' + $jar + '"')) $identityEnvironment 'identity'
    }

    $fixtureEnvironment = @{
        BASE_M27_PUBLIC_FIXTURE = 'true'
        BASE_M27_PUBLIC_JDBC_URL = $jdbc
        BASE_M27_PUBLIC_PASSWORD = $readerPassword
        BASE_M27_PUBLIC_STOP_FILE = $stop
        BASE_M27_PUBLIC_DOCKER_ADDRESS = $dockerAddress
    }
    $public = Start-OwnedService 'cmd.exe' @('/d', '/c',
        'mvnw.cmd -o -B spring-boot:test-run -Dspring-boot.run.main-class=com.baseielts.platform.content.publicprojection.PublicProjectionDemoServer') $fixtureEnvironment 'public'
    $ready = @{
        origin = Find-PublicOrigin
        database = $database
        postgresPort = $postgresPort
        fixtureKind = if ($Docker) { 'docker' } else { 'wsl' }
        history = $History
        serverVersion = '17.12'
    }
    if ($Docker) {
        $ready.container = $container
    } else {
        $ready.wslFixtureRoot = $fixtureRoot
        $ready.wslPort = $WslPort
    }
    if ($IdentityPort) {
        $ready.identityOrigin = "http://127.0.0.1:$IdentityPort"
        Wait-ForIdentity $ready.identityOrigin
    }
    $stagingPath = Join-Path $run 'ready.pending.json'
    $ready | ConvertTo-Json | Set-Content -LiteralPath $stagingPath
    Move-Item -LiteralPath $stagingPath -Destination (Join-Path $run 'ready.json')
    Write-Output "M2.7 fixture ready at $($ready.origin)."

    while (!(Test-Path -LiteralPath $stop)) {
        if ($public.HasExited -or ($identity -and $identity.HasExited)) { throw 'An owned M2.7 backend process exited unexpectedly.' }
        Start-Sleep -Milliseconds 200
    }
} finally {
    try {
        if ($public -and !$public.HasExited) {
            if (!(Test-Path -LiteralPath $stop)) { New-Item -ItemType File -Path $stop | Out-Null }
            if (!$public.WaitForExit(15000)) {
                $public.Kill($true)
                if (!$public.WaitForExit(5000)) { throw 'The owned public adapter did not exit.' }
                Write-Warning 'The owned public adapter did not stop normally.'
            }
        }
    } finally {
        try {
            if ($identity -and !$identity.HasExited) {
                Stop-Process -Id $identity.Id
                if (!$identity.WaitForExit(10000)) { throw 'The owned identity process did not exit promptly.' }
            }
        } finally {
            if ($ownedContainer -and $container -cmatch '^base-ielts-staff-test-[a-f0-9]{32}$') {
                docker stop --time 15 $container | Out-Null
                if ($LASTEXITCODE -ne 0) { throw 'Owned PostgreSQL container did not stop.' }
            } elseif ($fixtureRoot -cmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') {
                wsl.exe -d Ubuntu -- "$fixtureRoot/runtime/bin/pg_ctl" -D "$fixtureRoot/data" -m fast -w stop
                if ($LASTEXITCODE -ne 0) { throw 'Owned PostgreSQL fixture did not stop.' }
            }
        }
    }
}
