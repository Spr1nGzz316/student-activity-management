package org.xd.activity;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;
import org.xd.activity.Activity.*;

@Mapper
public interface ActivityMapper {
    @Select("SELECT id, name FROM activity_type ORDER BY id")
    List<Type> types();

    @Select("SELECT COUNT(*) FROM activity_type WHERE id = #{id}")
    int typeExists(long id);

    long count(@Param("q") Search query, @Param("now") LocalDateTime now, @Param("owner") String owner);

    List<Activity> search(@Param("q") Search query, @Param("now") LocalDateTime now,
                          @Param("offset") long offset, @Param("size") int size, @Param("owner") String owner);

    long countParticipants(@Param("id") long id, @Param("keyword") String keyword,
                           @Param("phone") String phone, @Param("checkedIn") Boolean checkedIn);

    List<Participant> participants(@Param("id") long id, @Param("keyword") String keyword,
                                   @Param("phone") String phone, @Param("checkedIn") Boolean checkedIn,
                                   @Param("offset") long offset,
                                   @Param("size") int size);

    Activity find(@Param("id") long id, @Param("now") LocalDateTime now);

    @Select("SELECT id FROM activity WHERE id = #{id} AND deleted_at IS NULL FOR UPDATE")
    Long lock(long id);

    @Select("""
            SELECT id FROM activity
            WHERE public_code = #{code} AND published_at IS NOT NULL AND deleted_at IS NULL AND demo_scenario IS NULL
            """)
    Long publicId(String code);

    @Select("""
            SELECT a.id FROM activity a JOIN administrator u ON u.id=a.administrator_id
            WHERE a.id=#{id} AND a.demo_scenario=#{scenario} AND u.username=#{owner} AND a.deleted_at IS NULL
            """)
    Long ownedDemo(@Param("owner") String owner, @Param("id") long id, @Param("scenario") String scenario);

    @Insert("""
            INSERT INTO activity (administrator_id, type_id, name, description, start_time, end_time,
                                  location, registration_deadline, capacity, live_url, demo_scenario)
            SELECT id, #{f.typeId}, #{f.name}, #{f.description}, #{f.startTime}, #{f.endTime},
                   #{f.location}, #{f.registrationDeadline}, #{f.capacity}, #{f.liveUrl}, #{scenario,jdbcType=VARCHAR}
            FROM administrator WHERE username = #{username}
            """)
    int insert(@Param("username") String username, @Param("f") Form form, @Param("scenario") String scenario);

    // 在插入活动的同一事务、同一连接中立即读取新 ID。
    @Select("SELECT LAST_INSERT_ID()")
    long insertedId();

    @Update("""
            UPDATE activity SET type_id=#{f.typeId}, name=#{f.name}, description=#{f.description},
                start_time=#{f.startTime}, end_time=#{f.endTime}, location=#{f.location},
                registration_deadline=#{f.registrationDeadline}, capacity=#{f.capacity},
                live_url=#{f.liveUrl}, page_expires_at=#{f.pageExpiresAt}, version=version+1
            WHERE id=#{id} AND deleted_at IS NULL AND version=#{f.version}
            """)
    int update(@Param("id") long id, @Param("f") Form form);

    @Update("""
            UPDATE activity SET published_at=#{now}, public_code=#{code,jdbcType=VARCHAR}, page_expires_at=#{expires}, version=version+1
            WHERE id=#{id} AND published_at IS NULL AND deleted_at IS NULL AND version=#{version}
            """)
    int publish(@Param("id") long id, @Param("now") LocalDateTime now,
                @Param("code") String code, @Param("expires") LocalDateTime expires, @Param("version") long version);

    @Update("""
            UPDATE activity SET deleted_at=#{now}, version=version+1
            WHERE id=#{id} AND deleted_at IS NULL AND version=#{version}
            """)
    int softDelete(@Param("id") long id, @Param("now") LocalDateTime now, @Param("version") long version);

    @Select("SELECT id, file_name FROM activity_attachment WHERE activity_id=#{id} ORDER BY id")
    List<Attachment> attachments(long id);

    @Select("SELECT file_url FROM activity_attachment WHERE id=#{fileId} AND activity_id=#{id}")
    String fileKey(@Param("id") long id, @Param("fileId") long fileId);

    @Insert("INSERT INTO activity_attachment(activity_id,file_name,file_url) VALUES (#{id},#{name},#{key})")
    void attach(@Param("id") long id, @Param("name") String name, @Param("key") String key);

    @Delete("DELETE FROM activity_attachment WHERE id=#{fileId} AND activity_id=#{id}")
    void detach(@Param("id") long id, @Param("fileId") long fileId);

    @Select("SELECT COUNT(*) FROM registration WHERE activity_id=#{id} AND phone=#{phone}")
    int registered(@Param("id") long id, @Param("phone") String phone);

    @Insert("""
            INSERT INTO registration(activity_id,participant_name,phone,college,registered_at)
            VALUES (#{id},#{entry.name},#{entry.phone},#{entry.college},#{now})
            """)
    void register(@Param("id") long id, @Param("entry") Registration entry,
                  @Param("now") LocalDateTime now);
}
