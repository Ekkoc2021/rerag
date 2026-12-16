package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.DocumentVersionEntity;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Mapper for {@code document_version}; composite-key lookups and updates use explicit SQL. */
public interface DocumentVersionMapper extends BaseMapper<DocumentVersionEntity> {

    @Update("UPDATE document_version SET recorded_at = #{recordedAt,jdbcType=TIMESTAMP}"
            + " WHERE document_id = #{documentId} AND version = #{version}")
    int updateRecordedAt(@Param("documentId") String documentId,
                         @Param("version") long version,
                         @Param("recordedAt") OffsetDateTime recordedAt);

    @Insert("INSERT INTO document_version (document_id, version, withdrawn, recorded_at)"
            + " VALUES (#{documentId}, #{version}, #{withdrawn},"
            + " #{recordedAt,jdbcType=TIMESTAMP})")
    int insertVersion(@Param("documentId") String documentId,
                      @Param("version") long version,
                      @Param("withdrawn") boolean withdrawn,
                      @Param("recordedAt") OffsetDateTime recordedAt);

    @Update("UPDATE document_version SET withdrawn = TRUE"
            + " WHERE document_id = #{documentId} AND version = #{version}")
    int updateWithdrawn(@Param("documentId") String documentId,
                        @Param("version") long version);

    @Select("SELECT COUNT(*) FROM document_version WHERE document_id = #{documentId}"
            + " AND version = #{version} AND recorded_at IS NOT NULL")
    int countRecorded(@Param("documentId") String documentId,
                      @Param("version") long version);

    @Select("SELECT COUNT(*) FROM document_version WHERE document_id = #{documentId}"
            + " AND version = #{version} AND withdrawn = TRUE")
    int countWithdrawn(@Param("documentId") String documentId,
                       @Param("version") long version);

    @Select("SELECT version FROM document_version WHERE document_id = #{documentId}"
            + " AND version < #{version} AND recorded_at IS NOT NULL"
            + " ORDER BY version DESC LIMIT 1")
    Long selectVersionBefore(@Param("documentId") String documentId,
                             @Param("version") long version);

    @Select("SELECT version FROM document_version WHERE document_id = #{documentId}"
            + " AND recorded_at IS NOT NULL ORDER BY version DESC LIMIT 1")
    Long selectLatestVersion(@Param("documentId") String documentId);
}
