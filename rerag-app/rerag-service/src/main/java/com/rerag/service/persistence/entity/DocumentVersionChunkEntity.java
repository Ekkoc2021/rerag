package com.rerag.service.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

/** MyBatis-Plus entity for one {@code document_version_chunk} row. */
@TableName("document_version_chunk")
public class DocumentVersionChunkEntity {

    @TableField("document_id")
    private String documentId;

    @TableField("version")
    private Long version;

    @TableField("chunk_id")
    private String chunkId;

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

    public String getChunkId() {
        return chunkId;
    }

    public void setChunkId(String chunkId) {
        this.chunkId = chunkId;
    }
}
