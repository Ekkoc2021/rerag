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

/** Calls {@code POST /internal/v1/chunk} and {@code /internal/v1/chunk-pdf} on the parser. */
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
            int status = e.getStatusCode().value();
            throw new ParserClientException(ParserClientException.ERROR_CODE_HTTP,
                    "Parser service returned HTTP " + status, status,
                    isRetryableStatus(status), e);
        } catch (ResourceAccessException e) {
            throw new ParserClientException(ParserClientException.ERROR_CODE_UNAVAILABLE,
                    "Parser service is unavailable", null, true, e);
        } catch (HttpMessageConversionException e) {
            throw new ParserClientException(ParserClientException.ERROR_CODE_RESPONSE,
                    "Parser response could not be decoded", null, false, e);
        } catch (RestClientException e) {
            throw new ParserClientException(ParserClientException.ERROR_CODE_RESPONSE,
                    "Parser response could not be read", null, false, e);
        }
    }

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
