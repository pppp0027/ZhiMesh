package com.pppp.zhimesh.common.knowledge.retrieval;

import com.pppp.zhimesh.common.entity.User;

/**
 * Verified caller identity passed across the knowledge retrieval boundary.
 * Carries only authorization-relevant attributes so callers and remote adapters
 * never rely on ThreadContext or full entity graphs.
 */
public record KnowledgePrincipal(Long userId, String userUuid, boolean admin) {

    public static KnowledgePrincipal anonymous() {
        return new KnowledgePrincipal(null, null, false);
    }

    public static KnowledgePrincipal from(User user) {
        if (user == null) {
            return anonymous();
        }
        return new KnowledgePrincipal(
                user.getId(),
                user.getUuid(),
                Boolean.TRUE.equals(user.getIsAdmin()));
    }

    public boolean isAuthenticated() {
        return userId != null && userId > 0;
    }
}
