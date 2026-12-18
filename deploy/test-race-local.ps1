#requires -Version 7.2
# Dual isolated loopback databases for browser acceptance; never touches the existing MySQL.
[CmdletBinding()]
param(
    [string]$JarPath,
    [string]$MySqlBin = 'C:\Program Files\MySQL\MySQL Server 8.0\bin',
    [switch]$Regression,
    [string]$PriorSchema,
    [string]$PriorJar,
    [switch]$MigrationOnly,
    [switch]$PlanB,
    [switch]$DemoEpoch,
    [switch]$ManualAttendance
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if (!$JarPath) { $JarPath = Join-Path $root 'backend/target/activity-0.1.0.jar' }
$jar = (Resolve-Path -LiteralPath $JarPath).Path
if ([bool]$PriorSchema -ne [bool]$PriorJar -or ($MigrationOnly -and !$PriorSchema)) {
    throw '迁移验证需要同时提供旧 schema 和旧 JAR。'
}
if ($DemoEpoch -and (!$PlanB -or !$PriorSchema)) { throw 'v005 迁移验收必须指定 -PlanB 和旧 v004 schema/JAR。' }
if ($PriorSchema) { $PriorSchema = (Resolve-Path -LiteralPath $PriorSchema).Path }
if ($PriorJar) { $PriorJar = (Resolve-Path -LiteralPath $PriorJar).Path }
$utf8 = [Text.UTF8Encoding]::new($false)
$java = (Get-Command java.exe).Source
$node = (Get-Command node.exe).Source
$curl = (Get-Command curl.exe).Source
$daemon = (Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqld.exe')).Path
$mysql = (Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysql.exe')).Path
$mysqladmin = (Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqladmin.exe')).Path
if ($ManualAttendance -and (!$PlanB -or !$PriorSchema -or $DemoEpoch)) { throw 'v006 requires -PlanB and a v005 schema/JAR' }
$ownPair = $ManualAttendance -and $MigrationOnly
$mainDbPort = if ($ownPair) {33471} else {33371}
$mainApiPort = if ($ownPair) {8185} else {8085}
$ports = if ($ownPair) {33471,8185} else {33371,33372,8085,18182,5173}
. (Join-Path $PSScriptRoot 'test-manual-migration.ps1')
if (Get-NetTCPConnection -State Listen -LocalPort $ports -ErrorAction SilentlyContinue) {
    throw '验收端口被占用：33371、33372、8085、18182、5173；不会停止已有服务。'
}
$base = Join-Path ([IO.Path]::GetTempPath()) ('activity-race-acceptance-' + [guid]::NewGuid().ToString('N'))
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
    $schemaFile = if ($PriorSchema) { $PriorSchema } else { Join-Path $root 'database/schema.sql' }
    $schema = [IO.File]::ReadAllText($schemaFile, $utf8)
    $seed = ''
    if ($PriorSchema) {
        $seed = @"
INSERT INTO administrator(username,password_hash,display_name) VALUES ('migration-fixture','unused','migration-fixture');
INSERT INTO activity(administrator_id,type_id,name,description,location,capacity,start_time,end_time,registration_deadline,published_at,public_code,page_expires_at)
SELECT id,1,'migration-v003-test','existing row','G324',100,'2099-03-08 12:00:00','2099-03-08 14:00:00','2099-03-08 11:00:00',NOW(),'11111111111111111111111111111111','2099-03-08 14:00:00'
FROM administrator WHERE username='migration-fixture';
INSERT INTO checkin_setting(activity_id,opens_at,closes_at,latitude,longitude,radius_meters,enabled,refresh_interval_seconds)
SELECT id,'2099-03-08 12:00:00','2099-03-08 14:00:00',34.1,108.9,225,0,60 FROM activity WHERE name='migration-v003-test';
"@
    }
    @"
CREATE DATABASE $name CHARACTER SET utf8mb4;
CREATE USER 'activity_race'@'localhost' IDENTIFIED BY '$($db.App)';
GRANT SELECT, INSERT, UPDATE, DELETE ON $name.* TO 'activity_race'@'localhost';
USE $name;
$schema
$seed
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
        'spring.datasource.username=activity_race', "spring.datasource.password=$($db.App)",
        "app.initial-password=$password", "app.upload-dir=$d/$tag-uploads",
        "app.checkin-map.config-file=$d/map-disabled", "app.checkin-map.usage-dir=$d/$tag-usage"
    ) + $settings, $utf8)
    $p = Hidden $java @('-Xmx320m', '-Duser.timezone=Asia/Shanghai', '-jar', ('"{0}"' -f $j),
        "--spring.config.additional-location=$([Uri]::new($properties).AbsoluteUri)") $tag
    Wait-Http "http://127.0.0.1:$port/api/auth/csrf" $p
    $p
}
function Test-Migration($db,[string]$name) {
    $cnf = Join-Path $base ("migration-" + $db.Port + ".cnf")
    $privateFiles.Add($cnf)
    [IO.File]::WriteAllLines($cnf,@('[client]','user=root',"password=$($db.Root)",
        'host=127.0.0.1','protocol=tcp',"port=$($db.Port)"),$utf8)
    $migration = [IO.File]::ReadAllText((Join-Path $root 'database/migrations/003_optimistic_versions.sql'),$utf8)
    $has = & $mysql "--defaults-file=$cnf" -N $name -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name IN ('activity','checkin_setting') AND column_name='version';"
    if ($LASTEXITCODE -or "$has".Trim() -ne '0') { throw '迁移验收需要没有版本字段的旧库' }
    $migration | & $mysql "--defaults-file=$cnf" $name | Out-Null
    if ($LASTEXITCODE) { throw 'v003 执行失败' }
    $query = "SELECT a.name,a.location,a.capacity,a.version,c.radius_meters,c.refresh_interval_seconds,c.version FROM activity a JOIN checkin_setting c ON c.activity_id=a.id WHERE a.name='migration-v003-test';"
    $initial = & $mysql "--defaults-file=$cnf" -N $name -e $query
    if ($LASTEXITCODE -or ($initial -replace '\s+',',') -ne 'migration-v003-test,G324,100,1,225,60,1') { throw '旧行迁移结果错误' }
    & $mysql "--defaults-file=$cnf" $name -e "UPDATE activity SET version=7 WHERE name='migration-v003-test'; UPDATE checkin_setting SET version=9 WHERE radius_meters=225;" | Out-Null
    if ($LASTEXITCODE) { throw '设置幂等测试数据失败' }
    $migration | & $mysql "--defaults-file=$cnf" $name | Out-Null
    if ($LASTEXITCODE) { throw 'v003 重复执行失败' }
    $result = & $mysql "--defaults-file=$cnf" -N $name -e $query
    if ($LASTEXITCODE -or ($result -replace '\s+',',') -ne 'migration-v003-test,G324,100,7,225,60,9') { throw 'v003 重复执行覆盖了已有数据' }
    "PASS $name 旧行、签到间隔和既有版本在迁移/重跑后保留"
}
function Test-PlanBMigration($db,[string]$name) {
    $cnf = Join-Path $base ("migration-v004-" + $db.Port + ".cnf")
    $privateFiles.Add($cnf)
    [IO.File]::WriteAllLines($cnf,@('[client]','user=root',"password=$($db.Root)",
        'host=127.0.0.1','protocol=tcp',"port=$($db.Port)"),$utf8)
    $migration = [IO.File]::ReadAllText((Join-Path $root 'database/migrations/004_activity_demos.sql'),$utf8)
    $shape=& $mysql "--defaults-file=$cnf" -N $name -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity' AND column_name='demo_scenario';"
    if ($LASTEXITCODE -or "$shape".Trim() -ne '0') { throw 'v004 验收需要未加演示标记的 v003 旧库' }
    $migration | & $mysql "--defaults-file=$cnf" $name | Out-Null
    if ($LASTEXITCODE) { throw 'v004 执行失败' }
    & $mysql "--defaults-file=$cnf" $name -e "INSERT INTO activity(administrator_id,type_id,name,description,location,capacity,start_time,end_time,registration_deadline,demo_scenario) SELECT administrator_id,type_id,'migration-v004-demo','example','G324',100,start_time,end_time,registration_deadline,'edit' FROM activity WHERE id=1;" | Out-Null
    if ($LASTEXITCODE) { throw '演示活动无法写入同一业务表' }
    & $mysql "--defaults-file=$cnf" $name -e "UPDATE activity SET public_code='22222222222222222222222222222222' WHERE name='migration-v004-demo';" *> "$base/blocked-demo-publish.log"
    if (!$LASTEXITCODE) { throw '旧接口发布动作不应能给演示行生成公开码' }
    if ([IO.File]::ReadAllText("$base/blocked-demo-publish.log") -notmatch 'chk_activity_demo_private') { throw '演示公开码拒绝并非私有性约束生效' }
    & $mysql "--defaults-file=$cnf" $name -e "INSERT INTO activity_demo_round (activity_id,owner_username,scenario,round_id,phase,state) SELECT id,'admin','edit','22222222-2222-2222-2222-222222222222','ready',JSON_OBJECT('sample',1) FROM activity WHERE name='migration-v004-demo';" | Out-Null
    if ($LASTEXITCODE) { throw 'v004 持久轮次测试写入失败' }
    $migration | & $mysql "--defaults-file=$cnf" $name | Out-Null
    if ($LASTEXITCODE) { throw 'v004 重跑失败' }
    $summary=& $mysql "--defaults-file=$cnf" -N $name -e "SELECT a.demo_scenario IS NULL,a.location,a.capacity,a.version,c.refresh_interval_seconds,c.version FROM activity a JOIN checkin_setting c ON c.activity_id=a.id WHERE a.id=1; SELECT a.demo_scenario,a.public_code IS NULL,d.phase,JSON_UNQUOTE(JSON_EXTRACT(d.state,'$.sample')) FROM activity a JOIN activity_demo_round d ON d.activity_id=a.id WHERE a.name='migration-v004-demo';"
    if ($LASTEXITCODE -or ($summary[0] -replace '\s+',',') -ne '1,G324,100,1,60,1' -or
        ($summary[1] -replace '\s+',',') -ne 'edit,1,ready,1') { throw 'v004 重跑未完整保留旧行和新轮次' }
    'PASS v004：历史行仍是普通活动；迁移可重跑且不覆盖真实行或轮次；数据库拒绝生成演示公开码'
}
function Test-DemoEpochMigration($db,[string]$name) {
    $cnf = Join-Path $base ("migration-v005-" + $db.Port + ".cnf")
    $privateFiles.Add($cnf)
    [IO.File]::WriteAllLines($cnf,@('[client]','user=root',"password=$($db.Root)",
        'host=127.0.0.1','protocol=tcp',"port=$($db.Port)"),$utf8)
    $migration = [IO.File]::ReadAllText((Join-Path $root 'database/migrations/005_demo_operation_epoch.sql'),$utf8)
    $shape=& $mysql "--defaults-file=$cnf" -N $name -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity_demo_round' AND column_name='operation_epoch';"
    if ($LASTEXITCODE -or "$shape".Trim() -ne '0') { throw 'v005 验收需要尚未添加操作代次的 v004 库' }
    & $mysql "--defaults-file=$cnf" $name -e "INSERT INTO activity(administrator_id,type_id,name,description,location,capacity,start_time,end_time,registration_deadline,demo_scenario) SELECT administrator_id,type_id,'migration-v005-demo','example','G328',200,start_time,end_time,registration_deadline,'edit' FROM activity WHERE id=1; INSERT INTO activity_demo_round (activity_id,owner_username,scenario,round_id,phase,state) SELECT id,'admin','edit','22222222-2222-2222-2222-222222222222','ended',JSON_OBJECT('sample',1) FROM activity WHERE name='migration-v005-demo';" | Out-Null
    if ($LASTEXITCODE) { throw 'v004 轮次样例写入失败' }
    $migration | & $mysql "--defaults-file=$cnf" $name | Out-Null
    if ($LASTEXITCODE) { throw 'v005 执行失败' }
    $query="SELECT a.location,a.capacity,d.owner_username,d.phase,d.operation_epoch,JSON_UNQUOTE(JSON_EXTRACT(d.state,'$.sample')) FROM activity_demo_round d JOIN activity a ON a.id=d.activity_id WHERE d.round_id='22222222-2222-2222-2222-222222222222';"
    $initial=& $mysql "--defaults-file=$cnf" -N $name -e $query
    if ($LASTEXITCODE -or ($initial -replace '\s+',',') -ne 'G328,200,admin,ended,0,1') { throw '旧轮次信息未保留' }
    & $mysql "--defaults-file=$cnf" $name -e "UPDATE activity_demo_round SET operation_epoch=7 WHERE round_id='22222222-2222-2222-2222-222222222222';" | Out-Null
    if ($LASTEXITCODE) { throw '设置重跑验证数据失败' }
    $migration | & $mysql "--defaults-file=$cnf" $name | Out-Null
    if ($LASTEXITCODE) { throw 'v005 重跑失败' }
    $latest=& $mysql "--defaults-file=$cnf" -N $name -e $query
    if ($LASTEXITCODE -or ($latest -replace '\s+',',') -ne 'G328,200,admin,ended,7,1') { throw 'v005 重跑覆盖了已有轮次' }
    'PASS v005：旧轮次与活动不变；代次默认 0，重跑不重置已有代次'
}
function Invoke-Node([string]$file) {
    & $node $file
    if ($LASTEXITCODE) { throw "验收失败：$file" }
}
$privateFiles = [Collections.Generic.List[string]]::new()
$old = @{}
foreach ($n in @('ADMIN_TEST_PASSWORD','ACTIVITY_DEMO_ORIGIN','ACTIVITY_DEMO_API','ACTIVITY_DEMO_ISOLATED')) {
    $old[$n] = [Environment]::GetEnvironmentVariable($n,'Process')
}
try {
    $main = Start-DB main-db $mainDbPort activity_main_acceptance
    if (!$PlanB) { $demo = Start-DB demo-db 33372 activity_race_demo }
    $mainPassword = Secret
    $demoPassword = Secret
    [void][IO.Directory]::CreateDirectory((Join-Path $base 'rounds'))
    $credential = Join-Path $base 'credential'
    $privateFiles.Add($credential)
    [IO.File]::WriteAllText($credential,$demoPassword,$utf8)
    $conf = $base.Replace('\','/')
    if ($PriorSchema) {
        $priorInstances = @()
        if ($ManualAttendance) { Test-ManualMigration $main activity_main_acceptance }
        elseif ($DemoEpoch) { Test-DemoEpochMigration $main activity_main_acceptance }
        elseif ($PlanB) { Test-PlanBMigration $main activity_main_acceptance }
        else {
            Test-Migration $main activity_main_acceptance
            Test-Migration $demo activity_race_demo
        }
        $priorInstances += [pscustomobject]@{Port=$mainApiPort; Password=$mainPassword; Process=(Start-Api old-main-api $main $mainApiPort activity_main_acceptance $mainPassword @() $PriorJar)}
        if (!$PlanB) {
            $priorInstances += [pscustomobject]@{Port=18182; Password=$demoPassword; Process=(Start-Api old-race-api $demo 18182 activity_race_demo $demoPassword @('app.concurrency-demo.isolated=true') $PriorJar)}
        }
        foreach ($instance in $priorInstances) {
            $api = "http://127.0.0.1:$($instance.Port)/api"
            $t = Invoke-RestMethod "$api/auth/csrf" -SessionVariable priorSession
            Invoke-WebRequest "$api/auth/login" -Method Post -WebSession $priorSession -Headers @{'X-CSRF-TOKEN'=$t.token} -Body @{username='admin';password=$instance.Password} | Out-Null
            $a = (Invoke-RestMethod "$api/activities/1" -WebSession $priorSession).activity
            $c = (Invoke-RestMethod "$api/activities/1/checkin" -WebSession $priorSession).setting
            if ($a.location -ne 'G324' -or $a.capacity -ne 100 -or $c.radiusMeters -ne 225 -or $c.refreshIntervalSeconds -ne 60) {
                throw '旧版无法回读迁移后的原数据'
            }
            "PASS 旧版 JAR 可回读 $($instance.Port) 端口迁移后的活动和签到设置"
            if ($ManualAttendance) { Test-OldManualGuard $api $priorSession }
            if ($DemoEpoch) {
                $csrf = (Invoke-RestMethod "$api/auth/csrf" -WebSession $priorSession).token
                $d = Invoke-RestMethod "$api/activity-demos" -Method Post -WebSession $priorSession -Headers @{'X-CSRF-TOKEN'=$csrf} -ContentType 'application/json' -Body '{"scenario":"seat"}'
                if ($d.activityId -lt 3 -or $d.phase -ne 'ready' -or !$d.roundId) { throw '旧 JAR 无法在 v005 库上创建和回读新轮次' }
                $read = Invoke-RestMethod "$api/activity-demos/$($d.activityId)" -WebSession $priorSession
                if ($read.roundId -ne $d.roundId) { throw '旧 JAR 回读轮次不一致' }
                'PASS 旧版 JAR 对 v005 库的演示创建和回读兼容'
            }
        }
        foreach ($instance in $priorInstances) { Stop-Process -Id $instance.Process.Id; $instance.Process.WaitForExit() }
        if ($MigrationOnly) { return }
    }
    if ($PlanB) {
        $null = Start-Api main-api $main 8085 activity_main_acceptance $mainPassword @()
    } else {
        $null = Start-Api race-api $demo 18182 activity_race_demo $demoPassword @('app.concurrency-demo.isolated=true')
        $null = Start-Api main-api $main 8085 activity_main_acceptance $mainPassword @(
            'app.concurrency-demo.api-url=http://127.0.0.1:18182',
            "app.concurrency-demo.password-file=$conf/credential",
            "app.concurrency-demo.state-dir=$conf/rounds"
        )
    }
    $front = Join-Path $root 'frontend'
    $vite = Hidden $node @(('"{0}"' -f (Join-Path $front 'node_modules/vite/bin/vite.js')),
        ('"{0}"' -f $front), '--host','127.0.0.1','--port','5173','--strictPort') 'vite'
    Wait-Http 'http://127.0.0.1:5173/' $vite
    $env:ADMIN_TEST_PASSWORD = $mainPassword
    $env:ACTIVITY_DEMO_ORIGIN = 'http://127.0.0.1:5173'
    $env:ACTIVITY_DEMO_API = 'http://127.0.0.1:8085'
    $env:ACTIVITY_DEMO_ISOLATED = '1'
    Push-Location -LiteralPath $front
    try {
        if ($PlanB) { Invoke-Node test-activity-demos.mjs }
        else {
            Invoke-Node test-concurrency-demo.mjs
            Invoke-Node test-edit-concurrency-demo.mjs
        }
        if ($PlanB -and $Regression) { Invoke-Node test-manual-checkin-live.mjs }
        Invoke-Node test-optimistic-lock.mjs
        if ($Regression) {
            foreach ($test in @('test-login.mjs','test-activities.mjs','test-checkin.mjs',
                'test-checkin-review.mjs','test-checkin-map.mjs','test-checkin-map-isolated.mjs',
                'test-password-isolated.mjs')) { Invoke-Node $test }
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
