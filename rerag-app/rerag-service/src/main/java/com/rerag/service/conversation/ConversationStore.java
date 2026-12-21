package com.rerag.service.conversation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Persistence port for conversations, ordered messages and rolling summaries.
 *
 * <p>Semantics shared by every adapter:
 * <ul>
 *   <li>{@link #create} stores an active conversation with version 0 and seq 0.</li>
 *   <li>{@link #appendTurn} checks ownership and the expected version, assigns consecutive
 *       sequences atomically, rejects a duplicate request id within the conversation, updates the
 *       last validated dimensions and increments the version once. A conflict writes nothing.</li>
 *   <li>{@link #listMessages} returns messages after a sequence in ascending order up to a limit;
 *       {@link #listRecentMessages} returns the newest messages above a floor in ascending
 *       order.</li>
 *   <li>{@link #searchMessages} is strictly scoped to a conversation owned by the requested
 *       user; a missing or foreign conversation yields an empty list.</li>
 *   <li>Timestamps are truncated to microseconds so in-memory and JDBC implementations round-trip
 *       identically.</li>
 * </ul>
 */
public interface ConversationStore {

    Conversation create(String userId, String title, Instant now);

    Optional<Conversation> findById(String conversationId);

    Optional<Conversation> findByIdAndOwner(String conversationId, String userId);

    AppendTurnResult appendTurn(AppendTurnCommand command);

    List<ConversationMessage> listMessages(String conversationId, long afterSeq, int limit);

    List<ConversationMessage> listRecentMessages(String conversationId, long afterSeq, int limit);

    Optional<ConversationMessage> findByIdempotent(String conversationId, String requestId);

    List<ConversationMessage> searchMessages(String conversationId, String userId, String query,
                                             int limit);

    Optional<ConversationSummary> getSummary(String conversationId);

    void saveSummary(ConversationSummary summary);

    Conversation archive(String conversationId, String userId, Instant now);
}
