package com.rerag.service.persistence;

/**
 * A request value that cannot be persisted (for example a NUL character or a blank identifier).
 * It extends {@link IllegalArgumentException} so direct callers keep validation semantics, and
 * lets the HTTP boundary translate persistence validation failures into the existing 400 mapping.
 */
public final class PersistenceValidationException extends IllegalArgumentException {

    public PersistenceValidationException(String message) {
        super(message);
    }
}
