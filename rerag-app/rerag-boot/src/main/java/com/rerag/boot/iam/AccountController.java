package com.rerag.boot.iam;

import com.rerag.boot.iam.AccountService.Proof;
import com.rerag.boot.iam.AccountService.Secret;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/auth")
public class AccountController {
    private final AccountService accounts;
    private final BrowserSessions sessions;
    private final TenantDirectory directory;
    private final Optional<BrowserSso> sso;

    public AccountController(AccountService accounts, BrowserSessions sessions, TenantDirectory directory,
                             Optional<BrowserSso> sso) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.directory = directory;
        this.sso = sso;
    }

    private BrowserSessions.Identity self(HttpServletRequest req) {
        var user = sessions.find(req, false).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if (accounts.external() != user.mode().equals("SSO") || !directory.session(user.actor()).access().active())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user;
    }

    @GetMapping("/status")
    Map<String, Object> status(HttpServletRequest req) {
        var current = sessions.find(req, false)
                .filter(u -> accounts.external() == u.mode().equals("SSO"))
                .map(u -> directory.session(u.actor())).filter(u -> u.access().active());
        return Map.of("actor", current.map(TenantDirectory.Session::actor).orElse(""),
                "local", !accounts.external(), "sso", sso.isPresent(),
                "admin", current.map(TenantDirectory.Session::administrator).orElse(false),
                "keys", !accounts.external() && current.filter(u ->
                        AccessRoutes.allowed(u, "GET", "/api/v1/auth/keys")).isPresent());
    }

    @PostMapping("/login")
    void login(@RequestBody Proof proof, HttpServletRequest req, HttpServletResponse res) {
        accounts.login(proof, req, res);
    }

    @PostMapping("/logout")
    void logout(HttpServletRequest req, HttpServletResponse res) {
        sessions.logout(req, res);
    }

    @PostMapping("/activate")
    Secret activate(@RequestBody Proof proof, HttpServletRequest req) {
        return accounts.setPassword(proof, null, req);
    }

    @PostMapping("/change")
    Secret change(@RequestBody Proof proof, HttpServletRequest req) {
        return accounts.setPassword(proof, self(req), req);
    }

    @PostMapping("/invite/{actor}")
    Secret invite(@RequestHeader("X-User-Id") String admin, @PathVariable String actor,
                  HttpServletRequest req) {
        return accounts.invite(admin, actor, req);
    }

    record KeyInput(String password, String label, int days) {
        @Override public String toString() { return "KeyInput[redacted]"; }
    }

    @GetMapping("/keys")
    List<AccountService.AppKey> keys(HttpServletRequest req) {
        return accounts.keys(self(req).actor());
    }

    @PostMapping("/keys")
    Secret createKey(@RequestBody KeyInput input, HttpServletRequest req) {
        return accounts.issueKey(self(req).actor(),input.password(),input.label(),input.days(),req);
    }

    @DeleteMapping("/keys/{id}")
    void deleteKey(@PathVariable UUID id, HttpServletRequest req) {
        accounts.removeKey(self(req).actor(),id,req);
    }

    @GetMapping("/sessions")
    List<BrowserSessions.Device> sessions(@RequestParam(defaultValue="false") boolean all, HttpServletRequest req) {
        return sessions.devices(self(req), all);
    }

    @DeleteMapping("/sessions/{id}")
    void revoke(@PathVariable UUID id, HttpServletRequest req) {
        sessions.revoke(self(req), id, req);
    }

    @GetMapping("/events")
    List<BrowserSessions.Event> events(@RequestParam(defaultValue="false") boolean all, HttpServletRequest req) {
        return sessions.events(self(req), all);
    }
}
