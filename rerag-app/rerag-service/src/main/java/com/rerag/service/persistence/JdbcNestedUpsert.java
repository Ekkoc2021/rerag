package com.rerag.service.persistence;

import java.util.function.IntSupplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the insert half of an update-then-insert upsert inside a nested transaction (JDBC
 * savepoint) when a transaction manager is available.
 *
 * <p>PostgreSQL aborts the whole current transaction after any failed statement, so catching a
 * duplicate-key error and retrying an UPDATE in the same transaction would fail with an aborted
 * transaction. The nested {@link TransactionTemplate} with
 * {@link TransactionDefinition#PROPAGATION_NESTED} creates a savepoint; when the insert raises
 * {@link DuplicateKeyException}, the nested transaction rolls back only to that savepoint, leaving
 * the outer transaction usable, and the caller retries the UPDATE in the outer transaction.
 */
final class JdbcNestedUpsert {

    private JdbcNestedUpsert() {
    }

    static TransactionTemplate nestedTemplate(PlatformTransactionManager transactionManager) {
        if (transactionManager == null) {
            return null;
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        return template;
    }

    static void insertOrRetryOuterUpdate(TransactionTemplate nestedTemplate,
                                         IntSupplier updateAction, Runnable insertAction) {
        if (nestedTemplate == null) {
            retryWithoutSavepoint(updateAction, insertAction);
            return;
        }
        try {
            nestedTemplate.executeWithoutResult(status -> {
                if (updateAction.getAsInt() == 0) {
                    insertAction.run();
                }
            });
        } catch (DuplicateKeyException race) {
            if (updateAction.getAsInt() == 0) {
                throw race;
            }
        }
    }

    private static void retryWithoutSavepoint(IntSupplier updateAction, Runnable insertAction) {
        if (updateAction.getAsInt() == 0) {
            try {
                insertAction.run();
            } catch (DuplicateKeyException race) {
                if (updateAction.getAsInt() == 0) {
                    throw race;
                }
            }
        }
    }
}
