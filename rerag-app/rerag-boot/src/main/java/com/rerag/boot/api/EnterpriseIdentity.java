package com.rerag.boot.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

/** Optional issuer-backed identity. When enabled local bearer files cannot bypass it. */
@Profile("lab")
@Component
@ConditionalOnProperty(name="rerag.oidc.issuer")
public final class EnterpriseIdentity {
    private final JwtDecoder decoder;
    private final String audience;
    private final String tenant;

    @org.springframework.beans.factory.annotation.Autowired
    public EnterpriseIdentity(@Value("${rerag.oidc.issuer}") String issuer,
            @Value("${rerag.oidc.jwk-set-uri}") String keys,
            @Value("${rerag.oidc.audience}") String audience,
            @Value("${rerag.deployment}") String tenant) {
        if (!issuer.startsWith("https://") || !keys.startsWith("https://") || audience.isBlank() || tenant.isBlank())
            throw new IllegalArgumentException("Incomplete issuer configuration");
        var nimbus = NimbusJwtDecoder.withJwkSetUri(keys).build();
        nimbus.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        this.decoder=nimbus;
        this.audience=audience;
        this.tenant=tenant;
    }

    EnterpriseIdentity(JwtDecoder decoder, String audience, String tenant) {
        this.decoder=decoder;
        this.audience=audience;
        this.tenant=tenant;
    }

    public record Principal(String actor, java.time.Instant expires) {}

    /** IdP must map its subject to an existing tenant member. Browser logins accept ID tokens only. */
    public Principal browser(String idToken, String client, String nonce) {
        Jwt jwt = decoder.decode(idToken);
        String actor = jwt.getSubject();
        String azp = jwt.getClaimAsString("azp");
        if (actor == null || !actor.matches("[a-zA-Z0-9_-]{1,64}") || jwt.getExpiresAt() == null
                || jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(java.time.Instant.now().plusSeconds(60))
                || jwt.getAudience() == null || !jwt.getAudience().contains(client)
                || ((jwt.getAudience().size() > 1 || azp != null) && !client.equals(azp))
                || !nonce.equals(jwt.getClaimAsString("nonce")) || !tenant.equals(jwt.getClaimAsString("tenant")))
            throw new JwtException("Invalid identity");
        return new Principal(actor, jwt.getExpiresAt());
    }

    boolean matches(String actor, String header) {
        if (actor==null || header==null || !header.startsWith("Bearer ")) return false;
        try {
            var jwt=decoder.decode(header.substring(7));
            return jwt.getExpiresAt()!=null && jwt.getAudience()!=null && jwt.getAudience().contains(audience)
                    && tenant.equals(jwt.getClaimAsString("tenant")) && actor.equals(jwt.getSubject());
        } catch (JwtException | IllegalArgumentException invalid) {
            return false;
        }
    }
}
