package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.admin.controller.ModelPlatformController;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.dto.ModelPlatformDto;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R5-C isolated schema, dual-path migration equivalence, and API-key encryption verification:
 * <ol>
 *   <li>Verifies fresh {@code all_ddl.sql} passes every assertion in {@code verify_schema.sql} with zero anomalies.</li>
 *   <li>Constructs an isolated legacy pre-R5 database on the same PostgreSQL container, seeds realistic legacy rows
 *       (vision/text/image/embedding/asr/tts models, 3-flag reasoners, plaintext API keys, OpenRouter tables, voice columns),
 *       runs {@code 053} twice (idempotent expand + backfill), encrypts plaintext API keys, runs {@code 054} twice
 *       (idempotent drop), and asserts exact column-by-column equivalence with {@code all_ddl.sql}.</li>
 *   <li>Verifies {@link ModelPlatformService} stores {@code enc:v1:} AES ciphertext, masks DTO output, preserves stored
 *       ciphertext on blank edit, and idempotently migrates legacy plaintext keys.</li>
 * </ol>
 */
class R5SchemaMigrationEquivalenceIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    Environment env;

    @Autowired
    ModelPlatformService modelPlatformService;

    @Autowired
    ModelPlatformController modelPlatformController;

    @Test
    void freshInstallPassesVerifySchemaAndUpgradedLegacySchemaMatchesColumnForColumn() throws Exception {
        // 1. Fresh install (Path 1: all_ddl.sql) — verify every check in verify_schema.sql returns 0 anomalies.
        String verifySql = Files.readString(Path.of("../db_migration/verify_schema.sql"));
        String jdbcUrl = env.getRequiredProperty("spring.datasource.url");
        String username = env.getRequiredProperty("spring.datasource.username");
        String password = env.getRequiredProperty("spring.datasource.password");

        Map<String, List<ColumnSpec>> freshColumns;
        try (Connection freshConn = DriverManager.getConnection(jdbcUrl, username, password)) {
            assertVerifySchemaZeroAnomalies(freshConn, verifySql);
            freshColumns = readTargetTableColumns(freshConn);
        }

        // 2. Upgraded legacy database (Path 2: pre-R5 legacy tables -> 053 x2 -> AES key encrypt -> 054 x2).
        String dbName = "r5_upgrade_rehearsal";
        String adminUrl = replaceDbName(jdbcUrl, "postgres");
        String upgradeUrl = replaceDbName(jdbcUrl, dbName);

        try (Connection adminConn = DriverManager.getConnection(adminUrl, username, password);
             Statement adminStmt = adminConn.createStatement()) {
            adminStmt.execute("DROP DATABASE IF EXISTS " + dbName);
            adminStmt.execute("CREATE DATABASE " + dbName);
        }

        try (Connection upConn = DriverManager.getConnection(upgradeUrl, username, password)) {
            seedLegacyPreR5SchemaAndRows(upConn);

            String sql053 = Files.readString(Path.of("../db_migration/053_r5_model_gateway_and_capabilities_expand.sql"));
            String sql054 = Files.readString(Path.of("../db_migration/054_r5_drop_legacy_model_voice_and_openrouter.sql"));

            // Execute 053 twice to verify idempotency and non-destructive backfill.
            executeScript(upConn, sql053);
            executeScript(upConn, sql053);

            verifyBackfilledDataAfter053(upConn);

            // Simulate R5-G API key AES encryption step on legacy plaintext keys.
            try (Statement stmt = upConn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT id, api_key FROM adi_model_platform WHERE api_key <> ''")) {
                List<long[]> ids = new ArrayList<>();
                List<String> keys = new ArrayList<>();
                while (rs.next()) {
                    ids.add(new long[]{rs.getLong(1)});
                    keys.add(rs.getString(2));
                }
                for (int i = 0; i < ids.size(); i++) {
                    String encrypted = GatewayApiKeyCipher.encrypt(keys.get(i));
                    assertThat(encrypted).startsWith(GatewayApiKeyCipher.PREFIX);
                    assertThat(GatewayApiKeyCipher.decrypt(encrypted)).isEqualTo(keys.get(i));
                    try (var ps = upConn.prepareStatement("UPDATE adi_model_platform SET api_key = ? WHERE id = ?")) {
                        ps.setString(1, encrypted);
                        ps.setLong(2, ids.get(i)[0]);
                        ps.executeUpdate();
                    }
                }
            }

            // Execute 054 twice to verify idempotency and complete legacy cleanup.
            executeScript(upConn, sql054);
            executeScript(upConn, sql054);

            // Re-running 053 even after 054 must still succeed cleanly (no missing legacy column error).
            executeScript(upConn, sql053);

            // Verify legacy rows/tables dropped cleanly.
            assertThat(queryInt(upConn, "SELECT count(*) FROM adi_ai_model WHERE type IN ('asr', 'tts')")).isZero();
            assertThat(queryInt(upConn, "SELECT count(*) FROM adi_sys_config WHERE name IN ('asr_setting', 'tts_setting', 'deepseek_setting')")).isZero();
            assertThat(queryInt(upConn, "SELECT count(*) FROM adi_workflow_component WHERE name IN ('Tongyiwanx', 'OpenAiImage')")).isZero();
            assertThat(queryInt(upConn, "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name LIKE 'adi_openrouter_%'")).isZero();
            assertThat(queryInt(upConn, "SELECT count(*) FROM adi_ai_model WHERE capabilities #>> '{thinking,default_effort}' = 'off'")).isZero();
            assertThat(queryInt(upConn, "SELECT count(*) FROM pg_constraint WHERE conname IN ('ck_character_message_reasoning_effort', 'ck_llm_call_record_reasoning_effort')")).isEqualTo(2);

            // Exact column-by-column schema equivalence across all 6 R5-modified tables!
            Map<String, List<ColumnSpec>> upgradedColumns = readTargetTableColumns(upConn);
            assertThat(upgradedColumns).isEqualTo(freshColumns);
        } finally {
            try (Connection adminConn = DriverManager.getConnection(adminUrl, username, password);
                 Statement adminStmt = adminConn.createStatement()) {
                adminStmt.execute("DROP DATABASE IF EXISTS " + dbName);
            }
        }
    }

    @Test
    void modelPlatformServiceEncryptsMasksPreservesKeyAndMigratesLegacyPlaintext() {
        User admin = new User();
        admin.setIsAdmin(true);
        ThreadContext.setCurrentUser(admin);
        Long createdId = null;
        Long legacyId = null;
        try {
            ModelPlatformDto req = new ModelPlatformDto();
            req.setName("r5-cipher-test");
            req.setTitle("Cipher Test");
            req.setBaseUrl("http://127.0.0.1:18080/v1");
            req.setApiKey("sk-argusgate-super-secret-8899");
            req.setIsEnable(true);
            req.setIsProxyEnable(false);

            ModelPlatformDto created = modelPlatformService.addOne(req);
            createdId = created.getId();
            assertThat(created.getHasApiKey()).isTrue();
            assertThat(created.getApiKeyMasked()).isEqualTo("sk-a****8899");
            assertThat(created.getApiKey()).isNull();

            // Verify raw DB column stores AES ciphertext with enc:v1: prefix (never plaintext).
            String storedInDb = database.queryForObject(
                    "select api_key from adi_model_platform where id = ?", String.class, createdId);
            assertThat(storedInDb).startsWith(GatewayApiKeyCipher.PREFIX);
            assertThat(storedInDb).doesNotContain("sk-argusgate-super-secret-8899");
            assertThat(GatewayApiKeyCipher.decrypt(storedInDb)).isEqualTo("sk-argusgate-super-secret-8899");

            // Editing with blank apiKey must preserve existing ciphertext.
            ModelPlatformDto editReq = new ModelPlatformDto();
            editReq.setId(createdId);
            editReq.setName("r5-cipher-test");
            editReq.setTitle("Cipher Test Renamed");
            editReq.setApiKey("");
            ModelPlatformDto edited = modelPlatformService.edit(editReq);
            assertThat(edited.getTitle()).isEqualTo("Cipher Test Renamed");
            assertThat(edited.getHasApiKey()).isTrue();
            assertThat(edited.getApiKeyMasked()).isEqualTo("sk-a****8899");
            assertThat(database.queryForObject("select api_key from adi_model_platform where id = ?",
                    String.class, createdId)).isEqualTo(storedInDb);

            // Simulate a legacy plaintext row and verify admin encrypt-legacy-keys endpoint migrates it idempotently.
            legacyId = database.queryForObject("""
                    insert into adi_model_platform(name, title, base_url, api_key, is_enable)
                    values ('r5-legacy-plain', 'Legacy', 'http://127.0.0.1:1', 'sk-plain-legacy-4321', false)
                    returning id
                    """, Long.class);
            Map<String, Integer> firstResp = modelPlatformController.encryptLegacyKeys();
            Map<String, Integer> secondResp = modelPlatformController.encryptLegacyKeys();
            assertThat(firstResp.get("encryptedCount")).isGreaterThanOrEqualTo(1);
            assertThat(secondResp.get("encryptedCount")).isZero();
            ModelPlatform migrated = modelPlatformService.getById(legacyId);
            assertThat(GatewayApiKeyCipher.isEncrypted(migrated.getApiKey())).isTrue();
            assertThat(GatewayApiKeyCipher.decrypt(migrated.getApiKey())).isEqualTo("sk-plain-legacy-4321");
        } finally {
            if (createdId != null) {
                modelPlatformService.softDelete(createdId);
            }
            if (legacyId != null) {
                modelPlatformService.softDelete(legacyId);
            }
            ThreadContext.unload();
        }
    }

    private void assertVerifySchemaZeroAnomalies(Connection conn, String verifySql) throws Exception {
        for (String raw : verifySql.split(";")) {
            String stmtSql = raw.strip();
            if (stmtSql.isEmpty() || stmtSql.lines().allMatch(l -> l.isBlank() || l.strip().startsWith("--"))) {
                continue;
            }
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(stmtSql)) {
                String firstCol = rs.getMetaData().getColumnLabel(1);
                if (firstCol.endsWith("_count")) {
                    assertThat(rs.next()).isTrue();
                    long count = rs.getLong(1);
                    String detail = rs.getMetaData().getColumnCount() >= 2 ? rs.getString(2) : "";
                    assertThat(count)
                            .as("verify_schema check %s must be 0, found: %s", firstCol, detail)
                            .isZero();
                }
            }
        }
    }

    private void seedLegacyPreR5SchemaAndRows(Connection conn) throws Exception {
        executeScript(conn, """
                CREATE TABLE adi_model_platform (
                    id bigserial primary key,
                    name varchar(45) default '' not null,
                    title varchar(45) default '' not null,
                    base_url varchar(250) default '' not null,
                    api_key varchar(100) default '' not null,
                    remark varchar(1000) default '' not null,
                    is_proxy_enable boolean default false not null,
                    is_openai_api_compatible boolean default false not null,
                    create_time timestamp default CURRENT_TIMESTAMP not null,
                    update_time timestamp default CURRENT_TIMESTAMP not null
                );
                CREATE TABLE adi_ai_model (
                    id bigserial primary key,
                    name varchar(255) default '' not null,
                    title varchar(255) default '' not null,
                    type varchar(45) default 'text' not null,
                    remark varchar(1000) default '',
                    platform varchar(45) default '' not null,
                    max_input_tokens int default 0 not null,
                    input_types varchar(100) default 'text' not null,
                    properties jsonb default '{}' not null,
                    response_format_types varchar(200) default 'text' not null,
                    is_support_web_search boolean default false not null,
                    is_reasoner boolean default false not null,
                    is_thinking_closable boolean default false not null,
                    is_default_close_thinking boolean default false not null,
                    is_free boolean default false not null,
                    is_enable boolean default false not null,
                    create_time timestamp default CURRENT_TIMESTAMP not null,
                    update_time timestamp default CURRENT_TIMESTAMP not null
                );
                CREATE UNIQUE INDEX uk_ai_model_platform_name ON adi_ai_model (platform, name);
                CREATE TABLE adi_sys_config (
                    id bigserial primary key,
                    name varchar(100) default '' not null,
                    value varchar(1000) default '' not null,
                    create_time timestamp default localtimestamp not null,
                    update_time timestamp default localtimestamp not null
                );
                CREATE TABLE adi_character (
                    id bigserial primary key,
                    user_id bigint default 0 not null,
                    uuid varchar(32) default '' not null,
                    title varchar(45) default '' not null,
                    remark varchar(500) default '' not null,
                    ai_system_message varchar(1000) default '' not null,
                    understand_context_enable boolean default true not null,
                    llm_temperature numeric(2, 1) default 0.7 not null,
                    mcp_ids varchar(1000) default '' not null,
                    kb_ids varchar(1000) default '' not null,
                    answer_content_type smallint default 1 not null,
                    is_autoplay_answer boolean default true not null,
                    is_enable_thinking boolean default false not null,
                    is_enable_web_search boolean default false not null,
                    is_agentic boolean default true not null,
                    tool_policy text,
                    audio_config jsonb default '{}' not null,
                    api_key varchar(200) default '' not null,
                    create_time timestamp default CURRENT_TIMESTAMP not null,
                    update_time timestamp default CURRENT_TIMESTAMP not null
                );
                CREATE TABLE adi_character_message (
                    id bigserial primary key,
                    parent_message_id bigint default 0 not null,
                    character_id bigint default 0 not null,
                    character_uuid varchar(32) default '' not null,
                    conversation_id bigint default 0 not null,
                    conversation_uuid varchar(32) default '' not null,
                    content_type smallint default 2 not null,
                    remark text default '' not null,
                    processed_remark text default '' not null,
                    thinking_content text default '' not null,
                    audio_uuid varchar(32) default '' not null,
                    audio_duration integer default 0 not null,
                    uuid varchar(32) default '' not null,
                    message_role integer default 1 not null,
                    user_id bigint default 0 not null,
                    ai_model_id bigint default 0 not null,
                    attachments varchar(1000) default '' not null,
                    create_time timestamp default CURRENT_TIMESTAMP not null,
                    update_time timestamp default CURRENT_TIMESTAMP not null,
                    is_ref_embedding boolean default false not null,
                    is_ref_graph boolean default false not null,
                    is_ref_memory_embedding boolean default false not null,
                    is_ref_bm25 boolean default false not null,
                    duration_ms bigint
                );
                CREATE TABLE adi_llm_call_record (
                    id bigserial primary key,
                    uuid varchar(32) not null default '',
                    source_type smallint not null default 0,
                    source_id bigint not null default 0,
                    user_id bigint not null default 0,
                    model_platform varchar(50) not null default '',
                    model_name varchar(100) not null default '',
                    input_tokens integer not null default 0,
                    output_tokens integer not null default 0,
                    duration integer not null default 0,
                    request_time timestamp not null default CURRENT_TIMESTAMP,
                    create_time timestamp not null default CURRENT_TIMESTAMP,
                    update_time timestamp not null default CURRENT_TIMESTAMP
                );
                CREATE TABLE adi_workflow_component (
                    id bigserial primary key,
                    name varchar(100) not null
                );
                CREATE TABLE adi_openrouter_sync_run (id bigserial primary key);
                CREATE TABLE adi_openrouter_model_state (id bigserial primary key);

                INSERT INTO adi_model_platform(name, title, base_url, api_key, is_openai_api_compatible)
                VALUES ('argusgate', 'ArgusGate', 'http://127.0.0.1:8080/v1', 'sk-legacy-argusgate-key', true),
                       ('deepseek', 'DeepSeek', 'https://api.deepseek.com/v1', 'sk-legacy-deepseek-key', false);

                INSERT INTO adi_ai_model(name, title, type, platform, max_input_tokens, input_types, response_format_types, is_support_web_search, is_reasoner, is_thinking_closable, is_default_close_thinking, properties, is_enable)
                VALUES ('gpt-4o-mini', 'GPT-4o Mini', 'text', 'argusgate', 128000, 'text', 'text,json_object', false, false, false, false, '{}'::jsonb, true),
                       ('qwen2-vl', 'Qwen Vision', 'vision', 'argusgate', 16384, 'text,image', 'text', false, false, false, false, '{}'::jsonb, true),
                       ('qwen-turbo', 'Qwen Turbo', 'text', 'argusgate', 98304, 'text', 'text,json_object', true, true, true, true, '{}'::jsonb, true),
                       ('deepseek-r1', 'DeepSeek R1', 'text', 'deepseek', 65536, 'text', 'text', false, true, false, false, '{}'::jsonb, true),
                       ('gpt-image-2', 'GPT Image 2', 'image', 'argusgate', 0, 'text', 'text', false, false, false, false, '{"max_images":4,"sizes":[{"value":"1024x1024"}]}'::jsonb, true),
                       ('text-embedding-3-small', 'Emb', 'embedding', 'argusgate', 8191, 'text', 'text', false, false, false, false, '{"dimension":1536}'::jsonb, true),
                       ('legacy-asr', 'ASR', 'asr', 'argusgate', 0, 'audio', 'text', false, false, false, false, '{}'::jsonb, false),
                       ('legacy-tts', 'TTS', 'tts', 'argusgate', 0, 'text', 'text', false, false, false, false, '{"voices":[]}'::jsonb, false);

                INSERT INTO adi_sys_config(name, value)
                VALUES ('asr_setting', '{}'), ('tts_setting', '{}'), ('deepseek_setting', '{}'), ('character_max_num', '50');
                INSERT INTO adi_workflow_component(name) VALUES ('Start'), ('Tongyiwanx'), ('OpenAiImage');
                """);
    }

    private void verifyBackfilledDataAfter053(Connection conn) throws Exception {
        // Non-destructive: asr/tts still present after 053.
        assertThat(queryInt(conn, "SELECT count(*) FROM adi_ai_model WHERE type IN ('asr', 'tts')")).isEqualTo(2);
        // vision merged to chat with image input modality.
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT type, capabilities::text FROM adi_ai_model WHERE name = 'qwen2-vl'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("chat");
            JsonNode caps = json.readTree(rs.getString(2));
            assertThat(caps.path("input_modalities").toString()).contains("image");
        }
        // Closable reasoner with default_close=true -> OPTIONAL + default_effort='none' + web_search=true.
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT capabilities::text FROM adi_ai_model WHERE name = 'qwen-turbo'")) {
            assertThat(rs.next()).isTrue();
            JsonNode caps = json.readTree(rs.getString(1));
            assertThat(caps.path("web_search").asBoolean()).isTrue();
            assertThat(caps.path("thinking").path("mode").asText()).isEqualTo("OPTIONAL");
            assertThat(caps.path("thinking").path("default_effort").asText()).isEqualTo("none");
            assertThat(caps.path("thinking").path("compatible_with_tools").asBoolean()).isTrue();
        }
        // DeepSeek non-closable reasoner -> ALWAYS_ON + compatible_with_tools=false.
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT capabilities::text FROM adi_ai_model WHERE name = 'deepseek-r1'")) {
            assertThat(rs.next()).isTrue();
            JsonNode caps = json.readTree(rs.getString(1));
            assertThat(caps.path("thinking").path("mode").asText()).isEqualTo("ALWAYS_ON");
            assertThat(caps.path("thinking").path("default_effort").asText()).isEqualTo("medium");
            assertThat(caps.path("thinking").path("compatible_with_tools").asBoolean()).isFalse();
        }
        // image -> image_gen and spec preserved with legacy object sizes flattened to WxH strings.
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT type, spec::text FROM adi_ai_model WHERE name = 'gpt-image-2'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("image_gen");
            JsonNode spec = json.readTree(rs.getString(2));
            assertThat(spec.path("max_images").asInt()).isEqualTo(4);
            assertThat(spec.path("sizes").isArray()).isTrue();
            assertThat(spec.path("sizes").size()).isEqualTo(1);
            assertThat(spec.path("sizes").get(0).asText()).isEqualTo("1024x1024");
        }
    }

    private Map<String, List<ColumnSpec>> readTargetTableColumns(Connection conn) throws Exception {
        List<String> tables = List.of(
                "adi_model_platform", "adi_ai_model", "adi_sys_config",
                "adi_character", "adi_character_message", "adi_llm_call_record");
        Map<String, List<ColumnSpec>> map = new LinkedHashMap<>();
        for (String table : tables) {
            List<ColumnSpec> cols = new ArrayList<>();
            try (var ps = conn.prepareStatement("""
                    SELECT column_name, data_type, character_maximum_length, is_nullable
                    FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = ?
                    ORDER BY column_name
                    """)) {
                ps.setString(1, table);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        cols.add(new ColumnSpec(
                                rs.getString(1),
                                rs.getString(2),
                                (Integer) rs.getObject(3),
                                rs.getString(4)));
                    }
                }
            }
            map.put(table, cols);
        }
        return map;
    }

    private static int queryInt(Connection conn, String sql) throws Exception {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void executeScript(Connection conn, String sql) throws Exception {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    private static String replaceDbName(String jdbcUrl, String newDbName) {
        int queryIdx = jdbcUrl.indexOf('?');
        String base = queryIdx >= 0 ? jdbcUrl.substring(0, queryIdx) : jdbcUrl;
        String suffix = queryIdx >= 0 ? jdbcUrl.substring(queryIdx) : "";
        int lastSlash = base.lastIndexOf('/');
        return base.substring(0, lastSlash + 1) + newDbName + suffix;
    }

    private record ColumnSpec(String name, String dataType, Integer maxLength, String nullable) {
    }
}
