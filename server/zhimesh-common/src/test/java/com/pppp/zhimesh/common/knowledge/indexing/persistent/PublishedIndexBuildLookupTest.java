package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S3-03 unit tests for {@link PublishedIndexBuildLookup#isArtifactVisible}.
 */
class PublishedIndexBuildLookupTest {

    @Test
    void versionedArtifactIsVisibleOnlyWhenMatchingActivePublishedBuild() {
        Map<String, String> active = Map.of("item-1", "build-live");

        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-1", "build-live", active)).isTrue();
        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-1", "build-stale", active)).isFalse();
        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-2", "build-uncommitted", active)).isFalse();
    }

    @Test
    void legacyUnversionedArtifactIsVisibleOnlyBeforeFirstPublishedBuild() {
        Map<String, String> active = Map.of("item-1", "build-live");

        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-1", "", active)).isFalse();
        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-1", null, active)).isFalse();
        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-legacy", "", active)).isTrue();
        assertThat(PublishedIndexBuildLookup.isArtifactVisible("item-legacy", null, active)).isTrue();
    }
}
