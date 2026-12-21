package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.AnswerTraceEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** Mapper for {@code answer_trace}; select/insert use BaseMapper and retention/update use SQL. */
public interface AnswerTraceMapper extends BaseMapper<AnswerTraceEntity> {

    @Update("UPDATE answer_trace SET user_id = #{userId},"
            + " knowledge_spaces = #{knowledgeSpaces}, question = #{question},"
            + " dimensions = #{dimensions}, as_of = #{asOf}, outcome = #{outcome},"
            + " refusal_reason = #{refusalReason,jdbcType=VARCHAR}, degraded = #{degraded},"
            + " rounds = #{rounds}, cached = #{cached}, citation_count = #{citationCount},"
            + " duration_millis = #{durationMillis}, created_at = #{createdAt},"
            + " conversation_id = #{conversationId,jdbcType=VARCHAR},"
            + " message_id = #{messageId,jdbcType=VARCHAR},"
            + " turn_seq = #{turnSeq,jdbcType=BIGINT},"
            + " rewritten_question = #{rewrittenQuestion,jdbcType=VARCHAR},"
            + " context_strategy = #{contextStrategy,jdbcType=VARCHAR},"
            + " summary_version = #{summaryVersion,jdbcType=VARCHAR},"
            + " context_item_count = #{contextItemCount,jdbcType=INTEGER},"
            + " context_tokens = #{contextTokens,jdbcType=INTEGER},"
            + " context_degraded = #{contextDegraded,jdbcType=BOOLEAN},"
            + " rewrite_degraded = #{rewriteDegraded,jdbcType=BOOLEAN},"
            + " recalled_seqs = #{recalledSeqs,jdbcType=VARCHAR}"
            + " WHERE trace_id = #{traceId}")
    int updateTrace(AnswerTraceEntity entity);

    @Delete("DELETE FROM answer_trace WHERE trace_id NOT IN"
            + " (SELECT trace_id FROM answer_trace"
            + " ORDER BY created_at DESC, trace_id DESC LIMIT #{maxRows})")
    int deleteBeyondRetention(@Param("maxRows") int maxRows);
}
