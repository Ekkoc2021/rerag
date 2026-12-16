package com.rerag.service.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/** MyBatis-Plus entity for one {@code document_version} row. */
@TableName("document_version")
public class DocumentVersionEntity {

    @TableField("document_id")
    private String documentId;

    @TableField("version")
    private Long version;

    @TableField("withdrawn")
    private Boolean withdrawn;

    @TableField("recorded_at")
    private OffsetDateTime recordedAt;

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

    public Boolean getWithdrawn() {
        return withdrawn;
    }

    public void setWithdrawn(Boolean withdrawn) {
        this.withdrawn = withdrawn;
    }

    public OffsetDateTime getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(OffsetDateTime recordedAt) {
        this.recordedAt = recordedAt;
    }
}
