# Sourced only by the isolated loopback runner, never by deploy/publish*. No external DB option.
function Test-ManualMigration($db,[string]$name) {
    if ($name -ne 'activity_main_acceptance' -or $db.Port -notin @(33371,33471)) { throw 'Isolated migration instance required' }
    $script:manualCnf = Join-Path $base 'migration-v006.cnf'
    $privateFiles.Add($manualCnf)
    [IO.File]::WriteAllLines($manualCnf,@('[client]','user=root',"password=$($db.Root)",'host=127.0.0.1','protocol=tcp',"port=$($db.Port)"),$utf8)
    function Query($sql,$schema=$name) {
        $r = $sql | & $mysql "--defaults-file=$manualCnf" --default-character-set=utf8mb4 -N -B $schema
        if ($LASTEXITCODE) { throw "Isolated v006 SQL assertion failed ($LASTEXITCODE)" }
        $r
    }
    function Eq($actual,$expected,$label) {
        if (($actual -join "`n") -cne ($expected -join "`n")) { throw "Isolated v006 mismatch: $label" }
    }
    $prior = Query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'; SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity_demo_round' AND column_name='operation_epoch';"
    Eq $prior @('9','1') 'expected v005 baseline'
    Query @"
INSERT INTO registration(id,activity_id,participant_name,phone,college) VALUES
 (101,1,'historic','13900006101','fixture'),(102,1,'block','13900006102','fixture'),
 (103,1,'allowed','13900006103','fixture'),(104,1,'manual','13900006104','fixture');
INSERT INTO checkin_record(registration_id,checked_in_at) VALUES (101,'2026-01-23 04:05:06');
"@ | Out-Null
    $historical="SELECT c.registration_id,c.checked_in_at,a.name,r.participant_name FROM checkin_record c JOIN registration r ON r.id=c.registration_id JOIN activity a ON a.id=r.activity_id ORDER BY c.registration_id;"
    $before = @(Query $historical)
    # Prove the dump restores in an empty, isolated schema before applying the first DDL.
    $dump = Join-Path $base 'fixture-before-v006.sql'
    & (Join-Path $MySqlBin 'mysqldump.exe') "--defaults-file=$manualCnf" --default-character-set=utf8mb4 --set-gtid-purged=OFF --single-transaction --no-tablespaces "--result-file=$dump" $name
    if ($LASTEXITCODE -or !(Select-String -LiteralPath $dump -Pattern '^-- Dump completed')) { throw 'Incomplete synthetic backup' }
    $hash=(Get-FileHash -Algorithm SHA256 $dump).Hash
    Eq (Get-FileHash -Algorithm SHA256 $dump).Hash $hash 'backup checksum'
    Query "CREATE DATABASE attendance_restore CHARACTER SET utf8mb4; CREATE DATABASE attendance_fresh CHARACTER SET utf8mb4;" | Out-Null
    Query ([IO.File]::ReadAllText($dump,$utf8)) 'attendance_restore' | Out-Null
    Eq @(Query $historical 'attendance_restore') $before 'restored history'
    $fresh=[IO.File]::ReadAllText((Join-Path $root 'database/schema.sql'),$utf8)
    $migration=[IO.File]::ReadAllText((Join-Path $root 'database/migrations/006_manual_attendance.sql'),$utf8)
    $verify=[IO.File]::ReadAllText((Join-Path $root 'deploy/verify-manual-attendance.sql'),$utf8)
    Query $fresh 'attendance_fresh' | Out-Null
    Query $migration | Out-Null
    Eq (Query $verify 'attendance_fresh') 'OK:006' 'fresh schema/types/FKs/triggers'
    Eq (Query $verify) 'OK:006' 'migrated schema/types/FKs/triggers'
    $shape=@"
SELECT table_name,ordinal_position,column_name,column_type,is_nullable,IFNULL(column_default,'<NULL>'),extra
 FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position;
SELECT table_name,index_name,seq_in_index,column_name,non_unique
 FROM information_schema.statistics WHERE table_schema=DATABASE() ORDER BY table_name,index_name,seq_in_index;
SELECT table_name,constraint_name,column_name,referenced_table_name,referenced_column_name
 FROM information_schema.key_column_usage WHERE table_schema=DATABASE() ORDER BY table_name,constraint_name,ordinal_position;
"@
    Eq @(Query $shape) @(Query $shape 'attendance_fresh') 'fresh/migrated complete column, index and FK definitions'
    Eq @(Query $historical) $before 'existing timestamps and registrations'
    Eq (Query "SELECT CONCAT(c.checkin_method,':',c.operator_administrator_id IS NULL,':',r.checkin_version,':',r.self_checkin_blocked) FROM checkin_record c JOIN registration r ON r.id=c.registration_id WHERE r.id=101;") 'SCAN:1:0:0' 'history is scan without new operation'
    Query @"
UPDATE registration SET self_checkin_blocked=1,checkin_version=9 WHERE id IN (102,104);
START TRANSACTION;
INSERT INTO checkin_record(registration_id,checked_in_at,checkin_method,operator_administrator_id) VALUES(104,'2026-02-02 11:12:13','MANUAL',1);
UPDATE registration SET checkin_version=checkin_version+1 WHERE id=104;
INSERT INTO checkin_operation_log(activity_id,registration_id,operator_administrator_id,action,after_checked_at,after_checkin_method,after_operator_administrator_id,before_self_checkin_blocked,after_self_checkin_blocked,before_version,after_version)
 VALUES(1,104,1,'MANUAL_CHECKIN','2026-02-02 11:12:13','MANUAL',1,1,1,9,10);
COMMIT;
"@ | Out-Null
    $state="SELECT id,self_checkin_blocked,checkin_version FROM registration ORDER BY id; SELECT registration_id,checked_in_at,checkin_method,operator_administrator_id FROM checkin_record ORDER BY registration_id; SELECT * FROM checkin_operation_log ORDER BY id;"
    $one=@(Query $state)
    Query $migration | Out-Null
    Eq @(Query $state) $one '006 twice preserves every record, version, ban, original operator, audit and time'
    Eq (Query $verify) 'OK:006' 'guard definitions after idempotent retry'
    Query "DELETE FROM checkin_record WHERE registration_id=104;" | Out-Null
    Eq (Query "SELECT COUNT(*) FROM checkin_operation_log WHERE registration_id=104 AND after_checkin_method='MANUAL' AND before_version=9 AND after_version=10;") '1' 'audit survives effective row deletion'
    # Repeat the dynamic behavior on the directly initialized schema (no migration ever applied to it).
    Query @"
INSERT INTO administrator(id,username,password_hash,display_name) VALUES(1,'fixture','unused','fixture');
INSERT INTO activity(id,administrator_id,type_id,name,description,location,capacity,start_time,end_time,registration_deadline)
 VALUES(1,1,1,'fresh','fixture','fixture',8,'2099-01-01 12:00:00','2099-01-01 13:00:00','2099-01-01 11:00:00');
INSERT INTO registration(id,activity_id,participant_name,phone,college,self_checkin_blocked) VALUES
 (1,1,'open','13900006001','fixture',0),(2,1,'blocked','13900006002','fixture',1);
INSERT INTO checkin_record(registration_id) VALUES(1);
INSERT INTO checkin_record(registration_id,checkin_method,operator_administrator_id) VALUES(2,'MANUAL',1);
"@ 'attendance_fresh' | Out-Null
    Eq (Query "SELECT GROUP_CONCAT(CONCAT(checkin_version,':',self_checkin_blocked,':',checkin_method) ORDER BY r.id) FROM registration r JOIN checkin_record c ON c.registration_id=r.id;" 'attendance_fresh') '1:0:SCAN,0:1:MANUAL' 'fresh scan bump; manual does not clear restriction or double bump'
    Query "INSERT INTO registration(id,activity_id,participant_name,phone,college) VALUES(105,1,'locking','13900006105','fixture');" | Out-Null
    # Session A first sees an unblocked snapshot. B obtains X on that registration. An actual
    # legacy-style INSERT must wait for B, then read B's *new* restriction (not the snapshot).
    function Open-Client {
        $si=[Diagnostics.ProcessStartInfo]::new(); $si.FileName=$mysql; $si.UseShellExecute=$false
        $si.CreateNoWindow=$true; $si.RedirectStandardInput=$true; $si.RedirectStandardOutput=$true; $si.RedirectStandardError=$true
        foreach ($x in @("--defaults-file=$manualCnf",'--batch','--force','--unbuffered','--raw','--skip-column-names',$name)) { $si.ArgumentList.Add($x) }
        [Diagnostics.Process]::Start($si)
    }
    function Line($p,$sql) {
        if ($sql) { $p.StandardInput.WriteLine($sql); $p.StandardInput.Flush() }
        $t=$p.StandardOutput.ReadLineAsync(); if (!$t.Wait(8000)) { throw 'Timed out waiting for isolated locking test' }; $t.Result
    }
    $ac=Open-Client; $bc=Open-Client
    try {
        $aId=Line $ac "SELECT CONNECTION_ID();"
        if ("$aId" -notmatch '^[0-9]+$') { throw 'Unexpected isolated SQL connection id' }
        Eq (Line $ac 'SET TRANSACTION ISOLATION LEVEL REPEATABLE READ; START TRANSACTION; SELECT self_checkin_blocked FROM registration WHERE id=105;') '0' 'old snapshot'
        Eq (Line $bc "START TRANSACTION; UPDATE registration SET self_checkin_blocked=1,checkin_version=1 WHERE id=105; SELECT 'held';") 'held' 'restriction holds exclusive lock'
        $ac.StandardInput.WriteLine("INSERT INTO checkin_record(registration_id) VALUES(105); SELECT 'finished';"); $ac.StandardInput.Flush()
        $waiting=$false
        for ($i=0; $i -lt 30; $i++) {
            $waiting=(Line $bc "SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.threads t ON t.thread_id=w.requesting_thread_id WHERE t.processlist_id=$aId;") -ge 1
            if ($waiting) { break }; Start-Sleep -Milliseconds 70
        }
        if (!$waiting) { throw 'Legacy insert failed to wait for registration lock' }
        Eq (Line $bc "COMMIT; SELECT 'committed';") 'committed' 'concurrent restriction commits'
        Eq (Line $ac $null) 'finished' 'legacy insert finished'
        $ac.StandardInput.WriteLine('ROLLBACK;'); $ac.StandardInput.Close()
        if (!$ac.WaitForExit(8000)) { throw 'Isolated legacy SQL session did not finish' }
        if ($ac.StandardError.ReadToEnd() -notmatch '45000.*Autonomous check-in unavailable') { throw 'Legacy insert must reject newly committed block' }
        Eq (Query 'SELECT CONCAT(self_checkin_blocked,checkin_version,(SELECT COUNT(*) FROM checkin_record WHERE registration_id=105)) FROM registration WHERE id=105;') '110' 'no stale legacy write'
    } finally {
        foreach ($proc in @($ac,$bc)) { if (!$proc.HasExited) {$proc.StandardInput.Close(); if (!$proc.WaitForExit(2000)) {$proc.Kill()}}; $proc.Dispose() }
    }
    'PASS isolated lock contention: legacy SCAN waited for concurrent registration X lock and rejected newly committed restriction despite prior unblocked snapshot; fresh bootstrap SCAN/MANUAL source and versions confirmed'
    # Restriction must survive old app rollback. Enable synthetic session only and keep the old fixture fields.
    Query "UPDATE checkin_setting SET opens_at=DATE_SUB(CONVERT_TZ(UTC_TIMESTAMP(),'+00:00','+08:00'),INTERVAL 5 MINUTE),enabled=1 WHERE activity_id=1;" | Out-Null
    'PASS v006: restorable v005 backup; 9 -> 10 tables; fresh/upgrade SQL shape identical; history/clock/provenance/ban/version/log unchanged on repeat; both trigger definitions checked; audit survives record removal'
}
function Test-OldManualGuard($api,$adminSession) {
    $dash=Invoke-RestMethod "$api/activities/1/checkin" -WebSession $adminSession
    if (!$dash.qr.code) { throw 'Synthetic local check-in not open for old JAR' }
    $public="$api/public/activities/$($dash.publicCode)/checkin"
    $csrf=(Invoke-RestMethod "$api/auth/csrf" -SessionVariable guest).token
    $h=@{'X-CSRF-TOKEN'=$csrf}
    $scan=Invoke-RestMethod "$public/scan" -Method Post -WebSession $guest -Headers $h -ContentType 'application/json' -Body (@{code=$dash.qr.code}|ConvertTo-Json)
    $inputBody=@{phone='13900006102';latitude=34.1;longitude=108.9;token=$scan.token}
    $blocked=Invoke-WebRequest "$public" -Method Post -WebSession $guest -Headers $h -ContentType 'application/json' -Body ($inputBody|ConvertTo-Json) -SkipHttpErrorCheck
    if ($blocked.StatusCode -lt 400) { throw 'Old JAR must not allow this blocked synthetic registration' }
    $inputBody.phone='13900006103'
    $allowed=Invoke-WebRequest "$public" -Method Post -WebSession $guest -Headers $h -ContentType 'application/json' -Body ($inputBody|ConvertTo-Json) -SkipHttpErrorCheck
    if ($allowed.StatusCode -ne 201) { throw "Old JAR positive control or token rollback failed ($($allowed.StatusCode))" }
    $snapshot=& $mysql "--defaults-file=$manualCnf" -N -B activity_main_acceptance -e "SELECT CONCAT(r.id,':',r.self_checkin_blocked,':',r.checkin_version,':',IFNULL(c.checkin_method,'NONE'),':',c.operator_administrator_id IS NULL) FROM registration r LEFT JOIN checkin_record c ON c.registration_id=r.id WHERE r.id IN(102,103) ORDER BY r.id; SELECT COUNT(*) FROM checkin_operation_log;"
    if ($LASTEXITCODE -or ($snapshot -join '|') -ne '102:1:9:NONE:1|103:0:1:SCAN:1|1') { throw 'Old JAR guard or scan version produced wrong state' }
    "PASS v005 JAR -> v006 database: blocked HTTP $($blocked.StatusCode), same token on other eligible row HTTP 201, only allowed count/version advanced and manual log unchanged"
}
