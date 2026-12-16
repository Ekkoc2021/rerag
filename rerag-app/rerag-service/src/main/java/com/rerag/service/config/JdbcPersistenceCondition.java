package com.rerag.service.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches when {@code rerag.persistence.mode} normalizes to {@code jdbc} (trimmed, case-insensitive),
 * shared by JDBC persistence and datasource wiring so whitespace or uppercase values cannot leave a
 * gap where neither memory nor JDBC stores are registered.
 */
public final class JdbcPersistenceCondition implements Condition {

    static final String MODE_PROPERTY = "rerag.persistence.mode";

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return isJdbcMode(context);
    }

    static boolean isJdbcMode(ConditionContext context) {
        String mode = context.getEnvironment().getProperty(MODE_PROPERTY);
        return mode != null && "jdbc".equalsIgnoreCase(mode.trim());
    }
}
