package org.xd.activity;

import java.nio.charset.StandardCharsets;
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
            if (!validPassword(initialPassword)) {
                throw new IllegalStateException("首次启动请设置 app.initial-password，至少 12 个字符且不超过 72 字节");
            }
            mapper.createAdmin(encoder.encode(initialPassword));
        }
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        String hash = mapper.findHash(username);
        if (hash == null) throw new UsernameNotFoundException("账号或密码错误");
        return new AdminPrincipal(username, hash);
    }

    private static boolean validPassword(String value) {
        return value != null && !value.isBlank() && value.codePointCount(0, value.length()) >= 12
                && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    public void changePassword(String username, String current, String next) {
        if (!validPassword(next)) throw ActivityProblem.invalid("新密码至少 12 个字符，最多 72 个字节");
        String hash = mapper.findHash(username);
        if (hash == null || current == null || current.isEmpty()
                || current.getBytes(StandardCharsets.UTF_8).length > 72 || !encoder.matches(current, hash)) {
            throw ActivityProblem.invalid("当前密码不正确");
        }
        if (current.equals(next)) throw ActivityProblem.invalid("新密码不能与当前密码相同");
        // 两个设备同时改密时，只允许仍持有原密码的请求成功。
        if (mapper.replacePassword(username, hash, encoder.encode(next)) != 1) {
            throw ActivityProblem.conflict("密码已变更，请重新登录");
        }
    }

    public boolean isCurrent(AdminPrincipal user) {
        return user.matchesVersion(mapper.findHash(user.getUsername()));
    }

    public String displayName(String username) {
        return mapper.findDisplayName(username);
    }
}
