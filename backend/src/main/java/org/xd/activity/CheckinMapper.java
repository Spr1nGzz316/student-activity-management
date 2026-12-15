package org.xd.activity;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;
import org.xd.activity.Checkin.Setting;

@Mapper
public interface CheckinMapper {
    @Select("""
            SELECT opens_at, closes_at, latitude, longitude, radius_meters, enabled, refresh_interval_seconds
            FROM checkin_setting WHERE activity_id=#{id}
            """)
    Setting setting(long id);

    @Insert("""
            INSERT INTO checkin_setting(activity_id, opens_at, closes_at, latitude, longitude,
                                        radius_meters, enabled, refresh_interval_seconds)
            VALUES (#{id}, #{s.opensAt}, #{s.closesAt}, #{s.latitude}, #{s.longitude},
                    #{s.radiusMeters}, TRUE, #{s.refreshIntervalSeconds})
            ON DUPLICATE KEY UPDATE opens_at=#{s.opensAt}, closes_at=#{s.closesAt},
                latitude=#{s.latitude}, longitude=#{s.longitude}, radius_meters=#{s.radiusMeters},
                enabled=TRUE, refresh_interval_seconds=#{s.refreshIntervalSeconds}
            """)
    void enable(@Param("id") long id, @Param("s") Setting setting);

    @Update("UPDATE checkin_setting SET closes_at=#{end} WHERE activity_id=#{id} AND closes_at>#{end}")
    void shorten(@Param("id") long id, @Param("end") LocalDateTime end);

    @Update("UPDATE checkin_setting SET enabled=FALSE WHERE activity_id=#{id}")
    void stop(long id);

    @Select("""
            SELECT COUNT(*) FROM registration r JOIN checkin_record c ON c.registration_id=r.id
            WHERE r.activity_id=#{id}
            """)
    long checkedInCount(long id);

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
