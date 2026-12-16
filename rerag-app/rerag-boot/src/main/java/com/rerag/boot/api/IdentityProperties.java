package com.rerag.boot.api;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Development identity configuration: {@code rerag.identity.users.<userId>=space1,space2}.
 * An absent or empty map denies every user.
 */
@ConfigurationProperties(prefix = "rerag.identity")
public record IdentityProperties(Map<String, Set<String>> users) {

    public IdentityProperties {
        users = users == null ? Map.of() : Map.copyOf(users);
    }
}
