package com.rerag.service.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches whenever {@code rerag.persistence.mode} is not {@code jdbc} (including when the property
 * is absent), using the same trim + case-insensitive normalization as
 * {@link JdbcPersistenceCondition} so process-local memory stores remain the default and are
 * disabled in JDBC mode.
 */
public final class NotJdbcPersistenceCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return !JdbcPersistenceCondition.isJdbcMode(context);
    }
}
