package com.pppp.zhimesh.common.chat.service;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.common.chat.dto.KeywordRefDto;
import com.pppp.zhimesh.common.chat.dto.RefEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefBm25;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefEmbedding;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefGraph;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageRefBm25Mapper;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageRefEmbeddingMapper;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageRefGraphMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * S2-02 legacy historical reference resilience tests:
 * covers missing fields, null/malformed JSON payloads, multi-row snapshots,
 * blank embedding IDs, and deleted underlying documents.
 */
class LegacyCharacterMessageRefTest {

    @Test
    void graphRefHandlesNullLiteralMalformedJsonMissingEntitiesAndMultipleRows() {
        CharacterMessageRefGraphMapper mapper = mock(CharacterMessageRefGraphMapper.class);
        CharacterMessageRefGraphService service = new CharacterMessageRefGraphService();
        ReflectionTestUtils.setField(service, "baseMapper", mapper);

        CharacterMessageRefGraph rowWithNullLiteral = new CharacterMessageRefGraph();
        rowWithNullLiteral.setEntitiesFromQuestion(null);
        rowWithNullLiteral.setGraphFromStore("null");

        CharacterMessageRefGraph rowWithMalformed = new CharacterMessageRefGraph();
        rowWithMalformed.setEntitiesFromQuestion("Alpha, ");
        rowWithMalformed.setGraphFromStore("{broken json");

        CharacterMessageRefGraph rowWithData = new CharacterMessageRefGraph();
        rowWithData.setEntitiesFromQuestion("Alpha,Beta");
        rowWithData.setGraphFromStore("""
                {"vertices":[{"id":"v1","name":"Alpha"}],"edges":[{"id":"e1","startId":"v1","endId":"v2","description":"LINKS"}]}
                """);

        when(mapper.listByMsgUuid("legacy-msg-1"))
                .thenReturn(List.of(rowWithNullLiteral, rowWithMalformed, rowWithData));

        RefGraphDto dto = service.getByMsgUuid("legacy-msg-1");

        assertThat(dto.getEntitiesFromQuestion()).containsExactly("Alpha", "Beta");
        assertThat(dto.getVertices()).hasSize(1);
        assertThat(dto.getEdges()).hasSize(1);
    }

    @Test
    void bm25RefHandlesNullQueryTermsMalformedJsonAndMissingSnapshot() {
        CharacterMessageRefBm25Mapper mapper = mock(CharacterMessageRefBm25Mapper.class);
        CharacterMessageRefBm25Service service = new CharacterMessageRefBm25Service();
        ReflectionTestUtils.setField(service, "baseMapper", mapper);

        CharacterMessageRefBm25 rowMissingFields = new CharacterMessageRefBm25();
        rowMissingFields.setQueryTerms(null);
        rowMissingFields.setChunkUuid("chunk-legacy-1");
        rowMissingFields.setContentSnapshot(null);

        CharacterMessageRefBm25 rowMalformedTerms = new CharacterMessageRefBm25();
        rowMalformedTerms.setQueryTerms("not-a-json-array");
        rowMalformedTerms.setChunkUuid("chunk-legacy-2");
        rowMalformedTerms.setContentSnapshot("Legacy snippet");

        CharacterMessageRefBm25 rowValidTerms = new CharacterMessageRefBm25();
        rowValidTerms.setQueryTerms("[\"observatory\",\"vault\"]");
        rowValidTerms.setChunkUuid("chunk-legacy-3");
        rowValidTerms.setContentSnapshot("Valid snippet");
        rowValidTerms.setScore(4.2D);
        rowValidTerms.setHitRank(1);

        when(mapper.listByMsgUuid("legacy-msg-2"))
                .thenReturn(List.of(rowMissingFields, rowMalformedTerms, rowValidTerms));

        KeywordRefDto dto = service.getByMsgUuid("legacy-msg-2");

        assertThat(dto.getTerms()).containsExactly("observatory", "vault");
        assertThat(dto.getHits()).hasSize(3);
        assertThat(dto.getHits().get(0).getText()).isEmpty();
        assertThat(dto.getHits().get(2).getText()).isEqualTo("Valid snippet");
    }

    @Test
    void embeddingRefHandlesBlankIdsAndDeletedDocumentsCleanly() {
        CharacterMessageRefEmbeddingMapper mapper = mock(CharacterMessageRefEmbeddingMapper.class);
        KnowledgeCatalog catalog = mock(KnowledgeCatalog.class);
        CharacterMessageRefEmbeddingService service = new CharacterMessageRefEmbeddingService();
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        KnowledgeRetrievalPort retrieval = mock(KnowledgeRetrievalPort.class);
        when(retrieval.catalog()).thenReturn(catalog);
        ReflectionTestUtils.setField(service, "retrieval", retrieval);

        CharacterMessageRefEmbedding blankRow = new CharacterMessageRefEmbedding();
        blankRow.setEmbeddingId("   ");
        when(mapper.listByMsgUuid("legacy-blank")).thenReturn(List.of(blankRow));

        List<RefEmbeddingDto> blankResult = service.listRefEmbeddings("legacy-blank");
        assertThat(blankResult).isEmpty();
        verifyNoInteractions(catalog);

        CharacterMessageRefEmbedding deletedDocRow = new CharacterMessageRefEmbedding();
        deletedDocRow.setEmbeddingId("11111111-1111-1111-1111-111111111111");
        when(mapper.listByMsgUuid("deleted-doc-msg")).thenReturn(List.of(deletedDocRow));
        when(catalog.listByEmbeddingIds(List.of("11111111-1111-1111-1111-111111111111")))
                .thenReturn(List.of());

        List<RefEmbeddingDto> deletedResult = service.listRefEmbeddings("deleted-doc-msg");
        assertThat(deletedResult).isEmpty();
    }
}
