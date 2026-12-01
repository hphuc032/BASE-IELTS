param(
    [Parameter(Mandatory)]
    [ValidatePattern('^sha256:[a-f0-9]{64}$')]
    [string]$FixtureImageId
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$container = 'base-ielts-m24-encoder-' + [Guid]::NewGuid().ToString('N')
$previousPassword = $env:POSTGRES_PASSWORD
$env:POSTGRES_PASSWORD = [Guid]::NewGuid().ToString('N')

function Invoke-FixtureCommand([string[]]$Arguments) {
    & docker @Arguments
    if ($LASTEXITCODE) {
        throw "Publication encoder fixture command failed with exit code $LASTEXITCODE."
    }
}

try {
    Invoke-FixtureCommand @('run','--rm','-d','--name',$container,'--network','none',
        '--tmpfs','/var/lib/postgresql/data','--env','POSTGRES_PASSWORD',$FixtureImageId) | Out-Null

    $ready = $false
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        docker exec $container pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
        if (!$LASTEXITCODE) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'The PostgreSQL encoder fixture did not become ready.' }

    $version = Invoke-FixtureCommand @('exec',$container,'psql','-XAtq','-U','postgres','-d','postgres',
        '-c',"select current_setting('server_version_num')")
    if ($version -ne '170012') { throw 'Expected PostgreSQL 17.12.' }
    Write-Output "Publication encoder fixture $container PostgreSQL $version"

    $assets = @{
        'backend/src/test/resources/publication-intent-v1.tsv' = 'm24-publication-intent-v1.tsv'
        'backend/src/test/postgresql/publication-intent-fixture.sql' = 'm24-publication-encoder.sql'
        'backend/src/test/postgresql/publication-intent-vectors.sql' = 'm24-publication-vectors.sql'
    }
    foreach ($asset in $assets.GetEnumerator()) {
        $source = Join-Path $root $asset.Key
        Invoke-FixtureCommand @('cp',$source,"${container}:/tmp/$($asset.Value)")
    }
    Invoke-FixtureCommand @('exec',$container,'psql','-Xq','-v','ON_ERROR_STOP=1','-U','postgres',
        '-d','postgres','-f','/tmp/m24-publication-encoder.sql','-f','/tmp/m24-publication-vectors.sql')
} finally {
    docker stop $container | Out-Null
    $env:POSTGRES_PASSWORD = $previousPassword
}
