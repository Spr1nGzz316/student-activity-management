package org.xd.activity;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;
import org.xd.activity.Checkin.Setting;

@Mapper
public interface CheckinMapper {
    @Select("""
            SELECT opens_at, closes_at, latitude, longitude, radius_meters, enabled, refresh_interval_seconds, version
            FROM checkin_setting WHERE activity_id=#{id}
            """)
    Setting setting(long id);

    @Insert("""
            INSERT INTO checkin_setting(activity_id, opens_at, closes_at, latitude, longitude,
                                        radius_meters, enabled, refresh_interval_seconds, version)
            VALUES (#{id}, #{s.opensAt}, #{s.closesAt}, #{s.latitude}, #{s.longitude},
                    #{s.radiusMeters}, TRUE, #{s.refreshIntervalSeconds}, 1)
            """)
    int create(@Param("id") long id, @Param("s") Setting setting);

    @Update("""
            UPDATE checkin_setting SET opens_at=#{s.opensAt}, closes_at=#{s.closesAt},
                latitude=#{s.latitude}, longitude=#{s.longitude}, radius_meters=#{s.radiusMeters},
                enabled=TRUE, refresh_interval_seconds=#{s.refreshIntervalSeconds}, version=version+1
            WHERE activity_id=#{id} AND version=#{s.version}
            """)
    int update(@Param("id") long id, @Param("s") Setting setting);

    @Update("""
            UPDATE checkin_setting SET closes_at=#{end}, enabled=#{enabled}, version=version+1
            WHERE activity_id=#{id} AND version=#{version}
            """)
    int reschedule(@Param("id") long id, @Param("version") long version,
                   @Param("end") LocalDateTime end, @Param("enabled") boolean enabled);

    @Update("UPDATE checkin_setting SET enabled=FALSE, version=version+1 WHERE activity_id=#{id} AND version=#{version}")
    int stop(@Param("id") long id, @Param("version") long version);

    @Select("""
            SELECT COUNT(*) FROM registration r JOIN checkin_record c ON c.registration_id=r.id
            WHERE r.activity_id=#{id}
            """)
    long checkedInCount(long id);

    @Select("""
            SELECT u.id FROM activity a JOIN administrator u ON u.id=a.administrator_id
            WHERE a.id=#{id} AND u.username=#{username} AND a.deleted_at IS NULL
              AND a.published_at IS NOT NULL AND a.demo_scenario IS NULL
            """)
    Long managingOperator(@Param("id") long id, @Param("username") String username);

    @Select("""
            SELECT id AS registration_id, self_checkin_blocked, checkin_version FROM registration
            WHERE activity_id=#{id} AND id=#{registrationId} FOR UPDATE
            """)
    Checkin.RegistrationState lockRegistration(@Param("id") long id, @Param("registrationId") long registrationId);

    @Select("SELECT checked_in_at, checkin_method, operator_administrator_id FROM checkin_record WHERE registration_id=#{registrationId}")
    Checkin.Attendance attendance(long registrationId);

    @Insert("""
            INSERT INTO checkin_record (registration_id, checked_in_at, checkin_method, operator_administrator_id)
            VALUES (#{registrationId}, #{at}, 'MANUAL', #{operator})
            """)
    int recordManual(@Param("registrationId") long registrationId, @Param("at") LocalDateTime at, @Param("operator") long operator);

    @Delete("DELETE FROM checkin_record WHERE registration_id=#{registrationId}")
    int removeAttendance(long registrationId);

    @Update("""
            UPDATE registration SET self_checkin_blocked=#{blocked}, checkin_version=checkin_version+1
            WHERE activity_id=#{id} AND id=#{registrationId} AND checkin_version=#{expected}
            """)
    int advance(@Param("id") long id, @Param("registrationId") long registrationId,
                @Param("blocked") boolean blocked, @Param("expected") long expected);

    @Insert("""
            INSERT INTO checkin_operation_log
              (activity_id,registration_id,operator_administrator_id,action,
               before_checked_at,after_checked_at,before_checkin_method,after_checkin_method,
               before_operator_administrator_id,after_operator_administrator_id,before_self_checkin_blocked,
               after_self_checkin_blocked,before_version,after_version,operated_at)
            VALUES (#{id},#{registrationId},#{operator},#{action},
                    #{before.checkedInAt},#{after.checkedInAt},#{before.checkinMethod},#{after.checkinMethod},
                    #{before.operatorAdministratorId},#{after.operatorAdministratorId},#{wasBlocked},
                    #{blocked},#{v0},#{v1},#{time})
            """)
    int logOperation(@Param("id") long id,@Param("registrationId") long registrationId,@Param("operator") long operator,
                     @Param("action") Checkin.Operation action,@Param("before") Checkin.Attendance before,
                     @Param("after") Checkin.Attendance after,@Param("wasBlocked") boolean wasBlocked,
                     @Param("blocked") boolean blocked,@Param("v0") long v0,@Param("v1") long v1,@Param("time") LocalDateTime time);

    @Select("SELECT id FROM registration WHERE activity_id=#{id} AND phone=#{phone}")
    Long registration(@Param("id") long id, @Param("phone") String phone);

    @Select("SELECT checked_in_at FROM checkin_record WHERE registration_id=#{registrationId}")
    LocalDateTime checkedInAt(long registrationId);

    @Insert("INSERT INTO checkin_record(registration_id, checked_in_at) VALUES (#{registrationId}, #{now})")
    void record(@Param("registrationId") long registrationId, @Param("now") LocalDateTime now);

    @Insert("INSERT INTO checkin_token(token_hash,activity_id,expires_at) VALUES (#{hash},#{id},#{expires})")
    void issue(@Param("id") long id, @Param("hash") String hash, @Param("expires") LocalDateTime expires);

    @Select("""
            SELECT COUNT(*) FROM checkin_token
            WHERE token_hash=#{hash} AND activity_id=#{id} AND used_at IS NULL AND expires_at>#{now}
            """)
    int valid(@Param("id") long id, @Param("hash") String hash, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE checkin_token SET used_at=#{now}
            WHERE token_hash=#{hash} AND activity_id=#{id} AND used_at IS NULL AND expires_at>#{now}
            """)
    int consume(@Param("id") long id, @Param("hash") String hash, @Param("now") LocalDateTime now);

    // 只清除短时凭证。结束或重新设置时作废未使用的凭证，不改动签到记录。
    @Delete("DELETE FROM checkin_token WHERE activity_id=#{id} AND used_at IS NULL")
    void revoke(long id);

    @Delete("DELETE FROM checkin_token WHERE activity_id=#{id} AND expires_at<=#{now}")
    void clearExpired(@Param("id") long id, @Param("now") LocalDateTime now);
}
