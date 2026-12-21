package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.ConversationEntity;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** Mapper for {@code conversation}; reads use BaseMapper and mutations use explicit SQL. */
public interface ConversationMapper extends BaseMapper<ConversationEntity> {

    @Insert("INSERT INTO conversation (conversation_id, user_id, title, last_dimensions,"
            + " last_seq, status, created_at, updated_at, version)"
            + " VALUES (#{conversationId}, #{userId}, #{title,jdbcType=VARCHAR},"
            + " #{lastDimensions}, #{lastSeq}, #{status}, #{createdAt}, #{updatedAt}, #{version})")
    int insertConversation(ConversationEntity entity);

    @Update("UPDATE conversation SET last_seq = #{lastSeq}, last_dimensions = #{lastDimensions},"
            + " updated_at = #{updatedAt}, version = version + 1"
            + " WHERE conversation_id = #{conversationId} AND user_id = #{userId}"
            + " AND version = #{expectedVersion} AND status = 'ACTIVE'")
    int updateTurn(@Param("conversationId") String conversationId,
                   @Param("userId") String userId,
                   @Param("lastSeq") long lastSeq,
                   @Param("lastDimensions") String lastDimensions,
                   @Param("updatedAt") OffsetDateTime updatedAt,
                   @Param("expectedVersion") long expectedVersion);

    @Update("UPDATE conversation SET status = 'ARCHIVED', updated_at = #{updatedAt},"
            + " version = version + 1 WHERE conversation_id = #{conversationId}"
            + " AND user_id = #{userId} AND status = 'ACTIVE'")
    int archive(@Param("conversationId") String conversationId,
                @Param("userId") String userId,
                @Param("updatedAt") OffsetDateTime updatedAt);
}
