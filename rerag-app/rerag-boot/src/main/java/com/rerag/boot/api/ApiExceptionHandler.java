package com.rerag.boot.api;

import com.rerag.service.ingest.IngestException;
import com.rerag.service.ingest.ParserClientException;
import com.rerag.service.persistence.PersistenceValidationException;
import com.rerag.service.reasoning.ModelInvocationException;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Converts internal failures into the stable public error envelope. Validation details are kept
 * because the caller can fix them; backend, transport and unexpected failures are reduced to a
 * generic message so no internal detail leaks.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException failure,
                                                             HttpServletRequest request) {
        String message = failure.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("; "));
        return error(HttpStatus.BAD_REQUEST, ApiErrorCodes.REQUEST_INVALID, message, request);
    }

    @ExceptionHandler(InvalidRequestFieldException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidField(InvalidRequestFieldException failure,
                                                               HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleUnreadableBody(HttpMessageNotReadableException failure,
                                                                 HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, ApiErrorCodes.REQUEST_INVALID,
                "Request body is missing or malformed", request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException failure, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, ApiErrorCodes.REQUEST_INVALID,
                failure.getName() + ": invalid value", request);
    }

    @ExceptionHandler(UserNotAuthorizedException.class)
    public ResponseEntity<ApiErrorResponse> handleUnauthorized(UserNotAuthorizedException failure,
                                                               HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(InvalidIngestionRequestException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidIngestion(
            InvalidIngestionRequestException failure, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(PersistenceValidationException.class)
    public ResponseEntity<ApiErrorResponse> handlePersistenceValidation(
            PersistenceValidationException failure, HttpServletRequest request) {
        InvalidIngestionRequestException mapped = new InvalidIngestionRequestException();
        return error(HttpStatus.BAD_REQUEST, mapped.getCode(), mapped.getMessage(), request);
    }

    @ExceptionHandler(DocumentTooLargeException.class)
    public ResponseEntity<ApiErrorResponse> handleDocumentTooLarge(
            DocumentTooLargeException failure, HttpServletRequest request) {
        return error(HttpStatus.PAYLOAD_TOO_LARGE, failure.getCode(), failure.getMessage(),
                request);
    }

    @ExceptionHandler(DocumentNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleDocumentNotFound(DocumentNotFoundException failure,
                                                                   HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(TraceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleTraceNotFound(TraceNotFoundException failure,
                                                                HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(IngestionUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleIngestionUnavailable(
            IngestionUnavailableException failure, HttpServletRequest request) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, failure.getCode(), failure.getMessage(),
                request);
    }

    @ExceptionHandler(DocumentHasEarlierVersionsException.class)
    public ResponseEntity<ApiErrorResponse> handleEarlierVersions(
            DocumentHasEarlierVersionsException failure, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(DocumentSpaceConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleSpaceConflict(
            DocumentSpaceConflictException failure, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(DocumentCatalogUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleCatalogUnavailable(
            DocumentCatalogUnavailableException failure, HttpServletRequest request) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, failure.getCode(), failure.getMessage(),
                request);
    }

    @ExceptionHandler(ParserClientException.class)
    public ResponseEntity<ApiErrorResponse> handleParserFailure(ParserClientException failure,
                                                                HttpServletRequest request) {
        Integer httpStatus = failure.getHttpStatus();
        boolean clientError = httpStatus != null && httpStatus >= 400 && httpStatus < 500;
        if (clientError && !failure.isRetryable()) {
            // The parser rejected the input. Keep the client error class, but return a safe message
            // instead of the parser's internal response body. Retryable 4xx responses (for example
            // 429) are operational failures and fall through to 503.
            HttpStatus status = httpStatus == 413
                    ? HttpStatus.valueOf(413) : HttpStatus.BAD_REQUEST;
            String message = httpStatus == 413
                    ? "Document is too large for the parser"
                    : "The document parser rejected the request";
            return error(status, ApiErrorCodes.REQUEST_INVALID, message, request);
        }
        return error(HttpStatus.SERVICE_UNAVAILABLE, ParserClientException.ERROR_CODE_UNAVAILABLE,
                "The document parser is temporarily unavailable", request);
    }

    @ExceptionHandler(IngestException.class)
    public ResponseEntity<ApiErrorResponse> handleIngestFailure(IngestException failure,
                                                                HttpServletRequest request) {
        HttpStatus status = switch (failure.getCode()) {
            case IngestException.ERROR_CODE_VERSION_CONFLICT,
                 IngestException.ERROR_CODE_VERSION_STALE,
                 IngestException.ERROR_CODE_VERSION_WITHDRAWN -> HttpStatus.CONFLICT;
            case IngestException.ERROR_CODE_VERSION_NOT_FOUND -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        String message = status == HttpStatus.INTERNAL_SERVER_ERROR
                ? "Internal server error" : failure.getMessage();
        return error(status, failure.getCode(), message, request);
    }

    @ExceptionHandler(ModelInvocationException.class)
    public ResponseEntity<ApiErrorResponse> handleModelUnavailable(ModelInvocationException failure,
                                                                  HttpServletRequest request) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, failure.getCode(),
                "The reasoning model is temporarily unavailable", request);
    }

    @ExceptionHandler(RetrievalUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleRetrievalUnavailable(
            RetrievalUnavailableException failure, HttpServletRequest request) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, failure.getCode(),
                "Evidence retrieval is temporarily unavailable", request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception failure,
                                                              HttpServletRequest request) {
        // Preserve framework-generated HTTP semantics (for example 404 or 415) instead of
        // converting every Spring MVC exception into a 500.
        if (failure instanceof ErrorResponse errorResponse) {
            HttpStatusCode status = errorResponse.getStatusCode();
            return error(status, "RERAG_HTTP_" + status.value(),
                    "Request could not be processed", request);
        }
        return error(HttpStatus.INTERNAL_SERVER_ERROR, ApiErrorCodes.INTERNAL_ERROR,
                "Internal server error", request);
    }

    private static ResponseEntity<ApiErrorResponse> error(HttpStatusCode status, String code,
                                                          String message, HttpServletRequest request) {
        return ResponseEntity.status(status)
                .body(new ApiErrorResponse(code, message, traceId(request)));
    }

    private static String traceId(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String traceId = request.getHeader("X-Trace-Id");
        return traceId == null || traceId.isBlank() ? null : traceId;
    }
}
