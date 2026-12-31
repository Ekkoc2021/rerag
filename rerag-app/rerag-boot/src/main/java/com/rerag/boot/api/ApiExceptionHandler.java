package com.rerag.boot.api;

import com.rerag.service.conversation.ConversationIdempotencyConflictException;
import com.rerag.service.conversation.ConversationNotFoundException;
import com.rerag.service.conversation.ConversationVersionConflictException;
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
 * Converts internal failures into the stable public error envelope {@link ApiErrorResponse}
 * ({@code code}, {@code message}, optional {@code traceId} echoed from {@code X-Trace-Id}).
 *
 * <p>稳定错误映射（对外契约，测试会固定这些状态码/错误码）：
 * <ul>
 *   <li>400 {@code REQUEST_INVALID}/字段错误：参数校验失败、非法字段、请求体不可解析、持久化输入校验；
 *       这些信息帮助调用方修正请求，因此保留原因；</li>
 *   <li>403：用户身份缺失/无授权（不区分“空间不存在”与“无权限”，避免信息泄露）；</li>
 *   <li>404：文档/轨迹不存在，或当前身份不可见的文档统一返回 404；</li>
 *   <li>409：版本冲突/过期/已撤回（IngestException 对应码）、删除最新版本但仍有历史版本、跨空间冲突、
 *       会话并发版本冲突/重复回合（{@code RERAG_CONVERSATION_CONFLICT}）、同 requestId 不同负载
 *       （{@code RERAG_REQUEST_ID_CONFLICT}）；</li>
 *   <li>413：文档/PDF 超过大小限制；</li>
 *   <li>503：解析服务、推理模型、检索后端、目录服务不可用或文档 API 依赖缺失；</li>
 *   <li>500：未知异常；框架自身抛出的 {@link ErrorResponse} 保留其 HTTP 语义（如 404/415）。</li>
 * </ul>
 *
 * <p>脱敏规则：除上述可操作校验信息外，后端/传输/未知异常一律改写为固定的通用文案，不把内部
 * 异常消息、堆栈、解析服务原始错误体或模型/ES 地址泄漏给调用方。解析服务 4xx 的原始响应体也被
 * 丢弃（413 用固定文案，其他 4xx 统一 400），只有可重试状态（429/5xx）才落到 503。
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
        // 持久化层输入校验失败对调用方等同 400 非法上传请求；不直接透传底层异常消息，
        // 统一使用 InvalidIngestionRequestException 的稳定错误码与文案。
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

    @ExceptionHandler(ConversationNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleConversationNotFound(
            ConversationNotFoundException failure, HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, failure.getCode(), failure.getMessage(), request);
    }

    @ExceptionHandler(ConversationVersionConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleConversationVersionConflict(
            ConversationVersionConflictException failure, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, ApiErrorCodes.CONVERSATION_CONFLICT,
                "Conversation was modified concurrently; retry the request", request);
    }

    @ExceptionHandler(ConversationIdempotencyConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleConversationIdempotencyConflict(
            ConversationIdempotencyConflictException failure, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, ApiErrorCodes.CONVERSATION_CONFLICT,
                "Conversation turn conflicts with an existing request", request);
    }

    @ExceptionHandler(RequestIdConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleRequestIdConflict(
            RequestIdConflictException failure, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, failure.getCode(), failure.getMessage(), request);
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
        // 版本冲突/过期/已撤回都是“版本状态冲突” → 409；快照不存在 → 404；其他未知 Ingest 错误脱敏为 500。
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
                                                              HttpServletRequest request,
                                                              jakarta.servlet.http.HttpServletResponse response) {
        // Never append JSON to a partially written OpenMetrics or SSE response.
        if (response.isCommitted()) return null;
        if ("/actuator/prometheus".equals(request.getRequestURI())) {
            response.resetBuffer();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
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
