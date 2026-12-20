"""Fresh and historical nine-table migration checks on a disposable local MySQL."""
import os
import socket
import subprocess as sp
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(os.environ.get("MYSQL_BIN", r"C:\Program Files\MySQL\MySQL Server 8.0\bin"))
FLAGS = getattr(sp, "CREATE_NO_WINDOW", 0)
assert os.environ.get("ACTIVITY_V006_SCHEMA"), "Point ACTIVITY_V006_SCHEMA to the archived v006 schema"
old = Path(os.environ["ACTIVITY_V006_SCHEMA"]).read_bytes()
new = (ROOT / "database/schema.sql").read_bytes()
migration = (ROOT / "database/migrations/007_retire_activity_demos.sql").read_bytes()
gate = (ROOT / "deploy/verify-v007.sql").read_bytes()
assert b"demo_scenario" in old and b"demo_scenario" not in new
tables = ("administrator", "activity_type", "activity", "activity_attachment",
          "registration", "checkin_setting", "checkin_record", "checkin_token", "checkin_operation_log")
primary = ("id","id","id","id","id","activity_id","registration_id","token_hash","id")

with tempfile.TemporaryDirectory(prefix="activity-v007-") as tmp:
    p = Path(tmp)
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = str(listener.getsockname()[1])
    def tool(name, *args, **kwargs):
        return sp.run([str(BIN / (name + ".exe")), "--no-defaults", *args], creationflags=FLAGS, **kwargs)
    common = ["--protocol=TCP", "-h127.0.0.1", "-P"+port, "-uroot"]
    def sql(data, db=None, success=True):
        x = tool("mysql", *common, "--batch", "--skip-column-names", "--default-character-set=utf8mb4",
                 *([db] if db else []), input=data if isinstance(data, bytes) else data.encode(),
                 capture_output=True)
        if bool(x.returncode) == success:
            raise AssertionError(x.stderr.decode(errors="replace"))
        return x.stdout
    tool("mysqld", "--initialize-insecure", "--datadir="+str(p/"data"),
         "--log-error="+str(p/"init.log"), check=True)
    server = sp.Popen([str(BIN/"mysqld.exe"), "--no-defaults", "--datadir="+str(p/"data"),
        "--port="+port, "--bind-address=127.0.0.1", "--mysqlx=OFF", "--skip-log-bin",
        "--log-error="+str(p/"server.log")], creationflags=FLAGS)
    try:
        for _ in range(120):
            if server.poll() is not None:
                raise RuntimeError("isolated database exited")
            try:
                sql("SELECT 1;")
                break
            except AssertionError:
                time.sleep(.3)
        else:
            raise RuntimeError("isolated database startup timeout")
        prefix = b"SET @retire007_verified_backup=1;\n"
        def setup(db, schema):
            sql("CREATE DATABASE "+db+" CHARACTER SET utf8mb4;")
            sql(schema, db)
        def verify(db):
            assert sql(gate, db).strip() == b"OK:007"
        def snapshot(db, legacy=False):
            projections = []
            for t, key in zip(tables, primary):
                columns = sql(f"SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='{t}' AND column_name<>'demo_scenario' ORDER BY ordinal_position;",db).decode().split()
                predicate = {"activity":"id=1","activity_attachment":"activity_id=1","registration":"activity_id=1",
                    "checkin_setting":"activity_id=1","checkin_record":"registration_id=1","checkin_token":"activity_id=1",
                    "checkin_operation_log":"activity_id=1"}.get(t,"1")
                projections.append(sql("SELECT "+",".join("`"+c+"`" for c in columns)+f" FROM {t} WHERE "+(predicate if legacy else "1")+f" ORDER BY {key};",db))
            return projections
        setup("fresh007", new)
        sql(prefix+migration, "fresh007")
        verify("fresh007")
        setup("empty006", old)
        sql(prefix+migration,"empty006")
        verify("empty006")
        sql(prefix+migration,"empty006")
        verify("empty006")
        setup("test006", old)
        sql("""
INSERT INTO administrator VALUES (1,'admin','test-only','Test owner');
INSERT INTO activity(id,administrator_id,type_id,name,description,start_time,end_time,location,registration_deadline,capacity,public_code,published_at,demo_scenario) VALUES
 (1,1,1,'normal','keep','2099-01-02','2099-01-03','X','2099-01-01',5,'normal-code','2098-01-01',NULL),
 (2,1,1,'seat','retire','2099-01-02','2099-01-03','X','2099-01-01',5,NULL,'2098-01-01','seat');
INSERT INTO activity_demo_round(activity_id,owner_username,scenario,round_id,phase,state)
 VALUES (2,'admin','seat','12345678-1234-1234-1234-123456789abc','cleaned',
 JSON_OBJECT('activityId',2,'scenario','seat','roundId','12345678-1234-1234-1234-123456789abc','phase','cleaned'));
INSERT INTO activity_attachment VALUES (1,1,'keep','/uploads/keep'), (2,2,'remove-row','/uploads/file');
INSERT INTO registration (id,activity_id,participant_name,phone,college) VALUES (1,1,'Normal','1','test'),(2,2,'Demo','2','test');
INSERT INTO checkin_setting(activity_id,opens_at,closes_at,latitude,longitude,radius_meters) VALUES
 (1,'2099-01-02','2099-01-03',34,108,20),(2,'2099-01-02','2099-01-03',34,108,20);
INSERT INTO checkin_token(token_hash,activity_id,expires_at) VALUES (REPEAT('a',64),1,'2099-01-02'),(REPEAT('b',64),2,'2099-01-02');
INSERT INTO checkin_record(registration_id) VALUES (1),(2);
INSERT INTO checkin_operation_log(id,activity_id,registration_id,operator_administrator_id,action,before_self_checkin_blocked,
 after_self_checkin_blocked,before_version,after_version) VALUES (1,1,1,1,'keep',0,0,0,1),(2,2,2,1,'demo',0,0,0,1);
""","test006")
        baseline = snapshot("test006", legacy=True)
        before = tool("mysqldump", *common, "--no-tablespaces", "--set-gtid-purged=OFF",
            "--single-transaction", "--hex-blob", "test006", check=True, capture_output=True).stdout
        setup("rollback006", before)
        assert snapshot("rollback006", legacy=True) == baseline
        assert sql("SELECT COUNT(*) FROM activity_demo_round;","rollback006").strip()==b"1"
        sql(migration, "test006", success=False)
        sql("UPDATE checkin_operation_log SET activity_id=1 WHERE id=2;","test006")
        sql(prefix+migration,"test006",success=False)
        assert sql("SELECT COUNT(*) FROM activity_demo_round;","test006").strip()==b"1"
        sql("UPDATE checkin_operation_log SET activity_id=2 WHERE id=2;","test006")
        phase = migration.split(b"DROP TABLE IF EXISTS activity_demo_round;")[0]
        sql(prefix+phase+b"DROP TABLE activity_demo_round;", "test006")
        assert sql("SELECT COUNT(*) FROM activity WHERE demo_scenario IS NOT NULL;","test006").strip()==b"0"
        sql(prefix+migration,"test006")
        verify("test006")
        assert snapshot("test006") == baseline
        sql(prefix+migration,"test006")
        verify("test006")
        assert snapshot("test006") == baseline
        print("PASS: fresh, empty v006, populated v006, backup restore, cross-reference refusal, DDL interruption retry, repeat, all nine tables")
    finally:
        tool("mysqladmin", *common, "shutdown", capture_output=True)
        try:
            server.wait(timeout=20)
        except sp.TimeoutExpired:
            server.kill()
            server.wait()

