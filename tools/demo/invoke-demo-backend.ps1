[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Start','Stop','Status','Seed','Backup','Restore','Reset')][string]$Action,
    [Parameter(Mandatory)][string]$StateDirectory,
    [ValidatePattern('^/(?:[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+$')]
    [string]$Runtime='/home/kali/.cache/base-ielts-m25-final-GRyc3QpQ/runtime',
    [ValidateRange(1024,65535)][int]$DatabasePort=55596,
    [ValidateRange(1024,65535)][int]$BackendPort=18090,
    [ValidatePattern('^[a-z0-9][a-z0-9_-]{0,31}$')][string]$GatewayKeyId='demo',
    [string]$BackupFile,
    [string]$ConfirmReset
)
$ErrorActionPreference='Stop'
$repo=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$backend=Join-Path $repo 'backend'
$stateDir=[IO.Path]::GetFullPath($StateDirectory)
$temp=[IO.Path]::GetFullPath([IO.Path]::GetTempPath())
if (!$stateDir.StartsWith($temp,[StringComparison]::OrdinalIgnoreCase) -or
    [IO.Path]::GetFileName($stateDir) -cnotmatch '^base-ielts-local-demo-[a-zA-Z0-9_-]+$') {
    throw 'Use a dedicated base-ielts-local-demo-* directory inside the current user temporary directory.'
}
if ($Runtime -match '(?:^|/)\.{1,2}(?:/|$)' -or $DatabasePort -eq $BackendPort) {
    throw 'Expected an absolute PostgreSQL prefix and distinct nonprivileged ports.'
}
$null=New-Item -Path $stateDir -ItemType Directory -Force
if ((Get-Item -LiteralPath $stateDir).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw 'Demo state cannot be a reparse point.'
}
$stateFile=Join-Path $stateDir 'backend-state.json'
$secretFile=Join-Path $stateDir 'database-credentials.xml'
$stopMarker=Join-Path $stateDir 'backend.stop'


function Check([string]$Step) {
    if ($LASTEXITCODE -ne 0) { throw "$Step exited $LASTEXITCODE." }
}
function Save-State {
    $next = "$stateFile.next"
    [IO.File]::WriteAllText($next, ($state | ConvertTo-Json -Compress))
    [IO.File]::Move($next, $stateFile, $true)
}
function Owned-State {
    if (!$state -or $state.Root -cnotmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$' -or
        $state.Database -cnotmatch '^m25_public_fresh_[a-f0-9]{32}$' -or
        $state.Token -cnotmatch '^[a-f0-9]{32}$' -or
        [int]$state.DatabasePort -notin 1024..65535 -or [int]$state.BackendPort -notin 1024..65535) {
        throw 'Invalid or absent dedicated Demo state.'
    }
    $identity=& wsl.exe -d Ubuntu --exec cat "$($state.Root)/demo-owner"
    Check 'Read isolated PostgreSQL ownership marker'
    if ($identity -cne "$($state.Token)|$($state.Database)|$($state.DatabasePort)") {
        throw 'Dedicated Demo database ownership marker mismatch.'
    }
}
function Sql([string]$Database,[string]$Body) {
    $Body | wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/psql" -XqAt -v ON_ERROR_STOP=1 -U postgres -h "$($state.Root)/socket" -p $state.DatabasePort -d $Database 2>$null
    Check 'Dedicated Demo PostgreSQL statement'
}
function Attest {
    Owned-State
    $version=Sql postgres "select current_setting('server_version_num') || '|' || current_setting('data_directory') || '|' || current_setting('listen_addresses') || '|' || current_setting('port')"
    if ($version -cne "170012|$($state.Root)/data|127.0.0.1|$($state.DatabasePort)") {
        throw 'PostgreSQL version, loopback address, data directory or port mismatch.'
    }
}
function Owned-Backend {
    if (!$state -or !$state.BackendPid) { return }
    $process=Get-Process -Id $state.BackendPid -ErrorAction SilentlyContinue
    if ($process -and $process.StartTime.ToUniversalTime().Ticks -eq [long]$state.BackendStarted -and
        $process.ProcessName -ceq 'java') { $process }
}
function Stop-Backend {
    $process=Owned-Backend
    if (!$process) { return }
    [IO.File]::Create($stopMarker).Dispose()
    if (!$process.WaitForExit(35000)) { throw 'Owned Java process did not complete graceful shutdown.' }
}
function Stop-Database {
    Owned-State
    & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_ctl" -D "$($state.Root)/data" status *> $null
    if ($LASTEXITCODE -eq 3) { return }
    Check 'Check owned PostgreSQL status'
    Attest
    & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_ctl" -D "$($state.Root)/data" -m fast -w stop
    Check 'Stop isolated PostgreSQL'
}
function Free-Port([int]$Port) {
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$Port)
    try { $listener.Start() } finally { $listener.Stop() }
}
function Use-Environment([hashtable]$Variables,[scriptblock]$Body) {
    $before=@{}
    foreach ($key in $Variables.Keys) {
        $before[$key]=[Environment]::GetEnvironmentVariable($key,'Process')
        [Environment]::SetEnvironmentVariable($key,$Variables[$key],'Process')
    }
    try { & $Body }
    finally {
        foreach ($key in $before.Keys) { [Environment]::SetEnvironmentVariable($key,$before[$key],'Process') }
    }
}
function Build-Classpath {
    $deps=Join-Path $stateDir 'demo-classpath.txt'
    & "$backend/mvnw.cmd" -o -B -f "$backend/pom.xml" test-compile dependency:build-classpath "-Dmdep.outputFile=$deps" *> (Join-Path $stateDir 'compile.log')
    Check 'Compile Demo and accepted application'
    "$backend/target/test-classes;$backend/target/classes;" + (Get-Content -Raw -LiteralPath $deps).Trim()
}
function Credentials {
    $protected=Import-Clixml -LiteralPath $secretFile
    $plain=@{}
    foreach ($key in $protected.Keys) {
        $plain[$key]=[Net.NetworkCredential]::new('',$protected[$key]).Password
        if ($plain[$key] -cnotmatch '^[a-f0-9]{64}$') { throw 'Invalid dedicated database credential.' }
    }
    $plain
}
function New-Database {
    $name='m25_public_fresh_' + [guid]::NewGuid().ToString('N')
    $token=[guid]::NewGuid().ToString('N')
    $init=@'
set -eu
umask 077
runtime=$1
port=$2
identity=$3
test "$("$runtime/bin/postgres" --version)" = 'postgres (PostgreSQL) 17.12'
root=$(mktemp -d /tmp/base-ielts-pg1712-XXXXXXXX)
ln -s "$runtime" "$root/runtime"
mkdir "$root/socket"
printf '%s\n' "$identity" >"$root/demo-owner"
trap 'if test -f "$root/data/postmaster.pid"; then "$runtime/bin/pg_ctl" -D "$root/data" -m fast -w stop >&2; fi' EXIT
"$runtime/bin/initdb" -D "$root/data" -U postgres --locale-provider=builtin --builtin-locale=C.UTF-8 --encoding=UTF8 --auth-local=trust --auth-host=reject >"$root/init.log"
printf '%s\n' 'local all all trust' 'host all all 127.0.0.1/32 scram-sha-256' >"$root/data/pg_hba.conf"
"$runtime/bin/pg_ctl" -D "$root/data" -l "$root/server.log" -o "-h 127.0.0.1 -k $root/socket -p $port -c log_min_error_statement=panic -c log_parameter_max_length_on_error=0" -w start >&2
printf '%s\n' "$root"
trap - EXIT
exit 0
'@
    $root=$init.Replace([string][char]13,'')+[char]10 | wsl.exe -d Ubuntu --exec bash -s -- $Runtime $DatabasePort "$token|$name|$DatabasePort"
    Check 'Initialize PostgreSQL 17.12 on WSL loopback'
    [pscustomobject]@{Database=$name;DatabasePort=$DatabasePort;BackendPort=$BackendPort;Root=$root;Token=$token;
        BackendPid=$null;BackendStarted=$null;Initialized=$false;Seeded=$false;AccountsReady=$false}
}
function Bootstrap {
    $secrets=@{}
    $protected=@{}
    foreach ($key in 'runtime','migration','reader','writer','publisher','public') {
        $secrets[$key]=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
        $protected[$key]=ConvertTo-SecureString $secrets[$key] -AsPlainText -Force
    }
    $protected | Export-Clixml -LiteralPath $secretFile
    $null=Sql postgres "CREATE DATABASE $($state.Database)"
    $settings=Join-Path $stateDir 'bootstrap.tmp'
    try {
        @"
BASE_DB_BOOTSTRAP_USER=postgres
BASE_DB_NAME=$($state.Database)
BASE_DB_RUNTIME_USER=base_ielts_runtime
BASE_DB_RUNTIME_PASSWORD=$($secrets.runtime)
BASE_DB_MIGRATION_USER=base_ielts_migration
BASE_DB_MIGRATION_PASSWORD=$($secrets.migration)
"@ | Set-Content -LiteralPath $settings
        & "$repo/scripts/initialize-dev-db.ps1" -SettingsFile $settings -WslFixtureRoot $state.Root -WslPort $state.DatabasePort
    } finally { if (Test-Path -LiteralPath $settings) { Remove-Item -LiteralPath $settings } }
    $variables=@{BASE_G02_DEMO_STAFF_FIXTURE='true';BASE_G02_DEMO_MIGRATE_ONLY='true';
        BASE_G02_DEMO_JDBC_URL="jdbc:postgresql://127.0.0.1:$($state.DatabasePort)/$($state.Database)";
        BASE_G02_DEMO_MIGRATION_PASSWORD=$secrets.migration}
    Use-Environment $variables {
        & $java -cp $classpath com.baseielts.fixture.LocalTunnelDemoServer *> (Join-Path $stateDir 'flyway.log')
        Check 'Install and validate exactly V1–V24 as the migration login'
    }
    $null=Sql $state.Database @"
CREATE ROLE content_catalog_reader_owner NOLOGIN NOINHERIT;
CREATE ROLE content_catalog_writer_owner NOLOGIN NOINHERIT;
CREATE ROLE content_reading_reader_owner NOLOGIN NOINHERIT;
CREATE ROLE content_reading_writer_owner NOLOGIN NOINHERIT;
CREATE ROLE content_staff_reader LOGIN NOINHERIT PASSWORD '$($secrets.reader)';
CREATE ROLE content_author_writer LOGIN NOINHERIT PASSWORD '$($secrets.writer)';
CREATE ROLE content_publisher_writer LOGIN NOINHERIT PASSWORD '$($secrets.publisher)';
CREATE ROLE content_public_projection_owner NOLOGIN NOINHERIT;
CREATE ROLE content_public_reader LOGIN NOINHERIT PASSWORD '$($secrets.public)';
GRANT CONNECT ON DATABASE $($state.Database) TO content_staff_reader, content_author_writer, content_publisher_writer, content_public_reader;
"@
    foreach ($name in 'catalog-staff','reading-staff','exercise-passage-bridge','exercise-staff','publication-staff','m25-public-grants') {
        $null=Sql $state.Database (Get-Content -Raw -LiteralPath "$backend/src/test/postgresql/$name.sql")
    }
    $state.Initialized=$true
    Save-State
}
function Seed {
    if ($state.Seeded) { throw 'The approved synthetic seed already ran.' }
    $null=Sql $state.Database (Get-Content -Raw -LiteralPath "$backend/src/test/postgresql/m25-public-data.sql")
    $state.Seeded=$true
    Save-State
}
function Provision-Accounts {
    if ($state.AccountsReady) { throw 'The synthetic accounts were already provisioned.' }
    $accountsFile=Join-Path $stateDir 'demo-accounts.xml'
    if (Test-Path -LiteralPath $accountsFile) { throw 'Earlier account provisioning may have committed. Preserve the current fixture and use a fresh state directory.' }
    $secrets=Credentials
    $variables=@{BASE_G02_DEMO_STAFF_FIXTURE='true';BASE_G02_DEMO_PROVISION_ONLY='true';
        BASE_G02_DEMO_MIGRATE_ONLY=$null;BASE_G02_DEMO_RUNTIME_PASSWORD=$secrets.runtime;
        BASE_G02_DEMO_JDBC_URL="jdbc:postgresql://127.0.0.1:$($state.DatabasePort)/$($state.Database)"}
    $labels=@{STAFF='staff@local-demo.invalid';STUDENT_ONE='student-one@local-demo.invalid';STUDENT_TWO='student-two@local-demo.invalid'}
    $accounts=@{}
    foreach ($label in $labels.Keys) {
        $random=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)).ToLowerInvariant()
        $variables["BASE_G02_DEMO_{0}_PASSWORD" -f $label]=$random
        $accounts[$labels[$label]]=ConvertTo-SecureString $random -AsPlainText -Force
    }
    $accounts | Export-Clixml -LiteralPath $accountsFile
    $operator=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
    $variables.BASE_G02_DEMO_OPERATOR_PASSWORD=$operator
    $until=[DateTime]::UtcNow.AddMinutes(10).ToString('yyyy-MM-dd HH:mm:ss')
    $null=Sql $state.Database "ALTER ROLE deployment_operator PASSWORD '$operator' VALID UNTIL '$until UTC'"
    try {
        Use-Environment $variables {
            & $java -cp $classpath com.baseielts.fixture.LocalTunnelDemoServer *> (Join-Path $stateDir 'accounts.log')
            Check 'Provision local operator and verified learner accounts through accepted identity routines'
        }
    } finally {
        $null=Sql $state.Database 'ALTER ROLE deployment_operator PASSWORD NULL'
    }
    $null=Sql $state.Database (Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'seed-demo-content.sql'))
    $state.AccountsReady=$true
    Save-State
}
function Start-Backend {
    $secrets=Credentials
    if (Test-Path -LiteralPath $stopMarker) { Remove-Item -LiteralPath $stopMarker }
    $variables=@{BASE_G02_DEMO_STAFF_FIXTURE='true';BASE_G02_DEMO_MIGRATE_ONLY=$null;
        BASE_G02_DEMO_JDBC_URL="jdbc:postgresql://127.0.0.1:$($state.DatabasePort)/$($state.Database)";
        BASE_G02_DEMO_SERVER_PORT=[string]$state.BackendPort;BASE_G02_DEMO_STOP_FILE=$stopMarker;
        BASE_G02_DEMO_RUNTIME_PASSWORD=$secrets.runtime;BASE_G02_DEMO_READER_PASSWORD=$secrets.reader;
        BASE_G02_DEMO_WRITER_PASSWORD=$secrets.writer;BASE_G02_DEMO_PUBLISHER_PASSWORD=$secrets.publisher;
        BASE_G02_DEMO_PUBLIC_PASSWORD=$secrets.public;BASE_G02_DEMO_GATEWAY_KEY_ID=$GatewayKeyId;
        BASE_G02_DEMO_GATEWAY_KEY_HEX=$env:BASE_GATEWAY_KEY_HEX}
    $process=Use-Environment $variables {
        $launch=@{FilePath=$java;ArgumentList=@('-cp',('"' + $classpath + '"'),'com.baseielts.fixture.LocalTunnelDemoServer');
            WorkingDirectory=$backend;WindowStyle='Hidden';PassThru=$true;
            RedirectStandardOutput=(Join-Path $stateDir 'backend.stdout.log');RedirectStandardError=(Join-Path $stateDir 'backend.stderr.log')}
        Start-Process @launch
    }
    $state.BackendPid=$process.Id
    $state.BackendStarted=$process.StartTime.ToUniversalTime().Ticks
    Save-State
    $origin="http://127.0.0.1:$($state.BackendPort)"
    $deadline=[DateTime]::UtcNow.AddSeconds(60)
    do {
        if ($process.HasExited) { throw 'Owned Demo JVM exited before becoming healthy.' }
        try {
            $health=Invoke-RestMethod -Uri "$origin/api/v1/health" -TimeoutSec 1
            if ($health.status -ceq 'UP') {
                $direct=Invoke-WebRequest -Uri "$origin/api/v1/public/courses" -SkipHttpErrorCheck -TimeoutSec 2
                if ($direct.StatusCode -eq 403) { return $origin }
                throw 'Unsigned access to the public projection was not denied.'
            }
        } catch [System.Net.Http.HttpRequestException], [System.OperationCanceledException] {}
        Start-Sleep -Milliseconds 200
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Owned Demo JVM did not report health.'
}
function Archive-Path([switch]$Existing) {
    if (!$BackupFile -or ![IO.Path]::IsPathFullyQualified($BackupFile)) { throw 'Specify an absolute archive path outside the checkout.' }
    $archive=[IO.Path]::GetFullPath($BackupFile)
    if ($archive.StartsWith($repo+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetExtension($archive) -cne '.dump' -or
        ([bool]$Existing -xor (Test-Path -LiteralPath $archive -PathType Leaf))) {
        throw 'Use an external .dump archive; it must be new for backup and existing for restore.'
    }
    $linux=& wsl.exe -d Ubuntu --exec wslpath -a $archive.Replace('\','/')
    Check 'Resolve external backup file on WSL'
    if ($linux -notmatch '^/mnt/[a-z]/') { throw 'Expected an external Windows archive under /mnt.' }
    [pscustomobject]@{Windows=$archive;Linux=$linux}
}
$lockPath = Join-Path $stateDir 'backend-state.lock'
$lock = [IO.File]::Open($lockPath,[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
try {
    $state=if (Test-Path -LiteralPath $stateFile) { Get-Content -Raw -LiteralPath $stateFile | ConvertFrom-Json }
    switch ($Action) {
    'Start' {
        if (Owned-Backend) { throw 'The owned backend is already running.' }
        if ($env:BASE_GATEWAY_KEY_HEX -cnotmatch '^[a-f0-9]{64}$') { throw 'Missing launcher-owned lowercase hex BASE_GATEWAY_KEY_HEX.' }
        if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to a Java 21 JDK.' }
        $java=Join-Path $env:JAVA_HOME 'bin/java.exe'
        $version=& $java -version 2>&1
        Check 'Verify Java'
        if (($version | Select-Object -First 1).ToString() -notmatch 'version "21(?:[.+"]|$)') { throw 'Java 21 required.' }
        if ($state -and !$state.Initialized) { throw 'Incomplete initialization. Stop and preserve the old state directory, then use a fresh one.' }
        $classpath=Build-Classpath
        Free-Port $(if ($state) { $state.BackendPort } else { $BackendPort })
        try {
            if (!$state) {
                Free-Port $DatabasePort
                $state=New-Database
                Save-State
                Attest
                Bootstrap
            } else {
                Owned-State
                & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_ctl" -D "$($state.Root)/data" status *> $null
                if ($LASTEXITCODE -eq 3) {
                    Free-Port $state.DatabasePort
                    $options="-h 127.0.0.1 -k $($state.Root)/socket -p $($state.DatabasePort) -c log_min_error_statement=panic -c log_parameter_max_length_on_error=0"
                    & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_ctl" -D "$($state.Root)/data" -l "$($state.Root)/server.log" -o $options -w start
                    Check 'Restart owned PostgreSQL'
                } else { Check 'Check owned PostgreSQL status' }
                Attest
            }
            if (!$state.Seeded) { Seed }; if (!$state.AccountsReady) { Provision-Accounts }
            Start-Backend
        } catch {
            $failure=$_
            if ($state) {
                try { Stop-Backend; Stop-Database } catch { Write-Warning 'Inspect owned processes using the retained state.' }
            }
            throw $failure
        }
    }
    'Stop' { Owned-State; Stop-Backend; Stop-Database }
    'Status' {
        Owned-State
        $process=Owned-Backend
        & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_ctl" -D "$($state.Root)/data" status *> $null
        [pscustomobject]@{PostgreSQL=($LASTEXITCODE -eq 0);PostgreSQLPort=$state.DatabasePort;Database=$state.Database;
            Backend=($null -ne $process);BackendPort=$state.BackendPort;Seeded=$state.Seeded;AccountsReady=$state.AccountsReady} | ConvertTo-Json -Compress
    }
    'Seed' { if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to Java 21.' }; $java=Join-Path $env:JAVA_HOME 'bin/java.exe'; $classpath=Build-Classpath; Attest; if (!$state.Seeded) { Seed }; Provision-Accounts }
    'Backup' {
        Attest
        $archive=Archive-Path
        & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_dump" --format=custom --host="$($state.Root)/socket" --port=$($state.DatabasePort) --username=postgres --file=$($archive.Linux) $state.Database
        Check 'Backup owned PostgreSQL'
        Get-FileHash -LiteralPath $archive.Windows
    }
    'Restore' {
        Attest
        $archive=Archive-Path -Existing
        $target='g02_demo_restore_' + [guid]::NewGuid().ToString('N')
        $null=Sql postgres "CREATE DATABASE $target TEMPLATE template0"
        & wsl.exe -d Ubuntu --exec "$($state.Root)/runtime/bin/pg_restore" --single-transaction --exit-on-error --host="$($state.Root)/socket" --port=$($state.DatabasePort) --username=postgres --dbname=$target $archive.Linux
        Check 'Restore into a fresh nonserving Demo database'
        $history=Sql $target "select count(*) || '|' || max(checksum) filter (where version = '24') from identity.flyway_schema_history where version is not null and success"
        if ($history -cne '25|2117271771') { throw 'Unexpected restored migration history.' }
        [pscustomobject]@{Database=$target;ArchiveSha256=(Get-FileHash -LiteralPath $archive.Windows).Hash;Verified=$history}
    }
    'Reset' {
        Owned-State
        if ($ConfirmReset -cne $state.Database) { throw 'Reset confirmation must match the exact owned Demo database name.' }
        Stop-Backend
        Stop-Database
        $suffix=[DateTime]::UtcNow.ToString('yyyyMMddTHHmmssffff')
        Move-Item -LiteralPath $stateFile -Destination "$stateFile.$suffix.retired"
        if (Test-Path -LiteralPath $secretFile) { Move-Item -LiteralPath $secretFile -Destination "$secretFile.$suffix.retired" }
        $accountsFile=Join-Path $stateDir 'demo-accounts.xml'
        if (Test-Path -LiteralPath $accountsFile) { Move-Item -LiteralPath $accountsFile -Destination "$accountsFile.$suffix.retired" }
        Write-Output 'Demo stopped and detached; prior fixture remains recoverable. Start creates a new dedicated fixture.'
    }
}
} finally { $lock.Dispose() }
