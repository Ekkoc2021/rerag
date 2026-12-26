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
