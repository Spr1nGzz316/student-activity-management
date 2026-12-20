#requires -Version 7.2
# Disposable loopback MySQL/API/Vite; never use a real database.
[CmdletBinding()]
param([string]$JarPath,[string]$MySqlBin='C:\Program Files\MySQL\MySQL Server 8.0\bin')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if (!$JarPath) { $JarPath=Join-Path $root 'backend/target/activity-0.1.0.jar' }
$jar=(Resolve-Path -LiteralPath $JarPath).Path
$utf8=[Text.UTF8Encoding]::new($false)
$java=(Get-Command java.exe).Source
$node=(Get-Command node.exe).Source
$curl=(Get-Command curl.exe).Source
$daemon=(Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqld.exe')).Path
$mysql=(Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysql.exe')).Path
$mysqladmin=(Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqladmin.exe')).Path
if (Get-NetTCPConnection -State Listen -LocalPort 33371,8085,5173 -ErrorAction SilentlyContinue) { throw 'Required local test ports are in use' }
$base = Join-Path ([IO.Path]::GetTempPath()) ('activity-v007-acceptance-' + [guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($base)
$ps = [Collections.Generic.List[Diagnostics.Process]]::new()
$dbs = [Collections.Generic.List[object]]::new()
function Secret { 'demo_' + [guid]::NewGuid().ToString('N') }
function Hidden($exe,$argsForProcess,$tag) {
    $p = Start-Process -FilePath $exe -ArgumentList $argsForProcess -WorkingDirectory $base -WindowStyle Hidden         -PassThru -RedirectStandardOutput "$base/$tag.out" -RedirectStandardError "$base/$tag.err"
    $ps.Add($p)
    $p
}
function Wait-Http($url, $p) {
    for ($i = 0; $i -lt 100; $i++) {
        if ($p.HasExited) { throw "验收进程提前退出，查看 $base" }
        if ((& $curl --silent --noproxy '*' --max-time 1 -o NUL -w '%{http_code}' $url) -eq '200') { return }
        Start-Sleep -Milliseconds 250
    }
    throw "验收服务未就绪：$url"
}
function Start-DB($tag,$port,$name) {
    $datadir = Join-Path $base "$tag-data"
    & $daemon --no-defaults --initialize-insecure "--datadir=$datadir" "--log-error=$base/$tag-init.log"
    if ($LASTEXITCODE) { throw "无法初始化 $tag 数据库" }
    $p = Hidden $daemon @('--no-defaults', ('"--datadir={0}"' -f $datadir), '--bind-address=127.0.0.1',
        "--port=$port", '--mysqlx=OFF', ('"--log-error={0}/{1}-mysql.log"' -f $base,$tag)) $tag
    $db = [pscustomobject]@{Port=$port; Data=$datadir; Root=''; App=Secret}
    $dbs.Add($db)
    for ($i = 0; $i -lt 80; $i++) {
        if ($p.HasExited) { throw "隔离数据库提前退出：$tag" }
        & $mysql --no-defaults --protocol=tcp -h 127.0.0.1 -P $port -u root -N -e 'SELECT 1' 2>$null | Out-Null
        if (!$LASTEXITCODE) { break }
        if ($i -eq 79) { throw "隔离数据库未就绪：$tag" }
        Start-Sleep -Milliseconds 250
    }
    $rootPassword = Secret
    $schema = [IO.File]::ReadAllText((Join-Path $root "database/schema.sql"),$utf8)
    @"
CREATE DATABASE $name CHARACTER SET utf8mb4;
CREATE USER 'activity_acceptance'@'localhost' IDENTIFIED BY '$($db.App)';
GRANT SELECT, INSERT, UPDATE, DELETE ON $name.* TO 'activity_acceptance'@'localhost';
USE $name;
$schema
ALTER USER 'root'@'localhost' IDENTIFIED BY '$rootPassword';
"@ | & $mysql --no-defaults --default-character-set=utf8mb4 --protocol=tcp -h 127.0.0.1 -P $port -u root *> "$base/$tag-seed.log"
    if ($LASTEXITCODE) { throw "隔离库建表失败：$tag" }
    $db.Root = $rootPassword
    $db
}
function Start-Api($tag,$db,$port,$name,$password,[string[]]$settings,[string]$executable=$jar) {
    $j = $executable.Replace('\','/')
    $d = $base.Replace('\','/')
    $properties = Join-Path $base "$tag.properties"
    $privateFiles.Add($properties)
    [IO.File]::WriteAllLines($properties,@(
        "server.port=$port", 'server.address=127.0.0.1',
        "spring.datasource.url=jdbc:mysql://127.0.0.1:$($db.Port)/${name}?characterEncoding=UTF-8&connectionTimeZone=Asia/Shanghai",
        'spring.datasource.username=activity_acceptance', "spring.datasource.password=$($db.App)",
        "app.initial-password=$password", "app.upload-dir=$d/$tag-uploads",
        "app.checkin-map.config-file=$d/map-disabled", "app.checkin-map.usage-dir=$d/$tag-usage"
    ) + $settings, $utf8)
    $p = Hidden $java @('-Xmx320m', '-Duser.timezone=Asia/Shanghai', '-jar', ('"{0}"' -f $j),
        "--spring.config.additional-location=$([Uri]::new($properties).AbsoluteUri)") $tag
    Wait-Http "http://127.0.0.1:$port/api/auth/csrf" $p
    $p
}
$privateFiles=[Collections.Generic.List[string]]::new()
$old=@{}
foreach ($n in @('ADMIN_TEST_PASSWORD','ACTIVITY_DEMO_ORIGIN','ACTIVITY_DEMO_API','ACTIVITY_DEMO_ISOLATED','ACTIVITY_RETIRED_FIXTURE_ID')) {
    $old[$n]=[Environment]::GetEnvironmentVariable($n,'Process')
}
try {
    $main=Start-DB main-db 33371 activity_main_acceptance
    $mainPassword=Secret
    $null=Start-Api main-api $main 8085 activity_main_acceptance $mainPassword @()
    $data=(1..10 | ForEach-Object { "((SELECT id FROM administrator WHERE username='admin'),1,'RetirementFixture Normal $_','Synthetic pagination regression','2099-01-03','2099-01-04','Loopback','2099-01-02',8)" }) -join ','
    $q="INSERT INTO activity (administrator_id,type_id,name,description,start_time,end_time,location,registration_deadline,capacity) VALUES $data;"
    $cnf=Join-Path $base 'fixture.cnf'
    try {
        [IO.File]::WriteAllLines($cnf,@('[client]','user=root',"password=$($main.Root)",'host=127.0.0.1','protocol=tcp','port=33371'),$utf8)
        for ($i=0;$i -lt 60;$i++) {
            $ready=& $mysql "--defaults-file=$cnf" -N activity_main_acceptance -e "SELECT COUNT(*) FROM administrator WHERE username='admin';"
            if ($LASTEXITCODE -eq 0 -and "$ready".Trim() -eq '1') { break }
            if ($i -eq 59) { throw 'Disposable admin did not initialize' }
            Start-Sleep -Milliseconds 300
        }
        $q | & $mysql "--defaults-file=$cnf" activity_main_acceptance
        if ($LASTEXITCODE) { throw 'Failed to seed disposable pagination fixture' }
    } finally { if (Test-Path -LiteralPath $cnf) { Remove-Item -LiteralPath $cnf } }
    $front=Join-Path $root 'frontend'
    $vite=Hidden $node @(('"{0}"' -f (Join-Path $front 'node_modules/vite/bin/vite.js')),('"{0}"' -f $front),'--host','127.0.0.1','--port','5173','--strictPort') 'vite'
    Wait-Http 'http://127.0.0.1:5173/' $vite
    $env:ADMIN_TEST_PASSWORD=$mainPassword
    $env:ACTIVITY_DEMO_ORIGIN='http://127.0.0.1:5173'
    $env:ACTIVITY_DEMO_API='http://127.0.0.1:8085'
    $env:ACTIVITY_DEMO_ISOLATED='1'
    $env:ACTIVITY_RETIRED_FIXTURE_ID='90000000'
    Push-Location -LiteralPath $front
    try {
        foreach ($test in @('test-manual-checkin-live.mjs','test-optimistic-lock.mjs','test-login.mjs','test-activities.mjs','test-checkin.mjs',
            'test-checkin-review.mjs','test-checkin-map.mjs','test-checkin-map-isolated.mjs','test-activity-demo-retired.mjs','test-retired-demo-live.mjs','test-password-isolated.mjs')) {
            & $node $test
            if ($LASTEXITCODE) { throw "Browser test failed: $test" }
        }
    } finally { Pop-Location }
} finally {
    foreach ($db in $dbs) {
        $cnf = Join-Path $base ("db-" + $db.Port + '.cnf')
        try {
            [IO.File]::WriteAllLines($cnf,@('[client]','user=root',"password=$($db.Root)",
                'host=127.0.0.1','protocol=tcp',"port=$($db.Port)"),$utf8)
            & $mysqladmin "--defaults-file=$cnf" --connect-timeout=2 shutdown 2>$null | Out-Null
        } finally {
            if (Test-Path -LiteralPath $cnf) { Remove-Item -LiteralPath $cnf }
            Get-NetTCPConnection -State Listen -LocalPort $db.Port -ErrorAction SilentlyContinue | ForEach-Object {
                $owned = Get-CimInstance Win32_Process -Filter "ProcessId=$($_.OwningProcess)" -ErrorAction SilentlyContinue
                if ($owned.Name -eq 'mysqld.exe' -and $owned.CommandLine -and $owned.CommandLine.Contains("--datadir=$($db.Data)")) {
                    Stop-Process -Id $owned.ProcessId -ErrorAction SilentlyContinue
                }
            }
        }
    }
    for ($i = $ps.Count - 1; $i -ge 0; $i--) {
        if (!$ps[$i].HasExited) { Stop-Process -Id $ps[$i].Id -ErrorAction SilentlyContinue }
    }
    foreach ($f in $privateFiles) {
        if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f }
    }
    foreach ($n in $old.Keys) { [Environment]::SetEnvironmentVariable($n,$old[$n],'Process') }
    Write-Host "隔离验收日志：$base"
}
