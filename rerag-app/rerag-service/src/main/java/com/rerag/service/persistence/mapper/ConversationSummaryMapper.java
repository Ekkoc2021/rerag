package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.ConversationSummaryEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Update;

/** Mapper for {@code conversation_summary}; reads use BaseMapper and upsert uses explicit SQL. */
public interface ConversationSummaryMapper extends BaseMapper<ConversationSummaryEntity> {

    @Insert("INSERT INTO conversation_summary (conversation_id, covered_through_seq, summary,"
            + " strategy, model_version, token_count, updated_at)"
            + " VALUES (#{conversationId}, #{coveredThroughSeq}, #{summary}, #{strategy},"
            + " #{modelVersion,jdbcType=VARCHAR}, #{tokenCount}, #{updatedAt})")
    int insertSummary(ConversationSummaryEntity entity);

    @Update("UPDATE conversation_summary SET covered_through_seq = #{coveredThroughSeq},"
            + " summary = #{summary}, strategy = #{strategy},"
            + " model_version = #{modelVersion,jdbcType=VARCHAR}, token_count = #{tokenCount},"
            + " updated_at = #{updatedAt} WHERE conversation_id = #{conversationId}"
            + " AND covered_through_seq < #{coveredThroughSeq}")
    int updateSummary(ConversationSummaryEntity entity);
}
