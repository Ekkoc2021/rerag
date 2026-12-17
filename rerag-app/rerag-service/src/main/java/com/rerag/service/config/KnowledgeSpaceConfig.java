package com.rerag.service.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Registers the {@link KnowledgeSpaceSchemaRegistry} from {@code rerag.knowledge-spaces.*}.
 * Configuration is validated at startup so an invalid dimension schema fails fast. Both the nested
 * {@code rerag.knowledge-spaces.spaces.<space>.*} form and the compact
 * {@code rerag.knowledge-spaces.<space>.*} form are accepted. Compact properties also support the
 * environment-variable style {@code RERAG_KNOWLEDGE_SPACES_<SPACE>_DIMENSIONS} and
 * {@code RERAG_KNOWLEDGE_SPACES_<SPACE>_REQUIRED_DIMENSIONS} for simple space names without
 * underscores.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KnowledgeSpaceProperties.class)
public class KnowledgeSpaceConfig {

    private static final String PREFIX = "rerag.knowledge-spaces.";
    private static final String NESTED_PREFIX = PREFIX + "spaces.";
    private static final String ENV_PREFIX = "RERAG_KNOWLEDGE_SPACES_";

    @Bean
    @ConditionalOnMissingBean
    public KnowledgeSpaceSchemaRegistry knowledgeSpaceSchemaRegistry(
            KnowledgeSpaceProperties properties, Environment environment) {
        Map<String, KnowledgeSpaceProperties.SpaceDefinition> spaces =
                new LinkedHashMap<>(properties.spaces());
        spaces.putAll(compactSpaces(environment));
        return KnowledgeSpaceSchemaRegistry.fromProperties(new KnowledgeSpaceProperties(spaces));
    }

    private static Map<String, KnowledgeSpaceProperties.SpaceDefinition> compactSpaces(
            Environment environment) {
        Set<String> names = new TreeSet<>();
        Map<String, Object> envCanonical = new LinkedHashMap<>();
        if (environment instanceof ConfigurableEnvironment configurable) {
            for (PropertySource<?> source : configurable.getPropertySources()) {
                if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                    continue;
                }
                for (String key : enumerable.getPropertyNames()) {
                    if (key.startsWith(PREFIX)) {
                        collectCompactName(key, names);
                    } else if (key.startsWith(ENV_PREFIX)) {
                        collectEnvCompact(key, enumerable, names, envCanonical);
                    }
                }
            }
        }
        Map<String, KnowledgeSpaceProperties.SpaceDefinition> direct = new LinkedHashMap<>();
        Binder binder = Binder.get(environment);
        for (String name : names) {
            binder.bind(PREFIX + name, Bindable.of(
                    KnowledgeSpaceProperties.SpaceDefinition.class))
                    .ifBound(definition -> direct.put(name, definition));
        }
        if (!envCanonical.isEmpty()) {
            StandardEnvironment envOnly = new StandardEnvironment();
            envOnly.getPropertySources().addFirst(
                    new MapPropertySource("rerag-compact-env", envCanonical));
            Binder envBinder = Binder.get(envOnly);
            for (String name : names) {
                envBinder.bind(PREFIX + name, Bindable.of(
                        KnowledgeSpaceProperties.SpaceDefinition.class))
                        .ifBound(definition -> direct.putIfAbsent(name, definition));
            }
        }
        return direct;
    }

    private static void collectCompactName(String key, Set<String> names) {
        if (!key.startsWith(PREFIX) || key.startsWith(NESTED_PREFIX)
                || key.equals(PREFIX + "spaces")) {
            return;
        }
        String rest = key.substring(PREFIX.length());
        int dot = rest.indexOf('.');
        String name = dot > 0 ? rest.substring(0, dot) : rest;
        if (!name.isBlank()) {
            names.add(name);
        }
    }

    private static void collectEnvCompact(String key, EnumerablePropertySource<?> source,
                                          Set<String> names, Map<String, Object> canonical) {
        String rest = key.substring(ENV_PREFIX.length()).toLowerCase(Locale.ROOT);
        int separator = rest.indexOf('_');
        if (separator <= 0) {
            return;
        }
        String name = rest.substring(0, separator);
        if (name.equals("spaces")) {
            return;
        }
        String property = rest.substring(separator + 1);
        if (property.equals("dimensions") || property.equals("required_dimensions")) {
            String canonicalProperty = property.equals("required_dimensions")
                    ? "required-dimensions" : "dimensions";
            Object value = source.getProperty(key);
            if (value != null) {
                canonical.put(PREFIX + name + "." + canonicalProperty, value);
            }
            names.add(name);
        }
    }
}
