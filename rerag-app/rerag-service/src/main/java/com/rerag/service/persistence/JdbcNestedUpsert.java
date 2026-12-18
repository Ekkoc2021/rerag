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

    /**
     * 执行“先 UPDATE，0 行则 INSERT”的幂等 upsert。若 INSERT 撞主键（并发插入竞态），
     * 在外层事务中重新执行一次 UPDATE；若 UPDATE 仍为 0 行，说明不是竞态而是真实错误，原样抛出。
     * 有事务管理器时 INSERT 在 savepoint（nested）内执行，失败只回滚到 savepoint；
     * 无事务管理器时退化为直接 INSERT/重试（适用于无外层事务的独立调用）。
     */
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

    /**
     * 没有 TransactionTemplate 时的退化路径：用于调用方未开启外层事务的场景。
     * 此时不存在 PostgreSQL “事务已 abort”的问题，但也不能保证外层操作与本次 upsert 原子。
     */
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
