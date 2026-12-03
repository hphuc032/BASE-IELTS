param(
    [ValidateSet('fresh','upgrade')][string]$History='fresh',
    [ValidateSet('Integrated','Staff','Student')][string]$Suite='Integrated',
    [ValidateRange(1024,65535)][int]$StaffPort=18128,
    [ValidateRange(1024,65535)][int]$NextPort=3328,
    [ValidateRange(1024,65535)][int]$TlsPort=3448,
    [ValidatePattern('^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$')][string]$WslFixtureRoot,
    [ValidateRange(1024,65535)][int]$WslPort=55572,
    [ValidateRange(1024,65535)][int]$WslJdbcPort=$WslPort,
    [ValidatePattern('^172\.(1[6-9]|2[0-9]|3[01])\.\d{1,3}\.\d{1,3}$')][string]$WslAddress,
    [switch]$ManualStudent
)
$ErrorActionPreference='Stop'
if ($ManualStudent -and $Suite -ne 'Student') { throw 'Manual public ingress only serves the Student fixture.' }
$root=Split-Path $PSScriptRoot -Parent
$backend=Join-Path $root 'backend'
$frontend=Join-Path $root 'frontend'
$java=Join-Path $env:JAVA_HOME 'bin/java.exe'
$javac=Join-Path $env:JAVA_HOME 'bin/javac.exe'
if (!(Test-Path -LiteralPath $java) -or !(Test-Path -LiteralPath (Join-Path $frontend 'node_modules/@playwright/test/cli.js'))) {
    throw 'Set JAVA_HOME and install the locked frontend dependencies.'
}
if (@(@($StaffPort,$NextPort,$TlsPort,$WslPort)|Sort-Object -Unique).Count -ne 4) { throw 'Use distinct loopback ports.' }
if (!$WslFixtureRoot) {
    $endpoint=docker context inspect --format '{{.Endpoints.docker.Host}}'
    if ($LASTEXITCODE -or $endpoint -cnotmatch '^npipe:////\./pipe/(dockerDesktopLinuxEngine|docker_engine)$' -or
        ($env:DOCKER_HOST -and $env:DOCKER_HOST -cne $endpoint)) { throw 'Use the local Windows Docker Engine.' }
}
$id=[Guid]::NewGuid().ToString('N')
$evidence=(New-Item -ItemType Directory (Join-Path ([IO.Path]::GetTempPath()) "base-ielts-m28-$History-$id")).FullName
$settings=Join-Path $evidence 'fixture.env'
$key=Join-Path $evidence 'private.key'
$stop=Join-Path $evidence 'stop'
$db="m25_public_$($History)_$id"
$container="base-ielts-staff-test-$id"
$owned=$false
$public=$null
$processes=[Collections.Generic.List[Diagnostics.Process]]::new()
$secrets=@{}
foreach($role in 'owner','runtime','migration','public','reader','writer','publisher','browser'){
    $secrets[$role]=[Guid]::NewGuid().ToString('N')+[Guid]::NewGuid().ToString('N')
}

function Check([string]$Step){
    if($LASTEXITCODE){throw "$Step exited $LASTEXITCODE. Evidence $evidence"}
}
function Sql {
    if ($WslFixtureRoot) {
        $input | wsl.exe -d Ubuntu --exec "$WslFixtureRoot/runtime/bin/psql" -h "$WslFixtureRoot/socket" -p $WslPort -XqAt -v ON_ERROR_STOP=1 -U postgres @args
    } else {
        $input | docker exec -i $container psql -XqAt -v ON_ERROR_STOP=1 -U postgres @args
    }
    Check 'Fixture SQL'
}
function With-Environment([hashtable]$Vars,[scriptblock]$Action){
    $prior=@{}
    foreach($k in $Vars.Keys){
        $prior[$k]=[Environment]::GetEnvironmentVariable($k,'Process')
        [Environment]::SetEnvironmentVariable($k,$Vars[$k],'Process')
    }
    try { & $Action } finally { foreach($k in $prior.Keys){[Environment]::SetEnvironmentVariable($k,$prior[$k],'Process')} }
}
function Launch([string]$Exe,[string[]]$Arguments,[string]$Dir,[string]$Label,[hashtable]$Vars){
    foreach($option in 'JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS'){$Vars[$option]=$null}
    $Vars.BASE_TEST_WSL_BOOTSTRAP_PASSWORD=$null
    $params=@{FilePath=$Exe;ArgumentList=$Arguments;WorkingDirectory=$Dir;Environment=$Vars;WindowStyle='Hidden';PassThru=$true
        RedirectStandardOutput=(Join-Path $evidence "$Label.stdout.log");RedirectStandardError=(Join-Path $evidence "$Label.stderr.log")}
    $process=Start-Process @params
    $processes.Add($process)
    $process
}
function Wait-Http([string]$Url,[Diagnostics.Process]$Process,[int]$Status=200){
    $until=[DateTime]::UtcNow.AddSeconds(70)
    do {
        if($Process.HasExited){throw "Owned process exited before readiness. Evidence $evidence"}
        try {
            $response=Invoke-WebRequest -Uri $Url -SkipCertificateCheck -SkipHttpErrorCheck -TimeoutSec 2
            if($response.StatusCode -eq $Status){return}
        } catch {}
        Start-Sleep -Milliseconds 250
    } while([DateTime]::UtcNow -lt $until)
    throw "Expected HTTP $Status from $Url. Evidence $evidence"
}

try {
    Write-Host "M2.8 evidence: $evidence"
    foreach($port in $StaffPort,$NextPort,$TlsPort){
        $socket=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$port)
        try {$socket.Start()} finally {$socket.Stop()}
    }
    if ($WslFixtureRoot) {
        $attestation=Sql -d postgres -c "select current_setting('server_version_num') || '|' || current_setting('data_directory') || '|' || current_setting('listen_addresses') || '|' || current_setting('port')"
        $listen='127.0.0.1'
        if($WslAddress){
            $actual=wsl.exe -d Ubuntu --exec hostname -I
            if($LASTEXITCODE -or $WslAddress -cnotin $actual.Trim().Split(' ')){throw 'Unexpected WSL interface address.'}
            $listen+=",$WslAddress"
        }
        if($attestation -cne "170012|$WslFixtureRoot/data|$listen|$WslPort"){throw 'Expected a dedicated PostgreSQL 17.12 WSL fixture.'}
        $pgPort=$WslJdbcPort
        $address=$null
        $fixture=@{WslFixtureRoot=$WslFixtureRoot;WslPort=$WslPort}
        Sql -d postgres -c "ALTER ROLE postgres PASSWORD '$($secrets.owner)'"
        Write-Host "M2.8 PostgreSQL 17.12 $WslFixtureRoot $db $History"
    } else {
        With-Environment @{POSTGRES_PASSWORD=$secrets.owner} {
            docker run --pull never --rm -d --name $container --tmpfs /var/lib/postgresql/data --publish 127.0.0.1::5432 --env POSTGRES_PASSWORD sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7 | Out-Null
            Check 'Start owned PostgreSQL'
        }
        $owned=$true
        $ready=$false
        foreach($i in 1..60){
            docker exec $container pg_isready -h 127.0.0.1 -U postgres *> $null
            if(!$LASTEXITCODE){$ready=$true;break}
            Start-Sleep -Milliseconds 350
        }
        if(!$ready -or (Sql -d postgres -c 'show server_version_num') -cne '170012'){throw 'Expected local PostgreSQL 17.12.'}
        $binding=docker port $container 5432/tcp
        if($LASTEXITCODE -or $binding -cnotmatch '^127\.0\.0\.1:([1-9][0-9]{3,4})$'){throw 'Expected a loopback-only database port.'}
        $pgPort=[int]$Matches[1]
        $address=docker inspect --format '{{.NetworkSettings.Networks.bridge.IPAddress}}' $container
        if($LASTEXITCODE -or $address -cnotmatch '^\d{1,3}(\.\d{1,3}){3}$'){throw 'Expected the attested Docker bridge address.'}
        $fixture=@{FixtureContainer=$container}
        Write-Host "M2.8 PostgreSQL 17.12 $container $db $History"
    }
    $jdbc="jdbc:postgresql://127.0.0.1:$pgPort/$db"
    Sql -d postgres -c "CREATE DATABASE $db"
    @"
BASE_DB_BOOTSTRAP_USER=postgres
BASE_DB_NAME=$db
BASE_DB_RUNTIME_USER=base_ielts_runtime
BASE_DB_RUNTIME_PASSWORD=$($secrets.runtime)
BASE_DB_MIGRATION_USER=base_ielts_migration
BASE_DB_MIGRATION_PASSWORD=$($secrets.migration)
"@ | Set-Content -LiteralPath $settings
    try { & "$PSScriptRoot/initialize-dev-db.ps1" -SettingsFile $settings @fixture } finally { Remove-Item -LiteralPath $settings }
    With-Environment @{
        BASE_TEST_M25_PUBLIC_MODE=$History; BASE_TEST_M25_PUBLIC_URL=$jdbc
        BASE_TEST_M25_OWNER_PASSWORD=$secrets.owner; BASE_TEST_M25_MIGRATION_PASSWORD=$secrets.migration
    } {
        & "$backend/mvnw.cmd" -o -B -f "$backend/pom.xml" '-Dtest=PublicProjectionFixtureMigrationTest' test *> (Join-Path $evidence 'migration.log')
        Check 'Flyway migrated, validated and reran the accepted history'
    }
    @"
CREATE ROLE content_catalog_reader_owner NOLOGIN NOINHERIT;
CREATE ROLE content_catalog_writer_owner NOLOGIN NOINHERIT;
CREATE ROLE content_reading_reader_owner NOLOGIN NOINHERIT;
CREATE ROLE content_reading_writer_owner NOLOGIN NOINHERIT;
CREATE ROLE content_staff_reader LOGIN NOINHERIT PASSWORD '$($secrets.reader)';
CREATE ROLE content_author_writer LOGIN NOINHERIT PASSWORD '$($secrets.writer)';
CREATE ROLE content_publisher_writer LOGIN NOINHERIT PASSWORD '$($secrets.publisher)';
CREATE ROLE content_public_projection_owner NOLOGIN NOINHERIT;
CREATE ROLE content_public_reader LOGIN NOINHERIT PASSWORD '$($secrets.public)';
GRANT CONNECT ON DATABASE $db TO content_staff_reader, content_author_writer, content_publisher_writer, content_public_reader;
"@ | Sql -d $db
    foreach($name in 'catalog-staff','reading-staff','exercise-passage-bridge','exercise-staff','publication-staff','m25-public-grants'){
        Get-Content -Raw -LiteralPath "$backend/src/test/postgresql/$name.sql" | Sql -d $db
    }
    if($Suite -eq 'Student'){
        Get-Content -Raw -LiteralPath "$backend/src/test/postgresql/m25-public-data.sql" | Sql -d $db
    }

    $accounts=@{}
    foreach($kind in 'STAFF','OTHER_STAFF','LEARNER'){
        $raw=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+','-').Replace('/','_')
        $digest=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::ASCII.GetBytes($raw)))
        $accounts[$kind]=@{Email="$($kind.ToLowerInvariant().Replace('_','-'))-$id@identity-test.invalid";Token=$raw;Digest=$digest}
    }
    $staff=$accounts.STAFF; $other=$accounts.OTHER_STAFF; $learner=$accounts.LEARNER
    $grantor="grantor-$id@identity-test.invalid"
    @"
BEGIN;
INSERT INTO identity.users(canonical_email,display_name)
VALUES ('$($staff.Email)','Staff Fixture'),('$($other.Email)','Second Staff Fixture'),('$($learner.Email)','Learner Fixture'),('$grantor','Fixture Grantor');
INSERT INTO identity.user_roles(user_id,role_id)
SELECT u.id,r.id FROM identity.users u JOIN identity.roles r
 ON (u.canonical_email IN ('$($staff.Email)','$($other.Email)') AND r.code='ADMIN') OR (u.canonical_email='$($learner.Email)' AND r.code='LEARNER');
INSERT INTO content_catalog.content_capability_grants(grantee_id,grantor_id,capability)
SELECT a.id,b.id,c.capability::content_catalog.capability FROM identity.users a CROSS JOIN identity.users b
CROSS JOIN (VALUES ('CONTENT_EDIT'),('CONTENT_PUBLISH')) c(capability)
WHERE a.canonical_email IN ('$($staff.Email)','$($other.Email)') AND b.canonical_email='$grantor';
INSERT INTO identity.verification_tokens(user_id,email_revision,token_digest,issued_at,expires_at)
SELECT id,email_revision,decode(CASE canonical_email WHEN '$($staff.Email)' THEN '$($staff.Digest)'
 WHEN '$($other.Email)' THEN '$($other.Digest)' ELSE '$($learner.Digest)' END,'hex'),clock_timestamp(),clock_timestamp()+interval '20 minutes'
FROM identity.users WHERE canonical_email IN ('$($staff.Email)','$($other.Email)','$($learner.Email)');
COMMIT;
"@ | Sql -d $db

    $dependency=Join-Path $evidence 'classpath.txt'
    & "$backend/mvnw.cmd" -o -B -f "$backend/pom.xml" test-compile dependency:build-classpath "-Dmdep.outputFile=$dependency" *> (Join-Path $evidence 'compile.log')
    Check 'Compile approved fixture adapters'
    $cp="$backend/target/test-classes;$backend/target/classes;"+(Get-Content -Raw -LiteralPath $dependency).Trim()
    $adapter=& "$PSScriptRoot/prepare-m28-staff-fixture.ps1"
    & $javac -encoding UTF-8 -cp $cp -d $adapter.classes $adapter.source $adapter.publicSource *> (Join-Path $evidence 'adapter.log')
    Check 'Compile guarded M2.8 Staff adapter'
    Write-Host "M2.8 generated Staff adapter SHA-256 $($adapter.generatedSha256)"
    $staffProcess=Launch $java @('-cp',('"'+$adapter.classes+';'+$cp+'"'),$adapter.className) $backend 'staff' @{
        BASE_M28_STAFF_FIXTURE='true';BASE_M28_JDBC_URL=$jdbc;BASE_M28_DOCKER_ADDRESS=$address;BASE_M28_SERVER_PORT="$StaffPort"
        BASE_M28_WSL_PORT=$(if ($WslFixtureRoot) { "$WslPort" });BASE_M28_WSL_ADDRESS=$WslAddress
        BASE_M28_RUNTIME_PASSWORD=$secrets.runtime;BASE_M28_READER_PASSWORD=$secrets.reader
        BASE_M28_WRITER_PASSWORD=$secrets.writer;BASE_M28_PUBLISHER_PASSWORD=$secrets.publisher
    }
    $staffOrigin="http://127.0.0.1:$StaffPort"
    Wait-Http "$staffOrigin/api/v1/health" $staffProcess
    Wait-Http "$staffOrigin/api/v1/teacher/courses" $staffProcess 401
    $public=Launch $java @('-cp',('"'+$adapter.classes+';'+$cp+'"'),$adapter.publicClassName) $backend 'public' @{
        BASE_M27_PUBLIC_FIXTURE='true';BASE_M27_PUBLIC_JDBC_URL=$jdbc;BASE_M27_PUBLIC_PASSWORD=$secrets.public
        BASE_M27_PUBLIC_STOP_FILE=$stop;BASE_M27_PUBLIC_DOCKER_ADDRESS=$address
        BASE_M28_WSL_PORT=$(if ($WslFixtureRoot) { "$WslPort" });BASE_M28_WSL_ADDRESS=$WslAddress
    }
    $deadline=[DateTime]::UtcNow.AddSeconds(60)
    do {
        if($public.HasExited){throw "Public projector exited. Evidence $evidence"}
        $ready=Select-String -LiteralPath (Join-Path $evidence 'public.stdout.log') -Pattern '^M2\.7 PUBLIC FIXTURE READY (http://127\.0\.0\.1:([1-9][0-9]{3,4}))$' | Select-Object -Last 1
        if($ready){break}
        Start-Sleep -Milliseconds 200
    } while([DateTime]::UtcNow -lt $deadline)
    if(!$ready){throw "Public projector did not report readiness. Evidence $evidence"}
    $projection=$ready.Matches[0].Groups[1].Value
    $publicPort=$ready.Matches[0].Groups[2].Value
    Wait-Http "$projection/api/v1/public/courses" $public
    $nextVariables=@{BASE_BACKEND_ORIGIN=$staffOrigin;BASE_STUDENT_FIXTURE_ORIGIN=$projection;BASE_STAFF_UI_FIXTURE=$null;BASE_STUDENT_UI_FIXTURE=$null}
    With-Environment $nextVariables {
        npm.cmd --prefix $frontend run build -- --webpack *> (Join-Path $evidence 'build.log')
        Check 'Build Next frontend'
    }
    $nextArgs=@('node_modules/next/dist/bin/next','start','-H','127.0.0.1','-p',"$NextPort")
    $direct="http://127.0.0.1:$NextPort"
    $default=Launch 'node.exe' $nextArgs $frontend 'default' $nextVariables.Clone()
    foreach($path in '/teacher','/student'){Wait-Http "$direct$path" $default 404}
    Stop-Process -Id $default.Id
    if(!$default.WaitForExit(10000)){throw 'Default frontend did not stop.'}
    $nextVariables.BASE_STAFF_UI_FIXTURE='true';$nextVariables.BASE_STUDENT_UI_FIXTURE='true'
    $next=Launch 'node.exe' $nextArgs $frontend 'frontend' $nextVariables
    Wait-Http "$direct/student" $next
    $config=Join-Path $evidence 'openssl.cnf'
    @('[req]','distinguished_name=dn','[dn]') | Set-Content -LiteralPath $config
    openssl.exe req -config $config -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=127.0.0.1 -addext subjectAltName=IP:127.0.0.1 -keyout $key -out (Join-Path $evidence 'certificate.pem') *> (Join-Path $evidence 'tls.log')
    Check 'Generate loopback TLS certificate'
    $origin="https://127.0.0.1:$TlsPort"
    $vars=@{BASE_M28_FIXTURE='true';BASE_M27_PUBLIC_FIXTURE='true';BASE_M28_TLS_PORT="$TlsPort";BASE_M28_NEXT_PORT="$NextPort";BASE_M28_SERVER_PORT="$StaffPort";BASE_M28_PUBLIC_PORT=$publicPort
        BASE_M27_ARTIFACTS=$evidence;BASE_M27_BROWSER_ORIGIN=$origin;BASE_M26_ARTIFACTS=$evidence;BASE_M26_BROWSER_ORIGIN=$origin;BASE_M26_STAFF_FIXTURE='true'}
    if ($Suite -eq 'Staff') {
        $vars.BASE_M26_TLS_PORT="$TlsPort"; $vars.BASE_M26_NEXT_PORT="$NextPort"; $vars.BASE_M26_SERVER_PORT="$StaffPort"
        $ingress=Launch 'node.exe' @('staff-e2e/fixture-ingress.mjs') $frontend 'ingress' $vars.Clone()
        Wait-Http "$origin/teacher" $ingress
    } elseif ($Suite -eq 'Student') {
        $vars.BASE_M27_TLS_PORT="$TlsPort"; $vars.BASE_M27_NEXT_PORT="$NextPort"
        $vars.BASE_STUDENT_FIXTURE_ORIGIN=$projection; $vars.BASE_M27_IDENTITY_ORIGIN=$staffOrigin
        $ingress=Launch 'node.exe' @('student-e2e/fixture-ingress.mjs') $frontend 'ingress' $vars.Clone()
        Wait-Http "$origin/student" $ingress
    } else {
        $ingress=Launch 'node.exe' @('fixtures/m28-ingress.mjs') $frontend 'ingress' $vars.Clone()
        Wait-Http "$origin/student" $ingress
    }
    $vars.BASE_TEST_WSL_BOOTSTRAP_PASSWORD=$null
    foreach($kind in $accounts.Keys){
        $fixtureAccount=if($Suite -ne 'Student'){$accounts[$kind]}
        $vars["BASE_M26_"+$kind+"_EMAIL"]=$fixtureAccount.Email
        $vars["BASE_M26_"+$kind+"_TOKEN"]=$fixtureAccount.Token
    }
    $vars.BASE_M26_BROWSER_PASSWORD=$(if($Suite -ne 'Student'){$secrets.browser})
    $config=switch ($Suite) {
        'Staff' {'playwright.staff.config.ts'}
        'Student' {'playwright.student.config.ts'}
        'Integrated' {'playwright.m28.config.ts'}
    }
    With-Environment $vars {
        Push-Location $frontend
        try {node.exe node_modules/@playwright/test/cli.js test --config $config *> (Join-Path $evidence 'playwright.log');Check "$Suite Edge"} finally {Pop-Location}
    }
    if($Suite -eq 'Integrated'){
        $facts=Get-Content -LiteralPath (Join-Path $evidence 'm28-browser-lifecycle.json') -Raw | ConvertFrom-Json | ConvertTo-Json -Compress -Depth 10
        Get-Content -LiteralPath "$backend/src/test/postgresql/m28-shared-assertions.sql" -Raw |
            Sql -d $db -v "evidence=$facts" | Set-Content -LiteralPath (Join-Path $evidence 'same-state.log')
    } elseif ($Suite -eq 'Student') {
        $pending=@'
BEGIN READ ONLY;
SELECT status = 'PENDING' AND password_hash IS NULL AND verified_at IS NULL AND verification_method IS NULL
FROM identity.users WHERE canonical_email = 'student-fixture-pending@identity-test.invalid';
COMMIT;
'@ | Sql -d $db
        if ($pending -cne 't') { throw 'The retained Student PENDING account state changed.' }
        Write-Host 'Read-only observer confirmed the retained Student fixture account remains PENDING.'
    }
    Write-Host "M2.8 $Suite Edge passed. Evidence $evidence"
    if ($ManualStudent) {
        $manualPort=3449
        $manualVariables=$vars.Clone()
        foreach ($name in @($manualVariables.Keys | Where-Object {$_ -like 'BASE_M26_*'})) { $manualVariables.Remove($name) }
        $manualVariables.Remove('BASE_M27_IDENTITY_ORIGIN')
        $manualVariables.BASE_M28_MANUAL_PUBLIC='true'
        $manualVariables.BASE_M28_TLS_PORT="$manualPort"
        $manual=Launch 'node.exe' @('fixtures/m28-ingress.mjs') $frontend 'manual' $manualVariables
        $manualOrigin="http://127.0.0.1:$manualPort"
        Wait-Http "$manualOrigin/student" $manual
        Wait-Http "$manualOrigin/api/v1/teacher/courses" $manual 404
        Wait-Http "$manualOrigin/api/v1/auth/csrf" $manual 404
        Write-Host "M2.8 MANUAL READY $manualOrigin/student evidence $evidence"
        $deadline=[DateTime]::UtcNow.AddMinutes(35)
        while (!(Test-Path -LiteralPath $stop) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Seconds 1 }
    }
} finally {
    if($public -and !$public.HasExited){
        New-Item -ItemType File -Path $stop -Force | Out-Null
        if(!$public.WaitForExit(15000)){Write-Warning 'Owned Public Projection stop timed out.'}
    }
    foreach($process in $processes){if(!$process.HasExited){Stop-Process -Id $process.Id;[void]$process.WaitForExit(10000)}}
    foreach($file in $key,$settings){if(Test-Path -LiteralPath $file){Remove-Item -LiteralPath $file}}
    if($owned){docker stop $container | Out-Null;if($LASTEXITCODE){Write-Warning "Owned container $container did not stop."}}
}
