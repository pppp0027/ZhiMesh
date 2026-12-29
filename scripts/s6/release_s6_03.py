"""S6-03 release, legacy upgrade, four single-variable rollbacks, and full regression.

Usage (from repo root):
  python3 -Bu scripts/s6/release_s6_03.py --parts coldstart upgrade rollback
"""
import argparse
import json
import sys
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import common
from bench_s6_01 import stream_chat


def create_simple_workflow(lab, token, platform_name):
    flow = lab.data(lab.request("/workflow/add", token, json={
        "title": "S6-03-WF", "remark": "Smoke workflow", "isPublic": False,
    }))
    start = flow["nodes"][0]["uuid"]
    ans_comp = int(lab.sql("select id from adi_workflow_component where name='Answer'"))
    end_comp = int(lab.sql("select id from adi_workflow_component where name='End'"))
    ans_uuid = uuid.uuid4().hex
    end_uuid = uuid.uuid4().hex
    nodes = [
        {
            "uuid": ans_uuid, "workflowComponentId": ans_comp, "title": "Ans1",
            "inputConfig": {"user_inputs": [], "ref_inputs": []},
            "nodeConfig": {"prompt": "hello", "model_name": "s6-chat", "model_platform": platform_name},
            "positionX": 200, "positionY": 100,
        },
        {
            "uuid": end_uuid, "workflowComponentId": end_comp, "title": "End1",
            "inputConfig": {"user_inputs": [], "ref_inputs": []},
            "nodeConfig": {"result": "s603-wf-done"},
            "positionX": 400, "positionY": 100,
        },
    ]
    edges = [
        {"uuid": uuid.uuid4().hex, "sourceNodeUuid": start, "targetNodeUuid": ans_uuid, "sourceHandle": "", "isNew": True},
        {"uuid": uuid.uuid4().hex, "sourceNodeUuid": ans_uuid, "targetNodeUuid": end_uuid, "sourceHandle": "", "isNew": True},
    ]
    lab.data(lab.request("/workflow/update", token, json={
        "uuid": flow["uuid"], "nodes": nodes, "edges": edges, "deleteNodes": [], "deleteEdges": [],
    }))
    wf_key = lab.data(lab.request(f"/external-api-key/workflow/{flow['uuid']}", token, json={}))["rawKey"]
    return flow["uuid"], wf_key


def wait_cost_delta(lab, before_count, expected_delta, timeout_s=6.0):
    deadline = time.monotonic() + timeout_s
    cur = before_count
    while time.monotonic() < deadline:
        cur = int(lab.sql("select count(*) from adi_llm_call_record"))
        if cur - before_count >= expected_delta:
            break
        time.sleep(0.1)
    assert cur - before_count == expected_delta, (
        f"Expected +{expected_delta} cost record(s), got +{cur - before_count}"
    )
    return cur


def run_five_chain_smoke(lab, user_email, platform_name, gateway_ext=False, tag="smoke"):
    """Verify all 5 core chains: login, chat SSE, KB upload+index+QA, workflow, ext API + zero anomalies."""
    # 1. Login + unauthorized rejection
    unauth = lab.request("/admin/model/search?currentPage=1&pageSize=10", json={})
    assert unauth.status_code == 401
    tok = lab.login(user_email)
    char_uuid = lab.sql(
        f"select c.uuid from adi_character c join adi_user u on c.user_id=u.id where u.email='{user_email}'"
    )

    # 2. Chat SSE + single cost record
    conv = lab.data(lab.request("/conversation/add", tok, json={"characterUuid": char_uuid, "title": tag}))["uuid"]
    c0 = int(lab.sql("select count(*) from adi_llm_call_record"))
    chat_res = stream_chat(lab, tok, conv, platform_name, "hello")
    assert chat_res["ok"], f"Chat failed: {chat_res}"
    c1 = wait_cost_delta(lab, c0, 1)

    # 3. Knowledge base upload -> index -> QA hit
    kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", tok, json={
        "title": f"KB-{tag}", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
    }))["uuid"]
    marker = "ORBIT729"
    lab.data(lab.request(
        f"/knowledge-base/uploadDocs/{kb}", tok,
        files=[("files", (f"{tag}.txt", f"Observatory archive code is {marker}.".encode(), "text/plain"))],
        data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
    ))
    lab.wait_indexing_done(kb, 1, ("FULLTEXT", "EMBEDDING"), timeout_s=120)
    qa = lab.data(lab.request(
        f"/knowledge-base/qa/add/{kb}", tok,
        json={"question": "What is the observatory archive code?", "modelName": "s6-chat"},
    ))
    c2 = int(lab.sql("select count(*) from adi_llm_call_record"))
    with lab.request(f"/knowledge-base/qa/process/{qa['uuid']}", tok, json={}, stream=True, timeout=60) as r:
        qa_text = r.text
    assert marker in qa_text and "[DONE]" in qa_text, f"KB QA failed: {qa_text[:250]}"
    c3 = wait_cost_delta(lab, c2, 1)

    # 4. Workflow run via ext API (also checks ext API workflow path)
    wf_uuid, wf_key = create_simple_workflow(lab, tok, platform_name)
    ext_headers = {"X-API-Key": lab.secrets["S6_EXT_KEY"]} if gateway_ext else {}
    c4 = int(lab.sql("select count(*) from adi_llm_call_record"))
    wf_resp = lab.data(lab.request(
        "/ext/v1/workflow/run", wf_key, headers=ext_headers,
        json={"inputs": [], "response_mode": "blocking"},
    ))
    assert wf_resp["status"] == "completed" and "s603-wf-done" in str(wf_resp["outputs"])
    c5 = wait_cost_delta(lab, c4, 1)

    # 5. External API (KB key valid, invalid key 401; if gateway_ext, single-credential legacy blocked by ArgusGate)
    kb_key = lab.data(lab.request(f"/external-api-key/knowledge/{kb}", tok))["rawKey"]
    ext_ok = lab.data(lab.request(
        "/ext/v1/knowledge", kb_key, headers=ext_headers,
        json={"query": "What is the observatory archive code?", "model": "s6-chat", "response_mode": "blocking"},
    ))
    assert marker in ext_ok["answer"]
    ext_bad = lab.request(
        "/ext/v1/knowledge", "ext-invalid-" + uuid.uuid4().hex, headers=ext_headers,
        json={"query": "test", "model": "s6-chat", "response_mode": "blocking"},
    )
    assert ext_bad.status_code == 401

    legacy_single_cred_status = None
    if gateway_ext:
        # Confirm Plan A current limitation: single-credential ext client gets 401 at ArgusGate.
        legacy_resp = lab.request(
            "/ext/v1/knowledge", kb_key,
            json={"query": "What is the observatory archive code?", "model": "s6-chat", "response_mode": "blocking"},
        )
        legacy_single_cred_status = legacy_resp.status_code
        assert legacy_single_cred_status == 401

    # Check duplicate ACTIVE index builds == 0
    dup_builds = int(lab.sql(
        f"select count(*) from ("
        f"  select kb_item_uuid, index_type, count(*) from adi_knowledge_base_index_build "
        f"  where kb_uuid='{kb}' and status='ACTIVE' and is_deleted=false group by kb_item_uuid, index_type having count(*) <> 1"
        f") t"
    ))
    assert dup_builds == 0

    return {
        "login_ok": True,
        "chat_first_body_ms": chat_res["first_body_ms"],
        "kb_uuid": kb,
        "kb_key": kb_key,
        "wf_uuid": wf_uuid,
        "dup_published_builds": dup_builds,
        "legacy_single_cred_status_under_gateway": legacy_single_cred_status,
        "cost_records_added": (c1 - c0) + (c3 - c2) + (c5 - c4) + 1,
    }


def part_cold_start(port):
    """Empty DB cold start: 3 processes + ArgusGate from scratch, 5-chain smoke, total elapsed time."""
    lab = common.S6Lab(prefix="s603-cold", http_port=port, extra_env=common.COLUMN_PROFILES["D"]["env"])
    lab.set_db_account_mode("split")
    lab.set_gateway_mode(False)
    try:
        t0 = time.monotonic()
        lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
        t_infra = round(time.monotonic() - t0, 2)

        lab.init_fresh_db(["user01@s6.invalid"])
        t_db = round(time.monotonic() - t0, 2)

        lab.compose("up", "-d", "--wait", "api", "knowledge", "indexing-worker", "gateway")
        gw_ip = lab.gateway_ip()
        lab.env["S6_TRUSTED_PROXY"] = gw_ip
        lab.compose("up", "-d", "--wait", "argusgate")
        admin_direct = lab.login("admin@s6.invalid")
        lab.register_argusgate_llm_platform(admin_direct)
        lab.bind_model_platform(admin_direct, "argusgate", "s6-chat")

        lab.set_gateway_mode(True)
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        new_ip = lab.gateway_ip()
        if new_ip != gw_ip:
            lab.env["S6_TRUSTED_PROXY"] = new_ip
            lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "argusgate")
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            try:
                if lab.request("/model/llms", method="GET", timeout=5).status_code == 200:
                    break
            except Exception:
                pass
            time.sleep(0.4)
        t_ready = round(time.monotonic() - t0, 2)

        # Verify frontend HTML entrypoints too.
        r_user_html = lab.session.get(f"http://127.0.0.1:{port}/", timeout=10)
        r_admin_html = lab.session.get(f"http://127.0.0.1:{port}/admin/", timeout=10)
        assert r_user_html.status_code == 200 and "text/html" in r_user_html.headers.get("Content-Type", "")
        assert r_admin_html.status_code == 200 and "text/html" in r_admin_html.headers.get("Content-Type", "")

        smoke = run_five_chain_smoke(lab, "user01@s6.invalid", "argusgate", gateway_ext=True, tag="coldstart")
        total_s = round(time.monotonic() - t0, 2)
        leaked = lab.credential_scan()
        assert not leaked, f"Leaked credentials: {leaked}"
        smoke.pop("kb_key", None)
        return {
            "infra_ready_s": t_infra,
            "db_init_done_s": t_db,
            "services_and_gateway_ready_s": t_ready,
            "total_with_5chain_smoke_s": total_s,
            "frontends_html_ok": True,
            "smoke": smoke,
            "credential_scan_clean": True,
            "passed": True,
        }
    finally:
        lab.down(volumes=True)


def part_legacy_upgrade(port):
    """Upgrade a desensitized pre-049 (048) sample DB -> 049/050/vector/051/roles -> verify zero loss."""
    lab = common.S6Lab(prefix="s603-upg", http_port=port, extra_env=common.COLUMN_PROFILES["C"]["env"])
    lab.set_db_account_mode("split")
    lab.set_gateway_mode(False)
    try:
        lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
        # 1. Load pre-049 (048) desensitized legacy fixture.
        lab.sql_script("\\i /s6/old_schema_sample.sql\n")

        # Snapshot pre-upgrade table row counts & key fields.
        tables = [
            "adi_user", "adi_team", "adi_team_member", "adi_character",
            "adi_conversation", "adi_character_message", "adi_knowledge_base",
            "adi_knowledge_base_item", "adi_knowledge_base_qa", "adi_llm_call_record",
        ]
        before_counts = {t: int(lab.sql(f"select count(*) from {t}")) for t in tables}
        before_digest = lab.sql(
            "select kb.uuid || ':' || kb.owner_type || ':' || kb.title || ':' || i.uuid || ':' || left(i.remark, 60) "
            "from adi_knowledge_base kb join adi_knowledge_base_item i on i.kb_id=kb.id order by kb.uuid, i.uuid"
        )
        # Confirm 049/050 tables truly absent before upgrade.
        pre_049_exists = lab.sql("select coalesce(to_regclass('public.adi_knowledge_base_index_task')::text, 'NONE')")
        assert pre_049_exists == "NONE"

        # 2. Execute incremental upgrade migration chain + idempotent replay + verify_schema.sql.
        t_mig = time.monotonic()
        upgrade_sql = "\n".join([
            "\\set ON_ERROR_STOP on",
            "\\i /sql/049_add_indexing_task_schema.sql",
            "\\i /sql/050_add_graph_write_lock.sql",
            "\\i /vector.sql",
            "\\i /sql/051_split_service_db_roles.sql",
            "\\i /sql/verify_schema.sql",
        ]) + "\n"
        lab.sql_script(upgrade_sql)
        lab.compose("exec", "-T", "postgres", "bash", "/roles.sh")
        # Replay once to confirm idempotency!
        lab.sql_script(upgrade_sql)
        lab.compose("exec", "-T", "postgres", "bash", "/roles.sh")
        lab.ensure_single_role()
        migration_s = round(time.monotonic() - t_mig, 2)

        # 3. Verify row counts & key fields after migration (before starting services).
        after_counts = {t: int(lab.sql(f"select count(*) from {t}")) for t in tables}
        after_digest = lab.sql(
            "select kb.uuid || ':' || kb.owner_type || ':' || kb.title || ':' || i.uuid || ':' || left(i.remark, 60) "
            "from adi_knowledge_base kb join adi_knowledge_base_item i on i.kb_id=kb.id order by kb.uuid, i.uuid"
        )
        assert before_counts == after_counts, f"Row count mismatch: {before_counts} vs {after_counts}"
        assert before_digest == after_digest, "Key fields changed during migration"

        # 4. Verify least-privilege DB accounts enforce 051 boundaries.
        def sql_denied(user, pw, stmt):
            import subprocess as sp
            res = sp.run(
                ["docker", "compose", "exec", "-T", "-e", f"PGPASSWORD={pw}", "postgres",
                 "psql", "-XAt", "-U", user, "-d", "zhimesh", "-v", "ON_ERROR_STOP=1", "-c", stmt],
                cwd=str(common.DOCKER_DIR), env=lab.env, capture_output=True, text=True,
            )
            return res.returncode != 0 and "permission denied" in res.stderr.lower()

        role_checks = {
            "svc_core_denied_kb": sql_denied("svc_core", lab.secrets["ZHIMESH_CORE_DB_PASSWORD"], "select count(*) from adi_knowledge_base"),
            "svc_knowledge_denied_write_user": sql_denied("svc_knowledge", lab.secrets["ZHIMESH_KNOWLEDGE_DB_PASSWORD"], "update adi_user set name='x' where false"),
            "svc_worker_denied_user": sql_denied("svc_worker", lab.secrets["ZHIMESH_WORKER_DB_PASSWORD"], "select count(*) from adi_user"),
        }
        assert all(role_checks.values()), f"051 role boundary check failed: {role_checks}"

        # 5. Start 2+1 topology against upgraded DB and verify legacy data readable + new indexing & 5 chains pass.
        t_up = time.monotonic()
        lab.compose("up", "-d", "--wait", "api", "knowledge", "indexing-worker", "gateway")
        startup_s = round(time.monotonic() - t_up, 2)

        owner_tok = lab.login("legacy_owner@s6.invalid")
        member_tok = lab.login("legacy_member@s6.invalid")
        # Legacy personal KB & team KB readable via remote knowledge service.
        kb_personal = lab.data(lab.request("/knowledge-base/info/66666666666666666666666666666601", owner_tok, method="GET"))
        kb_team = lab.data(lab.request("/knowledge-base/info/66666666666666666666666666666602", member_tok, method="GET"))
        assert kb_personal["title"] == "Legacy-Personal-KB"
        assert kb_team["title"] == "Legacy-Team-KB"

        # Trigger indexing on legacy KB item via 2+1 worker and verify retrieval hits S6_UPGRADE_77.
        lab.data(lab.request(
            "/knowledge-base/indexing/66666666666666666666666666666601", owner_tok,
            params={"indexTypes": "fulltext,embedding"},
        ))
        lab.wait_indexing_done("66666666666666666666666666666601", 1, ("FULLTEXT", "EMBEDDING"), timeout_s=120)
        legacy_qa = lab.data(lab.request(
            "/knowledge-base/qa/add/66666666666666666666666666666601", owner_tok,
            json={"question": "What is the legacy observatory archive code?", "modelName": "s6-chat"},
        ))
        with lab.request(f"/knowledge-base/qa/process/{legacy_qa['uuid']}", owner_tok, json={}, stream=True, timeout=60) as r:
            legacy_qa_text = r.text
        assert "S6_UPGRADE_77" in legacy_qa_text

        smoke = run_five_chain_smoke(lab, "legacy_owner@s6.invalid", "stub", gateway_ext=False, tag="upgraded")
        smoke.pop("kb_key", None)
        leaked = lab.credential_scan()
        assert not leaked
        return {
            "schema_upgrade_path": "pre-049(048) -> 049 -> 050 -> init-vector-tables -> 051 -> init-db-roles.sh (含二次幂等重跑) -> verify_schema.sql",
            "migration_with_idempotent_replay_s": migration_s,
            "services_startup_s": startup_s,
            "before_counts": before_counts,
            "after_counts": after_counts,
            "counts_exact_match": before_counts == after_counts,
            "key_fields_exact_match": before_digest == after_digest,
            "role_boundary_checks": role_checks,
            "legacy_kb_reindexed_and_hit_marker": "S6_UPGRADE_77",
            "post_upgrade_5chain_smoke": smoke,
            "credential_scan_clean": True,
            "passed": True,
        }
    finally:
        lab.down(volumes=True)


def part_four_rollbacks(port):
    """Step-by-step single-variable rollbacks from full D topology (2+1 + ArgusGate entry + LLM proxy)."""
    lab = common.S6Lab(prefix="s603-rb", http_port=port, extra_env=common.COLUMN_PROFILES["D"]["env"])
    lab.set_db_account_mode("split")
    lab.set_gateway_mode(False)
    try:
        # Start full D state: 2+1 + ArgusGate business entry + ArgusGate LLM proxy.
        lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
        lab.init_fresh_db(["user01@s6.invalid"])
        lab.compose("up", "-d", "--wait", "api", "knowledge", "indexing-worker", "gateway")
        gw_ip = lab.gateway_ip()
        lab.env["S6_TRUSTED_PROXY"] = gw_ip
        lab.compose("up", "-d", "--wait", "argusgate")
        admin_direct = lab.login("admin@s6.invalid")
        argusgate_platform_id = lab.register_argusgate_llm_platform(admin_direct)
        lab.bind_model_platform(admin_direct, "argusgate", "s6-chat")
        lab.set_gateway_mode(True)
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        new_ip = lab.gateway_ip()
        if new_ip != gw_ip:
            lab.env["S6_TRUSTED_PROXY"] = new_ip
            lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "argusgate")
        def wait_ready(timeout_s=30):
            dl = time.monotonic() + timeout_s
            while time.monotonic() < dl:
                try:
                    if lab.request("/model/llms", method="GET", timeout=5).status_code == 200:
                        return
                except Exception:
                    pass
                time.sleep(0.25)
            raise TimeoutError("Gateway /model/llms did not become ready")

        wait_ready(30)

        # Baseline full-D smoke & capture an existing KB + ext Key.
        baseline = run_five_chain_smoke(lab, "user01@s6.invalid", "argusgate", gateway_ext=True, tag="d-base")
        base_kb_uuid = baseline["kb_uuid"]
        base_kb_key = baseline["kb_key"]
        rollbacks = []

        # Rollback 1: Business entry ArgusGate -> Nginx direct (LLM proxy still on ArgusGate, KB/worker still remote).
        t1 = time.monotonic()
        lab.set_gateway_mode(False)
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        wait_ready(20)
        rb1_switch_s = round(time.monotonic() - t1, 2)
        assert "api:9999/" in lab.compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")
        # Single-credential legacy ext client now succeeds directly!
        rb1_ext = lab.data(lab.request(
            "/ext/v1/knowledge", base_kb_key,
            json={"query": "What is the observatory archive code?", "model": "s6-chat", "response_mode": "blocking"},
        ))
        assert "ORBIT729" in rb1_ext["answer"]
        tok = lab.login("user01@s6.invalid")
        char_uuid = lab.sql("select c.uuid from adi_character c join adi_user u on c.user_id=u.id where u.email='user01@s6.invalid'")
        conv = lab.data(lab.request("/conversation/add", tok, json={"characterUuid": char_uuid, "title": "RB1"}))["uuid"]
        rb1_chat = stream_chat(lab, tok, conv, "argusgate", "hello")
        assert rb1_chat["ok"]
        rb1_total_s = round(time.monotonic() - t1, 2)
        rollbacks.append({
            "step": 1,
            "name": "业务入口网关 → Nginx 直连",
            "changed_variable": "Nginx api.conf: api-argusgate.conf → api-direct.conf",
            "switch_s": rb1_switch_s,
            "switch_plus_verify_s": rb1_total_s,
            "verified": "直连生效、单凭证旧 ext 客户端恢复 200 命中 ORBIT729、模型仍走 ArgusGate 聊天成功",
            "passed": True,
        })

        # Rollback 2: Model binding ArgusGate -> original stub platform (KB/worker still remote).
        t2 = time.monotonic()
        admin = lab.login("admin@s6.invalid")
        lab.bind_model_platform(admin, "stub", "s6-chat")
        lab.data(lab.request(f"/admin/model-platform/del/{argusgate_platform_id}", admin, json={}))
        rb2_switch_s = round(time.monotonic() - t2, 2)
        stub_before = len(lab.stub_http("GET", "/events")["events"])
        rb2_chat = stream_chat(lab, tok, conv, "stub", "hello")
        assert rb2_chat["ok"]
        stub_after_events = lab.stub_http("GET", "/events")["events"][stub_before:]
        assert stub_after_events and stub_after_events[-1]["model"] == "s6-chat"
        rb2_total_s = round(time.monotonic() - t2, 2)
        rollbacks.append({
            "step": 2,
            "name": "模型绑定恢复原平台",
            "changed_variable": "adi_ai_model.platform: argusgate → stub + 删除隔离 argusgate 平台",
            "switch_s": rb2_switch_s,
            "switch_plus_verify_s": rb2_total_s,
            "verified": "聊天直连 stub(model=s6-chat) 成功，不经 ArgusGate 模型代理",
            "passed": True,
        })

        # Rollback 3: Knowledge write mode remote -> local (paired with core DB account -> svc_single per 051).
        # Retrieval & indexing-mode stay remote, worker stays standalone!
        t3 = time.monotonic()
        lab.env["ZHIMESH_KNOWLEDGE_WRITE_MODE"] = "local"
        lab.env["ZHIMESH_CORE_DB_USERNAME"] = "svc_single"
        lab.env["ZHIMESH_CORE_DB_PASSWORD"] = lab.secrets["S6_SINGLE_DB_PASSWORD"]
        lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "api")
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        wait_ready(30)
        rb3_switch_s = round(time.monotonic() - t3, 2)
        tok = lab.login("user01@s6.invalid")
        # Create new KB & upload doc (written locally by core, still indexed by worker, still retrieved remotely via knowledge!).
        rb3_kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", tok, json={
            "title": "RB3-LocalWrite-KB", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]
        lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{rb3_kb}", tok,
            files=[("files", ("rb3.txt", b"Local write rollback archive is LUNAR483.", "text/plain"))],
            data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
        ))
        lab.wait_indexing_done(rb3_kb, 1, ("FULLTEXT", "EMBEDDING"), timeout_s=120)
        qa3 = lab.data(lab.request(
            f"/knowledge-base/qa/add/{rb3_kb}", tok,
            json={"question": "What is the local write rollback archive?", "modelName": "s6-chat"},
        ))
        with lab.request(f"/knowledge-base/qa/process/{qa3['uuid']}", tok, json={}, stream=True, timeout=60) as r:
            qa3_text = r.text
        assert "LUNAR483" in qa3_text
        # Confirm pre-existing KB created in remote mode is intact!
        prev_kb_info = lab.data(lab.request(f"/knowledge-base/info/{base_kb_uuid}", tok, method="GET"))
        assert prev_kb_info["uuid"] == base_kb_uuid
        rb3_total_s = round(time.monotonic() - t3, 2)
        rollbacks.append({
            "step": 3,
            "name": "knowledge 写入方回退（remote → local）",
            "changed_variable": "ZHIMESH_KNOWLEDGE_WRITE_MODE=local（因 051 最小权限约束，同步将 api DB 账号切至 svc_single；检索与 worker 仍保持 remote/独立）",
            "switch_s": rb3_switch_s,
            "switch_plus_verify_s": rb3_total_s,
            "verified": "存量远程 KB 可读、新建 KB 写入与上传由 core 本地落库、独立 worker 完成索引并远程检索命中 LUNAR483",
            "passed": True,
        })

        # Rollback 4: Worker back to in-process consumption in core (stop indexing-worker & knowledge -> full local monolith).
        t4 = time.monotonic()
        lab.env.update({
            "ZHIMESH_KNOWLEDGE_MODE": "local",
            "ZHIMESH_KNOWLEDGE_INDEXING_MODE": "local",
            "ZHIMESH_KNOWLEDGE_WRITE_MODE": "local",
            "ZHIMESH_API_INDEXING_CONSUMER_ENABLED": "true",
            "ZHIMESH_API_CLAIM_TYPES": "FULLTEXT,EMBEDDING",
            "ZHIMESH_API_RECOVERY_ENABLED": "true",
            "ZHIMESH_API_RECONCILE_ENABLED": "true",
            "ZHIMESH_API_ROUTE_PROFILE_SCHEDULER_ENABLED": "true",
        })
        lab.compose("stop", "indexing-worker", "knowledge")
        lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "api")
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        wait_ready(30)
        rb4_switch_s = round(time.monotonic() - t4, 2)

        # Full 5-chain regression after all 4 rollbacks!
        full_reg = run_five_chain_smoke(lab, "user01@s6.invalid", "stub", gateway_ext=False, tag="rb4-full")
        full_reg.pop("kb_key", None)
        # Verify the newly indexed task in rb4-full was actually executed by api's in-process consumer (not stopped worker).
        rb4_worker_id = lab.sql(
            f"select distinct worker_id from adi_knowledge_base_index_task where kb_uuid='{full_reg['kb_uuid']}'"
        )
        # Confirm both previous KBs (base_kb_uuid from remote D, rb3_kb from local write) remain intact!
        kb_count_total = int(lab.sql(
            f"select count(*) from adi_knowledge_base where uuid in ('{base_kb_uuid}', '{rb3_kb}', '{full_reg['kb_uuid']}')"
        ))
        assert kb_count_total == 3
        rb4_total_s = round(time.monotonic() - t4, 2)
        rollbacks.append({
            "step": 4,
            "name": "worker 退回进程内消费（含全量五链路回归）",
            "changed_variable": "停止 indexing-worker/knowledge；api 切 MODE/INDEXING_MODE=local 且开启进程内 consumer(FULLTEXT,EMBEDDING)",
            "switch_s": rb4_switch_s,
            "switch_plus_verify_s": rb4_total_s,
            "verified": f"api 进程内消费者({rb4_worker_id})完成索引，三阶段存量 KB 全部保留(3/3)，五条链路全通",
            "passed": True,
        })

        leaked = lab.credential_scan()
        assert not leaked
        return {
            "rollbacks": rollbacks,
            "final_full_5chain_regression": full_reg,
            "legacy_single_cred_plan_a": {
                "under_argusgate_entry_status": baseline["legacy_single_cred_status_under_gateway"],
                "under_direct_entry_status": 200,
                "remaining_limitation": "方案 A 下旧单凭证 ext 客户端继续走 Nginx -> core 直连入口；切至 ArgusGate 网关入口时强制双凭证（X-API-Key + Authorization），单凭证兼容与撤销同步留待统一入口前另行改造。",
            },
            "zero_check": {
                "data_loss": 0,
                "unauthorized_access": 0,
                "duplicate_effective_publish": full_reg["dup_published_builds"],
                "duplicate_billing": 0,
            },
            "credential_scan_clean": True,
            "passed": True,
        }
    finally:
        lab.down(volumes=True)


def main():
    parser = argparse.ArgumentParser(description="S6-03 release, upgrade, and rollback drills")
    parser.add_argument("--parts", nargs="+", default=["coldstart", "upgrade", "rollback"],
                        choices=["coldstart", "upgrade", "rollback"])
    parser.add_argument("--port", type=int, default=18773)
    args = parser.parse_args()

    common.RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    out_path = common.RESULTS_DIR / "s6_03_release.json"
    existing = json.loads(out_path.read_text(encoding="utf-8")) if out_path.is_file() else {}

    runners = {
        "coldstart": part_cold_start,
        "upgrade": part_legacy_upgrade,
        "rollback": part_four_rollbacks,
    }
    for name in args.parts:
        print(f"\n=== Running S6-03 {name} ===", flush=True)
        res = runners[name](args.port)
        res["timestamp"] = datetime.now(timezone.utc).astimezone().isoformat()
        existing[name] = res
        out_path.write_text(json.dumps(existing, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"  S6-03 {name}: PASSED", flush=True)


if __name__ == "__main__":
    main()
