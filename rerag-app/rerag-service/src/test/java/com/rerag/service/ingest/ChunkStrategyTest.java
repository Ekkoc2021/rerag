package com.rerag.service.ingest;

import static org.junit.jupiter.api.Assertions.*;

import com.rerag.service.retrieval.EmbeddingProvider;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChunkStrategyTest {
    private ParsedChunk part(String id,String section,String text) {
        return new ParsedChunk(id,"PARAGRAPH",List.of(section),text,"L"+id+"-L"+id);
    }

    @Test void semanticCombinesOnlySimilarNeighborsUnderSameHeading() {
        var items=List.of(part("1","a","甲"),part("2","a","乙"),part("3","a","丙"),part("4","b","丁"));
        var embeddings=new EmbeddingProvider() {
            public List<float[]> embedAll(List<String> texts) {
                return List.of(new float[]{1,0},new float[]{1,0},new float[]{0,1},new float[]{0,1});
            }
            public float[] embed(String text) { throw new AssertionError(); }
        };
        var result=ChunkStrategy.SEMANTIC.split("正文",items,embeddings);
        assertEquals(3,result.size());
        assertEquals("甲\n\n乙",result.getFirst().text());
        assertEquals("L1-L2",result.getFirst().sourceAnchor());
        assertEquals(items,ChunkStrategy.STRUCTURED.split("正文",items,null));
    }

    @Test void overlappingChildVectorsReferenceCompleteParentsAndKeepUnicodeIntact() {
        String text=("🧭路径".repeat(87)+"。\n").repeat(7);
        var parts=List.of(part("1","a","正文"));
        for (var strategy:List.of(ChunkStrategy.FIXED,ChunkStrategy.RECURSIVE,ChunkStrategy.PARENT)) {
            var result=strategy.split(text,parts,null);
            assertEquals(result,strategy.split(text,parts,null));
            assertTrue(result.size()>1);
            assertEquals(result.size(),result.stream().map(ParsedChunk::chunkId).distinct().count());
            for (var p:result) {
                String value=ChunkStrategy.embeddingInput("guide:"+p.chunkId(),p.text());
                assertTrue(text.contains(value));
                assertFalse(Character.isLowSurrogate(value.charAt(0)));
                assertFalse(Character.isHighSurrogate(value.charAt(value.length()-1)));
                assertTrue(value.codePointCount(0,value.length()) <= (strategy==ChunkStrategy.PARENT?250:500));
            }
        }
    }
}
