"""S6-01 four-column same-load performance benchmark (A / B / C / D + rerun).

Usage (from repo root):
  python3 -Bu scripts/s6/bench_s6_01.py --columns A B C D --rerun C
"""
import argparse
import json
import sys
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import common
import corpus


def stream_chat(lab, token, conversation_uuid, platform, prompt, model_name="s6-chat", expect_done=True):
    """Run one /chat/process SSE request and measure first_event, first_body, last_event."""
    t0 = time.monotonic()
    first_event_ms = None
    first_body_ms = None
    events = []
    chunks = []
    trace_id = uuid.uuid4().hex
    try:
        with lab.request(
            "/chat/process",
            token=token,
            headers={"X-Trace-Id": trace_id},
            json={
                "conversationUuid": conversation_uuid,
                "prompt": prompt,
                "modelPlatform": platform,
                "modelName": model_name,
            },
            stream=True,
            timeout=90,
        ) as resp:
            if resp.status_code != 200:
                return {
                    "ok": False,
                    "status": resp.status_code,
                    "error": f"HTTP {resp.status_code}: {resp.text[:200]}",
                    "trace": trace_id,
                }
            ctype = resp.headers.get("Content-Type", "")
            if not ctype.startswith("text/event-stream"):
                return {
                    "ok": False,
                    "status": resp.status_code,
                    "error": f"Unexpected content-type: {ctype}",
                    "trace": trace_id,
                }
            current_event = ""
            for raw in resp.iter_lines(chunk_size=1):
                if not raw:
                    current_event = ""
                    continue
                line = raw.decode("utf-8", "replace")
                now_ms = (time.monotonic() - t0) * 1000.0
                if line.startswith("event:"):
                    ev = line[6:].strip()
                    current_event = ev
                    events.append(ev)
                    if first_event_ms is None:
                        first_event_ms = now_ms
                elif line.startswith("data:"):
                    payload = line[5:].strip()
                    # Only unnamed SSE message frames carry assistant body text
                    # (excludes event:STATE_CHANGED, event:[ERROR], and [META] trailer).
                    if current_event == "" and payload and not payload.startswith("[META]"):
                        chunks.append(payload)
                        if first_body_ms is None:
                            first_body_ms = now_ms
            last_event_ms = (time.monotonic() - t0) * 1000.0
            ok = (
                bool(events)
                and events[0] == "[START]"
                and ("[DONE]" in events if expect_done else True)
                and "[ERROR]" not in events
                and first_body_ms is not None
            )
            return {
                "ok": ok,
                "status": resp.status_code,
                "trace": trace_id,
                "first_event_ms": round(first_event_ms, 2) if first_event_ms is not None else None,
                "first_body_ms": round(first_body_ms, 2) if first_body_ms is not None else None,
                "last_event_ms": round(last_event_ms, 2),
                "chunks": len(chunks),
                "error": None if ok else f"events={events[:6]} chunks={chunks[:2]}",
            }
    except Exception as exc:
        return {
            "ok": False,
            "status": 0,
            "trace": trace_id,
            "error": f"{type(exc).__name__}: {exc}",
        }


def measure_disconnect_release(lab, token, user_id, char_uuid, platform):
    """Open an abortable SSE stream, close client mid-stream, measure Redis + stub release ms."""
    active_key = f"user:active-sse:{user_id}"
    conv_uuid = lab.data(lab.request("/conversation/add", token, json={
        "characterUuid": char_uuid, "title": "S6-abort",
    }))["uuid"]
    before_cancels = len(lab.stub_http("GET", "/events")["cancellations"])
    trace_id = uuid.uuid4().hex
    with lab.request(
        "/chat/process",
        token=token,
        headers={"X-Trace-Id": trace_id},
        json={
            "conversationUuid": conv_uuid,
            "prompt": "s6-abort",
            "modelPlatform": platform,
            "modelName": "s6-chat",
        },
        stream=True,
        timeout=30,
    ) as resp:
        assert resp.status_code == 200, f"abort status={resp.status_code}"
        lines = resp.iter_lines(chunk_size=512)
        seen = []
        matched = False
        for raw in lines:
            if len(seen) < 12:
                seen.append(raw[:120].decode("utf-8", "replace"))
            if raw.startswith(b"data:") and b"xxx" in raw:
                matched = True
                break
        assert matched, f"Abort stream did not emit xxx chunks; seen={seen}"
        scard = lab.redis("SCARD", active_key)
        assert scard == "1", f"Active SSE counter={scard} during stream; seen={seen}"
        t0 = time.monotonic()
    redis_ms = None
    stub_ms = None
    while time.monotonic() - t0 < 15:
        if redis_ms is None and lab.redis("SCARD", active_key) == "0":
            redis_ms = round((time.monotonic() - t0) * 1000.0, 1)
        if stub_ms is None:
            cancels = lab.stub_http("GET", "/events")["cancellations"]
            if len(cancels) > before_cancels:
                stub_ms = round((time.monotonic() - t0) * 1000.0, 1)
        if redis_ms is not None and stub_ms is not None:
            break
        time.sleep(0.05)
    # Immediately execute one successful chat to keep ModelHealthService failure counter at 0.
    heal = stream_chat(lab, token, conv_uuid, platform, "hello")
    assert heal["ok"], f"Post-disconnect heal chat failed: {heal}"
    complete_ms = (
        max(redis_ms, stub_ms)
        if (redis_ms is not None and stub_ms is not None)
        else -1
    )
    return {
        "trace": trace_id,
        "redis_release_ms": redis_ms,
        "stub_cancel_ms": stub_ms,
        "release_complete_ms": complete_ms,
    }


def wait_user_sse_idle(lab, user_ids, timeout_s=10):
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        total = 0
        for uid in user_ids:
            total += int(lab.redis("SCARD", f"user:active-sse:{uid}") or "0")
        if total == 0:
            return
        time.sleep(0.05)


def run_sse_wave(lab, user_entries, platform, concurrency, waves, prompt="hello"):
    """Run `waves` rounds of `concurrency` parallel SSE requests."""
    samples = []
    for w in range(waves):
        selected = user_entries[:concurrency]
        with ThreadPoolExecutor(max_workers=concurrency) as pool:
            futs = [
                pool.submit(stream_chat, lab, u["token"], u["conv"], platform, prompt)
                for u in selected
            ]
            for fut in as_completed(futs):
                samples.append(fut.result())
        wait_user_sse_idle(lab, [u["id"] for u in selected])
    return samples


def probe_login_and_admin(lab, admin_token, probe_email):
    t0 = time.monotonic()
    r_login = lab.request("/auth/login", json={"email": probe_email, "password": lab.secrets["S6_PASSWORD"]}, timeout=30)
    login_ms = (time.monotonic() - t0) * 1000.0
    login_ok = r_login.status_code == 200 and r_login.json().get("success", False)

    time.sleep(0.3)

    t1 = time.monotonic()
    r_admin = lab.request("/admin/model/search?currentPage=1&pageSize=10", token=admin_token, json={}, timeout=30)
    admin_ms = (time.monotonic() - t1) * 1000.0
    admin_ok = r_admin.status_code == 200 and r_admin.json().get("success", False)
    return {
        "login_ok": login_ok,
        "login_status": r_login.status_code,
        "login_ms": round(login_ms, 2),
        "admin_ok": admin_ok,
        "admin_status": r_admin.status_code,
        "admin_ms": round(admin_ms, 2),
    }


def setup_column_lab(col_key, http_port, label=None):
    profile = common.COLUMN_PROFILES[col_key]
    tag = (label or col_key).lower().replace("_", "-")
    lab = common.S6Lab(prefix=f"s601-{tag}", http_port=http_port, extra_env=profile["env"])
    lab.set_db_account_mode(profile["db_account_mode"])
    lab.set_gateway_mode(False)

    print(f"\n=== [{label or col_key}] {profile['name']} (project={lab.project}) ===", flush=True)
    lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
    emails = corpus.user_emails(corpus.USER_COUNT)
    lab.init_fresh_db(emails)
    # Raise per-user app-level text rate limit in benchmark DB only so 20-user load waves
    # measure system latency/concurrency rather than hitting the default 24 req/3min cap.
    lab.sql("update adi_sys_config set value = '{\"times\":2000,\"minutes\":3}' where name = 'request_text_rate_limit'")

    # Start backend services for this column (direct gateway first so gateway IP is known).
    start_svcs = [s for s in profile["services"] if s != "argusgate"]
    lab.compose("up", "-d", "--wait", *start_svcs)

    platform = "stub"
    if profile["use_gateway"]:
        gw_ip = lab.gateway_ip()
        lab.env["S6_TRUSTED_PROXY"] = gw_ip
        lab.compose("up", "-d", "--wait", "argusgate")
        admin_direct = lab.login("admin@s6.invalid")
        lab.register_argusgate_llm_platform(admin_direct)
        lab.bind_model_platform(admin_direct, "argusgate", "s6-chat")
        platform = "argusgate"

        lab.set_gateway_mode(True)
        lab.compose("up", "-d", "--no-deps", "--force-recreate", "gateway")
        # Re-check Nginx IP after recreate; update argusgate trusted-proxy if Docker reassigned it.
        new_ip = lab.gateway_ip()
        if new_ip != gw_ip:
            lab.env["S6_TRUSTED_PROXY"] = new_ip
            lab.compose("up", "-d", "--wait", "--no-deps", "--force-recreate", "argusgate")
        # Wait until gateway serves /api/model/llms cleanly via ArgusGate.
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            try:
                r = lab.request("/model/llms", method="GET", timeout=5)
                if r.status_code == 200:
                    break
            except Exception:
                pass
            time.sleep(0.5)
        conf = lab.compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")
        assert "argusgate:8080" in conf, f"Expected argusgate upstream, got: {conf}"
    else:
        conf = lab.compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")
        assert "api:9999/" in conf, f"Expected direct upstream, got: {conf}"

    return lab, profile, platform, emails


def run_column(col_key, http_port, label=None):
    label = label or col_key
    lab, profile, platform, emails = setup_column_lab(col_key, http_port, label=label)
    try:
        admin_token = lab.login("admin@s6.invalid")
        model_id = int(lab.sql("select id from adi_ai_model where name='s6-chat' and is_enable"))

        # Login 20 users and create one conversation each.
        user_entries = []
        rows = lab.sql(
            "select u.email, u.id, c.uuid from adi_user u "
            "join adi_character c on c.user_id = u.id "
            "where u.email like 'user%@s6.invalid' order by u.email"
        )
        for line in rows.splitlines():
            email, uid, char_uuid = line.split("|")
            tok = lab.login(email)
            conv = lab.data(lab.request("/conversation/add", tok, json={
                "characterUuid": char_uuid, "title": f"S6-{label}",
            }))["uuid"]
            user_entries.append({"email": email, "id": int(uid), "char": char_uuid, "token": tok, "conv": conv})
        assert len(user_entries) == corpus.USER_COUNT

        # Seed deterministic base corpus KB and wait for full indexing before measurements.
        base_kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", admin_token, json={
            "title": f"S6-Base-{label}", "ownerType": "PERSONAL",
            "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]
        base_docs = corpus.build_base_corpus()
        files = [("files", (fn, content.encode("utf-8"), "text/plain")) for fn, content, _, _ in base_docs]
        uploaded = lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{base_kb}",
            admin_token,
            files=files,
            data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
            timeout=120,
        ))
        assert len(uploaded) == len(base_docs) and all(x["indexQueued"] and x["parsed"] for x in uploaded)
        lab.wait_indexing_done(base_kb, len(base_docs), ("FULLTEXT", "EMBEDDING"), timeout_s=240)
        # Wait for base corpus route-profile background build to settle before warmup
        # so all 4 columns start from an identical steady-state baseline.
        rp_deadline = time.monotonic() + 90
        rp_status = ""
        while time.monotonic() < rp_deadline:
            rp_status = lab.sql(f"select coalesce(route_profile_status, '') from adi_knowledge_base where uuid='{base_kb}'")
            if rp_status == "READY":
                break
            time.sleep(0.5)
        print(f"  Base corpus route_profile_status={rp_status}", flush=True)

        base_chunk_count = int(lab.sql(f"select count(*) from adi_knowledge_base_chunk where kb_uuid='{base_kb}'"))
        base_vec_count = int(lab.sql(
            f"select count(*) from adi_knowledge_base_embedding_bge_512 where metadata->>'kb_uuid'='{base_kb}'"
        ))
        print(f"  Base corpus ready: docs={len(base_docs)} chunks={base_chunk_count} vectors={base_vec_count}", flush=True)

        # Fixed warmup identical across all columns.
        for i in range(4):
            w = stream_chat(lab, user_entries[i]["token"], user_entries[i]["conv"], platform, "hello")
            assert w["ok"], f"Warmup chat failed: {w}"
        for i in range(4):
            _, _, _, q = base_docs[i]
            ev = lab.data(lab.request(
                f"/admin/rag-evaluation/ask/{base_kb}",
                admin_token,
                json={
                    "questionId": f"warmup-{i}",
                    "question": q,
                    "answerModelId": model_id,
                    "retrievalOnly": True,
                    "useReranker": False,
                    "retrievalRoutes": ["vector", "bm25"],
                    "intentRouting": False,
                },
            ))
            assert ev["contexts"], f"Warmup retrieval missed: {ev}"
            time.sleep(0.55)
        for _ in range(2):
            probe_login_and_admin(lab, admin_token, user_entries[0]["email"])
            time.sleep(0.55)
        wait_user_sse_idle(lab, [u["id"] for u in user_entries])
        time.sleep(1.0)

        # Start overall resource sampling and mark GC baseline line.
        gc_before_all = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"))
        gc_line_start = gc_before_all["total_lines"]
        sampler = common.ResourceSampler(lab, db_interval_s=0.25, docker_interval_s=0.5)
        sampler.start()

        # Phase 0: Idle login/admin baseline (L0).
        print("  Phase 0: Idle login/admin baseline...", flush=True)
        idle_la_probes = []
        for _ in range(8):
            idle_la_probes.append(probe_login_and_admin(lab, admin_token, user_entries[0]["email"]))
            time.sleep(0.45)

        # Phase 1: Idle SSE chat concurrency ladder (1 / 5 / 10 / 20) + disconnect release.
        print("  Phase 1: Idle SSE ladder (1/5/10/20)...", flush=True)
        gc_line_idle_start = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"))["total_lines"]
        ladder_spec = [(1, 6), (5, 2), (10, 2), (20, 1)]  # 6 + 10 + 20 + 20 = 56 samples
        idle_by_conc = {}
        idle_all_samples = []
        for conc, waves in ladder_spec:
            s = run_sse_wave(lab, user_entries, platform, conc, waves, prompt="hello")
            idle_by_conc[str(conc)] = s
            idle_all_samples.extend(s)
        disconnect_probe = measure_disconnect_release(
            lab, user_entries[0]["token"], user_entries[0]["id"], user_entries[0]["char"], platform
        )
        gc_idle = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"), start_line=gc_line_idle_start)

        # Phase 2: Retrieval P50/P95 (24 queries spaced 550ms to stay within zhimesh-admin 2/s).
        print("  Phase 2: Retrieval latency (24 queries)...", flush=True)
        retrieval_total_ms = []
        retrieval_internal_ms = []
        retrieval_client_ms = []
        retrieval_hits = 0
        for idx in range(24):
            _, _, marker, q = base_docs[idx % len(base_docs)]
            t0 = time.monotonic()
            resp = lab.request(
                f"/admin/rag-evaluation/ask/{base_kb}",
                admin_token,
                json={
                    "questionId": f"s6-ret-{idx:02d}",
                    "question": q,
                    "answerModelId": model_id,
                    "retrievalOnly": True,
                    "useReranker": False,
                    "retrievalRoutes": ["vector", "bm25"],
                    "intentRouting": False,
                },
            )
            client_ms = (time.monotonic() - t0) * 1000.0
            ev = lab.data(resp)
            timing = ev.get("timingMs") or {}
            retrieval_total_ms.append(float(timing.get("total", client_ms)))
            retrieval_internal_ms.append(float(timing.get("retrieval", 0.0)))
            retrieval_client_ms.append(round(client_ms, 2))
            if any(marker in ctx for ctx in (ev.get("contexts") or [])):
                retrieval_hits += 1
            time.sleep(0.55)

        # Phase 3: Parallel Indexing (24 docs fulltext+embedding) + concurrent SSE waves.
        print("  Phase 3: Parallel indexing (24 docs) + concurrent SSE...", flush=True)
        batch_kb = lab.data(lab.request("/knowledge-base/saveOrUpdate", admin_token, json={
            "title": f"S6-Batch-{label}", "ownerType": "PERSONAL",
            "ingestTokenEstimator": "openai", "isStrict": False,
        }))["uuid"]
        batch_docs = corpus.build_indexing_batch(corpus.BATCH_DOC_COUNT, round_tag="s6")
        batch_files = [("files", (fn, content.encode("utf-8"), "text/plain")) for fn, content, _ in batch_docs]

        gc_line_busy_start = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"))["total_lines"]
        upload_start = time.monotonic()
        batch_uploaded = lab.data(lab.request(
            f"/knowledge-base/uploadDocs/{batch_kb}",
            admin_token,
            files=batch_files,
            data={"indexAfterUpload": "true", "indexTypes": "fulltext,embedding"},
            timeout=180,
        ))
        enqueue_done = time.monotonic()
        upload_ms = (enqueue_done - upload_start) * 1000.0
        assert len(batch_uploaded) == len(batch_docs) and all(x["indexQueued"] for x in batch_uploaded)

        indexing_done = threading.Event()
        indexing_result = {}

        def track_indexing():
            try:
                res = lab.wait_indexing_done(batch_kb, len(batch_docs), ("FULLTEXT", "EMBEDDING"), timeout_s=300)
                indexing_result["ok"] = True
                indexing_result["elapsed_from_enqueue_s"] = time.monotonic() - enqueue_done
                indexing_result["elapsed_total_s"] = time.monotonic() - upload_start
                indexing_result.update(res)
            except Exception as exc:
                indexing_result["ok"] = False
                indexing_result["error"] = str(exc)
            finally:
                indexing_done.set()

        idx_thread = threading.Thread(target=track_indexing, daemon=True)
        idx_thread.start()

        busy_sse_samples = []
        busy_overlap_samples = []
        wave_num = 0
        # Run 10-concurrent SSE waves continuously while indexing is active (minimum 3 waves = 30 samples).
        while not indexing_done.is_set() or len(busy_sse_samples) < 30:
            wave_overlap = not indexing_done.is_set()
            wave_samples = run_sse_wave(lab, user_entries, platform, concurrency=10, waves=1, prompt="hello")
            for s in wave_samples:
                s["overlapped_indexing"] = wave_overlap
                busy_sse_samples.append(s)
                if wave_overlap:
                    busy_overlap_samples.append(s)
            wave_num += 1
            if wave_num >= 25 and not indexing_done.is_set():
                # Avoid unbounded SSE count if indexing is unexpectedly slow; wait for indexing completion.
                break
        idx_thread.join(timeout=310)
        assert indexing_result.get("ok"), f"Batch indexing failed: {indexing_result}"
        gc_busy = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"), start_line=gc_line_busy_start)
        batch_chunk_count = int(lab.sql(f"select count(*) from adi_knowledge_base_chunk where kb_uuid='{batch_kb}'"))
        batch_vec_count = int(lab.sql(
            f"select count(*) from adi_knowledge_base_embedding_bge_512 where metadata->>'kb_uuid'='{batch_kb}'"
        ))

        # Phase 4: Sustained 20-Concurrent SSE Full Load + Login/Admin P95 (S7 Decision Evidence).
        print("  Phase 4: 20-concurrent sustained SSE full load + login/admin P95...", flush=True)
        in_flight_lock = threading.Lock()
        in_flight_state = {"cur": 0, "peak": 0}
        full_load_stop = threading.Event()
        full_load_sse = []
        redis_active_peak = {"val": 0}
        saturated_event = threading.Event()

        def sse_worker(u):
            local_results = []
            for _ in range(5):  # 5 rounds * ~1.5s = ~7.5s sustained 20-SSE load
                with in_flight_lock:
                    in_flight_state["cur"] += 1
                    if in_flight_state["cur"] > in_flight_state["peak"]:
                        in_flight_state["peak"] = in_flight_state["cur"]
                    if in_flight_state["cur"] >= 16:
                        saturated_event.set()
                try:
                    res = stream_chat(lab, u["token"], u["conv"], platform, "s6-hold")
                    local_results.append(res)
                finally:
                    with in_flight_lock:
                        in_flight_state["cur"] -= 1
                wait_user_sse_idle(lab, [u["id"]], timeout_s=5)
            return local_results

        def poll_redis_sse_peak():
            keys = [f"user:active-sse:{u['id']}" for u in user_entries]
            while not full_load_stop.is_set():
                try:
                    # Single pipeline-like lua check in redis-cli for fast accurate snapshot
                    lua = "local s=0 for i=1,#KEYS do s=s+redis.call('SCARD',KEYS[i]) end return s"
                    cnt = int(lab.redis("EVAL", lua, str(len(keys)), *keys) or "0")
                    if cnt > redis_active_peak["val"]:
                        redis_active_peak["val"] = cnt
                except Exception:
                    pass
                full_load_stop.wait(0.2)

        loaded_la_probes = []

        def run_loaded_la_probes():
            saturated_event.wait(timeout=10)
            while not full_load_stop.is_set():
                with in_flight_lock:
                    cur = in_flight_state["cur"]
                if cur < 12:
                    if len(loaded_la_probes) >= 8:
                        break
                p = probe_login_and_admin(lab, admin_token, user_entries[0]["email"])
                p["in_flight_at_probe"] = cur
                loaded_la_probes.append(p)
                time.sleep(0.35)

        t_redis = threading.Thread(target=poll_redis_sse_peak, daemon=True)
        t_la = threading.Thread(target=run_loaded_la_probes, daemon=True)
        t_redis.start()
        t_la.start()

        with ThreadPoolExecutor(max_workers=20) as pool:
            futs = [pool.submit(sse_worker, u) for u in user_entries]
            for fut in as_completed(futs):
                full_load_sse.extend(fut.result())

        full_load_stop.set()
        t_redis.join(timeout=5)
        t_la.join(timeout=10)

        # Collect overall resource metrics & GC metrics.
        res_summary = sampler.stop()
        gc_total = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"), start_line=gc_line_start)
        # Also read full GC log from JVM startup so heap peak is never 0 even if few GCs fired.
        gc_full_jvm = common.parse_gc_metrics(lab.read_gc_log("api", "gc-api.log"), start_line=0)
        leaked = lab.credential_scan()
        assert not leaked, f"Credentials leaked into logs: {leaked}"

        # Aggregate metrics cleanly.
        all_sse = idle_all_samples + busy_sse_samples + full_load_sse
        sse_ok_count = sum(1 for s in all_sse if s["ok"])
        sse_total_count = len(all_sse)
        sse_failures = [s for s in all_sse if not s["ok"]]

        idle_fb = [s["first_body_ms"] for s in idle_all_samples if s["ok"]]
        idle_fe = [s["first_event_ms"] for s in idle_all_samples if s["ok"]]
        idle_le = [s["last_event_ms"] for s in idle_all_samples if s["ok"]]

        # Primary parallel metric uses samples that actually overlapped active indexing.
        overlap_source = busy_overlap_samples if busy_overlap_samples else busy_sse_samples
        busy_fb = [s["first_body_ms"] for s in overlap_source if s["ok"]]
        busy_fe = [s["first_event_ms"] for s in overlap_source if s["ok"]]
        busy_le = [s["last_event_ms"] for s in overlap_source if s["ok"]]

        idle_la_login = [p["login_ms"] for p in idle_la_probes if p["login_ok"]]
        idle_la_admin = [p["admin_ms"] for p in idle_la_probes if p["admin_ok"]]
        idle_la_combined = idle_la_login + idle_la_admin

        loaded_la_login = [p["login_ms"] for p in loaded_la_probes if p["login_ok"]]
        loaded_la_admin = [p["admin_ms"] for p in loaded_la_probes if p["admin_ok"]]
        loaded_la_combined = loaded_la_login + loaded_la_admin
        loaded_la_errors = sum(1 for p in loaded_la_probes if not p["login_ok"]) + sum(
            1 for p in loaded_la_probes if not p["admin_ok"]
        )

        docs_per_min_enqueue = round(len(batch_docs) / (indexing_result["elapsed_from_enqueue_s"] / 60.0), 1)
        docs_per_min_total = round(len(batch_docs) / (indexing_result["elapsed_total_s"] / 60.0), 1)

        report = {
            "label": label,
            "column": col_key,
            "name": profile["name"],
            "timestamp": datetime.now(timezone.utc).astimezone().isoformat(),
            "project": lab.project,
            "db_account_mode": profile["db_account_mode"],
            "resource_budget": {
                k: v for k, v in profile["env"].items()
                if k.startswith("S6_") and any(x in k for x in ("CPUS", "MEM", "JAVA_OPTS"))
            },
            "corpus": {
                "seed": corpus.SEED,
                "base_docs": len(base_docs),
                "base_chunks": base_chunk_count,
                "base_vectors": base_vec_count,
                "batch_docs": len(batch_docs),
                "batch_chunks": batch_chunk_count,
                "batch_vectors": batch_vec_count,
            },
            "idle_sse": {
                "samples": len(idle_all_samples),
                "ok": sum(1 for s in idle_all_samples if s["ok"]),
                "first_body_ms": common.summarize_ms(idle_fb),
                "first_event_ms": common.summarize_ms(idle_fe),
                "last_event_ms": common.summarize_ms(idle_le),
                "by_concurrency": {
                    c: {
                        "ok": sum(1 for s in arr if s["ok"]),
                        "total": len(arr),
                        "first_body_ms": common.summarize_ms([s["first_body_ms"] for s in arr if s["ok"]]),
                    }
                    for c, arr in idle_by_conc.items()
                },
                "disconnect_release": disconnect_probe,
            },
            "parallel_indexing_sse": {
                "upload_parse_ms": round(upload_ms, 1),
                "indexing_enqueue_to_done_s": round(indexing_result["elapsed_from_enqueue_s"], 2),
                "indexing_total_s": round(indexing_result["elapsed_total_s"], 2),
                "throughput_docs_per_min": docs_per_min_enqueue,
                "throughput_docs_per_min_incl_upload": docs_per_min_total,
                "backlog_peak_tasks": indexing_result["max_backlog"],
                "overlap_sse_samples": len(busy_overlap_samples),
                "total_phase3_sse_samples": len(busy_sse_samples),
                "ok": sum(1 for s in overlap_source if s["ok"]),
                "first_body_ms": common.summarize_ms(busy_fb),
                "first_event_ms": common.summarize_ms(busy_fe),
                "last_event_ms": common.summarize_ms(busy_le),
            },
            "retrieval": {
                "queries": 24,
                "hits": retrieval_hits,
                "core_total_ms": common.summarize_ms(retrieval_total_ms),
                "knowledge_internal_ms": common.summarize_ms(retrieval_internal_ms),
                "client_rtt_ms": common.summarize_ms(retrieval_client_ms),
            },
            "sse_overall": {
                "ok": sse_ok_count,
                "total": sse_total_count,
                "failures_sample": sse_failures[:5],
                "client_concurrency_peak": in_flight_state["peak"],
                "redis_active_sse_peak": redis_active_peak["val"],
                "full_load_phase_ok": sum(1 for s in full_load_sse if s["ok"]),
                "full_load_phase_total": len(full_load_sse),
                "full_load_first_body_ms": common.summarize_ms([s["first_body_ms"] for s in full_load_sse if s["ok"]]),
            },
            "core_jvm": {
                "idle_phase": gc_idle,
                "busy_phase": gc_busy,
                "benchmark_window": gc_total,
                "full_jvm_since_start": gc_full_jvm,
            },
            "resources": res_summary,
            "login_admin": {
                "idle_L0": {
                    "probes": len(idle_la_probes),
                    "login_ms": common.summarize_ms(idle_la_login),
                    "admin_ms": common.summarize_ms(idle_la_admin),
                    "combined_ms": common.summarize_ms(idle_la_combined),
                },
                "loaded_20sse_L20": {
                    "probes": len(loaded_la_probes),
                    "errors": loaded_la_errors,
                    "login_ms": common.summarize_ms(loaded_la_login),
                    "admin_ms": common.summarize_ms(loaded_la_admin),
                    "combined_ms": common.summarize_ms(loaded_la_combined),
                    "in_flight_range": [
                        min((p["in_flight_at_probe"] for p in loaded_la_probes), default=0),
                        max((p["in_flight_at_probe"] for p in loaded_la_probes), default=0),
                    ],
                },
            },
            "credential_scan_clean": len(leaked) == 0,
        }

        common.RESULTS_DIR.mkdir(parents=True, exist_ok=True)
        out_path = common.RESULTS_DIR / f"s6_01_{label}.json"
        out_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(
            f"  DONE [{label}]: idle_fb={report['idle_sse']['first_body_ms']['p50']}/{report['idle_sse']['first_body_ms']['p95']}ms "
            f"busy_fb={report['parallel_indexing_sse']['first_body_ms']['p50']}/{report['parallel_indexing_sse']['first_body_ms']['p95']}ms "
            f"ret={report['retrieval']['core_total_ms']['p50']}/{report['retrieval']['core_total_ms']['p95']}ms "
            f"sse={sse_ok_count}/{sse_total_count}(peak={in_flight_state['peak']}/redis={redis_active_peak['val']}) "
            f"idx={docs_per_min_enqueue} docs/min "
            f"heap={gc_full_jvm['heap_peak_mb']}MiB gcP95={gc_total['gc_pause_p95_ms']}ms "
            f"db={res_summary['db_peak_by_user']} "
            f"L0={report['login_admin']['idle_L0']['combined_ms']['p95']}ms "
            f"L20={report['login_admin']['loaded_20sse_L20']['combined_ms']['p95']}ms",
            flush=True,
        )
        return report
    except Exception:
        print(f"  [DIAG {label}] Capturing failure diagnostics before teardown...", flush=True)
        for svc in ("api", "knowledge", "indexing-worker"):
            st = lab.compose("ps", "-a", svc, check=False)
            if st:
                print(f"  [PS {svc}] {st.splitlines()[-1]}", flush=True)
        print("  [API APP.LOG TAIL]", flush=True)
        print(lab.compose("exec", "-T", "api", "sh", "-c", "tail -n 35 /data/zhimesh-logs/app.log 2>/dev/null || true", check=False), flush=True)
        print("  [KNOWLEDGE LOG TAIL]", flush=True)
        print(lab.compose("logs", "--tail=35", "knowledge", check=False), flush=True)
        raise
    finally:
        lab.down(volumes=True)


def main():
    parser = argparse.ArgumentParser(description="S6-01 four-column performance comparison")
    parser.add_argument("--columns", nargs="+", default=["A", "B", "C", "D"], choices=["A", "B", "C", "D"])
    parser.add_argument("--rerun", default="C", help="Column to rerun for reproducibility (empty to skip)")
    parser.add_argument("--port", type=int, default=18771)
    args = parser.parse_args()

    results = {}
    for col in args.columns:
        results[col] = run_column(col, http_port=args.port, label=col)
    if args.rerun:
        results[f"{args.rerun}_rerun"] = run_column(args.rerun, http_port=args.port, label=f"{args.rerun}_rerun")

    summary_path = common.RESULTS_DIR / "s6_01_summary.json"
    summary_path.write_text(json.dumps(results, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\nSaved S6-01 summary to {summary_path}", flush=True)


if __name__ == "__main__":
    main()
