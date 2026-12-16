package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.DocumentCatalogEntity;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Mapper for {@code document_catalog}; composite-key upserts and queries use explicit SQL. */
public interface DocumentCatalogMapper extends BaseMapper<DocumentCatalogEntity> {

    String COLUMNS = "SELECT document_id, version, knowledge_space, trust_level, product_code,"
            + " region, channel, valid_from, valid_until, chunk_count, updated_at"
            + " FROM document_catalog";

    @Select(COLUMNS + " WHERE document_id = #{documentId} AND version = #{version}")
    DocumentCatalogEntity selectByVersion(@Param("documentId") String documentId,
                                          @Param("version") long version);

    @Select(COLUMNS + " WHERE document_id = #{documentId}"
            + " ORDER BY version DESC LIMIT 1")
    DocumentCatalogEntity selectLatest(@Param("documentId") String documentId);

    @Select(COLUMNS + " WHERE knowledge_space = #{knowledgeSpace}")
    List<DocumentCatalogEntity> selectByKnowledgeSpace(
            @Param("knowledgeSpace") String knowledgeSpace);

    @Select(COLUMNS + " WHERE document_id = #{documentId} ORDER BY version")
    List<DocumentCatalogEntity> selectByDocument(@Param("documentId") String documentId);

    @Update("UPDATE document_catalog SET knowledge_space = #{knowledgeSpace},"
            + " trust_level = #{trustLevel}, product_code = #{productCode,jdbcType=VARCHAR},"
            + " region = #{region}, channel = #{channel},"
            + " valid_from = #{validFrom,jdbcType=TIMESTAMP},"
            + " valid_until = #{validUntil,jdbcType=TIMESTAMP},"
            + " chunk_count = #{chunkCount}, updated_at = #{updatedAt}"
            + " WHERE document_id = #{documentId} AND version = #{version}")
    int updateCatalog(DocumentCatalogEntity entity);

    @Insert("INSERT INTO document_catalog (document_id, version, knowledge_space, trust_level,"
            + " product_code, region, channel, valid_from, valid_until, chunk_count, updated_at)"
            + " VALUES (#{documentId}, #{version}, #{knowledgeSpace}, #{trustLevel},"
            + " #{productCode,jdbcType=VARCHAR}, #{region}, #{channel},"
            + " #{validFrom,jdbcType=TIMESTAMP}, #{validUntil,jdbcType=TIMESTAMP},"
            + " #{chunkCount}, #{updatedAt})")
    int insertCatalog(DocumentCatalogEntity entity);
}
