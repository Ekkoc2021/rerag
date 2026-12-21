package com.rerag.service.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/** MyBatis-Plus entity for the single {@code conversation_summary} row of a conversation. */
@TableName("conversation_summary")
public class ConversationSummaryEntity {

    @TableId(value = "conversation_id", type = IdType.INPUT)
    private String conversationId;

    @TableField("covered_through_seq")
    private Long coveredThroughSeq;

    @TableField("summary")
    private String summary;

    @TableField("strategy")
    private String strategy;

    @TableField("model_version")
    private String modelVersion;

    @TableField("token_count")
    private Integer tokenCount;

    @TableField("updated_at")
    private OffsetDateTime updatedAt;

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public Long getCoveredThroughSeq() {
        return coveredThroughSeq;
    }

    public void setCoveredThroughSeq(Long coveredThroughSeq) {
        this.coveredThroughSeq = coveredThroughSeq;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public String getStrategy() {
        return strategy;
    }

    public void setStrategy(String strategy) {
        this.strategy = strategy;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public void setModelVersion(String modelVersion) {
        this.modelVersion = modelVersion;
    }

    public Integer getTokenCount() {
        return tokenCount;
    }

    public void setTokenCount(Integer tokenCount) {
        this.tokenCount = tokenCount;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
