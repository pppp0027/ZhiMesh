package com.pppp.zhimesh.knowledge.routeprofile;

import com.fasterxml.jackson.databind.JsonNode;

public record KnowledgeRouteProfileCandidate(
        String type,
        String key,
        String text,
        JsonNode sourceRefs
) {
}
