package com.pppp.zhimesh.knowledge.document;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeBaseItemRecoveryTest {

    @BeforeAll
    static void initializeLambdaColumnCache() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        assistant.setCurrentNamespace(KnowledgeBaseItem.class.getName());
        TableInfoHelper.initTableInfo(assistant, KnowledgeBaseItem.class);
    }

    @Test
    void failsGraphicalStatusesDoingBeyondTheConfiguredTimeout() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, new ZhiMeshProperties());
        when(mapper.update(isNull(), any())).thenReturn(2);

        LocalDateTime now = LocalDateTime.of(2026, 9, 2, 12, 0);
        int recovered = service.failTimedOutGraphIndexing(now);

        assertEquals(2, recovered);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();

        LocalDateTime staleBefore = now.minusMinutes(60);
        assertTrue(wrapper.getParamNameValuePairs().containsValue(GraphicalStatusEnum.DOING));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(staleBefore));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(GraphicalStatusEnum.FAIL));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now));
        assertTrue(wrapper.getSqlSet().toLowerCase().contains("graphical_status"));
    }

    @Test
    void timeoutFloorProtectsLiveIngestionFromZeroConfiguration() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().setGraphDoingTimeoutMinutes(0);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, properties);
        when(mapper.update(isNull(), any())).thenReturn(0);

        LocalDateTime now = LocalDateTime.of(2026, 9, 2, 12, 0);
        service.failTimedOutGraphIndexing(now);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now.minusMinutes(1)));
    }

    @Test
    void startupBoundaryFailsOnlyGraphDoingRowsChangedBeforeIt() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, new ZhiMeshProperties());
        when(mapper.update(isNull(), any())).thenReturn(1);

        LocalDateTime now = LocalDateTime.of(2026, 9, 21, 8, 0);
        LocalDateTime staleBefore = LocalDateTime.of(2026, 9, 21, 7, 59, 30);
        int recovered = service.failGraphIndexingStartedBefore(now, staleBefore);

        assertEquals(1, recovered);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();

        assertTrue(wrapper.getParamNameValuePairs().containsValue(GraphicalStatusEnum.DOING));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(staleBefore));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(GraphicalStatusEnum.FAIL));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now));
        assertTrue(wrapper.getSqlSet().toLowerCase().contains("graphical_status"));
        assertTrue(wrapper.getTargetSql().toLowerCase().contains("graphical_status_change_time"));
        assertTrue(wrapper.getTargetSql().contains("graphical_status_change_time <"));
        assertFalse(wrapper.getTargetSql().contains("<="));
    }

    @Test
    void failsEmbeddingStatusesDoingBeyondTheConfiguredTimeout() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, new ZhiMeshProperties());
        when(mapper.update(isNull(), any())).thenReturn(1);

        LocalDateTime now = LocalDateTime.of(2026, 9, 2, 12, 0);
        int recovered = service.failTimedOutEmbeddingIndexing(now);

        assertEquals(1, recovered);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();

        LocalDateTime staleBefore = now.minusMinutes(30);
        assertTrue(wrapper.getParamNameValuePairs().containsValue(EmbeddingStatusEnum.DOING));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(staleBefore));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(EmbeddingStatusEnum.FAIL));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now));
        assertTrue(wrapper.getSqlSet().toLowerCase().contains("embedding_status"));
    }

    @Test
    void embeddingTimeoutFloorProtectsLiveIngestionFromZeroConfiguration() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().setEmbeddingDoingTimeoutMinutes(0);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, properties);
        when(mapper.update(isNull(), any())).thenReturn(0);

        LocalDateTime now = LocalDateTime.of(2026, 9, 2, 12, 0);
        service.failTimedOutEmbeddingIndexing(now);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now.minusMinutes(1)));
    }

    @Test
    void failsFulltextStatusesDoingBeyondTheConfiguredTimeout() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, new ZhiMeshProperties());
        when(mapper.update(isNull(), any())).thenReturn(3);

        LocalDateTime now = LocalDateTime.of(2026, 9, 2, 12, 0);
        int recovered = service.failTimedOutFulltextIndexing(now);

        assertEquals(3, recovered);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();

        LocalDateTime staleBefore = now.minusMinutes(30);
        assertTrue(wrapper.getParamNameValuePairs().containsValue(FulltextStatusEnum.DOING));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(staleBefore));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(FulltextStatusEnum.FAIL));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now));
        assertTrue(wrapper.getSqlSet().toLowerCase().contains("fulltext_status"));
    }

    @Test
    void fulltextTimeoutFloorProtectsLiveIngestionFromZeroConfiguration() {
        KnowledgeBaseItemMapper mapper = mock(KnowledgeBaseItemMapper.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().setFulltextDoingTimeoutMinutes(0);
        KnowledgeBaseItemRecoveryService service =
                new KnowledgeBaseItemRecoveryService(mapper, properties);
        when(mapper.update(isNull(), any())).thenReturn(0);

        LocalDateTime now = LocalDateTime.of(2026, 9, 2, 12, 0);
        service.failTimedOutFulltextIndexing(now);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<KnowledgeBaseItem>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = wrapperCaptor.getValue();
        wrapper.getTargetSql();
        assertTrue(wrapper.getParamNameValuePairs().containsValue(now.minusMinutes(1)));
    }
}
