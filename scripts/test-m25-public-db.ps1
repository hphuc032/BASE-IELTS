param(
    [ValidatePattern('^sha256:[a-f0-9]{64}$')]
    [string]$FixtureImageId = 'sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7',
    [switch]$Timing
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$tag = [Guid]::NewGuid().ToString('N')
$container = "base-ielts-staff-test-$tag"
$settings = Join-Path ([IO.Path]::GetTempPath()) "m25-public-settings-$tag.env"
$names = @('POSTGRES_PASSWORD','MAVEN_BASEDIR','BASE_TEST_M25_PUBLIC_MODE','BASE_TEST_M25_PUBLIC_URL',
    'BASE_TEST_M25_PUBLIC_PASSWORD','BASE_TEST_M25_OWNER_PASSWORD','BASE_TEST_M25_MIGRATION_PASSWORD',
    'BASE_TEST_M25_PUBLIC_TIMING','BASE_TEST_M25_DATA_FILE','BASE_TEST_M25_MIGRATION_DIR')
$saved = @{}
foreach ($name in $names) { $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }

function Invoke-FixtureSql([string]$Database, [string]$Sql) {
    $Sql | docker exec -i $container psql -Xq -v ON_ERROR_STOP=1 -U postgres -d $Database
    if ($LASTEXITCODE -ne 0) { throw "M2.5 fixture SQL failed for $Database." }
}

function Invoke-BackendTests([string]$Classes) {
    & (Join-Path $root 'backend/mvnw.cmd') -o -B -f (Join-Path $root 'backend/pom.xml') "-Dtest=$Classes" test
    if ($LASTEXITCODE -ne 0) { throw "M2.5 tests failed for $($env:BASE_TEST_M25_PUBLIC_MODE)." }
}

$started = $false
try {
    $env:POSTGRES_PASSWORD = [Guid]::NewGuid().ToString('N')
    $env:BASE_TEST_M25_OWNER_PASSWORD = $env:POSTGRES_PASSWORD
    $env:BASE_TEST_M25_PUBLIC_PASSWORD = [Guid]::NewGuid().ToString('N')
    $env:BASE_TEST_M25_MIGRATION_PASSWORD = [Guid]::NewGuid().ToString('N')
    $runtimePassword = [Guid]::NewGuid().ToString('N')
    docker run --rm -d --name $container --tmpfs /var/lib/postgresql/data --publish 127.0.0.1::5432 --env POSTGRES_PASSWORD $FixtureImageId | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Unable to start the disposable M2.5 PostgreSQL fixture.' }
    $started = $true
    $ready = $false
    for ($attempt=0; $attempt -lt 40; $attempt++) {
        docker exec $container pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'Disposable PostgreSQL did not become ready.' }
    $version = docker exec $container psql -XAtq -U postgres -d postgres -c 'show server_version_num'
    if ($LASTEXITCODE -ne 0 -or $version -ne '170012') { throw 'PostgreSQL 17.12 is required.' }
    $port = docker port $container 5432/tcp
    if ($LASTEXITCODE -ne 0 -or $port -notmatch '^127\.0\.0\.1:([0-9]+)$') { throw 'Expected an isolated loopback port.' }
    $authority = $port
    $env:MAVEN_BASEDIR = Join-Path $root 'backend'
    $env:BASE_TEST_M25_MIGRATION_DIR = Join-Path $root 'backend/src/main/resources/db/migration'
    $env:BASE_TEST_M25_DATA_FILE = Join-Path $root 'backend/src/test/postgresql/m25-public-data.sql'
    $env:BASE_TEST_M25_PUBLIC_TIMING = if ($Timing) { 'true' } else { 'false' }
    $fixtureAcl = Get-Content -LiteralPath (Join-Path $root 'backend/src/test/postgresql/m25-public-grants.sql') -Raw

    Invoke-FixtureSql postgres @"
CREATE ROLE content_public_projection_owner NOLOGIN NOINHERIT;
CREATE ROLE content_public_reader LOGIN NOINHERIT PASSWORD '$env:BASE_TEST_M25_PUBLIC_PASSWORD';
"@

    foreach ($mode in @('fresh','upgrade')) {
        $database = "m25_public_${mode}_$tag"
        Invoke-FixtureSql postgres "CREATE DATABASE $database"
        @"
BASE_DB_BOOTSTRAP_USER=postgres
BASE_DB_NAME=$database
BASE_DB_RUNTIME_USER=base_ielts_runtime
BASE_DB_RUNTIME_PASSWORD=$runtimePassword
BASE_DB_MIGRATION_USER=base_ielts_migration
BASE_DB_MIGRATION_PASSWORD=$env:BASE_TEST_M25_MIGRATION_PASSWORD
"@ | Set-Content -LiteralPath $settings -Encoding utf8
        & (Join-Path $root 'scripts/initialize-dev-db.ps1') -SettingsFile $settings -FixtureContainer $container
        $env:BASE_TEST_M25_PUBLIC_MODE = $mode
        $env:BASE_TEST_M25_PUBLIC_URL = "jdbc:postgresql://$authority/$database"
        Write-Output "M25 database fixture $container/$database, PostgreSQL $version"
        Invoke-BackendTests 'PublicProjectionDbMigrationTest'
        Invoke-FixtureSql $database $fixtureAcl
        if ($mode -eq 'fresh') {
            Invoke-FixtureSql $database (Get-Content -LiteralPath $env:BASE_TEST_M25_DATA_FILE -Raw)
        }
        Invoke-BackendTests 'PublicProjectionPostgresTest'
        if ($Timing) {
            Invoke-FixtureSql $database (Get-Content -LiteralPath (Join-Path $root 'backend/src/test/postgresql/m25-public-timing-data.sql') -Raw)
            Invoke-BackendTests 'PublicProjectionDbPerformanceTest'
        }
    }
} finally {
    if ($started) { docker stop $container | Out-Null }
    if (Test-Path -LiteralPath $settings) { Remove-Item -LiteralPath $settings }
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
}
