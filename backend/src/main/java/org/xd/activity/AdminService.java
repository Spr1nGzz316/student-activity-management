package org.xd.activity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AdminService implements UserDetailsService, ApplicationRunner {
    private final AdminMapper mapper;
    private final PasswordEncoder encoder;
    private final String initialPassword;

    public AdminService(AdminMapper mapper, PasswordEncoder encoder,
                        @Value("${app.initial-password:}") String initialPassword) {
        this.mapper = mapper;
        this.encoder = encoder;
        this.initialPassword = initialPassword;
    }

    // 只在第一次启动时建管理员，后续启动不会覆盖已有口令。
    @Override
    public void run(ApplicationArguments args) {
        if (mapper.findHash("admin") == null) {
            if (initialPassword.length() < 12 || initialPassword.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
                throw new IllegalStateException("首次启动请设置 app.initial-password，至少 12 个字符且不超过 72 字节");
            }
            mapper.createAdmin(encoder.encode(initialPassword));
        }
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        String hash = mapper.findHash(username);
        if (hash == null) throw new UsernameNotFoundException("账号或密码错误");
        return User.withUsername(username).password(hash).roles("ADMIN").build();
    }

    public String displayName(String username) {
        return mapper.findDisplayName(username);
    }
}
