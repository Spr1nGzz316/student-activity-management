# Build and test before publishing. Only transfer compiled assets and the reviewed deployment templates.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ipaddress]$Server,
    [Parameter(Mandatory)][string]$IdentityFile,
    [string]$InterfaceAlias,
    [string]$JarPath,
    [ValidatePattern('^[a-f0-9]{64}$')][string]$ExpectedJar,
    [ValidatePattern('^[a-f0-9]{64}$')][string]$ExpectedIndex,
    [switch]$PackageOnly
)
$ErrorActionPreference = 'Stop'
if ($Server.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork) { throw 'IPv4 required' }
$ip = $Server.IPAddressToString
$root = Split-Path $PSScriptRoot -Parent
$jar = if ($JarPath) { (Resolve-Path -LiteralPath $JarPath).Path } else { Join-Path $root 'backend/target/activity-0.1.0.jar' }
$dist = Join-Path $root 'frontend/dist'
$deploy = Join-Path $root 'deploy'
$work = Join-Path $root 'backend/target/release'
$utf8 = [Text.UTF8Encoding]::new($false)
function Assert-CommandSuccess([string]$action) {
    if ($LASTEXITCODE -ne 0) { throw "$action failed ($LASTEXITCODE)" }
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($jar)
try {
    $entries = $zip.Entries.FullName
    if ($entries -notcontains 'BOOT-INF/classes/org/xd/activity/ActivityController.class') { throw 'Rebuild the application JAR' }
    # The migration is compatible with the old binary for rollback, not for a normal v006 publish.
    if ($entries -notcontains 'BOOT-INF/classes/org/xd/activity/Checkin$Operation.class' -or
        $entries -notcontains 'BOOT-INF/classes/org/xd/activity/Checkin$AttendanceView.class') { throw 'v006 attendance classes missing; rebuild the release JAR' }
    if ($entries -match '(^|/)(application-local[.]|[.]env|.*[.](pem|key)$)') { throw 'Unexpected private file in JAR' }
} finally { $zip.Dispose() }
$staging = Join-Path $work ([guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory((Join-Path $staging 'dist/assets'))
Copy-Item -LiteralPath $jar -Destination (Join-Path $staging 'activity.jar')
foreach ($name in @('index.html','campus.svg','checkin-map-frame.html','checkin-map-frame.js')) {
    Copy-Item -LiteralPath (Join-Path $dist $name) -Destination (Join-Path $staging 'dist')
}
$assets = Get-ChildItem -LiteralPath (Join-Path $dist 'assets') -File
if (!$assets -or ($assets.Name -notmatch '^[A-Za-z0-9_-]+[.](js|css)$')) { throw 'Check frontend/dist/assets' }
foreach ($file in $assets) { Copy-Item -LiteralPath $file.FullName -Destination (Join-Path $staging 'dist/assets') }
$schema = [IO.File]::ReadAllText((Join-Path $root 'database/schema.sql'), $utf8)
[IO.File]::WriteAllText((Join-Path $staging 'schema.sql'), $schema.Replace([string][char]13,''), $utf8)
$migration = [IO.File]::ReadAllText((Join-Path $root 'database/migrations/004_activity_demos.sql'), $utf8)
[IO.File]::WriteAllText((Join-Path $staging '004_activity_demos.sql'), $migration.Replace([string][char]13,''), $utf8)
$epochSql = [IO.File]::ReadAllText((Join-Path $root 'database/migrations/005_demo_operation_epoch.sql'), $utf8)
[IO.File]::WriteAllText((Join-Path $staging '005_demo_operation_epoch.sql'), $epochSql.Replace([string][char]13,''), $utf8)
$attendanceSql = [IO.File]::ReadAllText((Join-Path $root 'database/migrations/006_manual_attendance.sql'), $utf8)
[IO.File]::WriteAllText((Join-Path $staging '006_manual_attendance.sql'), $attendanceSql.Replace([string][char]13,''), $utf8)
foreach ($file in @('compose.yaml','https.template','bootstrap.sh','publish.sh','plan-b-migrate.sh','verify-manual-attendance.sql')) {
    $source = [IO.File]::ReadAllText((Join-Path $deploy $file), $utf8)
    [IO.File]::WriteAllText((Join-Path $staging $file), $source.Replace([string][char]13,''), $utf8)
}
$archive = Join-Path $staging 'release.tar.gz'
tar.exe -czf $archive -C $staging activity.jar bootstrap.sh compose.yaml https.template publish.sh schema.sql 004_activity_demos.sql 005_demo_operation_epoch.sql 006_manual_attendance.sql verify-manual-attendance.sql plan-b-migrate.sh dist
Assert-CommandSuccess 'Packaging'
$digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $archive).Hash.ToLowerInvariant()
$tag = $digest.Substring(0,16)
Write-Output "Bundle $archive SHA256 $digest"
if ($PackageOnly) { return }

$identity = (Resolve-Path -LiteralPath $IdentityFile).Path
$opts = @('-i',$identity,'-o','BatchMode=yes','-o','PreferredAuthentications=publickey',
          '-o','IdentitiesOnly=yes','-o','IdentityAgent=none','-o','StrictHostKeyChecking=yes',
          '-o','ConnectTimeout=20','-o','ServerAliveInterval=12','-o','ServerAliveCountMax=5')
if ($InterfaceAlias) {
    $local = (Get-NetIPAddress -AddressFamily IPv4 -InterfaceAlias $InterfaceAlias -AddressState Preferred |
        Select-Object -First 1).IPAddress
    if (!$local) { throw 'No local address found' }
    $opts += @('-o',"BindAddress=$local")
}
$remote = "root@$ip"
$dir = "/opt/activity/releases/$tag"
ssh.exe @opts $remote "set -eu && cd /opt/activity && test -f .env && install -d -m 700 releases $dir"
Assert-CommandSuccess 'Verify target'
Push-Location $staging
try {
    scp.exe @opts -q release.tar.gz "${remote}:$dir/bundle.tgz"
    Assert-CommandSuccess 'Upload'
} finally { Pop-Location }
$check = "cd $dir && echo '$digest  bundle.tgz' | sha256sum -c - && tar xzf bundle.tgz && bash -n publish.sh"
ssh.exe @opts $remote $check
Assert-CommandSuccess 'Verify remote bundle'
$unit = "activity-release-$tag"
$baseline = ''
if ($ExpectedJar) { $baseline += " --setenv=EXPECTED_BASELINE_JAR=$ExpectedJar" }
if ($ExpectedIndex) { $baseline += " --setenv=EXPECTED_BASELINE_INDEX=$ExpectedIndex" }
ssh.exe @opts $remote "systemd-run --quiet --wait --collect --unit=$unit$baseline bash $dir/publish.sh $ip"
$releaseExit = $LASTEXITCODE
ssh.exe @opts $remote "journalctl -u $unit -n 22 --no-pager -o cat"
if ($releaseExit -ne 0) { throw "Check $unit on the server before retrying" }
