"""Isolated real-process joint verification for ZhiMesh R5 <-> ArgusGate R5-A.

Run from docker/ with R5_DIR containing:
- gateway-core-0.1.0-SNAPSHOT.jar (built from ArgusGate R5-A)
- zhimesh-bootstrap-0.0.1-SNAPSHOT.jar
- zhimesh-knowledge-0.0.1-SNAPSHOT.jar
- zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar
"""
import hashlib
import json
import os
from pathlib import Path
import secrets
import struct
import subprocess
import sys
import time
import uuid
import zlib

import bcrypt
import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))


def make_large_png(min_bytes=1_250_000):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    width, height = 64, 64
    raw = (b"\x00" + b"\x11\x55\xaa" * width) * height
    # Add valid ancillary tEXt chunk so PNG decoders and magic-byte detectors both accept a >1.2 MiB file.
    pad = b"Comment\x00" + (b"R5PNGDATA" * ((min_bytes // 9) + 1))
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
        + chunk(b"tEXt", pad)
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


def configure():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    r5_dir = os.environ.get("R5_DIR")
    if not r5_dir or not Path(r5_dir, "gateway-core-0.1.0-SNAPSHOT.jar").is_file():
        raise RuntimeError("Set R5_DIR pointing to built ArgusGate and ZhiMesh JARs")
    gw_key = os.environ.get("R5_GATEWAY_KEY") or secrets.token_hex(24)
    os.environ["R5_GATEWAY_KEY"] = gw_key
    os.environ.update(
        COMPOSE_PROJECT_NAME="zhimesh-r5-" + secrets.token_hex(4),
        COMPOSE_FILE="docker-compose.yml:docker-compose.s1b-test.yml:docker-compose.r5-test.yml",
        COMPOSE_DISABLE_ENV_FILE="1",
        S1B_DIR=r5_dir,
        ZHIMESH_DB_HOST="postgres",
        IMAGE_VERSION="s51",
        HTTP_PORT=os.getenv("HTTP_PORT", "18765"),
        S1B_ADMIN_EMAIL="admin@r5.invalid",
        S1B_KEY_HASH=hashlib.sha256(gw_key.encode()).hexdigest(),
        ZHIMESH_GATEWAY_KEY_SHA256=hashlib.sha256(gw_key.encode()).hexdigest(),
        ZHIMESH_ENCRYPT_AES_KEY=secrets.token_hex(8),
        ZHIMESH_LLM_CHAT_DAILY_LIMIT="100000",
    )
    for name in (
        "S1B_PASSWORD",
        "R5_OPENAI_KEY",
        "R5_DASHSCOPE_KEY",
        "POSTGRES_PASSWORD",
        "ZHIMESH_REDIS_PASSWORD",
        "ZHIMESH_CORE_DB_PASSWORD",
        "ZHIMESH_KNOWLEDGE_DB_PASSWORD",
        "ZHIMESH_WORKER_DB_PASSWORD",
        "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
    ):
        os.environ[name] = secrets.token_hex(16)
    os.environ["S1B_HASH"] = bcrypt.hashpw(
        os.environ["S1B_PASSWORD"].encode(), bcrypt.gensalt(10, prefix=b"2a")
    ).decode()


def compose(*args):
    return subprocess.check_output(["docker", "compose", *args], text=True).strip()


def sql(statement):
    return compose(
        "exec", "-T", "postgres", "psql", "-XAt", "-U", "postgres",
        "-d", "zhimesh", "-v", "ON_ERROR_STOP=1", "-c", statement,
    )


def api_request(path, token=None, method="POST", **kwargs):
    base = "http://127.0.0.1:" + os.environ["HTTP_PORT"] + "/api"
    headers = kwargs.pop("headers", {})
    if token:
        headers["Authorization"] = token
    headers.setdefault("X-Trace-Id", uuid.uuid4().hex)
    return requests.request(method, base + path, headers=headers, timeout=120, **kwargs)


def ok_data(resp):
    assert resp.status_code == 200, (resp.status_code, resp.text[:300])
    body = resp.json()
    assert body.get("success") is True, (body.get("code"), body.get("message") or body.get("msg"), resp.text[:300])
    return body.get("data")


def login(email):
    return ok_data(api_request("/auth/login", json={"email": email, "password": os.environ["S1B_PASSWORD"]}))["token"]


def stub_calls():
    raw = compose("exec", "-T", "stub", "python", "-c",
                  "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8000/__calls').read().decode())")
    return json.loads(raw)


def gateway_probe(method, path, payload=None):
    script = """
import json, os, sys, urllib.request, urllib.error, uuid
method, path = sys.argv[1], sys.argv[2]
raw_body = sys.stdin.read()
key = os.environ["R5_GW_KEY_IN"]
headers = {"Authorization": "Bearer " + key, "X-Trace-Id": "probe_" + uuid.uuid4().hex[:16]}
data = None
if raw_body:
    headers["Content-Type"] = "application/json"
    data = raw_body.encode("utf-8")
req = urllib.request.Request("http://argusgate:8080" + path, data=data, headers=headers, method=method)
try:
    with urllib.request.urlopen(req, timeout=30) as resp:
        body = resp.read()
        print(json.dumps({"status": resp.status, "len": len(body), "body": body[:2000].decode("utf-8", "replace")}))
except urllib.error.HTTPError as err:
    body = err.read()
    print(json.dumps({"status": err.code, "len": len(body), "body": body[:2000].decode("utf-8", "replace")}))
"""
    env = dict(os.environ, R5_GW_KEY_IN=os.environ["R5_GATEWAY_KEY"])
    proc = subprocess.run(
        ["docker", "compose", "exec", "-T", "-e", "R5_GW_KEY_IN", "stub", "python", "-c", script, method, path],
        input="" if payload is None else json.dumps(payload),
        text=True, capture_output=True, check=True, env=env,
    )
    return json.loads(proc.stdout)


def setup():
    print("project:", os.environ["COMPOSE_PROJECT_NAME"], flush=True)
    compose("up", "-d", "--wait", "postgres", "redis", "stub", "argusgate", "user-web", "admin-web")
    compose("exec", "-T", "postgres", "psql", "-Xq", "-U", "postgres", "-d", "zhimesh", "-f", "/r5_init.sql")
    compose("exec", "-T", "postgres", "bash", "/roles.sh")
    compose("up", "-d", "--wait", "api", "knowledge", "indexing-worker", "gateway")
    print("stack ready", flush=True)


def run_chat_stream(user_token, character_uuid, model_name, prompt, reasoning_effort=None, image_uuids=None):
    conv = ok_data(api_request("/conversation/add", user_token, json={
        "characterUuid": character_uuid, "title": "R5-" + prompt[:16]
    }))
    body = {
        "conversationUuid": conv["uuid"],
        "prompt": prompt,
        "modelPlatform": "argusgate",
        "modelName": model_name,
    }
    if reasoning_effort is not None:
        body["reasoningEffort"] = reasoning_effort
    if image_uuids:
        body["imageUrls"] = image_uuids
    events = []
    thinking_parts = []
    answer_parts = []
    errors = []
    with api_request("/chat/process", user_token, json=body, stream=True) as resp:
        trace_id = resp.headers.get("X-Trace-Id", "")
        assert resp.status_code == 200, (resp.status_code, resp.text[:300])
        current_event = ""
        for raw_line in resp.iter_lines(chunk_size=1):
            line = raw_line.decode("utf-8", "replace")
            if not line:
                current_event = ""
            elif line.startswith("event:"):
                current_event = line[6:].strip()
                events.append(current_event)
            elif line.startswith("data:"):
                payload = line[5:].strip()
                if payload.startswith("[META]"):
                    continue
                if current_event == "[THINKING]":
                    thinking_parts.append(payload)
                elif current_event == "[ERROR]":
                    errors.append(payload)
                elif current_event not in ("[START]", "[DONE]", "[STATE_CHANGED]") and payload:
                    answer_parts.append(payload)
    return {
        "trace_id": trace_id,
        "conv_uuid": conv["uuid"],
        "events": events,
        "thinking": "".join(thinking_parts),
        "answer": "".join(answer_parts),
        "errors": errors,
    }


def run():
    setup()
    admin = login("admin@r5.invalid")
    user = login("user@r5.invalid")
    character_uuid = sql("select c.uuid from adi_character c join adi_user u on c.user_id=u.id where u.email='user@r5.invalid'")

    # ------------------------------------------------------------------
    # GATE 1: Public info (no voice settings) & Legacy API-key encryption
    # ------------------------------------------------------------------
    pub = ok_data(api_request("/sys/config/public/info", method="GET"))
    assert "asrSetting" not in pub and "ttsSetting" not in pub, pub
    assert not sql("select api_key from adi_model_platform where name='argusgate'").startswith("enc:v1:")
    enc1 = ok_data(api_request("/admin/model-platform/encrypt-legacy-keys", admin, json={}))
    enc2 = ok_data(api_request("/admin/model-platform/encrypt-legacy-keys", admin, json={}))
    assert enc1["encryptedCount"] == 1 and enc2["encryptedCount"] == 0, (enc1, enc2)
    stored_key = sql("select api_key from adi_model_platform where name='argusgate'")
    assert stored_key.startswith("enc:v1:") and os.environ["R5_GATEWAY_KEY"] not in stored_key
    print("[GATE 1 PASS] encrypt-legacy-keys idempotent & public info voice-free", flush=True)

    # ------------------------------------------------------------------
    # GATE 2: Admin gateway test connection + /v1/models preview & apply sync
    # ------------------------------------------------------------------
    platforms = ok_data(api_request("/admin/model-platform/search?currentPage=1&pageSize=10", admin, json={}))["records"]
    argus = [p for p in platforms if p["name"] == "argusgate"][0]
    assert argus["hasApiKey"] is True and argus["apiKeyMasked"] and argus.get("apiKey") is None
    platform_id = argus["id"]

    conn_resp = ok_data(api_request(f"/admin/model-platform/{platform_id}/test", admin, json={}))
    assert conn_resp["success"] is True and conn_resp["httpStatus"] == 200 and conn_resp["modelCount"] == 5, conn_resp

    dry_resp = ok_data(api_request(f"/admin/model-platform/{platform_id}/sync-models?dryRun=true", admin, json={}))
    assert dry_resp["dryRun"] is True and dry_resp["remoteCount"] == 5 and len(dry_resp["added"]) == 4, dry_resp
    assert sql("select count(*) from adi_ai_model") == "1"

    apply_resp = ok_data(api_request(f"/admin/model-platform/{platform_id}/sync-models?dryRun=false", admin, json={}))
    assert apply_resp["dryRun"] is False and len(apply_resp["added"]) == 4, apply_resp
    assert sql("select count(*) from adi_ai_model") == "5"
    assert sql("select count(*) from adi_ai_model where capabilities #>> '{thinking,default_effort}' = 'off'") == "0"
    assert sql("select capabilities #>> '{thinking,default_effort}' from adi_ai_model where name='gpt-5.4-mini'") == "none"

    # Enable all 5 synced models & mark free for test user
    model_ids = {}
    for row in sql("select id || ':' || name from adi_ai_model").splitlines():
        mid, mname = row.split(":", 1)
        model_ids[mname] = int(mid)
        ok_data(api_request("/admin/model/edit", admin, json={"id": int(mid), "isEnable": True, "isFree": True}))

    # Verify /model/llms, /model/imageModels, /model/rerankModels
    llms = ok_data(api_request("/model/llms", user, method="GET"))
    llm_names = {m["modelName"] for m in llms}
    assert {"gpt-5.4-mini", "text-only-chat"}.issubset(llm_names), llm_names
    gpt_info = [m for m in llms if m["modelName"] == "gpt-5.4-mini"][0]
    assert "image" in gpt_info["capabilities"]["inputModalities"]
    assert gpt_info["capabilities"]["thinking"]["defaultEffort"] == "none"

    img_models = ok_data(api_request("/model/imageModels", user, method="GET"))
    img_info = [m for m in img_models if m["modelName"] == "gpt-image-1"][0]
    assert img_info["spec"]["sizes"] == ["1024x1024", "1024x1536", "1536x1024"], img_info["spec"]

    rerank_models = ok_data(api_request("/model/rerankModels", user, method="GET"))
    assert any(m["modelName"] == "bge-reranker-v2-m3" for m in rerank_models), rerank_models
    print("[GATE 2 PASS] gateway test + /v1/models dryRun/apply sync + model endpoints", flush=True)

    # ------------------------------------------------------------------
    # GATE 3: Chat streaming reasoningEffort (none / high / reject off / heterogeneous failover)
    # ------------------------------------------------------------------
    # 3a: Reject legacy "off"
    bad_off = api_request("/chat/process", user, json={
        "characterUuid": character_uuid, "prompt": "hello",
        "modelPlatform": "argusgate", "modelName": "gpt-5.4-mini", "reasoningEffort": "off"
    })
    assert bad_off.status_code in (400, 200)
    if bad_off.status_code == 200:
        assert not bad_off.json().get("success", True), bad_off.text

    # 3b: reasoningEffort = "none"
    before_calls = len(stub_calls())
    res_none = run_chat_stream(user, character_uuid, "gpt-5.4-mini", "hello", reasoning_effort="none")
    assert "[DONE]" in res_none["events"] and "[THINKING]" not in res_none["events"], res_none
    assert "CHAT_OK:none" in res_none["answer"], res_none
    calls_none = [c for c in stub_calls()[before_calls:] if c["path"] == "/v1/chat/completions" and c["stream"]]
    assert len(calls_none) == 1 and calls_none[0]["reasoning_effort"] == "none", calls_none
    assert calls_none[0]["trace_id"].startswith("llm_"), calls_none[0]
    msg_effort = sql(f"select reasoning_effort from adi_character_message where conversation_uuid='{res_none['conv_uuid']}' and message_role=3")
    assert msg_effort == "none", msg_effort

    # 3c: reasoningEffort = "high"
    before_calls = len(stub_calls())
    before_rec_id = int(sql("select coalesce(max(id),0) from adi_llm_call_record"))
    res_high = run_chat_stream(user, character_uuid, "gpt-5.4-mini", "hello", reasoning_effort="high")
    assert "[DONE]" in res_high["events"] and "[THINKING]" in res_high["events"], res_high
    assert "step-1" in res_high["thinking"] and "step-2" in res_high["thinking"], res_high
    assert "CHAT_OK:high" in res_high["answer"], res_high
    calls_high = [c for c in stub_calls()[before_calls:] if c["path"] == "/v1/chat/completions" and c["stream"]]
    assert len(calls_high) == 1 and calls_high[0]["reasoning_effort"] == "high", calls_high
    rec_row = sql(f"select ai_model_id || '|' || reasoning_effort || '|' || reasoning_tokens || '|' || input_tokens || '|' || output_tokens from adi_llm_call_record where id > {before_rec_id} and source_type = 1 order by id desc limit 1")
    assert rec_row == f"{model_ids['gpt-5.4-mini']}|high|80|25|120", rec_row

    # 3d: Heterogeneous failover OPENAI (503) -> DASHSCOPE (enable_thinking=true, thinking_budget=16384)
    before_calls = len(stub_calls())
    before_rec_id = int(sql("select coalesce(max(id),0) from adi_llm_call_record"))
    res_fo = run_chat_stream(user, character_uuid, "gpt-5.4-mini", "R5_FAILOVER", reasoning_effort="high")
    assert "[DONE]" in res_fo["events"] and "FAILOVER_OK:qwen-plus:budget=16384" in res_fo["answer"], res_fo
    all_fo_chats = [c for c in stub_calls()[before_calls:] if c["path"] == "/v1/chat/completions"]
    calls_fo = [c for c in all_fo_chats if c["stream"]]
    assert len(calls_fo) == 2, calls_fo
    assert calls_fo[0]["model"] == "gpt-5.4-mini" and calls_fo[0]["status"] == 503
    assert calls_fo[1]["model"] == "qwen-plus" and calls_fo[1]["enable_thinking"] is True and calls_fo[1]["thinking_budget"] == 16384
    assert calls_fo[0]["trace_id"] == calls_fo[1]["trace_id"] and calls_fo[0]["trace_id"].startswith("llm_")
    bg_fo_chats = [c for c in all_fo_chats if not c["stream"]]
    for bg in bg_fo_chats:
        assert bg["reasoning_effort"] == "none" or bg["enable_thinking"] is False, bg
    new_recs = int(sql(f"select count(*) from adi_llm_call_record where id > {before_rec_id} and source_type = 1"))
    assert new_recs == 1, new_recs
    print(f"[GATE 3 PASS] reasoningEffort none/high (rec={rec_row}) + reject off + heterogeneous OPENAI->DASHSCOPE failover (trace={calls_fo[0]['trace_id']}, bgSyncNone={len(bg_fo_chats)})", flush=True)

    # ------------------------------------------------------------------
    # GATE 4: Multimodal >1.2 MiB PNG upload + Base64 quota safety + 400 INVALID_CAPABILITY
    # ------------------------------------------------------------------
    large_png = make_large_png(1_250_000)
    up = ok_data(api_request("/image/upload", user, files={"file": ("big_r5.png", large_png, "image/png")}))
    img_uuid = up["uuid"]
    before_calls = len(stub_calls())
    res_img = run_chat_stream(user, character_uuid, "gpt-5.4-mini", "describe image",
                              reasoning_effort="none", image_uuids=[img_uuid])
    assert "[DONE]" in res_img["events"], res_img
    assert f"IMAGE_OK:1:{len(large_png)}" in res_img["answer"], res_img
    calls_img = [c for c in stub_calls()[before_calls:] if c["path"] == "/v1/chat/completions" and c["stream"]]
    assert len(calls_img) == 1 and calls_img[0]["image_decoded_bytes"] == [len(large_png)], calls_img

    # Direct ArgusGate capability probe: image on text-only-chat -> 400 INVALID_CAPABILITY
    tiny_b64 = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2dIAAAAASUVORK5CYII="
    cap_probe = gateway_probe("POST", "/v1/chat/completions", {
        "model": "text-only-chat",
        "messages": [{"role": "user", "content": [
            {"type": "text", "text": "hi"},
            {"type": "image_url", "image_url": {"url": tiny_b64}},
        ]}],
    })
    assert cap_probe["status"] == 400 and json.loads(cap_probe["body"])["error"]["code"] == "INVALID_CAPABILITY", cap_probe

    # ZhiMesh guard also blocks image on text-only-chat
    res_blocked = run_chat_stream(user, character_uuid, "text-only-chat", "describe image", image_uuids=[img_uuid])
    assert "[ERROR]" in res_blocked["events"] and "[DONE]" not in res_blocked["events"], res_blocked
    print(f"[GATE 4 PASS] multimodal {len(large_png)}B PNG passed tight quota + 400 INVALID_CAPABILITY", flush=True)

    # ------------------------------------------------------------------
    # GATE 5: Knowledge Base (/v1/embeddings + DashScope /v1/rerank + background sync none)
    # ------------------------------------------------------------------
    kb = ok_data(api_request("/knowledge-base/saveOrUpdate", user, json={
        "title": "R5 Joint KB",
        "ownerType": "PERSONAL",
        "ingestTokenEstimator": "openai",
        "ingestModelId": model_ids["gpt-5.4-mini"],
        "rerankModelId": model_ids["bge-reranker-v2-m3"],
        "rerankTopN": 2,
        "isStrict": False,
    }))["uuid"]
    before_calls = len(stub_calls())
    docs = [
        ("files", ("target.txt", "The R5_TARGET observatory project archive number is ORBIT729.", "text/plain")),
        ("files", ("noise.txt", "The observatory project weather log records clear skies and mild wind.", "text/plain")),
    ]
    uploaded = ok_data(api_request(f"/knowledge-base/uploadDocs/{kb}", user, files=docs,
                                   data={"indexAfterUpload": "true", "indexTypes": "embedding,fulltext"}))
    assert len(uploaded) == 2 and all(item["indexQueued"] for item in uploaded), uploaded

    deadline = time.monotonic() + 90
    while True:
        done_cnt = int(sql("select count(*) from adi_knowledge_base_index_task where status='SUCCEEDED'"))
        failed_cnt = int(sql("select count(*) from adi_knowledge_base_index_task where status='FAILED'"))
        assert failed_cnt == 0, sql("select index_type || ':' || error_message from adi_knowledge_base_index_task where status='FAILED'")
        if done_cnt >= 4:
            break
        assert time.monotonic() < deadline, sql("select index_type || ':' || status from adi_knowledge_base_index_task")
        time.sleep(1)

    emb_calls = [c for c in stub_calls()[before_calls:] if c["path"] == "/v1/embeddings"]
    assert len(emb_calls) >= 1 and all(c["dimensions"] == 1536 for c in emb_calls), emb_calls

    # Run KB QA -> exercises knowledge /v1/embeddings + /v1/rerank (DashScope translation) + chat
    before_qa_calls = len(stub_calls())
    qa = ok_data(api_request(f"/knowledge-base/qa/add/{kb}", user, json={
        "question": "What is the observatory project archive number?",
        "modelName": "gpt-5.4-mini",
    }))
    qa_events, qa_chunks = [], []
    with api_request(f"/knowledge-base/qa/process/{qa['uuid']}", user, json={}, stream=True) as resp:
        assert resp.status_code == 200
        qa_event = ""
        for raw_line in resp.iter_lines(chunk_size=1):
            line = raw_line.decode("utf-8", "replace")
            if not line:
                qa_event = ""
            elif line.startswith("event:"):
                qa_event = line[6:].strip()
                qa_events.append(qa_event)
            elif line.startswith("data:") and not line.startswith("data: [META]"):
                txt = line[5:].strip()
                if qa_event not in ("[START]", "[DONE]", "[STATE_CHANGED]") and txt:
                    qa_chunks.append(txt)
    assert "[DONE]" in qa_events and "ORBIT729" in "".join(qa_chunks), (qa_events, qa_chunks)
    qa_calls = stub_calls()[before_qa_calls:]
    rerank_calls = [c for c in qa_calls if "rerank" in c["path"]]
    assert len(rerank_calls) >= 1, qa_calls
    sync_bg_chats = [c for c in qa_calls if c["path"] == "/v1/chat/completions" and not c["stream"]]
    for bg in sync_bg_chats:
        assert bg["reasoning_effort"] == "none" or bg["enable_thinking"] is False, bg
    print(f"[GATE 5 PASS] KB /v1/embeddings ({len(emb_calls)} calls) + DashScope /v1/rerank ({len(rerank_calls)} calls) + bg sync none", flush=True)

    # ------------------------------------------------------------------
    # GATE 6: Image Generation (/v1/images/generations + >4 MiB b64_json + invalid size)
    # ------------------------------------------------------------------
    before_calls = len(stub_calls())
    draw_resp = ok_data(api_request("/draw/generation", user, json={
        "interactingMethod": 1,
        "modelName": "gpt-image-1",
        "prompt": "a shiba inu coding in java",
        "size": "1024x1024",
        "quality": "medium",
        "number": 1,
    }))
    draw_uuid = draw_resp["uuid"]
    deadline = time.monotonic() + 60
    detail = None
    while time.monotonic() < deadline:
        detail = ok_data(api_request(f"/draw/detail/{draw_uuid}", user, method="GET"))
        if detail["processStatus"] == 3:
            break
        assert detail["processStatus"] != 2, detail
        time.sleep(0.5)
    assert detail and detail["processStatus"] == 3 and len(detail.get("imageUrls") or []) == 1, detail
    img_gen_calls = [c for c in stub_calls()[before_calls:] if c["path"] == "/v1/images/generations"]
    assert len(img_gen_calls) == 1 and img_gen_calls[0]["size"] == "1024x1024", img_gen_calls

    # Probe >4 MiB b64_json directly through ArgusGate (verifies max-response-bytes: 16777216)
    b64_probe = gateway_probe("POST", "/v1/images/generations", {
        "model": "gpt-image-1", "prompt": "large b64 test", "n": 1,
        "size": "1024x1024", "quality": "medium", "response_format": "b64_json",
    })
    assert b64_probe["status"] == 200 and b64_probe["len"] > 4_500_000, b64_probe

    # Probe invalid size "auto" -> 400 INVALID_CAPABILITY
    bad_size = gateway_probe("POST", "/v1/images/generations", {
        "model": "gpt-image-1", "prompt": "bad size", "n": 1, "size": "auto",
    })
    assert bad_size["status"] == 400 and json.loads(bad_size["body"])["error"]["code"] == "INVALID_CAPABILITY", bad_size
    print(f"[GATE 6 PASS] /v1/images/generations DrawService + {b64_probe['len']}B b64_json + 400 INVALID_CAPABILITY", flush=True)

    # ------------------------------------------------------------------
    # GATE 7: ArgusGate non-double-billing & Credential leak scan
    # ------------------------------------------------------------------
    gw_logs = compose("logs", "--no-log-prefix", "argusgate")
    assert "promptTokens=25 completionTokens=120 totalTokens=145" in gw_logs, "Missing expected token accounting line in argusgate logs"
    assert "reasoningTokens=80" in gw_logs, "Missing reasoningTokens=80 in argusgate logs"

    all_logs = compose("logs", "--no-log-prefix") + compose("exec", "-T", "api", "cat", "/data/zhimesh-logs/app.log")
    for secret_name in (
        "R5_GATEWAY_KEY",
        "R5_OPENAI_KEY",
        "R5_DASHSCOPE_KEY",
        "S1B_PASSWORD",
        "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
        "ZHIMESH_CORE_DB_PASSWORD",
        "ZHIMESH_REDIS_PASSWORD",
        "ZHIMESH_ENCRYPT_AES_KEY",
    ):
        assert os.environ[secret_name] not in all_logs, f"Secret leaked in logs: {secret_name}"
    print("[GATE 7 PASS] non-double-billing reasoningTokens verified & zero credential leaks", flush=True)
    print("ALL R5 JOINT VERIFICATION GATES PASSED!", flush=True)


if __name__ == "__main__":
    configure()
    try:
        run()
    except Exception:
        for svc in ("argusgate", "api", "knowledge", "indexing-worker"):
            try:
                print(f"=== LOGS {svc} ===", file=sys.stderr, flush=True)
                print(compose("logs", "--tail=120", svc), file=sys.stderr, flush=True)
            except Exception:
                pass
        raise
    finally:
        compose("down", "--volumes")
