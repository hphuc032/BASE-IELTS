[CmdletBinding(DefaultParameterSetName='Launch')]
param(
    [Parameter(Mandatory, ParameterSetName='Launch')]
    [ValidatePattern('^/(?:[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+$')][string]$Runtime,
    [Parameter(Mandatory, ParameterSetName='Drill')]
    [ValidatePattern('^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$')][string]$FixtureRoot,
    [Parameter(Mandatory, ParameterSetName='Drill')]
    [ValidatePattern('^m25_public_upgrade_[a-f0-9]{32}$')][string]$SourceDatabase,
    [Parameter(Mandatory, ParameterSetName='Drill')]
    [ValidatePattern('^m25_public_upgrade_[a-f0-9]{32}$')][string]$RestoreDatabase,
    [Parameter(Mandatory, ParameterSetName='Drill')][string]$Evidence,
    [ValidateRange(1024,65535)][int]$Port=55579
)

$ErrorActionPreference='Stop'
$lf=[string][char]10

if ($PSCmdlet.ParameterSetName -eq 'Drill') {
    if ($SourceDatabase -ceq $RestoreDatabase) { throw 'Use a distinct restore database.' }
    $shell=@'
set -euo pipefail
trap 'printf "Restore probe failed at shell line %s\n" "$LINENO" >&2' ERR
umask 077
root=$1
port=$2
source_db=$3
restore_db=$4
bin="$root/runtime/bin"
unset PGDATABASE PGHOST PGHOSTADDR PGUSER PGPASSWORD PGSERVICE PGSERVICEFILE PGOPTIONS PGSSLCERT PGSSLKEY PGSSLROOTCERT PGTARGETSESSIONATTRS
export PGCLIENTENCODING=UTF8
conn=(-h "$root/socket" -p "$port" -U postgres)
psql=("$bin/psql" -XqAt -v ON_ERROR_STOP=1 "${conn[@]}")
identity=$("${psql[@]}" -d postgres -c "SELECT current_setting('server_version_num') || '|' || current_setting('data_directory') || '|' || current_setting('port')")
test "$identity" = "170012|$root/data|$port"
test "$("$bin/pg_dump" --version)" = 'pg_dump (PostgreSQL) 17.12'
test "$("$bin/pg_restore" --version)" = 'pg_restore (PostgreSQL) 17.12'
test "$("${psql[@]}" -d "$source_db" -c 'SELECT count(*) FROM identity.flyway_schema_history WHERE success AND version IS NOT NULL')" = 25
test "$("${psql[@]}" -d "$source_db" -c 'SELECT count(*) > 0 FROM content_catalog.content_audit_events')" = t
test "$("${psql[@]}" -d "$source_db" -c 'SELECT count(*) > 0 FROM content_reading.evidence')" = t
work=$(mktemp -d "$root/m29-restore-XXXXXXXX")
printf 'backup_directory=%s\nsource_db=%s\nrestore_db=%s\npostgres_version=17.12\n' "$work" "$source_db" "$restore_db"

archive="$work/fixture.dump"
size() { "${psql[@]}" -d postgres -c "SELECT pg_database_size('$1')"; }
printf 'source_database_bytes=%s\n' "$(size "$source_db")"
clock=$(date +%s%N)
"$bin/pg_dump" "${conn[@]}" --format=custom --file="$archive" --dbname="$source_db"
printf 'backup_ms=%d\n' "$((($(date +%s%N)-clock)/1000000))"
sha256sum "$archive" > "$work/archive.sha256"
sha256sum --check --status "$work/archive.sha256"
"$bin/pg_restore" --list "$archive" > "$work/archive.toc"
printf 'archive_bytes=%s\n' "$(stat -c %s "$archive")"
printf 'archive_sha256=%s\n' "$(cut -d ' ' -f 1 "$work/archive.sha256")"

clock=$(date +%s%N)
"$bin/createdb" "${conn[@]}" --template=template0 "$restore_db"
"$bin/pg_restore" "${conn[@]}" --single-transaction --exit-on-error --dbname="$restore_db" "$archive"
# A renamed restore receives database-level ACLs separately. Preserve exact privileges
# and delegate flags from the fixture's postgres grantor. Never infer real role setup.
test "$("${psql[@]}" -d postgres -c "SELECT bool_and(a.grantor = d.datdba AND d.datdba = 'postgres'::regrole) FROM pg_database d, LATERAL aclexplode(d.datacl) a WHERE d.datname = '$source_db'")" = t
"${psql[@]}" --single-transaction -d postgres -v source="$source_db" -v target="$restore_db" <<'SQL'
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', :'target') \gexec
SELECT format('GRANT %s ON DATABASE %I TO %s%s', a.privilege_type, :'target',
           CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE quote_ident(pg_get_userbyid(a.grantee)) END,
           CASE WHEN a.is_grantable THEN ' WITH GRANT OPTION' ELSE '' END)
FROM pg_database d, LATERAL aclexplode(d.datacl) a
WHERE d.datname = :'source' AND a.grantee <> d.datdba
ORDER BY a.grantee, a.privilege_type
\gexec
SQL
printf 'restore_ms=%d\n' "$((($(date +%s%N)-clock)/1000000))"
printf 'restored_database_bytes=%s\n' "$(size "$restore_db")"

for db in "$source_db" "$restore_db"; do
    "${psql[@]}" -d postgres -v db="$db" <<'SQL' > "$work/$db.database"
SELECT d.datdba::regrole, d.encoding, d.datlocprovider, d.datcollate, d.datctype,
       d.datlocale, d.datcollversion, d.datconnlimit, d.datallowconn
FROM pg_database d WHERE d.datname = :'db';
SELECT a.grantor, a.grantee, a.privilege_type, a.is_grantable
FROM pg_database d, LATERAL aclexplode(d.datacl) a
WHERE d.datname = :'db' ORDER BY a.grantor, a.grantee, a.privilege_type;
SQL
    "$bin/pg_dump" "${conn[@]}" --schema-only --dbname="$db" |
        sed '/^\\restrict /d; /^\\unrestrict /d' > "$work/$db.schema"
    "${psql[@]}" -d "$db" <<'SQL' > "$work/$db.rows"
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT format(
    'SELECT %L, count(*), encode(sha256(convert_to(coalesce(string_agg(x.row_text, chr(10) ORDER BY x.row_text COLLATE "C"), ''''), ''UTF8'')), ''hex'') FROM (SELECT to_jsonb(t)::text AS row_text FROM %I.%I t) x;',
    schemaname || '.' || tablename, schemaname, tablename)
FROM pg_tables WHERE schemaname IN ('identity','content_catalog','content_reading','content_publication','public_projection')
ORDER BY schemaname, tablename
\gexec
SELECT format('SELECT %L, last_value, is_called FROM %I.%I;', schemaname || '.' || sequencename, schemaname, sequencename)
FROM pg_sequences WHERE schemaname IN ('identity','content_catalog','content_reading','content_publication','public_projection')
ORDER BY schemaname, sequencename
\gexec
COMMIT;
SQL
done
for unit in database rows; do
    cmp "$work/$source_db.$unit" "$work/$restore_db.$unit"
    printf 'matching_%s_sha256=%s\n' "$unit" "$(sha256sum "$work/$restore_db.$unit" | cut -d ' ' -f 1)"
done
# PostgreSQL can fold associative boolean CHECK groups when it reparses DDL.
# Reparse the independent plain source-schema dump and compare full canonical DDL.
reference_db="m25_public_upgrade_$(tr -d '-' < /proc/sys/kernel/random/uuid)"
[[ "$reference_db" =~ ^m25_public_upgrade_[a-f0-9]{32}$ ]]
"$bin/createdb" "${conn[@]}" --template=template0 "$reference_db"
"${psql[@]}" --single-transaction -d "$reference_db" -f "$work/$source_db.schema"
"$bin/pg_dump" "${conn[@]}" --schema-only --dbname="$reference_db" |
    sed '/^\\restrict /d; /^\\unrestrict /d' > "$work/$reference_db.schema"
cmp "$work/$reference_db.schema" "$work/$restore_db.schema"
printf 'schema_reference_db=%s\nmatching_schema_sha256=%s\n' "$reference_db" "$(sha256sum "$work/$restore_db.schema" | cut -d ' ' -f 1)"
printf 'data_manifest_entries=%s\n' "$(wc -l < "$work/$restore_db.rows")"
printf 'restored_rows=%s\n' "$(awk -F '|' 'length($3)==64 {s+=$2} END {print s+0}' "$work/$restore_db.rows")"
sha256sum --check --status "$work/archive.sha256"
exit 0
'@
    # The only parameters supplied to the isolated socket client are guarded paths and names.
    $shell.Replace(([string][char]13+$lf),$lf)+$lf |
        wsl.exe -d Ubuntu --exec bash -s -- $FixtureRoot $Port $SourceDatabase $RestoreDatabase |
        Tee-Object -FilePath (Join-Path $Evidence "restore-$RestoreDatabase.log")
    if ($LASTEXITCODE) { throw "Restore drill exited $LASTEXITCODE. Evidence $Evidence" }
    return
}

function Replace-Pinned([string]$Body,[string]$Existing,[string]$Next) {
    $offset=$Body.IndexOf($Existing,[StringComparison]::Ordinal)
    if ($offset -lt 0 -or $offset -ne $Body.LastIndexOf($Existing,[StringComparison]::Ordinal)) {
        throw "The accepted fixture launcher anchor is absent or ambiguous: $Existing"
    }
    $Body.Remove($offset,$Existing.Length).Insert($offset,$Next)
}
function Read-Pinned([string]$File,[string]$Hash) {
    $body=[IO.File]::ReadAllText((Join-Path $PSScriptRoot $File)).Replace(([string][char]13+$lf),$lf)
    $actual=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($body))).ToLowerInvariant()
    if ($actual -cne $Hash) { throw "Accepted fixture launcher changed: $File" }
    $body
}

$browser=Read-Pinned 'test-m28-integrated-browser.ps1' 'fd27d73636db8d4e40cf9e9fc88d24a9de89c30a440f4d3f32c5de969208e99f'
$wrapper=Read-Pinned 'test-m28-on-wsl.ps1' 'd64658d5b39281824eb3c46d95ed709b7e3003b139d7154eb11e3d6ab8dfc933'
$browser=$browser.Replace('$PSScriptRoot','$env:BASE_TEST_M29_ACCEPTED_SCRIPTS')
$restore=@'
    if (!$WslFixtureRoot -or $History -ne 'upgrade' -or $Suite -ne 'Integrated') {
        throw 'Restore-only composition requires an owned WSL integrated history.'
    }
    Get-Content -Raw -LiteralPath "$backend/src/test/postgresql/m25-public-data.sql" | Sql -d $db
    $restoreDb='m25_public_upgrade_'+[Guid]::NewGuid().ToString('N')
    & "$env:BASE_TEST_M29_ACCEPTED_SCRIPTS/test-m29-postgres-restore.ps1" -FixtureRoot $WslFixtureRoot -Port $WslPort -SourceDatabase $db -RestoreDatabase $restoreDb -Evidence $evidence
    $db=$restoreDb
    $jdbc="jdbc:postgresql://127.0.0.1:$pgPort/$db"
    Write-Host "Application acceptance will use restored database $db"

    $flywayPath=Join-Path $evidence 'ValidateRestored.java'
    @"
import org.flywaydb.core.Flyway;
import java.util.Arrays;
class ValidateRestored {
    public static void main(String[] args) {
        var restored = Flyway.configure().dataSource(args[0], "base_ielts_migration",
            System.getenv("BASE_TEST_M25_MIGRATION_PASSWORD")).defaultSchema("identity")
            .initSql("set role identity_migration_owner").target("24").load();
        restored.validate();
        if (Arrays.stream(restored.info().applied()).filter(item -> item.getVersion() != null).count() != 25
                || restored.migrate().migrationsExecuted != 0)
            throw new IllegalStateException("Restored Flyway state differs from the accepted V24 history");
        System.out.println("Flyway validate and no-op passed on restored V24");
    }
}
"@ | Set-Content -LiteralPath $flywayPath
    With-Environment @{BASE_TEST_M25_MIGRATION_PASSWORD=$secrets.migration;BASE_TEST_WSL_BOOTSTRAP_PASSWORD=$null} {
        & $java --class-path $cp $flywayPath $jdbc *> (Join-Path $evidence 'restored-flyway.log')
        Check 'Validate Flyway and no-op on restored database'
    }
'@
$browser=Replace-Pinned $browser '    $adapter=& "$env:BASE_TEST_M29_ACCEPTED_SCRIPTS/prepare-m28-staff-fixture.ps1"' (
    $restore.Replace(([string][char]13+$lf),$lf)+$lf+'    $adapter=& "$env:BASE_TEST_M29_ACCEPTED_SCRIPTS/prepare-m28-staff-fixture.ps1"')
$after=@'
        $receiptRestore='m25_public_upgrade_'+[Guid]::NewGuid().ToString('N')
        & "$env:BASE_TEST_M29_ACCEPTED_SCRIPTS/test-m29-postgres-restore.ps1" -FixtureRoot $WslFixtureRoot -Port $WslPort -SourceDatabase $db -RestoreDatabase $receiptRestore -Evidence $evidence
        Get-Content -LiteralPath "$backend/src/test/postgresql/m28-shared-assertions.sql" -Raw |
            Sql -d $receiptRestore -v "evidence=$facts" | Set-Content -LiteralPath (Join-Path $evidence 'restored-receipts.log')
'@
$studentAnchor='    } elseif ($Suite -eq ''Student'') {'+$lf+'        $pending=@'''
$browser=Replace-Pinned $browser $studentAnchor ($after.Replace(([string][char]13+$lf),$lf)+$lf+$studentAnchor)
$wrapper=Replace-Pinned $wrapper '$repo=Split-Path $PSScriptRoot -Parent' '$repo=Split-Path $env:BASE_TEST_M29_ACCEPTED_SCRIPTS -Parent'
$wrapper=Replace-Pinned $wrapper "'Integrated' { @('scripts/test-m28-integrated-browser.ps1','-History'" (
    '''Integrated'' { @($env:BASE_TEST_M29_GENERATED_LAUNCHER,''-History''')

$scratch=Join-Path ([IO.Path]::GetTempPath()) ("m29-restore-"+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $scratch | Out-Null
$generatedBrowser=Join-Path $scratch 'restore-integrated.ps1'
$generatedWrapper=Join-Path $scratch 'restore-on-wsl.ps1'
[IO.File]::WriteAllText($generatedBrowser,$browser)
[IO.File]::WriteAllText($generatedWrapper,$wrapper)
foreach ($generated in $generatedBrowser,$generatedWrapper) {
    $tokens=$null
    $parseErrors=$null
    [void][Management.Automation.Language.Parser]::ParseFile($generated,[ref]$tokens,[ref]$parseErrors)
    if ($parseErrors) { throw ($parseErrors | Out-String) }
    Write-Host "$generated SHA-256 $((Get-FileHash -LiteralPath $generated).Hash.ToLowerInvariant())"
}
$previousScripts=$env:BASE_TEST_M29_ACCEPTED_SCRIPTS
$previousLauncher=$env:BASE_TEST_M29_GENERATED_LAUNCHER
try {
    $env:BASE_TEST_M29_ACCEPTED_SCRIPTS=$PSScriptRoot
    $env:BASE_TEST_M29_GENERATED_LAUNCHER=$generatedBrowser
    & pwsh -NoProfile -File $generatedWrapper -Gate Integrated -History upgrade -Runtime $Runtime -Port $Port
    if ($LASTEXITCODE) { throw "Owned WSL restore gate failed with exit $LASTEXITCODE." }
} finally {
    $env:BASE_TEST_M29_ACCEPTED_SCRIPTS=$previousScripts
    $env:BASE_TEST_M29_GENERATED_LAUNCHER=$previousLauncher
}
