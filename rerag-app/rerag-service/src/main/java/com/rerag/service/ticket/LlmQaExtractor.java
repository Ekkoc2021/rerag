package com.rerag.service.ticket;

import com.rerag.service.reasoning.LlmResponseException;
import com.rerag.service.reasoning.ModelInvocationException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * LLM-backed {@link QaExtractor}. The model receives the redacted ticket inside a hardened data
 * block and must answer with strict JSON ({@code question, cause, solution, confidence, skip,
 * reason}). Malformed JSON, missing confidence, confidence outside {@code [0, 1]}, blank required
 * fields when not skipping, or a skip without a reason raise {@link LlmResponseException}. A
 * transport or gateway failure raises {@link ModelInvocationException}. An explicit skip returns
 * empty.
 */
public final class LlmQaExtractor implements QaExtractor {

    private final ChatClient chatClient;
    private final BeanOutputConverter<QaExtractionResponse> converter =
            new BeanOutputConverter<>(QaExtractionResponse.class);

    public LlmQaExtractor(ChatClient chatClient) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
    }

    @Override
    public Optional<ExtractedQa> extract(RawTicket ticket) {
        Objects.requireNonNull(ticket, "ticket");
        QaExtractionResponse response = request(TicketPrompts.user(ticket));
        Object skipValue = response.skip();
        if (!(skipValue instanceof Boolean skip)) {
            throw new LlmResponseException(
                    "QA extractor returned missing or non-boolean skip flag");
        }
        if (skip) {
            requireText(response.reason(), "reason");
            return Optional.empty();
        }
        String question = requireText(response.question(), "question");
        String cause = requireText(response.cause(), "cause");
        String solution = requireText(response.solution(), "solution");
        Double confidence = response.confidence();
        if (confidence == null || !Double.isFinite(confidence)
                || confidence < 0.0 || confidence > 1.0) {
            throw new LlmResponseException(
                    "QA extractor returned invalid confidence: " + confidence);
        }
        return Optional.of(new ExtractedQa(question, cause, solution, confidence));
    }

    private QaExtractionResponse request(String userPrompt) {
        String content;
        try {
            content = chatClient.prompt(new Prompt(List.of(
                            new SystemMessage(TicketPrompts.system()),
                            new UserMessage(userPrompt + "\n\n" + converter.getFormat()))))
                    .call()
                    .content();
        } catch (RuntimeException e) {
            throw new ModelInvocationException("QA extractor model call failed", e);
        }
        if (content == null || content.isBlank()) {
            throw new LlmResponseException("QA extractor returned no content");
        }
        try {
            QaExtractionResponse response = converter.convert(content);
            if (response == null) {
                throw new LlmResponseException("QA extractor returned unconvertible content");
            }
            return response;
        } catch (LlmResponseException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new LlmResponseException("QA extractor returned malformed JSON", e);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new LlmResponseException("QA extractor returned a blank " + name);
        }
        if (value.indexOf('\0') >= 0) {
            throw new LlmResponseException("QA extractor returned NUL in " + name);
        }
        return value.trim();
    }
}
