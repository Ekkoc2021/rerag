package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.ConversationMessageEntity;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Mapper for {@code conversation_message}; sequence allocation happens in the store. */
public interface ConversationMessageMapper extends BaseMapper<ConversationMessageEntity> {

    String COLUMNS = "message_id, conversation_id, seq, role, content, dimensions, as_of,"
            + " outcome, refusal_reason, citations, trace_id, request_id, request_hash,"
            + " token_estimate, created_at";

    @Insert("INSERT INTO conversation_message (message_id, conversation_id, seq, role, content,"
            + " dimensions, as_of, outcome, refusal_reason, citations, trace_id, request_id,"
            + " request_hash, token_estimate, created_at) VALUES (#{messageId},"
            + " #{conversationId}, #{seq}, #{role}, #{content}, #{dimensions},"
            + " #{asOf,jdbcType=TIMESTAMP}, #{outcome,jdbcType=VARCHAR},"
            + " #{refusalReason,jdbcType=VARCHAR}, #{citations,jdbcType=VARCHAR},"
            + " #{traceId,jdbcType=VARCHAR}, #{requestId,jdbcType=VARCHAR},"
            + " #{requestHash,jdbcType=VARCHAR}, #{tokenEstimate}, #{createdAt})")
    int insertMessage(ConversationMessageEntity entity);

    @Select("SELECT " + COLUMNS + " FROM conversation_message"
            + " WHERE conversation_id = #{conversationId} AND seq > #{afterSeq}"
            + " ORDER BY seq ASC LIMIT #{limit}")
    List<ConversationMessageEntity> selectAfter(@Param("conversationId") String conversationId,
                                                @Param("afterSeq") long afterSeq,
                                                @Param("limit") int limit);

    @Select("SELECT " + COLUMNS + " FROM conversation_message"
            + " WHERE conversation_id = #{conversationId} AND seq > #{afterSeq}"
            + " ORDER BY seq DESC LIMIT #{limit}")
    List<ConversationMessageEntity> selectRecentDesc(
            @Param("conversationId") String conversationId,
            @Param("afterSeq") long afterSeq,
            @Param("limit") int limit);

    @Select("SELECT " + COLUMNS + " FROM conversation_message"
            + " WHERE conversation_id = #{conversationId} AND request_id = #{requestId}"
            + " ORDER BY seq ASC LIMIT 1")
    ConversationMessageEntity selectByRequestId(
            @Param("conversationId") String conversationId,
            @Param("requestId") String requestId);

    @Select("<script>"
            + "SELECT m.message_id, m.conversation_id, m.seq, m.role, m.content, m.dimensions,"
            + " m.as_of, m.outcome, m.refusal_reason, m.citations, m.trace_id, m.request_id,"
            + " m.request_hash, m.token_estimate, m.created_at FROM conversation_message m"
            + " WHERE m.conversation_id = #{conversationId}"
            + " AND EXISTS (SELECT 1 FROM conversation c"
            + " WHERE c.conversation_id = m.conversation_id AND c.user_id = #{userId}"
            + " AND c.status = 'ACTIVE')"
            + " AND ("
            + "<foreach collection='patterns' item='pattern' separator=' OR '>"
            + "LOWER(m.content) LIKE #{pattern} ESCAPE '!'"
            + "</foreach>"
            + ") ORDER BY m.seq DESC LIMIT #{limit}"
            + "</script>")
    List<ConversationMessageEntity> searchCandidates(
            @Param("conversationId") String conversationId,
            @Param("userId") String userId,
            @Param("patterns") List<String> patterns,
            @Param("limit") int limit);
}
