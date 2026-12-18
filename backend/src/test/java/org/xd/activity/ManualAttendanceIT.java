package org.xd.activity;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.xd.activity.Checkin.Operation.*;
import org.xd.activity.Checkin.*;

/** Real committed MySQL transactions; only run on the disposable manual-attendance loopback instance. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="ACTIVITY_ATTENDANCE_TEST", matches="fresh-loopback-33376")
class ManualAttendanceIT {
    @Autowired ActivityService activities;
    @Autowired CheckinService service;
    @Autowired CheckinMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy security;
    @Autowired PasswordEncoder passwords;
    final String owner="test-"+UUID.randomUUID().toString().substring(0,10), pass="it-"+UUID.randomUUID();
    final String phone="13900002111", otherPhone="13900002112";
    final LocalDateTime t=LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withNano(0);
    private Activity activity;
    private long reg, other, ownerId;

    @BeforeEach void init() {
        assertEquals("activity_attendance_it", db.queryForObject("SELECT DATABASE()", String.class));
        assertEquals(33376, db.queryForObject("SELECT @@port", Integer.class));
        db.update("INSERT INTO administrator(username,password_hash,display_name) VALUES (?,?,?)",
                owner, passwords.encode(pass), "签到隔离验收");
        ownerId=db.queryForObject("SELECT id FROM administrator WHERE username=?", Long.class, owner);
        activity=fixture(true);
        reg=register(activity,phone); other=register(activity,otherPhone);
    }
    private Activity fixture(boolean published) {
        var form=new Activity.Form("签到修正验收",activities.types().get(0).id(),"本地测试",t.plusMinutes(30),
                t.plusHours(2),"G324",t.plusMinutes(25),12,null,null,List.of(),null);
        var a=activities.create(owner,form,List.of()).activity();
        return published?activities.publish(a.id(),new Activity.Publication(null,a.version())).activity():a;
    }
    private long register(Activity a,String number) {
        activities.register(a.publicCode(),new Activity.Registration("同名同学",number,"软件学院"));
        return mapper.registration(a.id(),number);
    }
    private Dashboard open(Activity a) {
        return service.enable(a.id(),new SettingForm(t.minusMinutes(2),t.plusHours(1),34d,108d,100,30,0L,a.version()));
    }
    private Pass token(Activity a,String session) {
        return service.scan(a.publicCode(),new Scan(service.dashboard(a.id()).qr().code()),session);
    }
    private Receipt submit(Activity a,Pass token,String number,String session) {
        return service.submit(a.publicCode(),new Submission(token.token(),number,34d,108d),session);
    }
    private AttendanceView apply(Operation op,long version) {
        return service.operate(activity.id(),reg,new OperationForm(op,version),owner);
    }
    private AttendanceView detail() { return service.attendanceDetail(activity.id(),reg,owner); }
    private int audit() { return db.queryForObject("SELECT count(*) FROM checkin_operation_log WHERE registration_id=?",Integer.class,reg); }
    private void rejects(int code,Runnable f) { assertEquals(code,assertThrows(ActivityProblem.class,f::run).status.value()); }
    private void blocked(Runnable f) {
        ActivityProblem e=assertThrows(ActivityProblem.class,f::run);
        assertEquals(409,e.status.value());assertEquals("请联系现场管理员核实签到",e.getMessage());
    }
    private void count(long expected) {
        assertEquals(expected,service.dashboard(activity.id()).checkedInCount());
        var roster=activities.roster(activity.id(),"",1);
        assertEquals(expected,roster.checkedInCount());assertEquals(2,roster.registeredCount());
        assertEquals(expected,activities.roster(activity.id(),"",1,true).total());
        assertEquals(2-expected,activities.roster(activity.id(),"",1,false).total());
        var row=roster.items().stream().filter(r->r.id()==reg).findFirst().orElseThrow();
        assertEquals(detail().checkinVersion(),row.checkinVersion());
        assertEquals(detail().checkinMethod(),row.checkinMethod());assertEquals(detail().selfCheckinBlocked(),row.selfCheckinBlocked());
        assertNotEquals(phone,row.maskedPhone());
    }
    @Test void manualAndScannedRevocationRequireFreshPassAndKeepProvenance() {
        open(activity);
        var before=apply(MANUAL_CHECKIN,0);assertEquals("MANUAL",before.checkinMethod());count(1);
        assertEquals(before,detail());rejects(409,()->apply(MANUAL_CHECKIN,0));assertEquals(1,audit());
        apply(REVOKE,1);count(0);var used=token(activity,"one");submit(activity,used,phone,"one");
        assertEquals("SCAN",detail().checkinMethod());assertEquals(3,detail().checkinVersion());
        apply(REVOKE,3);rejects(410,()->submit(activity,used,phone,"one"));
        submit(activity,token(activity,"two"),phone,"two");count(1);assertEquals(5,detail().checkinVersion());
        assertEquals(List.of("MANUAL_CHECKIN","REVOKE","REVOKE"),db.queryForList(
                "SELECT action FROM checkin_operation_log WHERE registration_id=? ORDER BY id",String.class,reg));
        var logs=db.queryForList("SELECT * FROM checkin_operation_log WHERE registration_id=? ORDER BY id",reg);
        assertEquals(ownerId,((Number)logs.get(1).get("operator_administrator_id")).longValue());
        assertEquals(ownerId,((Number)logs.get(1).get("before_operator_administrator_id")).longValue());
        assertEquals("MANUAL",logs.get(1).get("before_checkin_method"));assertNotNull(logs.get(1).get("before_checked_at"));
        assertNull(logs.get(1).get("after_checked_at"));assertEquals("SCAN",logs.get(2).get("before_checkin_method"));
        assertNull(logs.get(2).get("before_operator_administrator_id"));
    }
    @Test void blockStaysScopedAndRestoreChangesOnlyRestriction() {
        open(activity);var issued=token(activity,"early");var otherIssued=token(activity,"other");
        submit(activity,token(activity,"scan"),phone,"scan");apply(REVOKE_AND_BLOCK,1);count(0);
        blocked(()->submit(activity,issued,phone,"early"));
        blocked(()->submit(activity,token(activity,"early"),phone,"early"));
        blocked(()->submit(activity,token(activity,"new-device"),phone,"new-device"));
        assertEquals(1,mapper.valid(activity.id(),CheckinCodes.tokenHash(issued.token(),"early"),t));
        submit(activity,otherIssued,otherPhone,"other");count(1);
        var second=fixture(true);register(second,phone);open(second);submit(second,token(second,"same"),phone,"same");
        var manual=apply(MANUAL_CHECKIN,2);assertTrue(manual.selfCheckinBlocked());count(2);
        var restored=apply(RESTORE_SELF_CHECKIN,3);assertFalse(restored.selfCheckinBlocked());count(2);
        assertEquals(manual.checkedInAt(),restored.checkedInAt());assertEquals("MANUAL",restored.checkinMethod());
        apply(REVOKE_AND_BLOCK,4);count(1);apply(MANUAL_CHECKIN,5);assertFalse(apply(REVOKE,6).selfCheckinBlocked());
        submit(activity,issued,phone,"early");count(2);assertEquals(8,detail().checkinVersion());
    }
    @Test void restoringUnsignedRowDoesNotSignItOrConsumeItsPass() {
        var initial=open(activity);var valid=token(activity,"restore");
        apply(MANUAL_CHECKIN,0);apply(REVOKE_AND_BLOCK,1);blocked(()->submit(activity,valid,phone,"restore"));
        var restored=apply(RESTORE_SELF_CHECKIN,2);assertFalse(restored.selfCheckinBlocked());
        assertNull(restored.checkedInAt());count(0);rejects(409,()->apply(RESTORE_SELF_CHECKIN,3));
        submit(activity,token(activity,"fresh"),phone,"fresh");count(1);
        assertEquals(4,detail().checkinVersion());assertEquals(3,audit());
        assertEquals(initial.settingVersion(),service.dashboard(activity.id()).settingVersion());
        assertEquals(initial.activityVersion(),service.dashboard(activity.id()).activityVersion());
    }
    @Test void stoppedAndEndedCorrectionDoesNotRestartOrChangeSettings() {
        var open=open(activity);var token=token(activity,"ended");
        var stopped=service.stop(activity.id(),new SettingVersion(open.settingVersion(),open.activityVersion()));
        apply(MANUAL_CHECKIN,0);apply(REVOKE_AND_BLOCK,1);apply(RESTORE_SELF_CHECKIN,2);
        rejects(409,()->submit(activity,token,phone,"ended"));
        assertEquals(stopped.setting(),service.dashboard(activity.id()).setting());
        db.update("UPDATE activity SET registration_deadline=?, start_time=?, end_time=? WHERE id=?",
                t.minusHours(4),t.minusHours(3),t.minusHours(2),activity.id());
        assertEquals(State.ENDED,service.dashboard(activity.id()).state());
        var signed=apply(MANUAL_CHECKIN,3);
        assertTrue(signed.checkedInAt().isAfter(t.minusMinutes(1)));assertTrue(signed.checkedInAt().isAfter(t.minusHours(2)));
        assertEquals(stopped.setting(),mapper.setting(activity.id()));apply(REVOKE,4);count(0);
    }
    @Test void ownerRegistrationPublicationAndDemoGuardsPrecedeWrites() {
        var f=new OperationForm(MANUAL_CHECKIN,0L); var second=fixture(true);var foreign=register(second,phone);
        rejects(403,()->service.operate(activity.id(),reg,f,"admin"));
        rejects(403,()->service.attendanceDetail(activity.id(),reg,"admin"));
        rejects(404,()->service.operate(activity.id(),foreign,f,owner));
        rejects(404,()->service.operate(activity.id(),Long.MAX_VALUE,f,owner));
        rejects(409,()->service.operate(fixture(false).id(),reg,f,owner));
        var demo=activities.createDemo(owner,"seat").activity();
        rejects(404,()->service.operate(demo.id(),reg,f,owner));
        activities.delete(activity.id(),activity.version());rejects(404,()->apply(MANUAL_CHECKIN,0));assertEquals(0,audit());
    }
    @Test void actualSecurityChainChecksSessionCsrfAndRequestShape() throws Exception {
        MockMvc web=MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        var url="/api/activities/"+activity.id()+"/checkin/registrations/"+reg;
        var session=new MockHttpSession();
        var json=JsonMapper.builder().build();
        var csrf=json.readTree(web.perform(get("/api/auth/csrf").session(session)).andReturn().getResponse().getContentAsString()).get("token").asText();
        String body="{\"action\":\"MANUAL_CHECKIN\",\"expectedVersion\":0}";
        web.perform(post(url+"/operation").session(session).header("X-CSRF-TOKEN",csrf).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        web.perform(post("/api/auth/login").session(session).header("X-CSRF-TOKEN",csrf).param("username",owner).param("password",pass)).andExpect(status().isNoContent());
        web.perform(post(url+"/operation").session(session).contentType("application/json").content(body)).andExpect(status().isForbidden());
        csrf=json.readTree(web.perform(get("/api/auth/csrf").session(session)).andReturn().getResponse().getContentAsString()).get("token").asText();
        web.perform(post(url+"/operation").session(session).header("X-CSRF-TOKEN",csrf).contentType("application/json").content(body.replace("}",",\"operator\":1}"))).andExpect(status().isBadRequest());
        assertEquals(0,audit());
        web.perform(post(url+"/operation").session(session).header("X-CSRF-TOKEN",csrf).contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.checkinVersion").value(1));
        web.perform(get(url).session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.checkinMethod").value("MANUAL"));
        web.perform(post(url+"/operation").session(session).header("X-CSRF-TOKEN",csrf).contentType("application/json").content(body)).andExpect(status().isConflict());
        assertEquals(1,audit());
    }
    private void race(Runnable a,Runnable b) throws Exception {
        var workers=Executors.newFixedThreadPool(2);var ready=new CyclicBarrier(2);
        try {
            List<Future<Integer>> outcomes=new ArrayList<>();
            for(var op:List.of(a,b)) outcomes.add(workers.submit(()->{ready.await(10,TimeUnit.SECONDS);
                try {op.run();return 200;}catch(ActivityProblem ex){return ex.status.value();}}));
            var statuses=new ArrayList<Integer>();for(var future:outcomes) statuses.add(future.get(16,TimeUnit.SECONDS));
            Collections.sort(statuses);assertEquals(List.of(200,409),statuses);
        } finally {workers.shutdownNow();}
    }
    @Test void twoWindowsAndScanVersusManualCannotOverwriteNewerAttendance() throws Exception {
        open(activity);race(()->apply(MANUAL_CHECKIN,0),()->apply(MANUAL_CHECKIN,0));count(1);assertEquals(1,audit());
        apply(REVOKE,1);var token=token(activity,"race");
        race(()->apply(MANUAL_CHECKIN,2),()->submit(activity,token,phone,"race"));
        count(1);assertEquals(3,detail().checkinVersion());
        int logs="MANUAL".equals(detail().checkinMethod())?3:2;assertEquals(logs,audit());
        rejects(409,()->apply(REVOKE,1));assertEquals(logs,audit());count(1);
    }
    @Test void auditFailureRollsBackAttendanceVersionAndRestrictionOnIndependentRead() {
        apply(MANUAL_CHECKIN,0);
        // Only the last DAO write fails; every other SQL operation uses the actual disposable MySQL and transaction.
        var fault=(CheckinMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{CheckinMapper.class},
                (obj,method,args)->{if(method.getName().equals("logOperation")) throw new DataAccessResourceFailureException("fixture audit unavailable");
                    try{return method.invoke(mapper,args);} catch(InvocationTargetException e){throw e.getCause();}});
        var failing=new CheckinService(activities,fault);var before=detail();
        assertThrows(DataAccessResourceFailureException.class,()->tx.executeWithoutResult(s->failing.operate(
                activity.id(),reg,new OperationForm(REVOKE_AND_BLOCK,1L),owner)));
        assertEquals(before,detail());assertEquals(1,audit());count(1);
        apply(REVOKE_AND_BLOCK,1);assertTrue(detail().selfCheckinBlocked());assertEquals(2,audit());
    }
}
