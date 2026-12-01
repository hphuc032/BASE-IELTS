param([switch]$IncludeCatalog, [switch]$Combined, [switch]$ExerciseMigrations, [switch]$ExerciseAuthorization,
    [switch]$ExerciseWire, [switch]$ExerciseRegression, [switch]$ExerciseStorage, [switch]$CatalogWireOnExercise,
    [switch]$RegressionOnV23,
    [switch]$PublicationStoragePrototype, [switch]$PublicationOperationsPrototype, [switch]$PublicationHttpPrototype,
    [switch]$PublicationTimingPrototype, [switch]$PublicationInstalled, [switch]$PublicationInstalledTiming,
    [ValidatePattern('^sha256:[a-f0-9]{64}$')][string]$FixtureImageId,
    [string]$WslFixtureRoot, [int]$WslPort = 55481, [int]$WslJdbcPort = $WslPort)
if ($RegressionOnV23 -and (!$ExerciseRegression -or $PublicationInstalled -or $PublicationInstalledTiming)) {
    throw 'Use RegressionOnV23 with ExerciseRegression and its existing regression workloads.'
}
if ($Combined) { $IncludeCatalog = $true }
if ($ExerciseWire -or $ExerciseRegression -or $CatalogWireOnExercise) { $ExerciseAuthorization = $true }
if ($ExerciseAuthorization) { $ExerciseMigrations = $true }
if ($PublicationInstalledTiming) { $PublicationInstalled = $true }
if ($PublicationInstalled) {
    if ($PublicationStoragePrototype -or $PublicationOperationsPrototype -or $PublicationHttpPrototype -or
        $PublicationTimingPrototype -or $ExerciseStorage -or $IncludeCatalog -or $ExerciseAuthorization -or $WslFixtureRoot) {
        throw 'Run the installed publication suite in its own disposable Docker fixture.'
    }
    $ExerciseMigrations = $true
}
if ($PublicationTimingPrototype) { $PublicationHttpPrototype = $true }
if ($PublicationHttpPrototype) { $PublicationOperationsPrototype = $true }
if ($PublicationOperationsPrototype) { $PublicationStoragePrototype = $true }
if ($PublicationStoragePrototype) {
    if ($ExerciseStorage -or $IncludeCatalog -or $ExerciseAuthorization -or $WslFixtureRoot) {
        throw 'Run the publication storage prototype in its own disposable Docker fixture.'
    }
    $ExerciseMigrations = $true
}
if ($ExerciseStorage -and ($ExerciseMigrations -or $IncludeCatalog)) { throw 'Run the V20 storage contract in its own fixture.' }
if ($ExerciseMigrations -and $IncludeCatalog) { throw 'Run Exercise migration verification separately from Catalog and Reading acceptance.' }
if ($FixtureImageId -and $WslFixtureRoot) { throw 'Select one PostgreSQL fixture source.' }

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$suffix = [Guid]::NewGuid().ToString('N')
$container = "base-ielts-staff-test-$suffix"
$imageLine = (Get-Content -LiteralPath (Join-Path $root 'compose.yaml') |
    Where-Object { $_ -match '^\s+image: postgres:17\.12-' } | Select-Object -First 1)
if (!$imageLine) { throw 'The pinned PostgreSQL fixture image was not found.' }
$image = if ($FixtureImageId) { $FixtureImageId } else { $imageLine.Trim().Substring('image: '.Length) }
$migration = Join-Path $root 'backend/src/main/resources/db/migration'
if ($WslFixtureRoot -and $WslFixtureRoot -cnotmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') {
    throw 'Expected a dedicated WSL PostgreSQL fixture.'
}
$adminPassword = if ($WslFixtureRoot) { $env:BASE_TEST_WSL_BOOTSTRAP_PASSWORD } else { [Guid]::NewGuid().ToString('N') }
if ($adminPassword -cnotmatch '^[a-f0-9]{32}$') { throw 'Expected a generated fixture password.' }
function Invoke-StaffFixtureSql([string]$Database, [string]$Sql) {
    if ($WslFixtureRoot) {
        $Sql | wsl.exe -d Ubuntu -- "$WslFixtureRoot/runtime/bin/psql" -h "$WslFixtureRoot/socket" -p $WslPort -Xq -v ON_ERROR_STOP=1 -U postgres -d $Database
    } else {
        $Sql | docker exec -i $container psql -Xq -v ON_ERROR_STOP=1 -U postgres -d $Database
    }
    if ($LASTEXITCODE) { throw "Staff fixture SQL failed in $Database with exit code $LASTEXITCODE." }
}
$migrationPassword = [Guid]::NewGuid().ToString('N')
$readerPassword = [Guid]::NewGuid().ToString('N')
$writerPassword = [Guid]::NewGuid().ToString('N')
$tempBackend = Join-Path ([IO.Path]::GetTempPath()) "base-ielts-staff-test-$suffix"
$savedEnvironment = @{}
foreach ($variable in @('POSTGRES_PASSWORD', 'BASE_TEST_STAFF_DB', 'BASE_TEST_STAFF_AUTH',
    'BASE_TEST_STAFF_MIGRATION', 'BASE_TEST_EXERCISE_MIGRATION', 'BASE_TEST_M23_BRIDGE', 'BASE_TEST_EXERCISE_WIRE', 'BASE_TEST_STAFF_MIGRATION_PASSWORD', 'BASE_TEST_STAFF_OWNER_PASSWORD', 'BASE_TEST_STAFF_READER_PASSWORD',
    'BASE_TEST_STAFF_WRITER_PASSWORD', 'BASE_TEST_CATALOG_STAFF_API', 'MAVEN_BASEDIR',
    'BASE_TEST_CATALOG_G03', 'BASE_TEST_CATALOG_G03_WIRE', 'BASE_TEST_CATALOG_ENVELOPE', 'BASE_TEST_CATALOG_ENVELOPE_READERS', 'BASE_TEST_READING_COMBINED',
    'BASE_TEST_READING_V15_FRESH_URL', 'BASE_TEST_READING_V15_UPGRADE_URL',
    'BASE_TEST_READING_STAFF_READER_PASSWORD', 'BASE_TEST_READING_STAFF_WRITER_PASSWORD',
    'BASE_TEST_EXERCISE_DB', 'BASE_TEST_EXERCISE_MIGRATION_PASSWORD', 'BASE_TEST_M24_PUBLISH_AUTH',
    'BASE_TEST_M24_PUBLISHER_PASSWORD', 'BASE_TEST_M24_PUBLICATION_HTTP', 'BASE_TEST_M24_PUBLICATION_TIMING',
    'BASE_TEST_M24_PUBLICATION_INSTALLED', 'BASE_TEST_M24_RETAINED_UPGRADE',
    'BASE_DB_BOOTSTRAP_USER', 'BASE_DB_BOOTSTRAP_PASSWORD', 'BASE_DB_MIGRATION_PASSWORD')) {
    $savedEnvironment[$variable] = [Environment]::GetEnvironmentVariable($variable, 'Process')
}
$created = $false
$wireFailures = @()
try {
    if ($WslFixtureRoot) {
        $server = wsl.exe -d Ubuntu -- "$WslFixtureRoot/runtime/bin/psql" -h "$WslFixtureRoot/socket" -p $WslPort -XAtq -U postgres -d postgres -c "select current_setting('server_version_num')"
        if ($LASTEXITCODE -or $server -ne '170012') { throw 'WSL fixture is unavailable or is not exactly PostgreSQL 17.12.' }
    } else {
        # The test process is isolated from the project's Compose database and its roles.
        $env:POSTGRES_PASSWORD = $adminPassword
        docker run --rm -d --name $container --tmpfs /var/lib/postgresql/data --publish 127.0.0.1::5432 --env POSTGRES_PASSWORD $image | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Unable to start the isolated PostgreSQL fixture.' }
        $created = $true
        $ready = $false
        for ($i = 0; $i -lt 40; $i++) {
            docker exec $container pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
            if ($LASTEXITCODE -eq 0) { $ready = $true; break }
            Start-Sleep -Milliseconds 500
        }
        if (!$ready) { throw 'Isolated PostgreSQL did not become ready.' }
        $server = docker exec $container psql -XAtq -U postgres -d postgres -c "select current_setting('server_version_num')"
        if ($LASTEXITCODE -or $server -ne '170012') { throw 'Docker fixture is unavailable or is not exactly PostgreSQL 17.12.' }
    }

    $bootstrap = @"
CREATE ROLE content_catalog_reader_owner NOLOGIN;
CREATE ROLE content_catalog_writer_owner NOLOGIN;
CREATE ROLE content_reading_reader_owner NOLOGIN;
CREATE ROLE content_reading_writer_owner NOLOGIN;
CREATE ROLE content_staff_reader LOGIN NOINHERIT PASSWORD '$readerPassword';
CREATE ROLE content_author_writer LOGIN NOINHERIT PASSWORD '$writerPassword';
"@
    $fixtureGrants = @'
GRANT USAGE ON SCHEMA account_fence_routines TO content_staff_reader, content_author_writer;
GRANT EXECUTE ON FUNCTION account_fence_routines."lockAndCheckActor"(uuid,bigint)
TO content_staff_reader, content_author_writer;
'@
    Invoke-StaffFixtureSql postgres $bootstrap
    if ($PublicationStoragePrototype -or $PublicationInstalled) {
        $publisherPassword = [Guid]::NewGuid().ToString('N')
        Invoke-StaffFixtureSql postgres "CREATE ROLE content_publisher_writer LOGIN NOINHERIT PASSWORD '$publisherPassword'"
        $env:BASE_TEST_M24_PUBLISH_AUTH = 'true'
        $env:BASE_TEST_M24_PUBLISHER_PASSWORD = $publisherPassword
    }
    $v16Path = Join-Path $migration 'V16__staff_catalog_routines.sql'
    if ((Get-FileHash -LiteralPath $v16Path).Hash -cne '2E488FC22ABA5DF1AF34FB73DE0118D46E155D0FD4BD90A85F0F4B0A12810C81') {
        throw 'V16 bytes do not match the applied Catalog migration.'
    }
    if ($Combined -or $ExerciseMigrations) {
        $v173Path = Join-Path $migration 'V17_3__reading_staff_authoring.sql'
        if ((Get-FileHash -LiteralPath $v173Path).Hash -cne '2D32EAFAF4A7889C8D1ADD753E9F24224296295606BE0B8DCF056667575C31E1') {
            throw 'V17.3 bytes do not match the reviewed Reading migration.'
        }
    }
    if ($WslFixtureRoot) { $port = $WslJdbcPort } else {
        $address = docker port $container 5432/tcp
        if ($LASTEXITCODE -ne 0 -or $address -notmatch '^127\.0\.0\.1:([0-9]+)$') {
            throw 'Unexpected isolated fixture port binding.'
        }
        $port = $Matches[1]
    }
    $env:BASE_TEST_STAFF_AUTH = 'true'
    $env:BASE_TEST_STAFF_OWNER_PASSWORD = $adminPassword
    $env:BASE_TEST_STAFF_READER_PASSWORD = $readerPassword
    $env:BASE_TEST_STAFF_WRITER_PASSWORD = $writerPassword

    New-Item -ItemType Directory -Path $tempBackend | Out-Null
    foreach ($name in @('pom.xml', 'mvnw.cmd', '.mvn', 'src')) {
        Copy-Item -LiteralPath (Join-Path $root "backend/$name") -Destination $tempBackend -Recurse
    }
    $env:MAVEN_BASEDIR = $tempBackend
    $tests = 'FoundationSecurityTest,AuthSessionsTest,StaffAuthenticationTest,CatalogInputTest,CatalogHttpInputTest'
    if ($IncludeCatalog) { $tests += ',CatalogStaffApiPostgresTest,CatalogConnectionAdmissionTest,CatalogRouteBoundaryProofTest' }
    $settingsFile = Join-Path $tempBackend 'fixture.env'
    $env:BASE_TEST_STAFF_MIGRATION_PASSWORD = $migrationPassword
    $env:BASE_TEST_CATALOG_STAFF_API = if ($IncludeCatalog) { 'true' } else { 'false' }
    $modes = @('fresh')
    if ($IncludeCatalog -or $ExerciseMigrations -or $ExerciseStorage) { $modes += 'upgrade' }
    $runs = $modes
    if ($Combined) { $runs += @('placement', 'wire-envelope-fresh', 'wire-envelope-upgrade', 'wire-fresh', 'wire-upgrade') }
    if ($CatalogWireOnExercise) {
        if (!$ExerciseWire -and !$ExerciseRegression) { $runs = @() }
        $runs += @('wire-envelope-fresh', 'wire-envelope-upgrade', 'wire-fresh', 'wire-upgrade')
    }
    foreach ($run in $runs) {
        $mode = $run -replace '^wire-(envelope-)?', ''
        $wire = $run.StartsWith('wire-')
        $dbSuffix = if ($wire) { [Guid]::NewGuid().ToString('N') } else { $suffix }
        $database = if ($ExerciseMigrations) { "staff_exercise_${mode}_$dbSuffix" } else { "staff_${mode}_$dbSuffix" }
        if ($ExerciseStorage) { $database = "exercise_${mode}_$($dbSuffix.Substring(0, 12))" }
        Invoke-StaffFixtureSql postgres "CREATE DATABASE $database"
        @"
BASE_DB_BOOTSTRAP_USER=postgres
BASE_DB_NAME=$database
BASE_DB_RUNTIME_USER=base_ielts_runtime
BASE_DB_RUNTIME_PASSWORD=$([Guid]::NewGuid().ToString('N'))
BASE_DB_MIGRATION_USER=base_ielts_migration
BASE_DB_MIGRATION_PASSWORD=$migrationPassword
"@ | Set-Content -LiteralPath $settingsFile
        try {
            if ($WslFixtureRoot) {
                & (Join-Path $root 'scripts/initialize-dev-db.ps1') -SettingsFile $settingsFile -WslFixtureRoot $WslFixtureRoot -WslPort $WslPort
            } else {
                & (Join-Path $root 'scripts/initialize-dev-db.ps1') -SettingsFile $settingsFile -FixtureContainer $container
            }
        } finally {
            Remove-Item -LiteralPath $settingsFile
        }
        $fixture = if ($WslFixtureRoot) { $WslFixtureRoot } else { $container }
        Write-Output "Staff fixture: $fixture/$database ($mode)"
        $env:BASE_TEST_STAFF_DB = "jdbc:postgresql://127.0.0.1:$port/$database"
        if ($ExerciseStorage) {
            $env:BASE_TEST_EXERCISE_MIGRATION = $mode
            $env:BASE_TEST_EXERCISE_DB = $env:BASE_TEST_STAFF_DB
            $env:BASE_TEST_EXERCISE_MIGRATION_PASSWORD = $migrationPassword
            & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=ExerciseStoragePostgresTest' test
            if ($LASTEXITCODE -ne 0) { throw "Exercise storage contract failed with exit code $LASTEXITCODE." }
            continue
        }
        if ($PublicationInstalled -or $RegressionOnV23) {
            $env:BASE_TEST_M24_PUBLICATION_INSTALLED = $mode
            $env:BASE_TEST_M24_RETAINED_UPGRADE = if ($PublicationInstalled) { 'true' } else { 'false' }
            & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=PublicationFixtureMigrationTest' test
            if ($LASTEXITCODE -ne 0) { throw "Installed publication Flyway verification failed with exit code $LASTEXITCODE." }
        }
        if ($PublicationInstalled) {
            $vectorInput = Join-Path $tempBackend 'src/test/resources/publication-intent-v1.tsv'
            docker cp $vectorInput "${container}:/tmp/m24-publication-intent-v1.tsv"
            if ($LASTEXITCODE -ne 0) { throw 'Unable to stage G01 vectors in the disposable fixture.' }
            Invoke-StaffFixtureSql $database $fixtureGrants
            foreach ($file in @('catalog-staff.sql', 'reading-staff.sql', 'exercise-passage-bridge.sql',
                'exercise-staff.sql', 'publication-staff.sql', 'publication-intent-vectors.sql',
                'publication-operations-vectors.sql', 'publication-po21-vectors.sql')) {
                $sql = Get-Content -Raw -LiteralPath (Join-Path $tempBackend "src/test/postgresql/$file")
                if ($file -in @('publication-intent-vectors.sql', 'publication-operations-vectors.sql')) {
                    $sql = $sql.Replace('publication_fixture', 'content_publication')
                }
                Invoke-StaffFixtureSql $database $sql
            }
            if (!$PublicationInstalledTiming) {
                $historyPlan = Join-Path $tempBackend 'src/test/postgresql/publication-history-plan.sql'
                Invoke-StaffFixtureSql $database (Get-Content -Raw -LiteralPath $historyPlan)
            }
            $env:BASE_TEST_M24_PUBLICATION_HTTP = 'true'
            $env:BASE_TEST_M24_PUBLICATION_TIMING = if ($PublicationInstalledTiming) { 'true' } else { 'false' }
            $testsInstalled = 'AuthSessionsTest,StaffAuthenticationTest,PublicationIntentV1Test,PublicationInputTest,PublicationResultTest,PublicationRouteBoundaryTest,PublicationStaffApiPostgresTest,PublicationDatabaseContentionPostgresTest'
            & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') "-Dtest=$testsInstalled" test
            if ($LASTEXITCODE -ne 0) { throw "Installed publication verification failed with exit code $LASTEXITCODE." }
            continue
        }
        if ($ExerciseMigrations) {
            $env:BASE_TEST_EXERCISE_MIGRATION = $mode
            if (!$RegressionOnV23) {
                & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=ExerciseFixtureMigrationTest' test
                if ($LASTEXITCODE -ne 0) { throw "Exercise fixture Flyway failed with exit code $LASTEXITCODE." }
            }
            if ($PublicationStoragePrototype) {
                foreach ($file in @('publication-storage-fixture.sql', 'publication-storage-vectors.sql')) {
                    Invoke-StaffFixtureSql $database (Get-Content -Raw -LiteralPath (Join-Path $tempBackend "src/test/postgresql/$file"))
                }
                Invoke-StaffFixtureSql $database $fixtureGrants
                Invoke-StaffFixtureSql $database @'
GRANT USAGE ON SCHEMA account_fence_routines TO content_publisher_writer;
GRANT EXECUTE ON FUNCTION account_fence_routines."lockAndCheckActor"(uuid,bigint) TO content_publisher_writer;
'@
                if ($PublicationOperationsPrototype) {
                    $sqlFiles = @('catalog-staff.sql', 'reading-staff.sql', 'exercise-passage-bridge.sql',
                        'exercise-staff.sql', 'publication-intent-fixture.sql', 'publication-operations-fixture.sql',
                        'publication-operations-vectors.sql')
                    foreach ($file in $sqlFiles) {
                        $sqlPath = Join-Path $tempBackend "src/test/postgresql/$file"
                        Invoke-StaffFixtureSql $database (Get-Content -Raw -LiteralPath $sqlPath)
                    }
                }
                $publicationTests = 'AuthSessionsTest,StaffAuthenticationTest,PublicationIntentV1Test,PublicationInputTest,PublicationResultTest'
                if ($PublicationHttpPrototype) {
                    $env:BASE_TEST_M24_PUBLICATION_HTTP = 'true'
                    $env:BASE_TEST_M24_PUBLICATION_TIMING = if ($PublicationTimingPrototype) { 'true' } else { 'false' }
                    $publicationTests += ',PublicationRouteBoundaryTest,PublicationStaffApiPostgresTest'
                }
                & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') "-Dtest=$publicationTests" test
                if ($LASTEXITCODE -ne 0) { throw "Publisher isolation and canonical encoder checks failed with exit code $LASTEXITCODE." }
                continue
            }
            if ($ExerciseAuthorization) {
                $grants = $fixtureGrants
                foreach ($file in @('catalog-staff.sql', 'reading-staff.sql', 'exercise-passage-bridge.sql', 'exercise-staff.sql')) {
                    $grants += "`n" + (Get-Content -Raw -LiteralPath (Join-Path $root "backend/src/test/postgresql/$file"))
                }
                Invoke-StaffFixtureSql $database $grants
                if ($wire) {
                    $env:BASE_TEST_CATALOG_G03 = 'true'
                    $env:BASE_TEST_CATALOG_G03_WIRE = 'true'
                    $env:BASE_TEST_CATALOG_ENVELOPE = if ($run.StartsWith('wire-envelope-')) { 'true' } else { 'false' }
                    $env:BASE_TEST_CATALOG_ENVELOPE_READERS = '3'
                    & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=CatalogG03PostgresTest#verifiesPo09AndPo10OverAnEmbeddedHttpServer' test
                    if ($LASTEXITCODE -ne 0) { $wireFailures += "Catalog ${run}: exit $LASTEXITCODE" }
                    continue
                }
                $env:BASE_TEST_M23_BRIDGE = 'true'
                & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=ExercisePassageBridgePostgresTest' test
                if ($LASTEXITCODE -ne 0) { throw "Exercise authorization and bridge regression failed with exit code $LASTEXITCODE." }
                if ($ExerciseWire) {
                    $env:BASE_TEST_EXERCISE_WIRE = 'true'
                    & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=ExerciseG03WirePostgresTest' test
                    if ($LASTEXITCODE -ne 0) {
                        $wireFailures += "Exercise ${mode}: exit $LASTEXITCODE"
                    }
                }
                if ($ExerciseRegression) {
                    $env:BASE_TEST_CATALOG_STAFF_API = 'true'
                    if ($mode -eq 'fresh') { $env:BASE_TEST_READING_V15_FRESH_URL = $env:BASE_TEST_STAFF_DB }
                    else { $env:BASE_TEST_READING_V15_UPGRADE_URL = $env:BASE_TEST_STAFF_DB }
                    & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=CatalogStaffApiPostgresTest,CatalogRouteBoundaryProofTest,ReadingRouteBoundaryTest,PassageAuthoringContractTest' test
                    if ($LASTEXITCODE -ne 0) { throw "Accepted Catalog and Reading regression failed with exit code $LASTEXITCODE." }
                }
            }
            continue
        }
        $env:BASE_TEST_STAFF_MIGRATION = $mode
        & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=StaffFixtureMigrationTest' test
        if ($LASTEXITCODE -ne 0) { throw "Staff fixture Flyway failed with exit code $LASTEXITCODE." }

        $grants = $fixtureGrants
        if ($IncludeCatalog) {
            $grants += "`n" + (Get-Content -Raw -LiteralPath (Join-Path $root 'backend/src/test/postgresql/catalog-staff.sql'))
        }
        if ($Combined -and !$wire) {
            $grants += "`n" + (Get-Content -Raw -LiteralPath (Join-Path $root 'backend/src/test/postgresql/reading-staff.sql'))
        }
        Invoke-StaffFixtureSql $database $grants

        if ($Combined -and $mode -eq 'placement') {
            $env:BASE_TEST_READING_V15_UPGRADE_URL = $env:BASE_TEST_STAFF_DB
            continue
        }
        if ($Combined -and $mode -eq 'fresh' -and !$wire) {
            $env:BASE_TEST_READING_V15_FRESH_URL = $env:BASE_TEST_STAFF_DB
        }
        $selected = $tests
        if ($wire) {
            $env:BASE_TEST_CATALOG_G03 = 'true'
            $env:BASE_TEST_CATALOG_G03_WIRE = 'true'
            $env:BASE_TEST_CATALOG_ENVELOPE_READERS = '3'
            $env:BASE_TEST_CATALOG_ENVELOPE = if ($run.StartsWith('wire-envelope-')) { 'true' } else { 'false' }
            $selected = 'CatalogG03PostgresTest#verifiesPo09AndPo10OverAnEmbeddedHttpServer'
        }
        & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') "-Dtest=$selected" test
        if ($LASTEXITCODE -ne 0) { throw "Staff integration or regression tests failed with exit code $LASTEXITCODE." }
    }
    if ($Combined -or $ExerciseRegression) {
        $env:BASE_DB_BOOTSTRAP_USER = 'postgres'
        $env:BASE_DB_BOOTSTRAP_PASSWORD = $adminPassword
        $env:BASE_DB_MIGRATION_PASSWORD = $migrationPassword
        $env:BASE_TEST_READING_STAFF_READER_PASSWORD = $readerPassword
        $env:BASE_TEST_READING_STAFF_WRITER_PASSWORD = $writerPassword
        $env:BASE_TEST_READING_COMBINED = 'true'
        & (Join-Path $tempBackend 'mvnw.cmd') -B -f (Join-Path $tempBackend 'pom.xml') '-Dtest=ReadingStaffPersistencePostgresTest' test
        if ($LASTEXITCODE -ne 0) { throw "Combined Reading/Catalog verification failed with exit code $LASTEXITCODE." }
    }
    if ($wireFailures.Count -gt 0) {
        throw "Authenticated HTTP workload failed ($($wireFailures -join ', '))."
    }
} finally {
    if ($created) { docker stop $container | Out-Null }
    foreach ($variable in $savedEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($variable, $savedEnvironment[$variable], 'Process')
    }
}
