param(
    [ValidatePattern('^sha256:[a-f0-9]{64}$')]
    [string]$FixtureImageId = 'sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7',
    [ValidatePattern('^[A-Za-z0-9_.,#*]+$')][string]$AdditionalTests = 'PublicProjectionPostgresTest',
    [switch]$Timing,
    [switch]$SchemaOnly,
    [ValidateSet('both', 'fresh', 'upgrade')][string]$History = 'both',
    [ValidatePattern('^(all|normal-([1-9]|10)|large|bundle|mix|saturation|recovery)$')]
    [string]$Workload = 'all',
    [ValidateSet('all', '2', '8')][string]$Concurrency = 'all',
    [switch]$Diagnostics,
    [ValidatePattern('^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$')][string]$WslFixtureRoot,
    [ValidateRange(1024,65535)][int]$WslPort = 55481
)

$ErrorActionPreference = 'Stop'
$focused = $Workload -ne 'all' -or $Concurrency -ne 'all'
if ($focused -and (!$Timing -or $SchemaOnly)) {
    throw 'Workload and concurrency selectors require a timing run.'
}
if ($Concurrency -eq '2' -and $Workload -in @('saturation', 'recovery')) {
    throw 'Overload and recovery use concurrency eight.'
}

if ($WslFixtureRoot -and ($History -eq 'both' -or $PSBoundParameters.ContainsKey('FixtureImageId'))) {
    throw 'Use one history per dedicated WSL fixture and no Docker image override.'
}

$root = Split-Path $PSScriptRoot
$suffix = [Guid]::NewGuid().ToString('N')
$container = "base-ielts-staff-test-$suffix"
$temporary = Join-Path ([IO.Path]::GetTempPath()) "base-ielts-m25-$suffix"
$envNames = @('MAVEN_BASEDIR', 'POSTGRES_PASSWORD', 'BASE_TEST_M25_PUBLIC_MODE', 'BASE_TEST_M25_PUBLIC_URL',
    'BASE_TEST_M25_PUBLIC_PASSWORD', 'BASE_TEST_M25_OWNER_PASSWORD', 'BASE_TEST_M25_MIGRATION_PASSWORD',
    'BASE_TEST_M25_PUBLIC_TIMING', 'BASE_TEST_M25_PUBLIC_WORKLOAD', 'BASE_TEST_M25_PUBLIC_CONCURRENCY')
$saved = @{}
foreach ($name in $envNames) { $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$started = $false
$migrationPassword = [Guid]::NewGuid().ToString('N')
$runtimePassword = [Guid]::NewGuid().ToString('N')
$readerPassword = [Guid]::NewGuid().ToString('N')
$ownerPassword = if ($WslFixtureRoot) { $env:BASE_TEST_WSL_BOOTSTRAP_PASSWORD } else { [Guid]::NewGuid().ToString('N') }
if ($ownerPassword -cnotmatch '^[a-f0-9]{32}$') { throw 'Expected the generated dedicated fixture bootstrap password.' }

function Invoke-FixturePsql {
    if ($WslFixtureRoot) {
        $input | wsl.exe -d Ubuntu -- "$WslFixtureRoot/runtime/bin/psql" -h "$WslFixtureRoot/socket" -p $WslPort @args
    } else {
        $input | docker exec -i $container psql @args
    }
}

function Invoke-FixtureSql([string]$Database, [string]$Sql) {
    $Sql | Invoke-FixturePsql -Xq -v ON_ERROR_STOP=1 -U postgres -d $Database
    if ($LASTEXITCODE -ne 0) { throw "SQL fixture operation failed in $Database with exit $LASTEXITCODE" }
}

function Invoke-FixtureTests([string]$Tests) {
    & (Join-Path $temporary 'mvnw.cmd') -o -B -f (Join-Path $temporary 'pom.xml') "-Dtest=$Tests" test
    if ($LASTEXITCODE -ne 0) { throw "Fixture tests ($Tests) exited $LASTEXITCODE" }
}

try {
    New-Item -ItemType Directory -Path $temporary | Out-Null
    foreach ($path in @('pom.xml', 'mvnw.cmd', '.mvn', 'src')) {
        Copy-Item -LiteralPath (Join-Path $root "backend/$path") -Destination $temporary -Recurse
    }
    $env:MAVEN_BASEDIR = $temporary
    if ($WslFixtureRoot) {
        $identity = Invoke-FixturePsql -XAtq -v ON_ERROR_STOP=1 -U postgres -d postgres -c @"
select current_setting('server_version_num') || '|' || current_setting('data_directory')
    || '|' || current_setting('listen_addresses') || '|' || current_setting('port')
"@
        if ($LASTEXITCODE -or $identity -ne "170012|$WslFixtureRoot/data|127.0.0.1|$WslPort") {
            throw 'Expected a dedicated loopback PostgreSQL 17.12 WSL fixture.'
        }
        $port = $WslPort
        $fixture = $WslFixtureRoot
    } else {
        $env:POSTGRES_PASSWORD = $ownerPassword
        $postgresOptions = @()
        if ($Diagnostics) {
            docker info --format 'M2.5 Docker engine={{.ServerVersion}} logicalCpus={{.NCPU}} memoryBytes={{.MemTotal}}'
            $postgresOptions = @(
                '-c', 'log_line_prefix=%m [%p] db=%d user=%u tx=%x sqlstate=%e ',
                '-c', 'log_min_error_statement=panic',
                '-c', 'log_parameter_max_length_on_error=0'
            )
        }
        docker run --rm -d --name $container --tmpfs /var/lib/postgresql/data --publish 127.0.0.1::5432 --env POSTGRES_PASSWORD $FixtureImageId @postgresOptions | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Isolated PostgreSQL startup failed' }
        $started = $true
        $ready = $false
        for ($attempt = 0; $attempt -lt 60; $attempt++) {
            docker exec $container pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
            if (!$LASTEXITCODE) { $ready = $true; break }
            Start-Sleep -Milliseconds 500
        }
        if (!$ready) { throw 'Isolated PostgreSQL did not become ready' }
        $version = docker exec $container psql -XAtq -U postgres -d postgres -c "show server_version_num"
        if ($LASTEXITCODE -or $version -ne '170012') { throw 'Expected PostgreSQL 17.12' }
        $binding = docker port $container 5432/tcp
        if ($LASTEXITCODE -or $binding -notmatch '^127\.0\.0\.1:([0-9]+)$') { throw 'Expected an isolated loopback fixture binding' }
        $port = $Matches[1]
        $fixture = $container
    }
    Invoke-FixtureSql postgres @"
CREATE ROLE content_public_projection_owner NOLOGIN NOINHERIT;
CREATE ROLE content_public_reader LOGIN NOINHERIT PASSWORD '$readerPassword';
"@
    $env:BASE_TEST_M25_PUBLIC_PASSWORD = $readerPassword
    $env:BASE_TEST_M25_OWNER_PASSWORD = $ownerPassword
    $env:BASE_TEST_M25_MIGRATION_PASSWORD = $migrationPassword
    $env:BASE_TEST_M25_PUBLIC_TIMING = if ($Timing) { 'true' } else { 'false' }
    $env:BASE_TEST_M25_PUBLIC_WORKLOAD = $Workload
    $env:BASE_TEST_M25_PUBLIC_CONCURRENCY = $Concurrency
    if ($Timing) {
        $scope = if ($focused) { 'FOCUSED DIAGNOSTIC' } else { 'UNFILTERED' }
        Write-Output "M2.5 timing selector scope=$scope workload=$Workload concurrency=$Concurrency"
    }
    $workloadFailures = @()
    $histories = if ($History -eq 'both') { @('fresh', 'upgrade') } else { @($History) }
    foreach ($mode in $histories) {
        $database = "m25_public_${mode}_$suffix"
        Invoke-FixtureSql postgres "CREATE DATABASE $database"
        $settings = Join-Path $temporary 'fixture.env'
        @"
BASE_DB_BOOTSTRAP_USER=postgres
BASE_DB_NAME=$database
BASE_DB_RUNTIME_USER=base_ielts_runtime
BASE_DB_RUNTIME_PASSWORD=$runtimePassword
BASE_DB_MIGRATION_USER=base_ielts_migration
BASE_DB_MIGRATION_PASSWORD=$migrationPassword
"@ | Set-Content -LiteralPath $settings
        try {
            $target = if ($WslFixtureRoot) { @{ WslFixtureRoot = $WslFixtureRoot; WslPort = $WslPort } } else { @{ FixtureContainer = $container } }
            & (Join-Path $PSScriptRoot 'initialize-dev-db.ps1') -SettingsFile $settings @target
        } finally {
            Remove-Item -LiteralPath $settings
        }
        $env:BASE_TEST_M25_PUBLIC_MODE = $mode
        $env:BASE_TEST_M25_PUBLIC_URL = "jdbc:postgresql://127.0.0.1:$port/$database"
        Write-Output "M2.5 fixture: $fixture/$database PostgreSQL 17.12"
        if ($WslFixtureRoot) {
            Invoke-FixtureSql $database @"
select version(), current_database(), session_user, pg_database_size(current_database()),
       current_setting('port') as port, current_setting('data_directory') as data_directory;
show server_version;
"@
        }
        Invoke-FixtureTests 'PublicProjectionFixtureMigrationTest'
        if ($Diagnostics) {
            Invoke-FixtureSql $database @"
select name, setting, unit from pg_catalog.pg_settings
where name in ('server_version', 'max_connections', 'shared_buffers', 'effective_cache_size',
               'work_mem', 'statement_timeout', 'transaction_timeout', 'synchronous_commit',
               'log_line_prefix', 'log_min_error_statement', 'log_parameter_max_length_on_error')
order by name
"@
        }
        foreach ($file in @('m25-public-grants.sql', 'm25-public-data.sql')) {
            $source = Join-Path $temporary "src/test/postgresql/$file"
            Invoke-FixtureSql $database (Get-Content -LiteralPath $source -Raw)
        }
        if ($Timing) {
            $timingSeed = Join-Path $temporary 'src/test/postgresql/m25-public-timing-data.sql'
            Invoke-FixtureSql $database (Get-Content -LiteralPath $timingSeed -Raw)
        }
        if (!$SchemaOnly) {
            try {
                Invoke-FixtureTests $AdditionalTests
            } catch {
                $workloadFailures += "$mode ($($_.Exception.Message))"
            }
        }
    }
    if ($workloadFailures.Count) { throw "M2.5 workload failures: $($workloadFailures -join ', ')" }
} finally {
    if ($started) {
        try {
            if ($Diagnostics) {
                docker inspect --format 'M2.5 fixture status={{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}} memoryLimit={{.HostConfig.Memory}} nanoCpus={{.HostConfig.NanoCpus}}' $container
                $event = '(terminating connection due to|could not (receive|send) data|unexpected EOF|database system is (ready|shut down)|received (fast|immediate|smart) shutdown|server process .*terminated|out of memory|checkpoint (starting|complete))'
                docker logs --timestamps $container 2>&1 |
                    ForEach-Object { $_.ToString() } |
                    Select-String -Pattern "^.+ (LOG|FATAL|PANIC|WARNING):\s+$event" |
                    ForEach-Object { $_.Line }
            }
        } finally {
            docker stop $container | Out-Null
        }
    }
    foreach ($name in $envNames) {
        [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process')
    }
}
