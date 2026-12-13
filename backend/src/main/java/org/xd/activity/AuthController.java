package org.xd.activity;

import java.security.Principal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AdminService admins;

    public AuthController(AdminService admins) {
        this.admins = admins;
    }

    @GetMapping("/csrf")
    public Token csrf(CsrfToken token) {
        return new Token(token.getToken());
    }

    @GetMapping("/me")
    public Profile me(Principal current) {
        String name = current.getName();
        return new Profile(name, admins.displayName(name));
    }

    public record Profile(String username, String displayName) {}
    public record Token(String token) {}
}
