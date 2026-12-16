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
            + " product_code = #{productCode,jdbcType=VARCHAR}, region = #{region},"
            + " channel = #{channel}, as_of = #{asOf}, outcome = #{outcome},"
            + " refusal_reason = #{refusalReason,jdbcType=VARCHAR}, degraded = #{degraded},"
            + " rounds = #{rounds}, cached = #{cached}, citation_count = #{citationCount},"
            + " duration_millis = #{durationMillis}, created_at = #{createdAt}"
            + " WHERE trace_id = #{traceId}")
    int updateTrace(AnswerTraceEntity entity);

    @Delete("DELETE FROM answer_trace WHERE trace_id NOT IN"
            + " (SELECT trace_id FROM answer_trace"
            + " ORDER BY created_at DESC, trace_id DESC LIMIT #{maxRows})")
    int deleteBeyondRetention(@Param("maxRows") int maxRows);
}
