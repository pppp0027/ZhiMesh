package com.pppp.zhimesh.common.chat.service;

import com.alibaba.dashscope.utils.JsonUtils;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefGraph;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageRefGraphMapper;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
public class CharacterMessageRefGraphService extends ServiceImpl<CharacterMessageRefGraphMapper, CharacterMessageRefGraph> {

    public RefGraphDto getByMsgUuid(String messageUuid) {
        List<CharacterMessageRefGraph> list = this.getBaseMapper().listByMsgUuid(messageUuid);
        if (list == null || list.isEmpty()) {
            return RefGraphDto
                    .builder()
                    .vertices(Collections.emptyList())
                    .edges(Collections.emptyList())
                    .entitiesFromQuestion(Collections.emptyList())
                    .build();
        }

        LinkedHashSet<String> entities = new LinkedHashSet<>();
        List<GraphVertex> vertices = new ArrayList<>();
        Set<String> seenVertexIds = new LinkedHashSet<>();
        List<GraphEdge> edges = new ArrayList<>();
        Set<String> seenEdgeKeys = new LinkedHashSet<>();

        for (CharacterMessageRefGraph refGraph : list) {
            if (refGraph == null) {
                continue;
            }
            String entityCsv = StringUtils.defaultString(refGraph.getEntitiesFromQuestion());
            Arrays.stream(entityCsv.split(","))
                    .map(String::trim)
                    .filter(StringUtils::isNotBlank)
                    .forEach(entities::add);

            RefGraphDto parsed = parseGraphPayload(refGraph.getGraphFromStore());
            if (parsed == null) {
                continue;
            }
            if (parsed.getVertices() != null) {
                for (GraphVertex vertex : parsed.getVertices()) {
                    if (vertex == null) {
                        continue;
                    }
                    String id = StringUtils.trimToNull(vertex.getId());
                    if (id == null || seenVertexIds.add(id)) {
                        vertices.add(vertex);
                    }
                }
            }
            if (parsed.getEdges() != null) {
                for (GraphEdge edge : parsed.getEdges()) {
                    if (edge == null) {
                        continue;
                    }
                    String key = edgeDedupKey(edge);
                    if (key == null || seenEdgeKeys.add(key)) {
                        edges.add(edge);
                    }
                }
            }
        }

        return RefGraphDto.builder()
                .entitiesFromQuestion(new ArrayList<>(entities))
                .vertices(vertices)
                .edges(edges)
                .build();
    }

    private static RefGraphDto parseGraphPayload(String graphStr) {
        if (StringUtils.isBlank(graphStr)) {
            return null;
        }
        try {
            return JsonUtils.fromJson(graphStr, RefGraphDto.class);
        } catch (RuntimeException exception) {
            log.warn("Unable to parse legacy graph reference payload, ignoring malformed JSON: {}",
                    exception.getMessage());
            return null;
        }
    }

    private static String edgeDedupKey(GraphEdge edge) {
        if (StringUtils.isNotBlank(edge.getId())) {
            return "id:" + edge.getId().trim();
        }
        String src = StringUtils.defaultString(edge.getStartId());
        String dst = StringUtils.defaultString(edge.getEndId());
        String desc = StringUtils.defaultString(edge.getDescription());
        if (src.isEmpty() && dst.isEmpty() && desc.isEmpty()) {
            return null;
        }
        return src + "|" + dst + "|" + desc;
    }

}
