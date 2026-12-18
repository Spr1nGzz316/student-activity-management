# Start a fresh, loopback-only MySQL, Spring and demo stack. Never reuses a working or live database.
[CmdletBinding()]
param(
    [string]$MySqlBin = 'C:\Program Files\MySQL\MySQL Server 8.0\bin',
    [string]$JarPath,
    [ValidateRange(1024,65535)][int]$DbPort = 33368,
    [ValidateRange(1024,65535)][int]$ApiPort = 18176,
    [ValidateRange(1024,65535)][int]$DemoPort = 5198,
    [switch]$Smoke
)
$ErrorActionPreference = 'Stop'
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (!$JarPath) { $JarPath = Join-Path $root 'backend/target/activity-0.1.0.jar' }
$jar = (Resolve-Path -LiteralPath $JarPath).Path
$node = (Get-Command node.exe).Source
$java = (Get-Command java.exe).Source
$daemon = (Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqld.exe')).Path
$client = (Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysql.exe')).Path
$schema = Join-Path $root 'database/schema.sql'
if (!(Test-Path -LiteralPath (Join-Path $root 'frontend/node_modules/playwright-core'))) {
    throw '请先在 frontend 运行 npm ci。'
}
$ports = @($DbPort, $ApiPort, $DemoPort)
if (($ports | Select-Object -Unique).Count -ne 3 -or
    (Get-NetTCPConnection -State Listen -LocalPort $ports -ErrorAction SilentlyContinue)) {
    throw '演示所需端口已占用或重复，请改用其他端口。'
}
$dir = Join-Path ([IO.Path]::GetTempPath()) ('activity-demo-isolated-' + [guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($dir)
$fp = $dir.Replace('\','/')
$data = Join-Path $dir 'mysql-data'
$procs = [Collections.Generic.List[Diagnostics.Process]]::new()
function Secret { 'demo_' + [guid]::NewGuid().ToString('N') }
function RunHidden($exe, [string[]]$argsForProcess, [string]$tag) {
    $proc = Start-Process -FilePath $exe -ArgumentList $argsForProcess -WorkingDirectory $dir `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput "$dir/$tag.out" -RedirectStandardError "$dir/$tag.err"
    $procs.Add($proc)
    return $proc
}
function WaitHttp([string]$url, [Diagnostics.Process]$proc) {
    for ($i = 0; $i -lt 80; $i++) {
        $proc.Refresh()
        if ($proc.HasExited) { throw "演示服务提前退出。诊断日志：$dir" }
        $code = & curl.exe --silent --noproxy '*' --max-time 1 -o NUL -w '%{http_code}' $url
        if ($code -eq '200') { return }
        Start-Sleep -Milliseconds 350
    }
    throw "演示服务未就绪。诊断日志：$dir"
}
$old = @{}
$names = @('ACTIVITY_DEMO_PORT','ACTIVITY_DEMO_ISOLATED','ACTIVITY_DEMO_API','ADMIN_TEST_PASSWORD','SPRING_CONFIG_ADDITIONAL_LOCATION')
foreach ($name in $names) { $old[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
Push-Location -LiteralPath $dir
try {
    & $daemon --no-defaults --initialize-insecure "--datadir=$data" "--log-error=$dir/mysql-init.log"
    if ($LASTEXITCODE) { throw "无法初始化隔离数据库。诊断日志：$dir" }
    $db = RunHidden $daemon @('--no-defaults', ('"--datadir={0}"' -f $data), '--bind-address=127.0.0.1',
        "--port=$DbPort", '--mysqlx=OFF', ('"--log-error={0}/mysql.log"' -f $dir)) 'db'
    $dbReady = $false
    for ($i = 0; $i -lt 75; $i++) {
        $db.Refresh()
        if ($db.HasExited) { throw "隔离数据库提前退出。诊断日志：$dir" }
        & $client --no-defaults --protocol=tcp -h 127.0.0.1 -P $DbPort -u root -N -e 'SELECT 1' 2>$null | Out-Null
        if (!$LASTEXITCODE) { $dbReady = $true; break }
        Start-Sleep -Milliseconds 300
    }
    if (!$dbReady) { throw "隔离数据库未就绪。诊断日志：$dir" }
    Copy-Item -LiteralPath $schema -Destination "$dir/schema.sql"
    $rootPassword = Secret
    $dbPassword = Secret
    $demoPassword = Secret
    @"
ALTER USER 'root'@'localhost' IDENTIFIED BY '$rootPassword';
CREATE DATABASE activity_demo CHARACTER SET utf8mb4;
CREATE USER 'activity_demo'@'localhost' IDENTIFIED BY '$dbPassword';
GRANT SELECT, INSERT, UPDATE, DELETE ON activity_demo.* TO 'activity_demo'@'localhost';
USE activity_demo;
source schema.sql
"@ | & $client --no-defaults --default-character-set=utf8mb4 --protocol=tcp -h 127.0.0.1 -P $DbPort -u root *> "$dir/seed.log"
    if ($LASTEXITCODE) { throw "隔离数据库建表失败。诊断日志：$dir" }
    [IO.File]::WriteAllLines("$dir/acceptance.properties", @(
        'server.address=127.0.0.1', "server.port=$ApiPort",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${DbPort}/activity_demo?characterEncoding=UTF-8&connectionTimeZone=Asia/Shanghai",
        'spring.datasource.username=activity_demo', "spring.datasource.password=$dbPassword",
        "app.initial-password=$demoPassword", "app.upload-dir=$fp/uploads",
        "app.checkin-map.config-file=$fp/map-disabled", "app.checkin-map.usage-dir=$fp/map-usage"))
    $env:SPRING_CONFIG_ADDITIONAL_LOCATION = ([Uri]"$dir/acceptance.properties").AbsoluteUri
    $jdbc = "jdbc:mysql://127.0.0.1:${DbPort}/activity_demo?characterEncoding=UTF-8&connectionTimeZone=Asia/Shanghai"
    $backend = RunHidden $java @('-jar', ('"{0}"' -f $jar), '--server.address=127.0.0.1', "--server.port=$ApiPort",
        ('"--spring.datasource.url={0}"' -f $jdbc), '--spring.datasource.username=activity_demo',
        ('"--app.checkin-map.config-file={0}/map-disabled"' -f $fp),
        ('"--app.checkin-map.usage-dir={0}/map-usage"' -f $fp)) 'backend'
    WaitHttp "http://127.0.0.1:$ApiPort/api/auth/csrf" $backend
    $env:ACTIVITY_DEMO_PORT = "$DemoPort"
    $env:ACTIVITY_DEMO_ISOLATED = '1'
    $env:ACTIVITY_DEMO_API = "http://127.0.0.1:$ApiPort"
    $env:ADMIN_TEST_PASSWORD = $demoPassword
    $server = Join-Path $PSScriptRoot 'server.mjs'
    if ($Smoke) {
        $demo = RunHidden $node @(('"{0}"' -f $server)) 'demo'
        WaitHttp "http://127.0.0.1:$DemoPort/" $demo
        & $node (Join-Path $PSScriptRoot 'smoke.mjs')
    } else {
        & $node $server
    }
    if ($LASTEXITCODE) { throw "演示未通过。诊断日志：$dir" }
} finally {
    if ($db) {
        # The Windows mysqld launcher can have a child. Shut down the exact isolated instance over its own port.
        $adminConfig = Join-Path $dir 'shutdown.cnf'
        try {
            if ($rootPassword) {
                [IO.File]::WriteAllLines($adminConfig, @('[client]', 'user=root', "password=$rootPassword",
                    'host=127.0.0.1', 'protocol=tcp', "port=$DbPort"))
                & $client "--defaults-file=$adminConfig" -e 'SHUTDOWN' 2>$null | Out-Null
            }
        } catch { Write-Warning '未能正常关闭隔离 MySQL，将只停止本轮的进程。' }
        finally {
            if (Test-Path -LiteralPath $adminConfig) { Remove-Item -LiteralPath $adminConfig -ErrorAction SilentlyContinue }
        }
        # Fall back only for listeners whose command lines carry this exact fresh datadir.
        Get-NetTCPConnection -State Listen -LocalPort $DbPort -ErrorAction SilentlyContinue | ForEach-Object {
            $owned = Get-CimInstance Win32_Process -Filter "ProcessId=$($_.OwningProcess)" -ErrorAction SilentlyContinue
            if ($owned.Name -eq 'mysqld.exe' -and $owned.CommandLine -and
                $owned.CommandLine.Contains("--datadir=$data")) {
                Stop-Process -Id $owned.ProcessId -ErrorAction SilentlyContinue
            }
        }
    }
    for ($i = $procs.Count - 1; $i -ge 0; $i--) {
        if (!$procs[$i].HasExited) { Stop-Process -InputObject $procs[$i] -ErrorAction SilentlyContinue }
    }
    # The service has stopped; remove only our generated plaintext config, not any database or project data.
    $ownConfig = Join-Path $dir 'acceptance.properties'
    if (Test-Path -LiteralPath $ownConfig) { Remove-Item -LiteralPath $ownConfig -ErrorAction SilentlyContinue }
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $old[$name], 'Process') }
    Pop-Location
}
