package org.xd.activity;

import org.apache.ibatis.annotations.*;

@Mapper
public interface AdminMapper {
    @Select("SELECT password_hash FROM administrator WHERE username = #{username}")
    String findHash(String username);

    @Select("SELECT display_name FROM administrator WHERE username = #{username}")
    String findDisplayName(String username);

    @Insert("INSERT INTO administrator(username,password_hash,display_name) VALUES ('admin',#{hash},'活动管理员')")
    void createAdmin(String hash);

    @Update("UPDATE administrator SET password_hash = #{next} " +
            "WHERE username = #{username} AND BINARY password_hash = #{previous}")
    int replacePassword(@Param("username") String username, @Param("previous") String previous,
                        @Param("next") String next);
}
