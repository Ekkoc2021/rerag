package com.rerag.service.ingest;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 调用 Python 解析服务的 {@code POST /internal/v1/chunk}（文本/Markdown）与
 * {@code POST /internal/v1/chunk-pdf}（PDF Base64）接口。
 *
 * <p>错误分类（决定 HTTP 层状态码与是否重试，见 {@link ParserClientException}）：
 * <ul>
 *   <li>传输/可用性错误：连接失败、超时（{@link ResourceAccessException}）映射为
 *       {@code RERAG_PARSER_UNAVAILABLE}，标记可重试；</li>
 *   <li>HTTP 响应错误：非 2xx（{@link RestClientResponseException}）保留原始状态码；只有 429 与 5xx
 *       标记为可重试，其余 4xx 是解析服务对输入的拒绝（例如 413 超限、415 不支持的扩展名）；</li>
 *   <li>响应契约错误：JSON 无法解码/反序列化、documentId 不匹配、chunks 缺失、chunk 字段非法等
 *       统一映射为 {@code RERAG_PARSER_RESPONSE_INVALID}，不可重试（属于服务间契约问题，不是用户输入错误）。</li>
 * </ul>
 * 内部 token 通过 {@code X-Internal-Token} 请求头传递，不会出现在 URL 或日志中。
 */
public final class HttpParserClient implements ParserClient {

    private static final String CHUNK_PATH = "/internal/v1/chunk";
    private static final String CHUNK_PDF_PATH = "/internal/v1/chunk-pdf";
    private static final String TOKEN_HEADER = "X-Internal-Token";
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    private final RestClient restClient;
    private final String token;

    public HttpParserClient(String baseUrl, String token) {
        this(baseUrl, token, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
    }

    public HttpParserClient(String baseUrl, String token, Duration connectTimeout,
                            Duration readTimeout) {
        this(withTimeouts(connectTimeout, readTimeout), baseUrl, token);
    }

    public HttpParserClient(RestClient.Builder builder, String baseUrl, String token) {
        Objects.requireNonNull(builder, "builder");
        requireText(baseUrl, "baseUrl");
        requireText(token, "token");
        String normalizedBaseUrl = baseUrl.replaceAll("/+$", "");
        this.restClient = builder.baseUrl(normalizedBaseUrl).build();
        this.token = token;
    }

    @Override
    public List<ParsedChunk> parse(String documentId, String filename, String content) {
        Objects.requireNonNull(documentId, "documentId");
        Objects.requireNonNull(filename, "filename");
        Objects.requireNonNull(content, "content");
        ChunkResponse response = callParser(CHUNK_PATH,
                new ChunkRequest(documentId, filename, content));
        return toChunks(documentId, response);
    }

    @Override
    public List<ParsedChunk> parseCourse(String documentId, String filename, String content) {
        return toChunks(documentId, callParser(CHUNK_PATH,
                new CourseRequest(documentId, filename, content, true)));
    }

    private record CourseRequest(String documentId, String filename, String content, boolean course) {}

    @Override
    public List<ParsedChunk> parsePdf(String documentId, String filename, byte[] pdfContent) {
        Objects.requireNonNull(documentId, "documentId");
        Objects.requireNonNull(filename, "filename");
        Objects.requireNonNull(pdfContent, "pdfContent");
        String contentBase64 = Base64.getEncoder().encodeToString(pdfContent);
        ChunkResponse response = callParser(CHUNK_PDF_PATH,
                new PdfChunkRequest(documentId, filename, contentBase64));
        return toChunks(documentId, response);
    }

    private ChunkResponse callParser(String path, Object request) {
        try {
            return restClient.post()
                    .uri(path)
                    .header(TOKEN_HEADER, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(ChunkResponse.class);
        } catch (RestClientResponseException e) {
            // 解析服务返回了 HTTP 错误响应：保留状态码，429/5xx 可重试，其余 4xx 视为输入被拒绝。
            int status = e.getStatusCode().value();
            throw new ParserClientException(ParserClientException.ERROR_CODE_HTTP,
                    "Parser service returned HTTP " + status, status,
                    isRetryableStatus(status), e);
        } catch (ResourceAccessException e) {
            // 连接失败/读写超时等网络层问题：服务暂不可用，可重试。
            throw new ParserClientException(ParserClientException.ERROR_CODE_UNAVAILABLE,
                    "Parser service is unavailable", null, true, e);
        } catch (HttpMessageConversionException e) {
            // 2xx 但响应体不符合 ChunkResponse 结构：契约错误，不应重试。
            throw new ParserClientException(ParserClientException.ERROR_CODE_RESPONSE,
                    "Parser response could not be decoded", null, false, e);
        } catch (RestClientException e) {
            // 其他 RestClient 层错误按响应读取/契约错误处理，不标记可重试。
            throw new ParserClientException(ParserClientException.ERROR_CODE_RESPONSE,
                    "Parser response could not be read", null, false, e);
        }
    }

    /**
     * 校验解析服务返回体的契约并转换为领域对象：documentId 必须回显请求值（防止串文档）、chunks 字段必须存在、
     * 每个 chunk 必须能通过 {@link ParsedChunk} 构造校验。任何违约都抛不可重试的
     * {@code RERAG_PARSER_RESPONSE_INVALID}，而不是让半成品 chunk 进入发布流程。
     */
    private static List<ParsedChunk> toChunks(String documentId, ChunkResponse response) {
        if (response == null) {
            throw responseError("Parser returned no response body");
        }
        if (!documentId.equals(response.documentId())) {
            throw responseError("Parser response documentId does not match request");
        }
        if (response.chunks() == null) {
            throw responseError("Parser response has no chunks field");
        }
        List<ParsedChunk> chunks = new ArrayList<>(response.chunks().size());
        for (ChunkPayload payload : response.chunks()) {
            if (payload == null) {
                throw responseError("Parser response contains a null chunk");
            }
            try {
                chunks.add(new ParsedChunk(payload.chunkId(), payload.chunkType(),
                        payload.headingPath(), payload.text(), payload.sourceAnchor()));
            } catch (RuntimeException e) {
                throw new ParserClientException(ParserClientException.ERROR_CODE_RESPONSE,
                        "Parser response contains a malformed chunk", null, false, e);
            }
        }
        return List.copyOf(chunks);
    }

    private static boolean isRetryableStatus(int status) {
        return status == 429 || (status >= 500 && status < 600);
    }

    private static ParserClientException responseError(String message) {
        return new ParserClientException(ParserClientException.ERROR_CODE_RESPONSE, message,
                null, false, null);
    }

    private static RestClient.Builder withTimeouts(Duration connectTimeout, Duration readTimeout) {
        requirePositive(connectTimeout, "connectTimeout");
        requirePositive(readTimeout, "readTimeout");
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(requestFactory);
    }

    private static void requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private record ChunkRequest(String documentId, String filename, String content) {
    }

    private record PdfChunkRequest(String documentId, String filename, String contentBase64) {
    }

    private record ChunkResponse(String documentId, List<ChunkPayload> chunks) {
    }

    private record ChunkPayload(String chunkId, String chunkType, List<String> headingPath,
                                String text, String sourceAnchor) {
    }
}
