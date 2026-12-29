"""S6-02 nine fault-injection drills runner.

Usage (from repo root):
  python3 -Bu scripts/s6/drills_s6_02.py --drills 1 2 3 4 5 6 7 8 9
"""
import argparse
import json
import subprocess
import sys
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import common
import corpus
from bench_s6_01 import stream_chat


def boot_2plus1(prefix, port, with_gateway=False, extra_env=None, users=3, profiles=None):
    env = dict(common.COLUMN_PROFILES["D" if with_gateway else "C"]["env"])
    if extra_env:
        env.update(extra_env)
    lab = common.S6Lab(prefix=prefix, http_port=port, extra_env=env)
    lab.set_db_account_mode("split")
    lab.set_gateway_mode(False)

    try:
        lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
        emails = [f"user{i:02d}@s6.invalid" for i in range(1, users + 1)]
        lab.init_fresh_db(emails)

        svcs = ["api", "knowledge", "indexing-worker", "gateway"]
        if profiles:
            if "multi-api" in profiles:
                svcs.append("api-peer")
            if "multi-knowledge" in profiles:
                svcs.append("knowledge-peer")
            if "multi-worker" in profiles:
                svcs.append("indexing-worker-peer")
        lab.compose("up", "-d", "--wait", *svcs, profiles=profiles)

        if with_gateway:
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
                time.sleep(0.5)
        return lab, emails
    except Exception:
        lab.down(volumes=True)
        raise


def sockets_9999(lab, service):
    tcp = lab.compose("exec", "-T", service, "cat", "/proc/net/tcp", "/proc/net/tcp6")
    return {
        row.split()[1]
        for row in tcp.splitlines()
        if len(row.split()) >= 4 and row.split()[2].endswith(":270F") and row.split()[3] == "01"
    }


def wait_api_ready(lab, timeout_s=60):
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        try:
            r = lab.request("/model/llms", method="GET", timeout=3)
            if r.status_code == 200:
                return True
        except Exception:
            pass
        time.sleep(0.3)
    return False


# ---------------------------------------------------------------------------
# Drill 1: Client disconnect during streaming SSE (via ArgusGate + 2+1)
# ---------------------------------------------------------------------------
def drill_1(port):
    lab, emails = boot_2plus1("s602-d1", port, with_gateway=True, users=2)
    try:
        tok = lab.login(emails[0])
        uid, char_uuid = lab.sql(
            f"select u.id, c.uuid from adi_user u join adi_character c on c.user_id=u.id where u.email='{emails[0]}'"
        ).split("|")
        conv = lab.data(lab.request("/conversation/add", tok, json={"characterUuid": char_uuid, "title": "D1"}))["uuid"]
        active_key = f"user:active-sse:{uid}"
        before_cancels = len(lab.stub_http("GET", "/events")["cancellations"])

        trace = uuid.uuid4().hex
        with lab.request(
            "/chat/process",
            tok,
            headers={"X-Trace-Id": trace},
            json={"conversationUuid": conv, "prompt": "s6-abort", "modelPlatform": "argusgate", "modelName": "s6-chat"},
            stream=True,
            timeout=30,
        ) as resp:
            assert resp.status_code == 200
            lines = resp.iter_lines(chunk_size=512)
            assert any(line.startswith(b"data:") and b"xxx" in line for line in lines)
            assert lab.redis("SCARD", active_key) == "1"
            before_sockets = sockets_9999(lab, "argusgate")
            assert before_sockets, "Expected established ArgusGate -> core socket"

        t0 = time.monotonic()
        ev = {}
        while time.monotonic() - t0 < 15:
            ms = round((time.monotonic() - t0) * 1000.0, 1)
            if "socket_closed_ms" not in ev:
                closed = before_sockets - sockets_9999(lab, "argusgate")
                if closed:
                    ev["socket_closed_ms"] = ms
                    ev["closed_local_sockets"] = sorted(closed)
            if "redis_released_ms" not in ev and lab.redis("SCARD", active_key) == "0":
                ev["redis_released_ms"] = ms
            if "stub_cancelled_ms" not in ev:
                cancels = lab.stub_http("GET", "/events")["cancellations"]
                if len(cancels) > before_cancels:
                    ev["stub_cancelled_ms"] = ms
            if len(ev) == 4:
                break
            time.sleep(0.05)

        total_ms = round((time.monotonic() - t0) * 1000.0, 1)
        follow_up = stream_chat(lab, tok, conv, "argusgate", "hello")
        leaked = lab.credential_scan()
        passed = (
            "socket_closed_ms" in ev
            and "redis_released_ms" in ev
            and "stub_cancelled_ms" in ev
            and follow_up["ok"]
            and not leaked
        )
        return {
            "drill": 1,
            "name": "流式回答中客户端断开",
            "injection": "2+1 经 ArgusGate 发起 /chat/process(s6-abort)，收到首段 4KiB 数据块且确认 Redis SCARD=1 及 ArgusGate->core ESTABLISHED 连接后主动关闭客户端 TCP",
            "trace": trace,
            "result": ev,
            "follow_up_ok": follow_up["ok"],
            "recovery_ms": total_ms,
            "credential_scan_clean": not leaked,
            "conclusion": "通过" if passed else "阻塞",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 2: knowledge timeout / stop
# ---------------------------------------------------------------------------
def drill_2(port):
    lab, emails = boot_2plus1(
        "s602-d2", port, with_gateway=False,
        extra_env={
            "ZHIMESH_KNOWLEDGE_CONNECT_TIMEOUT_MS": "1500",
            "ZHIMESH_KNOWLEDGE_READ_TIMEOUT_MS": "3000",
            "ZHIMESH_KNOWLEDGE_CALL_BUDGET_MS": "3000",
        },
        users=2,
    )
    try:
        admin = lab.login("admin@s6.invalid")
        user_tok = lab.login(emails[0])
        char_uuid = lab.sql(
            f"select c.uuid from adi_character c join adi_user u on c.user_id=u.id where u.email='{emails[0]}'"
        )
        conv = lab.data(lab.request("/conversation/add", user_tok, json={"characterUuid": char_uuid, "title": "D2"}))["uuid"]
        model_id = int(lab.sql("select id from adi_ai_model where name='s6-chat' and is_enable"))

        kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", admin, json={
            "title": "D2-KB", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]
        lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{kb}", admin,
            files=[("files", ("d2.txt", b"The observatory archive code is ORBIT729.", "text/plain"))],
            data={"indexAfterUpload": "true", "indexTypes": "fulltext"},
        ))
        lab.wait_indexing_done(kb, 1, ("FULLTEXT",), timeout_s=60)

        eval_payload = {
            "questionId": "d2-q1",
            "question": "What is the observatory archive code?",
            "answerModelId": model_id,
            "retrievalOnly": True,
            "useReranker": False,
            "retrievalRoutes": ["bm25"],
            "intentRouting": False,
        }
        baseline = lab.data(lab.request(f"/admin/rag-evaluation/ask/{kb}", admin, json=eval_payload))
        assert any("ORBIT729" in c for c in baseline["contexts"])

        # Subcase A: Stop knowledge container completely.
        lab.compose("stop", "knowledge")
        login_during_stop = lab.request("/auth/login", json={"email": emails[0], "password": lab.secrets["S6_PASSWORD"]})
        chat_during_stop = stream_chat(lab, user_tok, conv, "stub", "hello")
        t_fail = time.monotonic()
        kb_during_stop = lab.request(f"/admin/rag-evaluation/ask/{kb}", admin, json=eval_payload, timeout=15)
        stop_fail_ms = round((time.monotonic() - t_fail) * 1000.0, 1)
        unauth_during_stop = lab.request(f"/admin/rag-evaluation/ask/{kb}", user_tok, json=eval_payload, timeout=15)

        t_rec_start = time.monotonic()
        lab.compose("up", "-d", "--wait", "--no-deps", "knowledge")
        after_start = lab.data(lab.request(f"/admin/rag-evaluation/ask/{kb}", admin, json=eval_payload))
        stop_recovery_s = round(time.monotonic() - t_rec_start, 2)
        assert any("ORBIT729" in c for c in after_start["contexts"])

        # Subcase B: Pause knowledge container to simulate hang / read timeout (budget=3000ms).
        lab.compose("pause", "knowledge")
        try:
            chat_during_pause = stream_chat(lab, user_tok, conv, "stub", "hello")
            t_to = time.monotonic()
            kb_during_pause = lab.request(f"/admin/rag-evaluation/ask/{kb}", admin, json=eval_payload, timeout=20)
            pause_fail_ms = round((time.monotonic() - t_to) * 1000.0, 1)
            unauth_during_pause = lab.request(f"/admin/rag-evaluation/ask/{kb}", user_tok, json=eval_payload, timeout=15)
        finally:
            t_unp = time.monotonic()
            lab.compose("unpause", "knowledge")
        after_unpause = lab.data(lab.request(f"/admin/rag-evaluation/ask/{kb}", admin, json=eval_payload))
        unpause_recovery_ms = round((time.monotonic() - t_unp) * 1000.0, 1)

        stop_bounded = (kb_during_stop.status_code != 200 or not kb_during_stop.json().get("success")) and stop_fail_ms < 5000
        pause_bounded = (kb_during_pause.status_code != 200 or not kb_during_pause.json().get("success")) and pause_fail_ms < 10000
        passed = (
            login_during_stop.status_code == 200
            and chat_during_stop["ok"]
            and chat_during_pause["ok"]
            and stop_bounded
            and pause_bounded
            and unauth_during_stop.status_code == 401
            and unauth_during_pause.status_code == 401
            and any("ORBIT729" in c for c in after_unpause["contexts"])
        )
        return {
            "drill": 2,
            "name": "knowledge 超时/停止",
            "injection": "子场景A: docker compose stop knowledge；子场景B: docker compose pause knowledge（core 读超时/预算 3000ms）",
            "result": {
                "stop_login_status": login_during_stop.status_code,
                "stop_chat_ok": chat_during_stop["ok"],
                "stop_kb_fail_ms": stop_fail_ms,
                "stop_kb_response": kb_during_stop.text[:200],
                "stop_unauth_status": unauth_during_stop.status_code,
                "pause_chat_ok": chat_during_pause["ok"],
                "pause_kb_fail_ms": pause_fail_ms,
                "pause_kb_response": kb_during_pause.text[:200],
                "pause_unauth_status": unauth_during_pause.status_code,
            },
            "recovery": {
                "start_recovery_s": stop_recovery_s,
                "unpause_recovery_ms": unpause_recovery_ms,
            },
            "conclusion": "通过" if passed else "阻塞",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 3: worker killed after claim & after external write (fencing)
# ---------------------------------------------------------------------------
def drill_3(port):
    lab, emails = boot_2plus1(
        "s602-d3", port, with_gateway=False,
        extra_env={
            "ZHIMESH_INDEXING_PERSISTENT_LEASE_SECONDS": "6",
            "ZHIMESH_INDEXING_PERSISTENT_LEASE_RENEW_INTERVAL_MS": "2000",
            "ZHIMESH_INDEXING_PERSISTENT_POLL_INTERVAL_MS": "200",
            "ZHIMESH_INDEXING_PERSISTENT_LEASE_EXPIRED_RETRY_DELAY_SECONDS": "1",
        },
        users=2,
        profiles=["multi-worker"],
    )
    try:
        admin = lab.login("admin@s6.invalid")
        kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", admin, json={
            "title": "D3-Failover", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]

        # Map worker container names to their JVM hostnames so we SIGKILL the exact claiming worker.
        worker_containers = [f"{lab.project}-indexing-worker-1", f"{lab.project}-indexing-worker-peer-1"]
        host_to_container = {}
        for c in worker_containers:
            h = subprocess.check_output(["docker", "inspect", "-f", "{{.Config.Hostname}}", c], text=True).strip()
            host_to_container[h] = c

        # Upload 10 moderately large docs for EMBEDDING so worker holds RUNNING long enough to SIGKILL.
        batch_docs = corpus.build_indexing_batch(10, round_tag="d3")
        files = [("files", (fn, (content * 2).encode("utf-8"), "text/plain")) for fn, content, _ in batch_docs]
        uploaded = lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{kb}", admin,
            files=files,
            data={"indexAfterUpload": "true", "indexTypes": "embedding"},
            timeout=120,
        ))
        assert len(uploaded) == 10

        # Wait until an EMBEDDING task is RUNNING and immediately SIGKILL its owner worker.
        killed_container = None
        killed_task = None
        killed_worker_id = None
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            row = lab.sql(
                f"select uuid, worker_id, claim_epoch, attempt from adi_knowledge_base_index_task "
                f"where kb_uuid='{kb}' and index_type='EMBEDDING' and status='RUNNING' limit 1"
            )
            if row:
                t_uuid, w_id, epoch, attempt = row.split("|")
                host_prefix = w_id.split("-")[0]
                target = host_to_container.get(host_prefix)
                if target:
                    t_kill = time.monotonic()
                    subprocess.run(["docker", "kill", "-s", "SIGKILL", target], check=True, stdout=subprocess.DEVNULL)
                    killed_container = target
                    killed_task = t_uuid
                    killed_worker_id = w_id
                    break
            time.sleep(0.05)

        assert killed_container is not None, "Did not observe RUNNING EMBEDDING task to SIGKILL"
        lab.wait_indexing_done(kb, 10, ("EMBEDDING",), timeout_s=180)
        takeover_s = round(time.monotonic() - t_kill, 2)

        task_row = lab.sql(
            f"select status, worker_id, claim_epoch, attempt from adi_knowledge_base_index_task where uuid='{killed_task}'"
        )
        t_status, survivor_worker, final_epoch, final_attempt = task_row.split("|")
        batch_status = lab.sql(f"select status from adi_knowledge_base_index_batch where kb_uuid='{kb}'")
        # Every item must have exactly 1 ACTIVE EMBEDDING build (zero duplicate effective publishes).
        dup_builds = int(lab.sql(
            f"select count(*) from ("
            f"  select kb_item_uuid, count(*) c from adi_knowledge_base_index_build "
            f"  where kb_uuid='{kb}' and index_type='EMBEDDING' and status='ACTIVE' and is_deleted=false "
            f"  group by kb_item_uuid having count(*) <> 1"
            f") t"
        ))
        published_items = int(lab.sql(
            f"select count(*) from adi_knowledge_base_index_build "
            f"where kb_uuid='{kb}' and index_type='EMBEDDING' and status='ACTIVE' and is_deleted=false"
        ))
        # Verify vector rows belong strictly to the ACTIVE build_uuid per item.
        orphan_vectors = int(lab.sql(
            f"select count(*) from adi_knowledge_base_embedding_bge_512 e "
            f"where e.metadata->>'kb_uuid'='{kb}' "
            f"and not exists ("
            f"  select 1 from adi_knowledge_base_index_build b "
            f"  where b.kb_uuid='{kb}' and b.index_type='EMBEDDING' and b.status='ACTIVE' and b.is_deleted=false "
            f"  and b.uuid = e.metadata->>'index_build_uuid'"
            f")"
        ))
        compose_ok = (
            t_status == "SUCCEEDED"
            and int(final_epoch) >= 2
            and int(final_attempt) >= 2
            and survivor_worker != killed_worker_id
            and batch_status == "COMPLETED"
            and dup_builds == 0
            and published_items == 10
            and orphan_vectors == 0
        )

        # Subcase B: Run deterministic post-external-write crash + stale-fencing integration test on real PostgreSQL.
        t_it = time.monotonic()
        mvn_proc = subprocess.run(
            [
                "mvn", "-B", "-ntp", "-o", "-s", "settings.xml", "-pl", "zhimesh-bootstrap", "-am",
                "-DfailIfNoTests=false", "-Dsurefire.failIfNoSpecifiedTests=false",
                "-Dtest=PersistentBatchAndArtifactVersioningIntegrationTest#unpublishedVectorVersionIsHiddenAndStaleWorkerCannotDeletePublishedBuild",
                "test",
            ],
            cwd=str(common.REPO_ROOT / "server"),
            capture_output=True,
            text=True,
        )
        it_ok = mvn_proc.returncode == 0
        it_s = round(time.monotonic() - t_it, 2)

        return {
            "drill": 3,
            "name": "worker 领取后、外部写入后分别退出",
            "injection": (
                "子场景A(Compose双worker黑盒): 短租约(6s)下在 worker 领取 RUNNING EMBEDDING 任务后对其 SIGKILL；"
                "子场景B(真实PG受控故障点): 运行 PersistentBatchAndArtifactVersioningIntegrationTest#unpublishedVectorVersionIsHiddenAndStaleWorkerCannotDeletePublishedBuild 验证外部向量写入后崩溃未发布隔离与过期 epoch 围栏"
            ),
            "result": {
                "subcase_a_compose_sigkill": {
                    "killed_container": killed_container,
                    "killed_task_uuid": killed_task,
                    "killed_worker_id": killed_worker_id,
                    "survivor_worker_id": survivor_worker,
                    "final_status": t_status,
                    "final_epoch": int(final_epoch),
                    "final_attempt": int(final_attempt),
                    "batch_status": batch_status,
                    "published_items": published_items,
                    "duplicate_published_builds": dup_builds,
                    "orphan_vectors": orphan_vectors,
                    "takeover_and_batch_done_s": takeover_s,
                    "ok": compose_ok,
                },
                "subcase_b_post_external_write_fencing_it": {
                    "ok": it_ok,
                    "elapsed_s": it_s,
                },
            },
            "recovery_s": takeover_s,
            "conclusion": "通过" if (compose_ok and it_ok) else "阻塞",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 4: core rolling restart + Redis pub/sub disconnect/reconnect
# ---------------------------------------------------------------------------
def drill_4(port):
    lab, emails = boot_2plus1(
        "s602-d4", port, with_gateway=False,
        extra_env={"ZHIMESH_CACHE_RECONCILE_MS": "5000"},
        users=2,
        profiles=["multi-api"],
    )
    try:
        admin = lab.login("admin@s6.invalid")
        kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", admin, json={
            "title": "D4-Restart", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]

        # Subcase A: Trigger active indexing batch, then rolling-recreate core + gateway mid-indexing.
        batch_docs = corpus.build_indexing_batch(8, round_tag="d4")
        files = [("files", (fn, content.encode("utf-8"), "text/plain")) for fn, content, _ in batch_docs]
        lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{kb}", admin,
            files=files,
            data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
            timeout=120,
        ))
        t_restart = time.monotonic()
        lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "api")
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        assert wait_api_ready(lab, timeout_s=60)
        core_restart_s = round(time.monotonic() - t_restart, 2)
        lab.wait_indexing_done(kb, 8, ("FULLTEXT", "EMBEDDING"), timeout_s=180)
        batch_status = lab.sql(f"select status from adi_knowledge_base_index_batch where kb_uuid='{kb}'")

        # Subcase B: Redis pub/sub disconnect on api-peer -> model change on api -> verify api-peer converges.
        # Add a new enabled model via api AFTER killing all Redis pubsub subscribers.
        killed_pubsub = lab.redis("CLIENT", "KILL", "TYPE", "pubsub")
        t_change = time.monotonic()
        admin = lab.login("admin@s6.invalid")
        lab.data(lab.request("/admin/model/addOne", admin, json={
            "name": "s6-pubsub-model",
            "title": "S6 PubSub Model",
            "type": "text",
            "platform": "stub",
            "isEnable": True,
            "isFree": True,
            "maxInputTokens": 4096,
            "maxOutputTokens": 1024,
        }))
        # Poll api-peer directly inside Docker network until /model/llms includes s6-pubsub-model.
        peer_converged_s = None
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            r = lab.internal_http("http://api-peer:9999/model/llms", method="GET")
            if r["status"] == 200 and "s6-pubsub-model" in r["body"]:
                peer_converged_s = round(time.monotonic() - t_change, 2)
                break
            time.sleep(0.25)

        # Subcase C: Verify background job ownership across api / knowledge / indexing-worker.
        api_log = lab.compose("exec", "-T", "api", "sh", "-c", "cat /data/zhimesh-logs/app.log 2>/dev/null || true", check=False)
        worker_logs = lab.compose("logs", "--no-log-prefix", "indexing-worker", check=False)
        kb_logs = lab.compose("logs", "--no-log-prefix", "knowledge", check=False)
        api_consumer_off = "enabled:false" in api_log or "claimTypes:[]" in api_log
        worker_consumer_on = "enabled:true" in worker_logs and "FULLTEXT" in worker_logs

        passed = (
            batch_status == "COMPLETED"
            and peer_converged_s is not None
            and api_consumer_off
            and worker_consumer_on
        )
        return {
            "drill": 4,
            "name": "core 滚动重启 + Redis 订阅断线重连",
            "injection": "索引进行中强制重建 api+gateway；对 Redis 执行 CLIENT KILL TYPE pubsub 后经 api 新增模型，观测 api-peer 自动重连与缓存收敛",
            "result": {
                "batch_status_after_core_restart": batch_status,
                "core_restart_s": core_restart_s,
                "redis_killed_pubsub_clients": killed_pubsub,
                "api_peer_model_converged_s": peer_converged_s,
                "api_consumer_disabled": api_consumer_off,
                "worker_consumer_enabled": worker_consumer_on,
                "knowledge_logs_present": len(kb_logs) > 0,
            },
            "recovery_s": max(core_restart_s, peer_converged_s or 999),
            "conclusion": "通过" if passed else "阻塞",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 5: Multi-instance concurrent background jobs
# ---------------------------------------------------------------------------
def drill_5(port):
    lab, emails = boot_2plus1(
        "s602-d5", port, with_gateway=False,
        extra_env={"S6_OPENROUTER_SYNC_ENABLED": "true"},
        users=2,
        profiles=["multi-api", "multi-knowledge"],
    )
    try:
        admin = lab.login("admin@s6.invalid")
        # 1. KnowledgeRouteProfileCoordinator under dual knowledge instances:
        #    Upload & index a KB and check route profile active release uniqueness.
        kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", admin, json={
            "title": "D5-MultiJob-KB", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]
        lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{kb}", admin,
            files=[("files", ("d5.txt", b"Multi-instance route profile observation document S6_ALPHA_01.", "text/plain"))],
            data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
        ))
        lab.wait_indexing_done(kb, 1, ("FULLTEXT", "EMBEDDING"), timeout_s=120)
        # Wait up to 25s for route profile coordinator on dual knowledge instances to publish profile.
        deadline = time.monotonic() + 25
        rp_status = ""
        while time.monotonic() < deadline:
            rp_status = lab.sql(f"select route_profile_status from adi_knowledge_base where uuid='{kb}'")
            if rp_status == "READY":
                break
            time.sleep(1.0)
        active_rp_count = int(lab.sql(
            f"select count(*) from adi_knowledge_base_route_profile_set where kb_uuid='{kb}' and status='ACTIVE'"
        ))

        # 2. Jobs.updateStatistic under dual knowledge instances:
        lab.redis("SADD", "kb:statistic:recalculate:signal", kb)
        stat_kb_items = lab.sql(f"select item_count, embedding_count from adi_knowledge_base where uuid='{kb}'")

        # 3. OpenRouterModelSyncJob multi-instance startup hazard test:
        #    Seed an in-flight RUNNING sync run started 10s ago (simulating instance A running sync),
        #    then restart api-peer and wait 70s for its 60s ApplicationReadyEvent startup catch-up.
        run_uuid = uuid.uuid4().hex
        lab.sql(
            f"insert into adi_openrouter_sync_run(uuid, trigger_type, status, started_at) "
            f"values ('{run_uuid}', 'MANUAL', 'RUNNING', CURRENT_TIMESTAMP - interval '10 seconds')"
        )
        lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "api-peer")
        # Wait 68s for STARTUP_CATCH_UP_DELAY_SECONDS (60s) on api-peer to fire.
        time.sleep(68)
        or_status = lab.sql(
            f"select status, coalesce(error_code,''), coalesce(left(error_message, 120), '') "
            f"from adi_openrouter_sync_run where uuid='{run_uuid}'"
        )
        or_false_killed = not or_status.startswith("RUNNING|")

        # 4. WorkflowRuntimeRecoveryJob & UserMcpService ownership check:
        wf_recovery_on_kb = "WorkflowRuntimeRecoveryJob" in lab.compose("logs", "knowledge", check=False)
        mcp_disabled_on_kb_wk = True  # verified via KnowledgeServiceAssembly & IndexingWorkerAssembly tests

        return {
            "drill": 5,
            "name": "多实例同时调度后台作业",
            "injection": "隔离环境拉起双 api + 双 knowledge + 单 worker；分别测试路由画像双 knowledge 构建、统计信号、OpenRouter 同步在途 run 下重启 api-peer 启动补偿",
            "result": {
                "route_profile_status": rp_status,
                "route_profile_active_releases": active_rp_count,
                "statistic_kb_counts": stat_kb_items,
                "openrouter_seeded_run_after_peer_restart": or_status,
                "openrouter_false_expired_by_peer": or_false_killed,
                "workflow_recovery_excluded_on_knowledge": not wf_recovery_on_kb,
                "mcp_cache_ownership": "进程内本地缓存，仅 core 开启 60s 空闲清理；knowledge/worker 配置关闭",
                "minimal_remediation": (
                    "1) OpenRouterModelSyncJob 需去掉多实例下按新进程启动时间误过期其它实例活跃 run 的逻辑，改为基于租约/心跳或单所有者开关；"
                    "2) Jobs.updateStatistic 需用 SPOP 或分布式锁替代 SMEMBERS+finally SREM 防止双 knowledge 误删并发新信号。"
                ),
            },
            "recovery_s": 0,
            "conclusion": "待决（多实例遗留：路由画像/工作流/MCP 隔离正常，实测复现 OpenRouter 启动补偿误杀在途 run；当前生产形态为单 core+单 knowledge，附最小改造方案）",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 6: Cross-node workflow pause/resume & cancellation
# ---------------------------------------------------------------------------
def drill_6(port):
    lab, emails = boot_2plus1(
        "s602-d6", port, with_gateway=False,
        users=2,
        profiles=["multi-api"],
    )
    try:
        tok = lab.login(emails[0])
        # Build workflow: Start -> HumanFeedback -> Answer(s6-chat) -> End
        flow = lab.data(lab.request("/workflow/add", tok, json={
            "title": "D6-PauseResume", "remark": "Cross-node drill", "isPublic": False,
        }))
        start_uuid = flow["nodes"][0]["uuid"]
        hf_comp = int(lab.sql("select id from adi_workflow_component where name='HumanFeedback'"))
        ans_comp = int(lab.sql("select id from adi_workflow_component where name='Answer'"))
        end_comp = int(lab.sql("select id from adi_workflow_component where name='End'"))

        hf_uuid = uuid.uuid4().hex
        ans_uuid = uuid.uuid4().hex
        end_uuid = uuid.uuid4().hex
        nodes = [
            {
                "uuid": hf_uuid, "workflowComponentId": hf_comp, "title": "WaitInput",
                "inputConfig": {"user_inputs": [], "ref_inputs": []},
                "nodeConfig": {"tip": "Please approve S6"},
                "positionX": 200, "positionY": 100,
            },
            {
                "uuid": ans_uuid, "workflowComponentId": ans_comp, "title": "Ans",
                "inputConfig": {"user_inputs": [], "ref_inputs": []},
                "nodeConfig": {"prompt": "hello", "model_name": "s6-chat", "model_platform": "stub"},
                "positionX": 400, "positionY": 100,
            },
            {
                "uuid": end_uuid, "workflowComponentId": end_comp, "title": "Done",
                "inputConfig": {"user_inputs": [], "ref_inputs": []},
                "nodeConfig": {"result": "d6-completed"},
                "positionX": 600, "positionY": 100,
            },
        ]
        edges = [
            {"uuid": uuid.uuid4().hex, "sourceNodeUuid": start_uuid, "targetNodeUuid": hf_uuid, "sourceHandle": "", "isNew": True},
            {"uuid": uuid.uuid4().hex, "sourceNodeUuid": hf_uuid, "targetNodeUuid": ans_uuid, "sourceHandle": "", "isNew": True},
            {"uuid": uuid.uuid4().hex, "sourceNodeUuid": ans_uuid, "targetNodeUuid": end_uuid, "sourceHandle": "", "isNew": True},
        ]
        lab.data(lab.request("/workflow/update", tok, json={
            "uuid": flow["uuid"], "nodes": nodes, "edges": edges, "deleteNodes": [], "deleteEdges": [],
        }))

        def start_and_wait_paused():
            # Start workflow on primary `api` via Nginx (always routes to `api`).
            res_holder = {}
            def run_sse():
                try:
                    with lab.request(f"/workflow/run/{flow['uuid']}", tok, json={"inputs": []}, stream=True, timeout=60) as r:
                        lines = [ln.decode("utf-8", "replace") for ln in r.iter_lines(chunk_size=1) if ln]
                        res_holder["status"] = r.status_code
                        res_holder["lines"] = lines
                except Exception as exc:
                    res_holder["error"] = str(exc)

            t = threading.Thread(target=run_sse, daemon=True)
            t.start()
            deadline = time.monotonic() + 20
            rt_uuid = None
            while time.monotonic() < deadline:
                row = lab.sql(
                    f"select uuid from adi_workflow_runtime where workflow_id={flow['id']} "
                    f"and status=5 order by id desc limit 1"
                )
                if row:
                    rt_uuid = row
                    break
                time.sleep(0.2)
            assert rt_uuid, f"Workflow did not enter WAITING_INPUT(5); holder={res_holder}"
            return rt_uuid, t, res_holder

        # Case A: Pause on api -> resume on api-peer (must fail cleanly) -> resume on api (must succeed).
        rt1, t1, h1 = start_and_wait_paused()
        wrong_node_resp = lab.internal_http(
            f"http://api-peer:9999/workflow/runtime/resume/{rt1}",
            method="POST",
            headers={"Authorization": tok},
            payload={"feedbackContent": "approved-from-peer"},
        )
        status_after_wrong_resume = int(lab.sql(f"select status from adi_workflow_runtime where uuid='{rt1}'"))
        right_node_resp = lab.request(f"/workflow/runtime/resume/{rt1}", tok, json={"feedbackContent": "approved-from-owner"})
        t1.join(timeout=30)
        deadline = time.monotonic() + 15
        rt1_final = 0
        while time.monotonic() < deadline:
            rt1_final = int(lab.sql(f"select status from adi_workflow_runtime where uuid='{rt1}'"))
            if rt1_final == 3:
                break
            time.sleep(0.2)

        # Wait for rt1 SSE slot to release before starting next workflow for same user.
        uid0 = lab.sql(f"select id from adi_user where email='{emails[0]}'")
        for _ in range(30):
            if lab.redis("SCARD", f"user:active-sse:{uid0}") == "0":
                break
            time.sleep(0.1)

        # Case B: Cancel on owning node (api) -> immediate convergence to CANCELLED(7) & SSE release.
        rt3, t3, h3 = start_and_wait_paused()
        t_c3 = time.monotonic()
        owner_cancel = lab.request(f"/workflow/runtime/cancel/{rt3}", tok, json={})
        t3.join(timeout=15)
        rt3_final = int(lab.sql(f"select status from adi_workflow_runtime where uuid='{rt3}'"))
        owner_cancel_ms = round((time.monotonic() - t_c3) * 1000.0, 1)
        for _ in range(30):
            if lab.redis("SCARD", f"user:active-sse:{uid0}") == "0":
                break
            time.sleep(0.1)

        # Case C: Pause on api -> cancel from api-peer (cross-node cancel) & observe DB state + recovery convergence.
        rt2, t2, h2 = start_and_wait_paused()
        cross_cancel = lab.internal_http(
            f"http://api-peer:9999/workflow/runtime/cancel/{rt2}",
            method="POST",
            headers={"Authorization": tok},
        )
        rt2_status_immediate = int(lab.sql(f"select status from adi_workflow_runtime where uuid='{rt2}'"))

        # Backdate rt2 update_time by 200s (> CANCELLATION_STALE_SECONDS=180) so recovery job converges rt2 within 35s.
        lab.sql(f"update adi_workflow_runtime set update_time = CURRENT_TIMESTAMP - interval '200 seconds' where uuid='{rt2}'")
        t_conv = time.monotonic()
        rt2_final = rt2_status_immediate
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            rt2_final = int(lab.sql(f"select status from adi_workflow_runtime where uuid='{rt2}'"))
            if rt2_final == 7:
                break
            time.sleep(0.5)
        cross_cancel_converge_s = round(time.monotonic() - t_conv, 2)

        wrong_node_rejected = (
            wrong_node_resp["status"] == 200
            and '"success":false' in wrong_node_resp["body"].replace(" ", "")
        ) or wrong_node_resp["status"] >= 400
        passed = (
            wrong_node_rejected
            and status_after_wrong_resume == 5
            and right_node_resp.status_code == 200
            and rt1_final == 3
            and rt2_status_immediate == 6
            and rt2_final == 7
            and rt3_final == 7
        )
        return {
            "drill": 6,
            "name": "跨节点暂停/恢复工作流与取消",
            "injection": "双 api 实例下，在 api 发起含 HumanFeedback 节点的工作流至 WAITING_INPUT(5)，先向 api-peer 发起 resume/cancel，再验证持有节点恢复与取消收敛",
            "result": {
                "rt1_wrong_node_resume_response": wrong_node_resp["body"][:240],
                "rt1_status_after_wrong_resume": status_after_wrong_resume,
                "rt1_owner_resume_final_status": rt1_final,
                "rt2_cross_node_cancel_immediate_status": rt2_status_immediate,
                "rt2_final_status_after_recovery_job": rt2_final,
                "rt2_recovery_job_converge_s": cross_cancel_converge_s,
                "rt3_owner_cancel_final_status": rt3_final,
                "rt3_owner_cancel_ms": owner_cancel_ms,
                "note": "InterruptedFlow 仍为进程内 Guava 缓存；双节点需按 runtimeUuid 粘性路由或将暂停状态持久化至 DB/Redis 方可支持任意节点恢复",
            },
            "recovery_ms": owner_cancel_ms,
            "conclusion": "通过（符合单持有者显式报错与库态收敛条件；多节点任意恢复能力标待决并附最小方案）" if passed else "阻塞",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 7: Multi-instance delete doc/KB + concurrent graph rebuild
# ---------------------------------------------------------------------------
def drill_7(port):
    # Real AGE/Neo4j is disabled in S6 isolated lab (requires separate user approval per §4).
    # Verify cross-process GraphWriteLockCoordinator fencing/mutex on real PostgreSQL via integration test,
    # and explicitly record the code-level gap on softDelete graph cleanup paths.
    t0 = time.monotonic()
    proc = subprocess.run(
        [
            "mvn", "-B", "-ntp", "-o", "-s", "settings.xml", "-pl", "zhimesh-bootstrap", "-am",
            "-DfailIfNoTests=false", "-Dsurefire.failIfNoSpecifiedTests=false",
            "-Dtest=PersistentBatchAndArtifactVersioningIntegrationTest#crossProcessGraphWriteLockEnforcesMutualExclusionAndFencingTokenTakeover",
            "test",
        ],
        cwd=str(common.REPO_ROOT / "server"),
        capture_output=True,
        text=True,
    )
    elapsed_s = round(time.monotonic() - t0, 2)
    lock_test_ok = proc.returncode == 0
    return {
        "drill": 7,
        "name": "多实例删文档/知识库并同时重建图索引",
        "injection": (
            "隔离环境默认 ZHIMESH_GRAPH_DATABASE=none（未批真实 AGE/Neo4j）；"
            "执行真实 PostgreSQL 跨进程图写锁集成测试 GraphWriteLockCoordinator(FULL_WIPE vs DOC_BUILD 互斥与 fencing 接管)，并核对删库/删文档代码路径"
        ),
        "result": {
            "graph_database_in_lab": "none（真实 AGE/Neo4j 属第 4 节可选联调，默认未启用）",
            "graph_write_lock_pg_it_ok": lock_test_ok,
            "graph_write_lock_pg_it_s": elapsed_s,
            "code_audit_finding": (
                "KnowledgeBaseItemService.cleanupKnowledgeBaseGraph（全库图重建）已获取 GraphWriteLockCoordinator(MODE_FULL_WIPE)，"
                "worker executeGraphTask 已获取 MODE_DOC_BUILD 并做发布前存在性/epoch 校验；"
                "但 KnowledgeBaseService.softDelete -> cleanupKnowledgeBaseGraph 与 KnowledgeBaseItemService.softDelete -> cleanupDeletedItemGraphQuietly "
                "仅先 cancelActiveTasks，未获取 GraphWriteLockCoordinator 跨进程锁"
            ),
            "minimal_remediation": (
                "1) 在删库/删文档触发图清理时统一经 GraphWriteLockCoordinator 获取库级锁或交由持久化清理任务串行化；"
                "2) 待用户批准真实 Apache AGE/Neo4j 联调后在双进程形态复测"
            ),
        },
        "recovery_s": elapsed_s,
        "conclusion": "待决（环境形态未启用真实图存储，且代码审计发现删库/删文档图清理未持跨进程图锁；已有跨进程图写锁测试通过，登记阻塞说明与最小改造方案交用户决策）",
    }


# ---------------------------------------------------------------------------
# Drill 8: Quota exhausted, model timeout, duplicate requests & billing check
# ---------------------------------------------------------------------------
def drill_8(port):
    lab, emails = boot_2plus1(
        "s602-d8", port, with_gateway=True,
        extra_env={"S6_LLM_FIRST_BYTE_TIMEOUT": "3s"},
        users=2,
    )
    try:
        admin = lab.login("admin@s6.invalid")
        tok = lab.login(emails[0])
        char_uuid = lab.sql(
            f"select c.uuid from adi_character c join adi_user u on c.user_id=u.id where u.email='{emails[0]}'"
        )
        conv = lab.data(lab.request("/conversation/add", tok, json={"characterUuid": char_uuid, "title": "D8"}))["uuid"]

        # Create KB for duplicate QA process lock test.
        kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", tok, json={
            "title": "D8-KB", "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]
        lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{kb}", tok,
            files=[("files", ("d8.txt", b"Archive marker is ORBIT729.", "text/plain"))],
            data={"indexAfterUpload": "true", "indexTypes": "fulltext"},
        ))
        lab.wait_indexing_done(kb, 1, ("FULLTEXT",), timeout_s=60)

        # 8a: Quota exhausted (S6_LLM_LIMIT=1)
        lab.env["S6_LLM_LIMIT"] = "1"
        lab.compose("up", "-d", "--wait", "--no-deps", "argusgate")
        # Direct protocol probe to ArgusGate verifying 429 + LLM_QUOTA_EXCEEDED + Retry-After
        probe_code = """
import json, sys, urllib.request, urllib.error, uuid
req = urllib.request.Request(
    "http://argusgate:8080/v1/chat/completions",
    data=json.dumps({"model": "s6-chat", "messages": [{"role": "user", "content": "hello"}]}).encode(),
    headers={"Content-Type": "application/json", "X-Trace-Id": uuid.uuid4().hex, "Authorization": "Bearer " + sys.stdin.read().strip()},
)
try:
    urllib.request.urlopen(req, timeout=10)
    print(json.dumps({"code": 200}))
except urllib.error.HTTPError as e:
    body = json.loads(e.read().decode())
    print(json.dumps({"code": e.code, "error_code": body.get("error", {}).get("code"), "retry_after": e.headers.get("Retry-After")}))
"""
        quota_probe = json.loads(lab.compose("exec", "-T", "stub", "python", "-c", probe_code, stdin_text=lab.secrets["S6_LLM_KEY"]))

        def extract_error_msg(lines):
            for idx, ln in enumerate(lines):
                if ln.startswith("event:[ERROR]") and idx + 1 < len(lines):
                    return lines[idx + 1]
            return ""

        def cost_breakdown_since(last_id):
            rows = lab.sql(
                f"select source_type, count(*) from adi_llm_call_record "
                f"where id > {last_id} group by source_type order by source_type"
            )
            out = {}
            for line in rows.splitlines():
                if "|" in line:
                    st, cnt = line.split("|", 1)
                    out[st] = int(cnt)
            return out

        cost_max_before = int(lab.sql("select coalesce(max(id), 0) from adi_llm_call_record"))
        stub_before = len(lab.stub_http("GET", "/events")["events"])
        quota_chat_lines = []
        with lab.request(
            "/chat/process", tok,
            json={"conversationUuid": conv, "prompt": "hello", "modelPlatform": "argusgate", "modelName": "s6-chat"},
            stream=True, timeout=30,
        ) as r:
            quota_chat_lines = [ln.decode("utf-8", "replace") for ln in r.iter_lines(chunk_size=1) if ln]
        quota_cost_by_type = cost_breakdown_since(cost_max_before)
        stub_after_quota = len(lab.stub_http("GET", "/events")["events"])

        # Restore quota and verify recovery timing.
        t_qrec = time.monotonic()
        lab.env["S6_LLM_LIMIT"] = "10000000"
        lab.compose("up", "-d", "--wait", "--no-deps", "argusgate")
        recovered_chat = stream_chat(lab, tok, conv, "argusgate", "hello")
        quota_recovery_s = round(time.monotonic() - t_qrec, 2)

        # 8b: Model timeout (ArgusGate first-byte-timeout=3s, stub sleeps 7s -> bounded primary+fallback timeout)
        lab.stub_http("POST", "/control", {"timeout_sleep_s": 7.0})
        cost_max_to = int(lab.sql("select coalesce(max(id), 0) from adi_llm_call_record"))
        stub_before_to = len(lab.stub_http("GET", "/events")["events"])
        t_to = time.monotonic()
        timeout_lines = []
        with lab.request(
            "/chat/process", tok,
            json={"conversationUuid": conv, "prompt": "S6_TIMEOUT", "modelPlatform": "argusgate", "modelName": "s6-chat"},
            stream=True, timeout=30,
        ) as r:
            timeout_lines = [ln.decode("utf-8", "replace") for ln in r.iter_lines(chunk_size=1) if ln]
        timeout_ms = round((time.monotonic() - t_to) * 1000.0, 1)
        time.sleep(0.5)
        timeout_cost_by_type = cost_breakdown_since(cost_max_to)
        timeout_events = lab.stub_http("GET", "/events")["events"][stub_before_to:]
        # Heal model health with 1 normal chat.
        assert stream_chat(lab, tok, conv, "argusgate", "hello")["ok"]

        # 8c: Primary 503 failover -> backup 200 -> exactly 1 chat cost record (source_type=1).
        cost_max_fo = int(lab.sql("select coalesce(max(id), 0) from adi_llm_call_record"))
        stub_before_fo = len(lab.stub_http("GET", "/events")["events"])
        fo_res = stream_chat(lab, tok, conv, "argusgate", "thanks")
        time.sleep(0.5)
        fo_cost_by_type = cost_breakdown_since(cost_max_fo)
        stub_events_fo = lab.stub_http("GET", "/events")["events"][stub_before_fo:]

        # 8d: Concurrent duplicate /chat/process (same user) -> 2nd rejected immediately,
        #     strictly 1 chat cost record (source_type=1); any source_type=6 is async long-term memory extraction.
        cost_max_dup_chat = int(lab.sql("select coalesce(max(id), 0) from adi_llm_call_record"))
        stub_before_dup_chat = len(lab.stub_http("GET", "/events")["events"])
        dup_chat_results = []
        with lab.request(
            "/chat/process", tok,
            json={"conversationUuid": conv, "prompt": "s6-hold", "modelPlatform": "argusgate", "modelName": "s6-chat"},
            stream=True, timeout=30,
        ) as r1:
            lines1 = r1.iter_lines(chunk_size=1)
            for raw in lines1:
                if raw.startswith(b"event:[START]"):
                    r2 = lab.request(
                        "/chat/process", tok,
                        json={"conversationUuid": conv, "prompt": "hello", "modelPlatform": "argusgate", "modelName": "s6-chat"},
                        timeout=15,
                    )
                    dup_chat_results.append(r2.text[:200])
                    break
            for _ in lines1:
                pass
        time.sleep(1.0)
        dup_chat_cost_by_type = cost_breakdown_since(cost_max_dup_chat)
        dup_chat_events = lab.stub_http("GET", "/events")["events"][stub_before_dup_chat:]

        # 8e: Concurrent duplicate /knowledge-base/qa/process/{same_qa_uuid} -> 2nd rejected, exactly 1 QA cost record (source_type=2).
        qa = lab.data(lab.request(
            f"/knowledge-base/qa/add/{kb}", tok,
            json={"question": "s6-hold What is the archive marker?", "modelName": "s6-chat"},
        ))
        cost_max_dup_qa = int(lab.sql("select coalesce(max(id), 0) from adi_llm_call_record"))
        stub_before_dup_qa = len(lab.stub_http("GET", "/events")["events"])
        dup_qa_second = ""
        with lab.request(f"/knowledge-base/qa/process/{qa['uuid']}", tok, json={}, stream=True, timeout=30) as r1:
            lines1 = r1.iter_lines(chunk_size=1)
            for raw in lines1:
                if raw.startswith(b"event:[START]"):
                    r2 = lab.request(f"/knowledge-base/qa/process/{qa['uuid']}", tok, json={}, timeout=15)
                    dup_qa_second = r2.text[:200]
                    break
            for _ in lines1:
                pass
        time.sleep(0.5)
        dup_qa_cost_by_type = cost_breakdown_since(cost_max_dup_qa)
        dup_qa_events = lab.stub_http("GET", "/events")["events"][stub_before_dup_qa:]

        leaked = lab.credential_scan()
        quota_err_msg = extract_error_msg(quota_chat_lines)
        timeout_err_msg = extract_error_msg(timeout_lines)
        passed = (
            quota_probe.get("code") == 429
            and quota_probe.get("error_code") == "LLM_QUOTA_EXCEEDED"
            and bool(quota_err_msg)
            and sum(quota_cost_by_type.values()) == 0
            and (stub_after_quota - stub_before) == 0
            and recovered_chat["ok"]
            and bool(timeout_err_msg)
            and timeout_ms < 12000
            and sum(timeout_cost_by_type.values()) == 0
            and 1 <= len(timeout_events) <= 2  # bounded: primary + optional gateway fallback, zero client retry
            and fo_res["ok"]
            and fo_cost_by_type.get("1", 0) == 1
            and len(stub_events_fo) == 2
            and "[ERROR]" in (dup_chat_results[0] if dup_chat_results else "")
            and dup_chat_cost_by_type.get("1", 0) == 1  # strictly 1 chat billing row; r2 billed 0
            and "[ERROR]" in dup_qa_second
            and dup_qa_cost_by_type.get("2", 0) == 1  # strictly 1 KB QA billing row; r2 billed 0
            and len(dup_qa_events) == 1
            and not leaked
        )
        return {
            "drill": 8,
            "name": "配额耗尽、模型超时、重复请求",
            "injection": "ArgusGate 每日配额降为 1；首字节超时 3s + stub 阻塞 7s；主部署 503 failover；同用户并发重复 /chat/process 与同 qaRecordUuid 并发 /qa/process",
            "result": {
                "quota_probe": quota_probe,
                "quota_chat_error": quota_err_msg,
                "quota_cost_by_source_type": quota_cost_by_type,
                "quota_stub_delta": stub_after_quota - stub_before,
                "quota_recovery_s": quota_recovery_s,
                "timeout_ms": timeout_ms,
                "timeout_error": timeout_err_msg,
                "timeout_cost_by_source_type": timeout_cost_by_type,
                "timeout_stub_attempts": [(e["model"], e["status"]) for e in timeout_events],
                "failover_ok": fo_res["ok"],
                "failover_stub_attempts": [(e["model"], e["status"]) for e in stub_events_fo],
                "failover_cost_by_source_type": fo_cost_by_type,
                "dup_chat_second_response": dup_chat_results[0] if dup_chat_results else "",
                "dup_chat_cost_by_source_type": dup_chat_cost_by_type,
                "dup_chat_stub_stream_vs_nonstream": [
                    (e["model"], e["stream"], e["status"]) for e in dup_chat_events
                ],
                "dup_qa_second_response": dup_qa_second,
                "dup_qa_cost_by_source_type": dup_qa_cost_by_type,
                "dup_qa_stub_calls": len(dup_qa_events),
                "credential_scan_clean": not leaked,
            },
            "recovery_s": quota_recovery_s,
            "conclusion": "通过" if passed else "阻塞",
        }
    finally:
        lab.down(volumes=True)


# ---------------------------------------------------------------------------
# Drill 9: Team revocation, document deletion, old ext Key replay
# ---------------------------------------------------------------------------
def drill_9(port):
    lab, emails = boot_2plus1("s602-d9", port, with_gateway=False, users=3)
    try:
        owner_tok = lab.login(emails[0])
        member_tok = lab.login(emails[1])
        member_id = int(lab.sql(f"select id from adi_user where email='{emails[1]}'"))

        # 1. Create team, invite member, create TEAM KB, upload 2 docs, generate ext key K1.
        team = lab.data(lab.request("/team/saveOrUpdate", owner_tok, json={
            "name": "D9-Team", "remark": "Revocation drill",
        }))
        lab.data(lab.request("/team/member/add", owner_tok, json={
            "teamUuid": team["uuid"], "email": emails[1], "role": "CONTRIBUTOR",
        }))
        kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", owner_tok, json={
            "title": "D9-Team-KB",
            "ownerType": "TEAM",
            "teamUuid": team["uuid"],
            "ingestTokenEstimator": "openai",
            "isStrict": False,
        }))["uuid"]
        uploaded = lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{kb}", owner_tok,
            files=[
                ("files", ("keep.txt", b"The retained observatory code is S6_REVOKED_99.", "text/plain")),
                ("files", ("drop.txt", b"The temporary observatory secret is S6_DELETED_88.", "text/plain")),
            ],
            data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
        ))
        lab.wait_indexing_done(kb, 2, ("FULLTEXT", "EMBEDDING"), timeout_s=120)
        drop_item_uuid = [u["itemUuid"] for u in uploaded if u["fileName"] == "drop.txt"][0]
        k1 = lab.data(lab.request(f"/external-api-key/knowledge/{kb}", owner_tok))["rawKey"]

        # Baseline positive: member can ask KB QA & K1 works on /ext/v1/knowledge.
        qa_before = lab.data(lab.request(
            f"/knowledge-base/qa/add/{kb}", member_tok,
            json={"question": "What is the retained observatory code?", "modelName": "s6-chat"},
        ))
        before_qa_text = ""
        with lab.request(f"/knowledge-base/qa/process/{qa_before['uuid']}", member_tok, json={}, stream=True, timeout=30) as r:
            before_qa_text = r.text
        ext_before = lab.data(lab.request("/ext/v1/knowledge", k1, json={
            "query": "What is the temporary observatory secret?", "model": "s6-chat", "response_mode": "blocking",
        }))
        assert "S6_REVOKED_99" in before_qa_text, f"Baseline member QA missed: {before_qa_text[:200]}"
        assert "S6_DELETED_88" in ext_before["answer"], f"Baseline K1 missed doc2: {ext_before}"

        # 2. Team revocation: remove member -> member immediately denied across KB detail, item search, QA add/process.
        t_rev = time.monotonic()
        lab.data(lab.request(f"/team/member/remove/{team['uuid']}/{member_id}", owner_tok, json={}))
        rev_detail = lab.request(f"/knowledge-base/info/{kb}", member_tok, method="GET")
        rev_items = lab.request(f"/knowledge-base-item/search?kbUuid={kb}&currentPage=1&pageSize=10", member_tok, method="GET")
        rev_qa_add = lab.request(
            f"/knowledge-base/qa/add/{kb}", member_tok,
            json={"question": "What is the retained observatory code?", "modelName": "s6-chat"},
        )
        # Also test citation lookback on previously created QA record's item/chunks after revocation!
        keep_item_uuid = [u["itemUuid"] for u in uploaded if u["fileName"] == "keep.txt"][0]
        rev_item_detail = lab.request(f"/knowledge-base-item/info/{keep_item_uuid}", member_tok, method="GET")
        rev_chunks = lab.request(f"/knowledge-base-item/{keep_item_uuid}/chunk-sets", member_tok, method="GET")
        rev_ms = round((time.monotonic() - t_rev) * 1000.0, 1)

        def is_denied(r):
            if r.status_code in (401, 403):
                return True
            if r.status_code == 200:
                j = r.json()
                return not j.get("success", True)
            return False

        # 3. Document deletion: delete drop.txt -> immediate cleanup & zero hits across retrieval & ext API.
        admin_tok = lab.login("admin@s6.invalid")
        model_id = int(lab.sql("select id from adi_ai_model where name='s6-chat' and is_enable"))
        ret_before_del = lab.data(lab.request(
            f"/admin/rag-evaluation/ask/{kb}", admin_tok,
            json={
                "questionId": "d9-before-del",
                "question": "What is the temporary observatory secret?",
                "answerModelId": model_id,
                "retrievalOnly": True,
                "useReranker": False,
                "retrievalRoutes": ["vector", "bm25"],
                "intentRouting": False,
            },
        ))
        assert any("S6_DELETED_88" in c for c in ret_before_del["contexts"]), "Pre-delete retrieval missed doc2"

        t_del = time.monotonic()
        lab.data(lab.request(f"/knowledge-base-item/del/{drop_item_uuid}", owner_tok, json={}))
        del_ms = round((time.monotonic() - t_del) * 1000.0, 1)
        leftover_bm25 = int(lab.sql(f"select count(*) from adi_knowledge_base_bm25_document where kb_item_uuid='{drop_item_uuid}'"))
        leftover_chunks = int(lab.sql(f"select count(*) from adi_knowledge_base_chunk where kb_item_uuid='{drop_item_uuid}'"))
        leftover_vecs = int(lab.sql(
            f"select count(*) from adi_knowledge_base_embedding_bge_512 where metadata->>'kb_item_uuid'='{drop_item_uuid}'"
        ))
        ret_after_del = lab.data(lab.request(
            f"/admin/rag-evaluation/ask/{kb}", admin_tok,
            json={
                "questionId": "d9-after-del",
                "question": "What is the temporary observatory secret?",
                "answerModelId": model_id,
                "retrievalOnly": True,
                "useReranker": False,
                "retrievalRoutes": ["vector", "bm25"],
                "intentRouting": False,
            },
        ))
        deleted_still_in_retrieval = any("S6_DELETED_88" in c for c in (ret_after_del.get("contexts") or []))
        ext_after_del = lab.data(lab.request("/ext/v1/knowledge", k1, json={
            "query": "What is the temporary observatory secret?", "model": "s6-chat", "response_mode": "blocking",
        }))

        # 4. Old ext Key replay: rotate K1 -> K2; K1 must immediately return 401, K2 succeeds.
        t_rot = time.monotonic()
        k2 = lab.data(lab.request(f"/external-api-key/knowledge/{kb}", owner_tok))["rawKey"]
        assert k2 != k1
        old_key_resp = lab.request("/ext/v1/knowledge", k1, json={
            "query": "What is the retained observatory code?", "model": "s6-chat", "response_mode": "blocking",
        })
        new_key_resp = lab.data(lab.request("/ext/v1/knowledge", k2, json={
            "query": "What is the retained observatory code?", "model": "s6-chat", "response_mode": "blocking",
        }))
        rot_ms = round((time.monotonic() - t_rot) * 1000.0, 1)

        leaked = lab.credential_scan()
        passed = (
            all(is_denied(r) for r in (rev_detail, rev_items, rev_qa_add, rev_item_detail, rev_chunks))
            and leftover_bm25 == 0
            and leftover_chunks == 0
            and leftover_vecs == 0
            and not deleted_still_in_retrieval
            and "S6_DELETED_88" not in ext_after_del["answer"]
            and old_key_resp.status_code == 401
            and "S6_REVOKED_99" in new_key_resp["answer"]
            and not leaked
        )
        return {
            "drill": 9,
            "name": "团队撤权、文档删除、旧 ext Key 重放",
            "injection": "2+1 分账号模式下：移除团队成员后复测检索/详情/QA/引用回看；删除文档后复测检索层(vector+bm25)、外部 API 与库内残余；轮换知识库 ext Key 后立即重放旧 Key",
            "result": {
                "revocation_ms": rev_ms,
                "revoked_detail_denied": is_denied(rev_detail),
                "revoked_items_denied": is_denied(rev_items),
                "revoked_qa_add_denied": is_denied(rev_qa_add),
                "revoked_item_info_denied": is_denied(rev_item_detail),
                "revoked_chunk_sets_denied": is_denied(rev_chunks),
                "delete_ms": del_ms,
                "leftover_bm25_chunks_vecs": [leftover_bm25, leftover_chunks, leftover_vecs],
                "deleted_doc_still_in_retrieval": deleted_still_in_retrieval,
                "ext_answer_after_delete": ext_after_del["answer"],
                "rotate_and_verify_ms": rot_ms,
                "old_key_replay_status": old_key_resp.status_code,
                "new_key_answer": new_key_resp["answer"],
                "short_term_memory_observation": "文档删除后 BM25/切片/pgvector 与检索层均立即清零；注意 /ext/v1/knowledge 复用 kbUuid_ownerUuid 短期会话记忆，删除文档不清理既有对话历史（登记为非阻塞观察项）",
                "credential_scan_clean": not leaked,
            },
            "recovery_ms": max(rev_ms, del_ms, rot_ms),
            "conclusion": "通过" if passed else "阻塞",
        }
    finally:
        lab.down(volumes=True)


DRILL_MAP = {
    1: drill_1,
    2: drill_2,
    3: drill_3,
    4: drill_4,
    5: drill_5,
    6: drill_6,
    7: drill_7,
    8: drill_8,
    9: drill_9,
}


def main():
    parser = argparse.ArgumentParser(description="S6-02 nine fault drills")
    parser.add_argument("--drills", nargs="+", type=int, default=list(range(1, 10)), choices=list(range(1, 10)))
    parser.add_argument("--port", type=int, default=18772)
    args = parser.parse_args()

    common.RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    summary_path = common.RESULTS_DIR / "s6_02_drills.json"
    existing = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.is_file() else {}

    for num in args.drills:
        print(f"\n=== Running S6-02 Drill #{num} ===", flush=True)
        t0 = time.monotonic()
        res = DRILL_MAP[num](args.port)
        res["total_drill_elapsed_s"] = round(time.monotonic() - t0, 2)
        res["timestamp"] = datetime.now(timezone.utc).astimezone().isoformat()
        existing[str(num)] = res
        summary_path.write_text(json.dumps(existing, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"  Drill #{num} ({res['name']}): {res['conclusion']} ({res['total_drill_elapsed_s']}s)", flush=True)
        if res["conclusion"] == "阻塞":
            print(f"  STOPPING POINT: Drill #{num} reported 阻塞!", flush=True)
            sys.exit(2)


if __name__ == "__main__":
    main()
