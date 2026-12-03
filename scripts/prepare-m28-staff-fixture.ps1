[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repository = Split-Path $PSScriptRoot -Parent
$accepted = Join-Path $repository 'backend/src/test/java/com/baseielts/fixture/StaffDemoServer.java'
$target = Join-Path $repository 'backend/target'
$lf = [string][char]10
$expectedSource = '7797800d6d87b6b2bf0b2ed3433f2ff297597700f7223e830139f4e365fd7c57'

function Get-TextDigest([string]$Text) {
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($Text))).ToLowerInvariant()
}

function Replace-Once([string]$Text, [string]$Old, [string]$New) {
    $index = $Text.IndexOf($Old, [StringComparison]::Ordinal)
    if ($index -lt 0 -or $Text.LastIndexOf($Old, [StringComparison]::Ordinal) -ne $index) {
        throw 'Accepted fixture bridge anchor missing or ambiguous.'
    }
    $Text.Remove($index, $Old.Length).Insert($index, $New)
}

function Remove-Section([string]$Text, [string]$From, [string]$To) {
    $start = $Text.IndexOf($From, [StringComparison]::Ordinal)
    if ($start -lt 0) { throw 'Accepted fixture bridge section start missing.' }
    $end = $Text.IndexOf($To, $start + $From.Length, [StringComparison]::Ordinal)
    if ($end -lt 0) { throw 'Accepted fixture bridge section end missing.' }
    $Text.Remove($start, $end - $start)
}

$body = [IO.File]::ReadAllText($accepted).Replace(([string][char]13 + $lf), $lf)
if ((Get-TextDigest $body) -cne $expectedSource) {
    throw 'Accepted M2.6 StaffDemoServer source SHA-256 did not match.'
}

# Generate an additional non-production launcher. The existing source and JAR stay untouched.
$body = Remove-Section $body '    private static final List<String> VERSIONS =' '    private StaffDemoServer()'
$body = Remove-Section $body '        if ("true".equals(System.getenv("BASE_M26_MIGRATE_ONLY"))) {' '        start(target);'
$body = Remove-Section $body '    private static void migrate(' '    private static void start('
$body = Replace-Once $body ('import org.flywaydb.core.Flyway;' + $lf) ''
$body = Replace-Once $body ('import org.flywaydb.core.api.MigrationInfo;' + $lf) ''
$body = Replace-Once $body '(staff_demo_[a-f0-9]{32})' '(m25_public_(?:fresh|upgrade)_[a-f0-9]{32})'
$body = Replace-Once $body '|| !"127.0.0.1".equals(entry.getString(5)) || target.port() != entry.getInt(6)' '|| !target.serverAddress().equals(entry.getString(5)) || target.serverPort() != entry.getInt(6)'
$body = Replace-Once $body 'M2.6 requires a dedicated staff_demo fixture on IPv4 loopback' 'M2.8 requires a dedicated public fixture on IPv4 loopback'
$body = Replace-Once $body 'record Target(String url, String database, int port)' 'record Target(String url, String database, String serverAddress, int serverPort)'
$serverGuard = @'
        tcpPort(matcher.group(1));
        String dockerAddress = System.getenv("BASE_M28_DOCKER_ADDRESS");
        String wslPort = System.getenv("BASE_M28_WSL_PORT");
        String wslAddress = System.getenv("BASE_M28_WSL_ADDRESS");
        if (dockerAddress != null && dockerAddress.isEmpty()) dockerAddress = null;
        if (wslPort != null && wslPort.isEmpty()) wslPort = null;
        if (wslAddress != null && wslAddress.isEmpty()) wslAddress = null;
        if ((dockerAddress == null) == (wslPort == null) || (dockerAddress != null && wslAddress != null)) {
            throw new IllegalArgumentException("Choose exactly one attested Docker or WSL PostgreSQL fixture");
        }
        if (dockerAddress != null) {
            requirePrivateAddress(dockerAddress);
            return new Target(value, matcher.group(2), dockerAddress, 5432);
        }
        if (wslAddress == null) wslAddress = "127.0.0.1";
        if (!"127.0.0.1".equals(wslAddress)) requirePrivateAddress(wslAddress);
        return new Target(value, matcher.group(2), wslAddress, tcpPort(wslPort));
    }

    private static void requirePrivateAddress(String address) {
        if (!address.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}")) {
            throw new IllegalArgumentException("M2.8 requires an attested private IPv4 server address");
        }
        int[] octets = Arrays.stream(address.split("\\.")).mapToInt(Integer::parseInt).toArray();
        if (Arrays.stream(octets).anyMatch(octet -> octet > 255)
            || !(octets[0] == 10 || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                 || (octets[0] == 192 && octets[1] == 168))) {
            throw new IllegalArgumentException("M2.8 requires an attested private IPv4 server address");
        }
'@
$body = Replace-Once $body '        return new Target(value, matcher.group(2), tcpPort(matcher.group(1)));' ($serverGuard.Replace(([string][char]13 + $lf), $lf))
$body = $body.Replace('StaffDemoServer', 'IntegratedStaffDemoServer').Replace('BASE_M26_', 'BASE_M28_').Replace('M2.6 fixture', 'M2.8 fixture')
$body = Replace-Once $body '        var target = fixtureTarget(required("JDBC_URL"));' ('        if ("true".equals(System.getenv("BASE_M28_MIGRATE_ONLY"))) {' + $lf +
    '            throw new IllegalArgumentException("The integrated fixture launcher does not run migrations");' + $lf +
    '        }' + $lf + '        var target = fixtureTarget(required("JDBC_URL"));')

$acceptedPublic = Join-Path $repository 'backend/src/test/java/com/baseielts/platform/content/publicprojection/PublicProjectionDemoServer.java'
$expectedPublic = '6ecbf2345d2b53a4c94529f38bdb044ccca19fab596a258d40eb0259010f0bea'
$publicBody = [IO.File]::ReadAllText($acceptedPublic).Replace(([string][char]13 + $lf), $lf)
if ((Get-TextDigest $publicBody) -cne $expectedPublic) {
    throw 'Accepted M2.7 PublicProjectionDemoServer source SHA-256 did not match.'
}

# Keep the public role and eight-slot reader intact and attest the physical server behind loopback.
$publicGuard = @'
        String wslPort = System.getenv("BASE_M28_WSL_PORT");
        String wslAddress = System.getenv("BASE_M28_WSL_ADDRESS");
        if (dockerAddress != null && dockerAddress.isEmpty()) dockerAddress = null;
        if (wslPort != null && wslPort.isEmpty()) wslPort = null;
        if (wslAddress != null && wslAddress.isEmpty()) wslAddress = null;
        if ((dockerAddress == null) == (wslPort == null) || (dockerAddress != null && wslAddress != null)) {
            throw new IllegalArgumentException("Choose exactly one attested Docker or WSL PostgreSQL fixture");
        }
        if (wslPort != null) {
            if (!wslPort.matches("[1-9][0-9]{3,4}") || Integer.parseInt(wslPort) < 1024 || Integer.parseInt(wslPort) > 65535) {
                throw new IllegalArgumentException("Invalid fixture PostgreSQL server port");
            }
            serverPort = Integer.parseInt(wslPort);
            if (wslAddress != null && !"127.0.0.1".equals(wslAddress)) {
                if (!wslAddress.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}")
                    || !InetAddress.getByName(wslAddress).isSiteLocalAddress()) {
                    throw new IllegalArgumentException("M2.8 requires an attested private WSL server address");
                }
                serverAddress = wslAddress;
            }
        }
'@
$publicBody = Replace-Once $publicBody '        if (dockerAddress != null) {' (
    $publicGuard.Replace(([string][char]13 + $lf), $lf) + $lf + '        if (dockerAddress != null) {')
$publicBody = $publicBody.Replace('PublicProjectionDemoServer', 'IntegratedPublicProjectionDemoServer')
$staffDigest = Get-TextDigest $body
$publicDigest = Get-TextDigest $publicBody
$generated = Join-Path $target "m28-fixture-$($staffDigest.Substring(0, 12))-$($publicDigest.Substring(0, 12))"
$classes = Join-Path $generated 'classes'
$source = Join-Path $generated 'IntegratedStaffDemoServer.java'
$publicSource = Join-Path $generated 'IntegratedPublicProjectionDemoServer.java'

foreach ($directory in $target, $generated, $classes) {
    if (Test-Path -LiteralPath $directory) {
        $item = Get-Item -LiteralPath $directory
        if (!$item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Expected ordinary build output directories.'
        }
    } else {
        [void][IO.Directory]::CreateDirectory($directory)
    }
}

function Save-Generated([string]$Path, [string]$Text, [string]$Digest) {
    if (Test-Path -LiteralPath $Path) {
        $item = Get-Item -LiteralPath $Path
        if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
            (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() -cne $Digest) {
            throw 'Existing generated fixture source differs; preserve it and use a new build output.'
        }
    } else {
        [IO.File]::WriteAllText($Path, $Text)
    }
}

Save-Generated $source $body $staffDigest
Save-Generated $publicSource $publicBody $publicDigest
[pscustomobject]@{
    source = $source
    classes = $classes
    className = 'com.baseielts.fixture.IntegratedStaffDemoServer'
    acceptedSourceSha256 = $expectedSource
    generatedSha256 = $staffDigest
    publicSource = $publicSource
    publicClassName = 'com.baseielts.platform.content.publicprojection.IntegratedPublicProjectionDemoServer'
    acceptedPublicSourceSha256 = $expectedPublic
    generatedPublicSha256 = $publicDigest
}
