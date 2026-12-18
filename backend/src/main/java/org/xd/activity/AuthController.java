package org.xd.activity;

import java.security.Principal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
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

    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(Authentication current, @RequestBody PasswordChange input,
                               HttpServletRequest request, HttpServletResponse response) {
        admins.changePassword(current.getName(), input.currentPassword(), input.newPassword());
        new SecurityContextLogoutHandler().logout(request, response, current);
    }

    public record PasswordChange(String currentPassword, String newPassword) {
        @Override public String toString() { return "PasswordChange[redacted]"; }
    }

    public record Profile(String username, String displayName) {}
    public record Token(String token) {}
}
