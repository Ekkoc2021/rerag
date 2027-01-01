package com.rerag.boot.iam;

import com.rerag.boot.api.EnterpriseIdentity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

/** Fixed provider and callback. State is bound to a second HttpOnly browser secret and consumed once. */
@RestController
@Profile("lab")
@ConditionalOnProperty(name="rerag.oidc.client-id")
@RequestMapping("/api/v1/auth")
public final class BrowserSso {
    private final JdbcTemplate db;
    private final BrowserSessions sessions;
    private final TenantDirectory directory;
    private final EnterpriseIdentity issuer;
    private final TransactionTemplate tx;
    private final String client, secret;
    private final URI authorization, tokenEndpoint, redirect;
    private final RestClient http;

    public BrowserSso(JdbcTemplate db, BrowserSessions sessions, TenantDirectory directory, EnterpriseIdentity issuer,
                      PlatformTransactionManager manager,
                      @Value("${rerag.oidc.client-id}") String client,
                      @Value("${rerag.oidc.client-secret:}") String secret,
                      @Value("${rerag.oidc.authorization-uri}") URI authorization,
                      @Value("${rerag.oidc.token-uri}") URI tokenEndpoint,
                      @Value("${rerag.oidc.redirect-uri}") URI redirect) {
        this.db = db;
        this.sessions = sessions;
        this.directory = directory;
        this.issuer = issuer;
        this.tx = new TransactionTemplate(manager);
        for (URI uri : new URI[]{authorization, tokenEndpoint, redirect}) {
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getQuery() != null)
                throw new IllegalArgumentException("Expected fixed HTTPS OIDC endpoints");
        }
        if (client.isBlank() || !redirect.getPath().endsWith("/api/v1/auth/callback"))
            throw new IllegalArgumentException("Invalid OIDC client settings");
        this.client = client;
        this.secret = secret;
        this.authorization = authorization;
        this.tokenEndpoint = tokenEndpoint;
        this.redirect = redirect;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(7));
        http = RestClient.builder().requestFactory(factory).build();
    }

    @PostMapping("/sso")
    Map<String, String> start(@RequestParam(defaultValue="false") boolean admin, HttpServletRequest req,
                              HttpServletResponse res) {
        String state = LocalTokens.generate(), nonce = LocalTokens.generate();
        String verifier = LocalTokens.generate(), binding = LocalTokens.generate();
        db.update("delete from iam_oidc_request where expires<=now()");
        db.update("""
            insert into iam_oidc_request(digest,binding,nonce,verifier,admin_ui,expires)
            values(?,?,?,?,?,now()+interval '5 minutes')
            """, LocalTokens.digest(state), LocalTokens.digest(binding), nonce, verifier, admin);
        BrowserSessions.setCookie(req, res, "flow", binding, Duration.ofMinutes(5));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(LocalTokens.digest(verifier));
        return Map.of("url", UriComponentsBuilder.fromUri(authorization).queryParam("response_type", "code")
                .queryParam("client_id", "{client}").queryParam("redirect_uri", "{uri}")
                .queryParam("scope", "openid").queryParam("nonce", nonce).queryParam("state", state)
                .queryParam("code_challenge",challenge).queryParam("code_challenge_method","S256")
                .encode().buildAndExpand(client, redirect.toString()).toUriString());
    }

    private record Flow(String nonce, String verifier, boolean admin) {}

    @GetMapping("/callback")
    void callback(@RequestParam String state, @RequestParam String code, HttpServletRequest req,
                  HttpServletResponse res) {
        String binding = BrowserSessions.cookie(req, "flow");
        if (binding == null || !state.matches("[A-Za-z0-9_-]{43}") || code.isBlank() || code.length()>4096)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Flow flow = db.query("""
                delete from iam_oidc_request where digest=? and binding=? and expires>now()
                returning nonce,verifier,admin_ui
                """, r -> r.next() ? new Flow(r.getString(1),r.getString(2),r.getBoolean(3)) : null,
                LocalTokens.digest(state), LocalTokens.digest(binding));
        if (flow == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        BrowserSessions.setCookie(req, res, "flow", "", Duration.ZERO);
        EnterpriseIdentity.Principal principal;
        try {
            var form = new LinkedMultiValueMap<String,String>();
            form.add("grant_type", "authorization_code");
            form.add("code", code);
            form.add("redirect_uri",redirect.toString());
            form.add("code_verifier",flow.verifier());
            if (secret.isEmpty()) form.add("client_id",client);
            var response = http.post().uri(tokenEndpoint).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .headers(h -> { if (!secret.isEmpty()) h.setBasicAuth(client,secret, StandardCharsets.UTF_8); })
                    .body(form).retrieve().body(Map.class);
            principal = issuer.browser((String)response.get("id_token"),client,flow.nonce());
        } catch (RuntimeException failure) {
            sessions.record("unknown","SSO_DENIED","unknown",req);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        tx.executeWithoutResult(status -> {
            db.queryForObject("select revision from iam_policy for update",Long.class);
            if (!directory.session(principal.actor()).access().active())
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            sessions.create(req,res,principal.actor(),"SSO",principal.expires());
        });
        res.setStatus(303);
        // Remove the entire /api/v1/auth/callback suffix without accepting a browser return URL.
        String base = redirect.toString().substring(0, redirect.toString().length() - "/api/v1/auth/callback".length());
        res.setHeader("Location", base + (flow.admin() ? "/admin/index.html" : "/"));
    }
}
