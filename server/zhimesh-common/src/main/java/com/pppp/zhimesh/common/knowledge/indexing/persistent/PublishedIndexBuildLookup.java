package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import org.apache.commons.lang3.StringUtils;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight read-side lookup exposing currently published ({@code ACTIVE})
 * build UUIDs per item from {@code adi_knowledge_base_index_build}, so vector
 * and graph readers never return uncommitted or superseded S3-03 artifacts.
 */
@Component
public class PublishedIndexBuildLookup {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public PublishedIndexBuildLookup(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Returns {@code kb_item_uuid -> active_build_uuid} for the given KBs and index type. */
    public Map<String, String> findActiveBuildUuids(Collection<String> kbUuids, IndexTaskType indexType) {
        Set<String> scope = sanitizeScope(kbUuids);
        if (scope.isEmpty() || indexType == null) {
            return Map.of();
        }
        Map<String, String> result = new HashMap<>();
        jdbcTemplate.query("""
                SELECT kb_item_uuid, uuid
                FROM adi_knowledge_base_index_build
                WHERE kb_uuid IN (:kbUuids)
                  AND index_type = :indexType
                  AND is_active = true
                  AND status = 'ACTIVE'
                  AND is_deleted = false
                """,
                new MapSqlParameterSource()
                        .addValue("kbUuids", scope)
                        .addValue("indexType", indexType.name()),
                rs -> {
                    String itemUuid = rs.getString("kb_item_uuid");
                    String buildUuid = rs.getString("uuid");
                    if (StringUtils.isNotBlank(itemUuid) && StringUtils.isNotBlank(buildUuid)) {
                        result.put(itemUuid, buildUuid);
                    }
                });
        return Map.copyOf(result);
    }

    /** Returns true when at least one non-active build row exists for the given KBs and index type. */
    public boolean hasUnpublishedBuilds(Collection<String> kbUuids, IndexTaskType indexType) {
        Set<String> scope = sanitizeScope(kbUuids);
        if (scope.isEmpty() || indexType == null) {
            return false;
        }
        Boolean exists = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM adi_knowledge_base_index_build
                    WHERE kb_uuid IN (:kbUuids)
                      AND index_type = :indexType
                      AND is_active = false
                      AND status IN ('PENDING', 'BUILDING', 'READY')
                      AND is_deleted = false
                )
                """,
                new MapSqlParameterSource()
                        .addValue("kbUuids", scope)
                        .addValue("indexType", indexType.name()),
                Boolean.class);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Determines whether one artifact carrying {@code (kbItemUuid, artifactBuildUuid)}
     * is visible under {@code activeBuildByItem}.
     *
     * <ul>
     *   <li>Versioned artifact ({@code artifactBuildUuid} non-blank): visible ONLY if it
     *       equals {@code activeBuildByItem.get(kbItemUuid)}.</li>
     *   <li>Legacy unversioned artifact ({@code artifactBuildUuid} blank): visible ONLY if
     *       no versioned S3 build has been published for {@code kbItemUuid} yet.</li>
     * </ul>
     */
    public static boolean isArtifactVisible(String kbItemUuid,
                                            String artifactBuildUuid,
                                            Map<String, String> activeBuildByItem) {
        String activeBuild = (activeBuildByItem == null || StringUtils.isBlank(kbItemUuid))
                ? null
                : activeBuildByItem.get(kbItemUuid);
        if (StringUtils.isNotBlank(artifactBuildUuid)) {
            return artifactBuildUuid.equals(activeBuild);
        }
        return activeBuild == null;
    }

    private static Set<String> sanitizeScope(Collection<String> kbUuids) {
        if (kbUuids == null || kbUuids.isEmpty()) {
            return Set.of();
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String uuid : kbUuids) {
            if (StringUtils.isNotBlank(uuid)) {
                cleaned.add(uuid.trim());
            }
        }
        return cleaned;
    }
}
