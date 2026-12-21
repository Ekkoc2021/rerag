package com.rerag.service.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/** MyBatis-Plus entity for one {@code answer_trace} row. */
@TableName("answer_trace")
public class AnswerTraceEntity {

    @TableId(value = "trace_id", type = IdType.INPUT)
    private String traceId;

    @TableField("user_id")
    private String userId;

    @TableField("knowledge_spaces")
    private String knowledgeSpaces;

    @TableField("question")
    private String question;

    @TableField("dimensions")
    private String dimensions;

    @TableField("as_of")
    private OffsetDateTime asOf;

    @TableField("outcome")
    private String outcome;

    @TableField("refusal_reason")
    private String refusalReason;

    @TableField("degraded")
    private Boolean degraded;

    @TableField("rounds")
    private Integer rounds;

    @TableField("cached")
    private Boolean cached;

    @TableField("citation_count")
    private Integer citationCount;

    @TableField("duration_millis")
    private Long durationMillis;

    @TableField("created_at")
    private OffsetDateTime createdAt;

    @TableField("conversation_id")
    private String conversationId;

    @TableField("message_id")
    private String messageId;

    @TableField("turn_seq")
    private Long turnSeq;

    @TableField("rewritten_question")
    private String rewrittenQuestion;

    @TableField("context_strategy")
    private String contextStrategy;

    @TableField("summary_version")
    private String summaryVersion;

    @TableField("context_item_count")
    private Integer contextItemCount;

    @TableField("context_tokens")
    private Integer contextTokens;

    @TableField("context_degraded")
    private Boolean contextDegraded;

    @TableField("rewrite_degraded")
    private Boolean rewriteDegraded;

    @TableField("recalled_seqs")
    private String recalledSeqs;

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getKnowledgeSpaces() {
        return knowledgeSpaces;
    }

    public void setKnowledgeSpaces(String knowledgeSpaces) {
        this.knowledgeSpaces = knowledgeSpaces;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getDimensions() {
        return dimensions;
    }

    public void setDimensions(String dimensions) {
        this.dimensions = dimensions;
    }

    public OffsetDateTime getAsOf() {
        return asOf;
    }

    public void setAsOf(OffsetDateTime asOf) {
        this.asOf = asOf;
    }

    public String getOutcome() {
        return outcome;
    }

    public void setOutcome(String outcome) {
        this.outcome = outcome;
    }

    public String getRefusalReason() {
        return refusalReason;
    }

    public void setRefusalReason(String refusalReason) {
        this.refusalReason = refusalReason;
    }

    public Boolean getDegraded() {
        return degraded;
    }

    public void setDegraded(Boolean degraded) {
        this.degraded = degraded;
    }

    public Integer getRounds() {
        return rounds;
    }

    public void setRounds(Integer rounds) {
        this.rounds = rounds;
    }

    public Boolean getCached() {
        return cached;
    }

    public void setCached(Boolean cached) {
        this.cached = cached;
    }

    public Integer getCitationCount() {
        return citationCount;
    }

    public void setCitationCount(Integer citationCount) {
        this.citationCount = citationCount;
    }

    public Long getDurationMillis() {
        return durationMillis;
    }

    public void setDurationMillis(Long durationMillis) {
        this.durationMillis = durationMillis;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(OffsetDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public Long getTurnSeq() {
        return turnSeq;
    }

    public void setTurnSeq(Long turnSeq) {
        this.turnSeq = turnSeq;
    }

    public String getRewrittenQuestion() {
        return rewrittenQuestion;
    }

    public void setRewrittenQuestion(String rewrittenQuestion) {
        this.rewrittenQuestion = rewrittenQuestion;
    }

    public String getContextStrategy() {
        return contextStrategy;
    }

    public void setContextStrategy(String contextStrategy) {
        this.contextStrategy = contextStrategy;
    }

    public String getSummaryVersion() {
        return summaryVersion;
    }

    public void setSummaryVersion(String summaryVersion) {
        this.summaryVersion = summaryVersion;
    }

    public Integer getContextItemCount() {
        return contextItemCount;
    }

    public void setContextItemCount(Integer contextItemCount) {
        this.contextItemCount = contextItemCount;
    }

    public Integer getContextTokens() {
        return contextTokens;
    }

    public void setContextTokens(Integer contextTokens) {
        this.contextTokens = contextTokens;
    }

    public Boolean getContextDegraded() {
        return contextDegraded;
    }

    public void setContextDegraded(Boolean contextDegraded) {
        this.contextDegraded = contextDegraded;
    }

    public Boolean getRewriteDegraded() {
        return rewriteDegraded;
    }

    public void setRewriteDegraded(Boolean rewriteDegraded) {
        this.rewriteDegraded = rewriteDegraded;
    }

    public String getRecalledSeqs() {
        return recalledSeqs;
    }

    public void setRecalledSeqs(String recalledSeqs) {
        this.recalledSeqs = recalledSeqs;
    }
}
