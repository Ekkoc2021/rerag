package com.rerag.service.ticket;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Activates ticket auto-configuration when any base ticket source property is present
 * ({@code source-id}, {@code table} or {@code select-sql}). Keeping this condition on base
 * configuration rather than only {@code table} lets select-SQL sources use the same optional
 * wiring. Invalid or incomplete configuration then fails fast during {@link TicketProperties}
 * binding instead of silently disabling the connector.
 */
public final class TicketSourceConfiguredCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment environment = context.getEnvironment();
        return environment.containsProperty("rerag.tickets.source-id")
                || environment.containsProperty("rerag.tickets.table")
                || environment.containsProperty("rerag.tickets.select-sql");
    }
}
