package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InMemoryUserGrantResolverTest {

    @Test
    void unconfiguredResolverDeniesEveryUser() {
        UserGrantResolver resolver = new InMemoryUserGrantResolver(Map.of());

        assertThat(resolver.resolve("alice")).isEmpty();
    }

    @Test
    void unknownOrMissingUserIsDenied() {
        UserGrantResolver resolver = new InMemoryUserGrantResolver(Map.of("alice", Set.of("retail")));

        assertThat(resolver.resolve(null)).isEmpty();
        assertThat(resolver.resolve(" ")).isEmpty();
        assertThat(resolver.resolve("mallory")).isEmpty();
    }

    @Test
    void configuredUserGetsOnlyItsConfiguredSpaces() {
        UserGrantResolver resolver = new InMemoryUserGrantResolver(
                Map.of("alice", Set.of("retail", " public ")));

        assertThat(resolver.resolve(" alice ")).hasValue(Set.of("retail", "public"));
    }

    @Test
    void aUserWithOnlyBlankSpacesIsTreatedAsUnauthorized() {
        UserGrantResolver resolver = new InMemoryUserGrantResolver(Map.of("alice", Set.of(" ")));

        assertThat(resolver.resolve("alice")).isEmpty();
    }
}
