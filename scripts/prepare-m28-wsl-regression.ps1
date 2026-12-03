[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$target = Join-Path $repo 'backend/target'
$lf = [string][char]10

function Digest([string]$Text) {
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($Text))).ToLowerInvariant()
}
function Normalize([string]$Text) { $Text.Replace(([string][char]13 + $lf), $lf) }
function Accepted([string]$Name, [string]$Sha256) {
    $body = Normalize ([IO.File]::ReadAllText((Join-Path $PSScriptRoot $Name)))
    if ((Digest $body) -cne $Sha256) { throw "Accepted runner source pin differs for $Name." }
    $body
}
function At([string]$Body, [string]$Old, [string]$New) {
    $anchor = Normalize $Old
    $start = $Body.IndexOf($anchor, [StringComparison]::Ordinal)
    if ($start -lt 0 -or $start -ne $Body.LastIndexOf($anchor, [StringComparison]::Ordinal)) {
        throw "Expected exactly one accepted WSL adaptation anchor: $anchor"
    }
    $Body.Remove($start, $anchor.Length).Insert($start, (Normalize $New))
}

$public = Accepted 'test-m25-public-projection.ps1' 'b9330e4199f6026cccd720db3ffe51db9f455a9844bdeaa11cc4e0076b0aff41'
$staff = Accepted 'test-m2-staff-auth.ps1' '2e656ad142869566afa27bab27dba2aba8b3d75b3753d841c8c52036412a491a'
$rootGuard = @'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../..')).Path
$ip = [Net.IPAddress]::None
if (!$WslFixtureRoot -or $WslPort -lt 1024 -or $WslPort -gt 65535 -or
    $WslJdbcPort -lt 1024 -or $WslJdbcPort -gt 65535 -or
    $WslAddress -cnotmatch '^\d{1,3}(?:\.\d{1,3}){3}$' -or
    ![Net.IPAddress]::TryParse($WslAddress, [ref]$ip) -or
    $ip.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork) {
    throw 'The M2.8 runner requires a dedicated PostgreSQL WSL root and private relay identity.'
}
$octets = $ip.GetAddressBytes()
if (!($octets[0] -eq 10 -or ($octets[0] -eq 172 -and $octets[1] -in 16..31) -or
    ($octets[0] -eq 192 -and $octets[1] -eq 168))) {
    throw 'The M2.8 WSL host must use a private IPv4 address.'
}
'@
$public = At $public '    [ValidateRange(1024,65535)][int]$WslPort = 55481' @'
    [ValidateRange(1024,65535)][int]$WslPort = 55481,
    [ValidateRange(1024,65535)][int]$WslJdbcPort = $WslPort,
    [string]$WslAddress
'@
$public = At $public '$root = Split-Path $PSScriptRoot' $rootGuard
$public = At $public '170012|$WslFixtureRoot/data|127.0.0.1|$WslPort' '170012|$WslFixtureRoot/data|127.0.0.1,$WslAddress|$WslPort'
$public = At $public '$port = $WslPort' '$port = $WslJdbcPort'
$public = At $public 'Join-Path $PSScriptRoot ''initialize-dev-db.ps1''' 'Join-Path $root ''scripts/initialize-dev-db.ps1'''

$staff = At $staff '[int]$WslJdbcPort = $WslPort)' '[int]$WslJdbcPort = $WslPort, [string]$WslAddress)'
$staff = At $staff '$root = Split-Path $PSScriptRoot' $rootGuard
$staff = At $staff '$PublicationTimingPrototype -or $ExerciseStorage -or $IncludeCatalog -or $ExerciseAuthorization -or $WslFixtureRoot)' '$PublicationTimingPrototype -or $ExerciseStorage -or $IncludeCatalog -or $ExerciseAuthorization)'
$staff = At $staff 'Run the installed publication suite in its own disposable Docker fixture.' 'Run the installed publication suite in its own disposable fixture.'
$staff = At $staff @'
        $server = wsl.exe -d Ubuntu -- "$WslFixtureRoot/runtime/bin/psql" -h "$WslFixtureRoot/socket" -p $WslPort -XAtq -U postgres -d postgres -c "select current_setting('server_version_num')"
        if ($LASTEXITCODE -or $server -ne '170012') { throw 'WSL fixture is unavailable or is not exactly PostgreSQL 17.12.' }
'@ @'
        $server = wsl.exe -d Ubuntu -- "$WslFixtureRoot/runtime/bin/psql" -h "$WslFixtureRoot/socket" -p $WslPort -XAtq -v ON_ERROR_STOP=1 -U postgres -d postgres -c "select current_setting('server_version_num') || '|' || current_setting('data_directory') || '|' || current_setting('listen_addresses') || '|' || current_setting('port')"
        if ($LASTEXITCODE -or $server -cne "170012|$WslFixtureRoot/data|127.0.0.1,$WslAddress|$WslPort") {
            throw 'Expected a dedicated PostgreSQL 17.12 fixture with the attested private listener.'
        }
'@
$dockerCopy = @(
    ('            docker cp $vectorInput "$' + '{container}:/tmp/m24-publication-intent-v1.tsv"'),
    '            if ($LASTEXITCODE -ne 0) { throw ''Unable to stage G01 vectors in the disposable fixture.'' }'
) -join $lf
$staff = At $staff $dockerCopy @'
            $drivePath = [IO.Path]::GetFullPath($vectorInput)
            if ($drivePath -cnotmatch '^([A-Za-z]):[\\/](.+)$') {
                throw 'Expected a drive-local Windows path for the exact G01 vectors.'
            }
            $wslVector = '/mnt/' + $Matches[1].ToLowerInvariant() + '/' + $Matches[2].Replace('\','/')
            $fixtureVector = "$WslFixtureRoot/m24-publication-intent-v1.tsv"
            wsl.exe -d Ubuntu --exec cp -- $wslVector $fixtureVector
            if ($LASTEXITCODE) { throw 'Unable to stage G01 vectors in the disposable WSL fixture.' }
            wsl.exe -d Ubuntu --exec cmp -s -- $wslVector $fixtureVector
            if ($LASTEXITCODE) { throw 'Disposable fixture G01 vectors differ from the accepted input.' }
'@
$staff = At $staff @'
                $sql = Get-Content -Raw -LiteralPath (Join-Path $tempBackend "src/test/postgresql/$file")
                if ($file -in @('publication-intent-vectors.sql', 'publication-operations-vectors.sql')) {
'@ @'
                $sql = Get-Content -Raw -LiteralPath (Join-Path $tempBackend "src/test/postgresql/$file")
                if ($file -eq 'publication-intent-vectors.sql') {
                    $sql = $sql.Replace('/tmp/m24-publication-intent-v1.tsv', "$WslFixtureRoot/m24-publication-intent-v1.tsv")
                }
                if ($file -in @('publication-intent-vectors.sql', 'publication-operations-vectors.sql')) {
'@

$outputName = 'm28-wsl-regression-' + (Digest $public).Substring(0,12) + '-' + (Digest $staff).Substring(0,12)
$output = Join-Path $target $outputName
foreach ($directory in $target, $output) {
    if (Test-Path -LiteralPath $directory) {
        $item = Get-Item -LiteralPath $directory
        if (!$item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Expected ordinary build output directories.'
        }
    } else { [void][IO.Directory]::CreateDirectory($directory) }
}
function Write-Copy([string]$Name, [string]$Body) {
    $path = Join-Path $output $Name
    if (Test-Path -LiteralPath $path) {
        $item = Get-Item -LiteralPath $path
        if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
            (Get-FileHash -LiteralPath $path).Hash.ToLowerInvariant() -cne (Digest $Body)) {
            throw "Unexpected generated WSL copy $Name."
        }
    } else { [IO.File]::WriteAllText($path, $Body) }
    $errors = $null
    [void][Management.Automation.Language.Parser]::ParseFile($path, [ref]$null, [ref]$errors)
    if ($errors) { throw "Generated WSL copy $Name did not parse." }
    $path
}
[pscustomobject]@{
    public = Write-Copy 'test-m25-public-projection-wsl.ps1' $public
    publicSha256 = Digest $public
    staff = Write-Copy 'test-m2-staff-auth-wsl.ps1' $staff
    staffSha256 = Digest $staff
}
