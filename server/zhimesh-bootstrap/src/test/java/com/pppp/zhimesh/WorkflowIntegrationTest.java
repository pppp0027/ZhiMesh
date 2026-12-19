package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkflowIntegrationTest extends ApplicationIntegrationTest {

    private static final String RUN = "/ext/v1/workflow/run";
    private static final Map<String, Object> INPUT = Map.of("response_mode", "blocking", "inputs", List.of());

    @Test
    void rejectsMissingAndUnknownKeys() throws Exception {
        byte[] body = json.writeValueAsBytes(INPUT);
        mvc.perform(post(RUN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(RUN).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header(AUTHORIZATION, "ext-" + uuid()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void resourceKeyRunsOnlyItsWorkflowAndPersistsBothNodes() throws Exception {
        Session session = login();
        JsonNode workflow = request("/workflow/add", session.token(),
                Map.of("title", "Smoke", "remark", "Minimal", "isPublic", false));
        String workflowUuid = workflow.path("uuid").asText();
        String start = workflow.at("/nodes/0/uuid").asText();
        assertThat(start).hasSize(32);
        Long component = database.queryForObject(
                "select id from adi_workflow_component where name = 'End'", Long.class);
        String end = uuid();
        var node = Map.of("uuid", end, "workflowComponentId", component, "title", "End",
                "inputConfig", Map.of("user_inputs", List.of(), "ref_inputs", List.of()),
                "nodeConfig", Map.of("result", "workflow-evidence"), "positionX", 200, "positionY", 100);
        var edge = Map.of("uuid", uuid(), "sourceNodeUuid", start, "targetNodeUuid", end,
                "sourceHandle", "", "isNew", true);
        request("/workflow/update", session.token(), Map.of("uuid", workflowUuid, "nodes", List.of(node),
                "edges", List.of(edge), "deleteNodes", List.of(), "deleteEdges", List.of()));
        String key = request("/external-api-key/workflow/" + workflowUuid, session.token(), Map.of())
                .path("rawKey").asText();
        assertThat(key.startsWith("ext-")).isTrue();
        JsonNode result = request(RUN, key, INPUT);
        assertThat(result.path("status").asText()).isEqualTo("completed");
        assertThat(result.path("outputs").toString()).contains("workflow-evidence");
        assertThat(database.queryForObject("""
                select count(*) from adi_workflow_runtime runtime
                join adi_workflow_runtime_node node on node.workflow_runtime_id = runtime.id
                join adi_workflow flow on flow.id = runtime.workflow_id
                where runtime.uuid = ? and runtime.status = 3 and runtime.user_id = ? and flow.uuid = ?
                """, Integer.class, result.path("task_id").asText(), session.userId(), workflowUuid)).isEqualTo(2);
    }

    private JsonNode request(String path, String token, Map<String, ?> body) throws Exception {
        byte[] result = mvc.perform(post(path).header(AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(result).path("data");
    }
}
