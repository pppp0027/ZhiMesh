package com.pppp.zhimesh;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S5-03 least-privilege PostgreSQL role isolation & data integrity audit test:
 * 1. Verifies {@code 051_split_service_db_roles.sql} is idempotent.
 * 2. Runs cross-domain ownership & orphan-reference audit queries.
 * 3. Proves with real {@code SET LOCAL ROLE} checks that:
 *    - {@code zhimesh_core_app} cannot read/write KB internal tables directly;
 *    - {@code zhimesh_knowledge_app} cannot mutate users, conversations, or billing;
 *    - {@code zhimesh_worker_app} cannot read/write users, conversations, workflows, or billing.
 */
class ServiceDbRoleIsolationIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    TransactionTemplate tx;

    @Test
    void migration051IsIdempotentEnforcesRoleBoundariesAndAuditsDataIntegrity() throws Exception {
        String sql = Files.readString(Path.of("../db_migration/051_split_service_db_roles.sql"));
        // Apply twice to verify idempotency.
        database.execute(sql);
        database.execute(sql);

        Integer roleCount = database.queryForObject("""
                select count(*) from pg_roles
                where rolname in ('zhimesh_core_app', 'zhimesh_knowledge_app', 'zhimesh_worker_app')
                """, Integer.class);
        assertThat(roleCount).isEqualTo(3);

        // S5-03 data integrity audit queries (zero orphans / duplicate active builds on clean schema).
        Integer orphanItems = database.queryForObject("""
                select count(*) from adi_knowledge_base_item i
                where i.is_deleted = false
                  and not exists (select 1 from adi_knowledge_base kb where kb.uuid = i.kb_uuid)
                """, Integer.class);
        Integer duplicateActiveBuilds = database.queryForObject("""
                select count(*) from (
                    select kb_item_uuid, index_type
                    from adi_knowledge_base_index_build
                    where is_active = true and is_deleted = false
                    group by kb_item_uuid, index_type
                    having count(*) > 1
                ) dup
                """, Integer.class);
        Integer orphanExtKeys = database.queryForObject("""
                select count(*) from adi_user_ext_api_key k
                where k.is_deleted = false
                  and not exists (select 1 from adi_user u where u.id = k.user_id)
                """, Integer.class);
        assertThat(orphanItems).isZero();
        assertThat(duplicateActiveBuilds).isZero();
        assertThat(orphanExtKeys).isZero();

        // 1. core role: allowed on core tables, DENIED on KB internal tables.
        assertAllowed("zhimesh_core_app", "select count(*) from adi_user");
        assertAllowed("zhimesh_core_app", "select count(*) from adi_conversation");
        assertAllowed("zhimesh_core_app", "select count(*) from adi_knowledge_base_qa");
        assertDenied("zhimesh_core_app", "select count(*) from adi_knowledge_base_item");
        assertDenied("zhimesh_core_app", "select count(*) from adi_knowledge_base_index_task");

        // 2. knowledge role: allowed on KB tables & read-only user lookup; DENIED on user/chat/billing writes.
        assertAllowed("zhimesh_knowledge_app", "select count(*) from adi_knowledge_base");
        assertAllowed("zhimesh_knowledge_app", "select count(*) from adi_knowledge_base_index_task");
        assertAllowed("zhimesh_knowledge_app", "select count(*) from adi_user");
        assertDenied("zhimesh_knowledge_app", "update adi_user set name = 'x' where id = -1");
        assertAllowed("zhimesh_knowledge_app", "select id from adi_team where id = -1 for update");
        assertDenied("zhimesh_knowledge_app", "update adi_team set name = 'x' where id = -1");
        assertDenied("zhimesh_knowledge_app", "select count(*) from adi_conversation");
        assertDenied("zhimesh_knowledge_app", "delete from adi_user_day_cost where id = -1");
        assertDenied("zhimesh_knowledge_app", "select count(*) from adi_llm_call_record");

        // 3. worker role: allowed on indexing tables & KB item status updates; DENIED on user/chat/workflow/billing.
        assertAllowed("zhimesh_worker_app", "select count(*) from adi_knowledge_base_index_task");
        assertAllowed("zhimesh_worker_app", "select count(*) from adi_knowledge_base_bm25_document");
        assertAllowed("zhimesh_worker_app", "update adi_knowledge_base_item set fulltext_status = 1 where id = -1");
        assertDenied("zhimesh_worker_app", "select count(*) from adi_user");
        assertDenied("zhimesh_worker_app", "select count(*) from adi_conversation");
        assertDenied("zhimesh_worker_app", "select count(*) from adi_workflow");
        assertDenied("zhimesh_worker_app", "select count(*) from adi_llm_call_record");
    }

    private void assertAllowed(String role, String sql) {
        tx.executeWithoutResult(status -> {
            database.execute("SET LOCAL ROLE " + role);
            database.execute(sql);
        });
    }

    private void assertDenied(String role, String sql) {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            database.execute("SET LOCAL ROLE " + role);
            database.execute(sql);
        })).hasStackTraceContaining("permission denied");
    }
}
