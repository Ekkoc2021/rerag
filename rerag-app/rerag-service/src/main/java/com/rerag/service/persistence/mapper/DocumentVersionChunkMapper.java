package com.rerag.service.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.rerag.service.persistence.entity.DocumentVersionChunkEntity;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Mapper for {@code document_version_chunk}; batch insert and snapshot lookup are explicit SQL. */
public interface DocumentVersionChunkMapper extends BaseMapper<DocumentVersionChunkEntity> {

    @Insert("<script>"
            + "INSERT INTO document_version_chunk (document_id, version, chunk_id) VALUES "
            + "<foreach collection='chunkIds' item='chunkId' separator=','>"
            + "(#{documentId}, #{version}, #{chunkId})"
            + "</foreach>"
            + "</script>")
    int insertBatch(@Param("documentId") String documentId,
                    @Param("version") long version,
                    @Param("chunkIds") Collection<String> chunkIds);

    @Select("SELECT chunk_id FROM document_version_chunk WHERE document_id = #{documentId}"
            + " AND version = #{version}")
    List<String> selectChunkIds(@Param("documentId") String documentId,
                                @Param("version") long version);
}
