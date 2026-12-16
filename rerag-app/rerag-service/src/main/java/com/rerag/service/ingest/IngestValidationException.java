package com.rerag.service.ingest;

/**
 * An input-policy violation that the caller can fix: a missing product code, a blank name or body,
 * an unsupported extension, the 2 MiB limit, or a parser result that breaks the chunk contract.
 *
 * <p>It extends {@link IllegalArgumentException} so existing ingest callers keep their validation
 * semantics. The HTTP layer deliberately catches only this type (not every
 * {@code IllegalArgumentException}) and maps it to 400, leaving programming errors and index
 * conflicts to their own mappings.
 */
public final class IngestValidationException extends IllegalArgumentException {

    public IngestValidationException(String message) {
        super(message);
    }
}
