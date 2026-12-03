param(
    [Parameter(Mandatory)][ValidateSet('Integrated','Staff','Student','M1','CatalogReading','Exercise','Storage','Publication','PublicationTiming','Public','PO26')][string]$Gate,
    [ValidateSet('fresh','upgrade')][string]$History='fresh',
    [Parameter(Mandatory)][ValidatePattern('^/(?:[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+$')][string]$Runtime,
    [ValidateRange(1024,65535)][int]$Port=55573,
    [switch]$Manual
)
$ErrorActionPreference='Stop'
if ($Runtime -match '(?:^|/)\.{1,2}(?:/|$)') { throw 'Use an absolute PostgreSQL installation prefix.' }
if ($Manual -and $Gate -ne 'Student') { throw 'Manual public ingress only serves the Student fixture.' }
$repo=Split-Path $PSScriptRoot -Parent
$fixture=$null
$relay=$null
$credential=[guid]::NewGuid().ToString('N')
$previousCredential=$env:BASE_TEST_WSL_BOOTSTRAP_PASSWORD
$evidence=(New-Item -ItemType Directory (Join-Path ([IO.Path]::GetTempPath()) ("m28-$Gate-$History-"+[guid]::NewGuid().ToString('N')))).FullName
Write-Host "M2.8 $Gate $History evidence $evidence"
function Check([string]$Step) {
    if ($LASTEXITCODE) { throw "$Step failed with exit $LASTEXITCODE. Evidence $evidence" }
}

$private='^172\.(1[6-9]|2[0-9]|3[01])\.\d{1,3}\.\d{1,3}$'
$routes=wsl.exe -d Ubuntu --exec ip -j -4 route show default
Check 'Read Ubuntu default route'
$peer=($routes | ConvertFrom-Json | Select-Object -First 1).gateway
if ($peer -cnotmatch $private -or
    @(Get-NetIPAddress -AddressFamily IPv4 | Where-Object {$_.InterfaceAlias -like '*WSL*' -and $_.IPAddress -ceq $peer}).Count -ne 1) {
    throw 'Expected the private Windows WSL gateway.'
}
$routes=wsl.exe -d Ubuntu --exec ip -j -4 route get $peer
Check 'Read Ubuntu private route'
$address=($routes | ConvertFrom-Json | Select-Object -First 1).prefsrc
if ($address -cnotmatch $private -or $address -ceq $peer) { throw 'Expected a private Ubuntu interface address.' }

$start=@'
set -eu
umask 077
runtime=$1
port=$2
address=$3
peer=$4
test "$("$runtime/bin/postgres" --version)" = 'postgres (PostgreSQL) 17.12'
root=$(mktemp -d /tmp/base-ielts-pg1712-XXXXXXXX)
ln -s "$runtime" "$root/runtime"
mkdir "$root/socket"
trap 'if test -f "$root/data/postmaster.pid"; then "$runtime/bin/pg_ctl" -D "$root/data" -m fast -w stop >&2; fi' EXIT
"$runtime/bin/initdb" -D "$root/data" -U postgres --locale-provider=builtin --builtin-locale=C.UTF-8 --encoding=UTF8 --auth-local=trust --auth-host=reject >"$root/init.log"
printf '%s\n' 'local all all trust' 'host all all 127.0.0.1/32 scram-sha-256' "host all all $peer/32 scram-sha-256" >"$root/data/pg_hba.conf"
"$runtime/bin/pg_ctl" -D "$root/data" -l "$root/server.log" -o "-h 127.0.0.1,$address -k $root/socket -p $port -c log_min_error_statement=panic -c log_parameter_max_length_on_error=0" -w start >&2
printf '%s\n' "$root"
trap - EXIT
exit 0
'@
try {
    $lf=[string][char]10
    $fixture=$start.Replace(([string][char]13+$lf),$lf)+$lf | wsl.exe -d Ubuntu --exec bash -s -- $Runtime $Port $address $peer
    Check 'Start dedicated WSL PostgreSQL'
    if ($fixture -cnotmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') { throw 'Unexpected fixture path.' }
    $bin="$fixture/runtime/bin"
    $socket="$fixture/socket"
    $attested=wsl.exe -d Ubuntu --exec "$bin/psql" -h $socket -p $Port -U postgres -d postgres -XAtq -v ON_ERROR_STOP=1 -c "select current_setting('server_version_num') || '|' || current_setting('data_directory') || '|' || current_setting('listen_addresses') || '|' || current_setting('port')"
    Check 'Check fixture identity'
    if ($attested -cne "170012|$fixture/data|127.0.0.1,$address|$Port") { throw 'Unexpected PostgreSQL server identity.' }
    "ALTER ROLE postgres PASSWORD '$credential';" | wsl.exe -d Ubuntu --exec "$bin/psql" -h $socket -p $Port -U postgres -d postgres -Xq -v ON_ERROR_STOP=1
    Check 'Set isolated bootstrap credential'
    $env:BASE_TEST_WSL_BOOTSTRAP_PASSWORD=$credential
    $relayFile=Join-Path $evidence 'relay.cjs'
    @'
const net = require("node:net");
const host = process.argv[2];
const port = Number(process.argv[3]);
if (!/^172\.(1[6-9]|2[0-9]|3[01])\.\d{1,3}\.\d{1,3}$/.test(host) || !Number.isInteger(port)) throw new Error("Invalid private PostgreSQL target");
const server = net.createServer(client => {
  const upstream = net.connect({host, port});
  client.on("error", () => upstream.destroy());
  upstream.on("error", () => client.destroy());
  client.on("close", () => upstream.destroy());
  upstream.on("close", () => client.destroy());
  client.pipe(upstream).pipe(client);
});
server.listen(0, "127.0.0.1", () => console.log(server.address().port));
'@ | Set-Content -LiteralPath $relayFile
    $relayLog=Join-Path $evidence 'relay-port.log'
    $relay=Start-Process node.exe -ArgumentList @(('"'+$relayFile+'"'),$address,"$Port") -WindowStyle Hidden -PassThru -RedirectStandardOutput $relayLog -RedirectStandardError (Join-Path $evidence 'relay-error.log')
    $jdbc=$null
    for($i=0;$i -lt 40;$i++){
        if ($relay.HasExited) { throw 'Owned loopback relay exited.' }
        $jdbc=Get-Content -LiteralPath $relayLog -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($jdbc -cmatch '^[1-9][0-9]{3,4}$') { break }
        Start-Sleep -Milliseconds 200
    }
    if ($jdbc -cnotmatch '^[1-9][0-9]{3,4}$') { throw 'No owned loopback relay port.' }
    Write-Host "Attested $fixture Windows JDBC loopback port $jdbc"
    Push-Location $repo
    try {
        $command=switch($Gate) {
            'Integrated' { @('scripts/test-m28-integrated-browser.ps1','-History',$History,'-Suite','Integrated') }
            'Staff' { @('scripts/test-m28-integrated-browser.ps1','-History',$History,'-Suite','Staff') }
            'Student' { @('scripts/test-m28-integrated-browser.ps1','-History',$History,'-Suite','Student') }
            'M1' { @('scripts/test-m1-on-wsl-fixture.ps1','-FixtureRoot',$fixture,'-Port',$Port,'-JdbcPort',$jdbc) }
            'CatalogReading' { @('scripts/test-m2-staff-auth.ps1','-Combined') }
            'Exercise' { @('scripts/test-m2-staff-auth.ps1','-ExerciseWire','-ExerciseRegression','-RegressionOnV23') }
            'Storage' { @('scripts/test-m2-staff-auth.ps1','-ExerciseStorage') }
            'Publication' { @((& scripts/prepare-m28-wsl-regression.ps1).staff,'-PublicationInstalled') }
            'PublicationTiming' { @((& scripts/prepare-m28-wsl-regression.ps1).staff,'-PublicationInstalledTiming') }
            'Public' { @((& scripts/prepare-m28-wsl-regression.ps1).public,'-History',$History,'-AdditionalTests','PublicProjectionPostgresTest,PublicProjectionPostgresHttpTest') }
            'PO26' { @((& scripts/prepare-m28-wsl-regression.ps1).public,'-History',$History,'-Timing','-AdditionalTests','PublicProjectionPostgresHttpTest') }
        }
        if ($Gate -ne 'M1') { $command+=@('-WslFixtureRoot',$fixture,'-WslPort',$Port,'-WslJdbcPort',$jdbc) }
        if ($Gate -in 'Integrated','Staff','Student','Public','PO26','Publication','PublicationTiming') { $command+=@('-WslAddress',$address) }
        if ($Manual) { $command+='-ManualStudent' }
        $log=Join-Path $evidence 'gate.log'
        & pwsh -NoProfile -File @command *> $log
        $result=$LASTEXITCODE
        "exit=$result" | Set-Content -LiteralPath (Join-Path $evidence 'result.txt')
        Get-Content -LiteralPath $log -Tail 24
        if ($result) { throw "$Gate $History exited $result. Evidence $evidence" }
    } finally { Pop-Location }
} finally {
    $env:BASE_TEST_WSL_BOOTSTRAP_PASSWORD=$previousCredential
    if ($relay -and !$relay.HasExited) { Stop-Process -Id $relay.Id }
    if ($fixture -cmatch '^/tmp/base-ielts-pg1712-[A-Za-z0-9]{8}$') {
        wsl.exe -d Ubuntu --exec "$fixture/runtime/bin/pg_ctl" -D "$fixture/data" -m fast -w stop
        Check 'Stop owned isolated PostgreSQL'
    }
}
