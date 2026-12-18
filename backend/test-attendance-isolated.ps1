#requires -Version 7.2
[CmdletBinding()]
param(
  [string]$MySqlBin = 'C:\Program Files\MySQL\MySQL Server 8.0\bin',
  [string]$Maven,
  [switch]$OnlyAttendance,
  [switch]$DemoLockRegression
)
# Never use the existing local/remote application DB. Both ports/databases are purpose-specific.
$ErrorActionPreference='Stop'
$OutputEncoding=[Text.UTF8Encoding]::new($false)
$port=if($DemoLockRegression){33375}else{33376}
$dbname=if($DemoLockRegression){'activity_fault_it'}else{'activity_attendance_it'}
$tests=if($DemoLockRegression){'ActivityDemoLockFaultIT'}elseif($OnlyAttendance){'ManualAttendanceIT'}else{'*Test,*IT'}
if(Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue){throw "Port $port occupied; existing process left untouched"}
$root=Split-Path $PSScriptRoot -Parent
$d=(Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqld.exe')).Path
$sql=(Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysql.exe')).Path
$sa=(Resolve-Path -LiteralPath (Join-Path $MySqlBin 'mysqladmin.exe')).Path
if(!$Maven){$Maven=Join-Path $PSScriptRoot 'mvnw.cmd'}
$here=Join-Path ([IO.Path]::GetTempPath()) ('manual-attendance-it-'+[guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($here)
$data=Join-Path $here 'data'
$admin='rt_'+[guid]::NewGuid().ToString('N'); $app='app_'+[guid]::NewGuid().ToString('N')
$secured=$false; $p=$null; $rc=1
$names=@('SPRING_DATASOURCE_URL','SPRING_DATASOURCE_USERNAME','SPRING_DATASOURCE_PASSWORD','APP_INITIAL_PASSWORD',
         'APP_UPLOAD_DIR','SPRING_CONFIG_IMPORT','ACTIVITY_ATTENDANCE_TEST','ACTIVITY_FAULT_TEST','MYSQL_PWD','JAVA_HOME')
$previous=@{};foreach($n in $names){$previous[$n]=[Environment]::GetEnvironmentVariable($n)}
try {
    $env:MYSQL_PWD=$null
    & $d --no-defaults --initialize-insecure "--datadir=$data" "--log-error=$here/init.log"; if($LASTEXITCODE){throw 'DB initialization failed'}
    $p=Start-Process -FilePath $d -WorkingDirectory $here -WindowStyle Hidden -PassThru -ArgumentList @('--no-defaults',
        ('--datadir="{0}"' -f $data),'--bind-address=127.0.0.1',"--port=$port",'--mysqlx=OFF',('--log-error="{0}\mysqld.log"' -f $here))
    for($i=0;$i -lt 120;$i++){
        & $sql --no-defaults --protocol=tcp -h 127.0.0.1 -P $port -u root -N -e 'SELECT 1' *> $null
        if(!$LASTEXITCODE){break};if($p.HasExited -or $i -eq 119){throw 'Test DB not ready'}; Start-Sleep -Milliseconds 250
    }
    $schema=[IO.File]::ReadAllText((Join-Path $root 'database/schema.sql'))
    ("CREATE DATABASE $dbname CHARACTER SET utf8mb4; CREATE USER 'attendance_it'@'localhost' IDENTIFIED BY '$app'; GRANT SELECT,INSERT,UPDATE,DELETE ON $dbname.* TO 'attendance_it'@'localhost'; USE $dbname;`n"+
        $schema+"`nALTER USER 'root'@'localhost' IDENTIFIED BY '$admin';`n") |
        & $sql --no-defaults --protocol=tcp -h 127.0.0.1 -P $port -u root --default-character-set=utf8mb4 *> "$here/seed.log"
    if($LASTEXITCODE){throw 'Test schema initialization failed'};$secured=$true
    $env:SPRING_CONFIG_IMPORT='optional:classpath:/no-local-attendance.properties'
    $env:SPRING_DATASOURCE_URL="jdbc:mysql://127.0.0.1:$port/${dbname}?characterEncoding=UTF-8&connectionTimeZone=Asia/Shanghai"
    $env:SPRING_DATASOURCE_USERNAME='attendance_it';$env:SPRING_DATASOURCE_PASSWORD=$app
    $env:APP_INITIAL_PASSWORD='it_'+[guid]::NewGuid().ToString('N');$env:APP_UPLOAD_DIR=Join-Path $here 'uploads'
    $env:ACTIVITY_ATTENDANCE_TEST=if($DemoLockRegression){$null}else{'fresh-loopback-33376'}
    $env:ACTIVITY_FAULT_TEST=if($DemoLockRegression){'fresh-loopback-33375'}else{$null}
    if(!$env:JAVA_HOME -or !(Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin/javac.exe'))){
        $env:JAVA_HOME=Split-Path (Split-Path (Get-Command javac.exe).Source -Parent) -Parent
    }
    Push-Location $PSScriptRoot
    try { & $Maven -o "-Dtest=$tests" test *> "$here/maven.log"; $rc=$LASTEXITCODE }
    finally {Pop-Location}
    Select-String "$here/maven.log" -Pattern 'Tests run:|BUILD SUCCESS|BUILD FAILURE' | ForEach-Object Line
    Write-Output "Isolated test log: $here/maven.log"
} finally {
    if($p -and !$p.HasExited){
        if($secured){$env:MYSQL_PWD=$admin}
        & $sa --no-defaults --protocol=tcp -h 127.0.0.1 -P $port -u root shutdown *> $null
        if(!$p.WaitForExit(8500)){Write-Warning 'Own test DB did not shut down; leaving its data intact'}
    }
    foreach($n in $names){[Environment]::SetEnvironmentVariable($n,$previous[$n])}
    # Delete only the uniquely created temporary data and upload directories. Keep the Maven report.
    if(!$p -or $p.HasExited){
        $base=[IO.Path]::GetFullPath($here)
        if(([IO.Path]::GetDirectoryName($base) -eq [IO.Path]::GetTempPath().TrimEnd('\')) -and
           ([IO.Path]::GetFileName($base) -match '^manual-attendance-it-[0-9a-f]{32}$')){
            foreach($child in @('data','uploads','seed.log')){
                $path=[IO.Path]::GetFullPath((Join-Path $base $child))
                if(([IO.Path]::GetDirectoryName($path) -eq $base) -and (Test-Path -LiteralPath $path)){
                    Remove-Item -LiteralPath $path -Recurse -Force
                }
            }
        }
    }
}
exit $rc
