package com.rerag.service.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/** MyBatis-Plus entity for one {@code document_catalog} row. */
@TableName("document_catalog")
public class DocumentCatalogEntity {

    @TableField("document_id")
    private String documentId;

    @TableField("version")
    private Long version;

    @TableField("knowledge_space")
    private String knowledgeSpace;

    @TableField("trust_level")
    private String trustLevel;

    @TableField("product_code")
    private String productCode;

    @TableField("region")
    private String region;

    @TableField("channel")
    private String channel;

    @TableField("valid_from")
    private OffsetDateTime validFrom;

    @TableField("valid_until")
    private OffsetDateTime validUntil;

    @TableField("chunk_count")
    private Integer chunkCount;

    @TableField("updated_at")
    private OffsetDateTime updatedAt;

    public String getDocumentId() {
        return documentId;
    }

    public void setDocumentId(String documentId) {
        this.documentId = documentId;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    public String getKnowledgeSpace() {
        return knowledgeSpace;
    }

    public void setKnowledgeSpace(String knowledgeSpace) {
        this.knowledgeSpace = knowledgeSpace;
    }

    public String getTrustLevel() {
        return trustLevel;
    }

    public void setTrustLevel(String trustLevel) {
        this.trustLevel = trustLevel;
    }

    public String getProductCode() {
        return productCode;
    }

    public void setProductCode(String productCode) {
        this.productCode = productCode;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getChannel() {
        return channel;
    }

    public void setChannel(String channel) {
        this.channel = channel;
    }

    public OffsetDateTime getValidFrom() {
        return validFrom;
    }

    public void setValidFrom(OffsetDateTime validFrom) {
        this.validFrom = validFrom;
    }

    public OffsetDateTime getValidUntil() {
        return validUntil;
    }

    public void setValidUntil(OffsetDateTime validUntil) {
        this.validUntil = validUntil;
    }

    public Integer getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(Integer chunkCount) {
        this.chunkCount = chunkCount;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
