"""Run from docker/ with S1B_DIR pointing at the isolated build directory."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
import uuid

import bcrypt

from reconcile import REJECTIONS, provider_calls, reconcile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))


def configure():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    if not os.environ.get("S1C_API_KEY"):
        raise RuntimeError("Set a fresh S1C_API_KEY for this run")
    os.environ.update(
        COMPOSE_PROJECT_NAME="zhimesh-s1c-" + secrets.token_hex(4),
        COMPOSE_FILE="docker-compose.yml:docker-compose.s1b-test.yml:docker-compose.s1c-test.yml",
        COMPOSE_DISABLE_ENV_FILE="1", ZHIMESH_DB_HOST="postgres", IMAGE_VERSION="s51",
        HTTP_PORT=os.getenv("HTTP_PORT", "18762"), S1B_ADMIN_EMAIL="admin@s1c.invalid",
        S1B_KEY_HASH=hashlib.sha256(os.environ["S1C_API_KEY"].encode()).hexdigest(),
        ZHIMESH_ENCRYPT_AES_KEY=secrets.token_hex(8), S1C_LIMIT="1000000",
    )
    for name in ("S1B_PASSWORD", "S1C_PROVIDER_KEY", "POSTGRES_PASSWORD", "ZHIMESH_REDIS_PASSWORD",
                 "ZHIMESH_CORE_DB_PASSWORD", "ZHIMESH_KNOWLEDGE_DB_PASSWORD",
                 "ZHIMESH_WORKER_DB_PASSWORD", "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN"):
        os.environ[name] = secrets.token_hex(16)
    os.environ["S1B_HASH"] = bcrypt.hashpw(os.environ["S1B_PASSWORD"].encode(),
                                          bcrypt.gensalt(10, prefix=b"2a")).decode()


def sql(statement):
    return lab.compose("exec", "-T", "postgres", "psql", "-XAt", "-U", "postgres",
                       "-d", "zhimesh", "-v", "ON_ERROR_STOP=1", "-c", statement)


def setup():
    print("project", os.environ["COMPOSE_PROJECT_NAME"])
    lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
    with Path("../scripts/s1c/init.sql").open() as fixture:
        subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-Xq",
                        "-U", "postgres", "-d", "zhimesh"], stdin=fixture, check=True,
                       stdout=subprocess.DEVNULL)
    lab.compose("exec", "-T", "postgres", "bash", "/roles.sh")
    lab.compose("up", "-d", "--wait", "api", "knowledge", "indexing-worker", "gateway", "argusgate")
    os.environ["S1B_CHARACTER"] = sql("select c.uuid from adi_character c join adi_user u "
                                      "on c.user_id=u.id where u.email='user@s1b.invalid'")
    assert "api:9999/" in lab.compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")


def register(admin):
    response = lab.request("/admin/model-platform/add", admin, json={
        "name": "argusgate", "title": "ArgusGate", "baseUrl": "http://argusgate:8080/v1",
        "isOpenaiApiCompatible": True, "isProxyEnable": False, "apiKey": os.environ["S1C_API_KEY"]
    })
    assert response.status_code == 200 and response.json()["success"]
    return response.json()["data"]["id"]


def bind(admin, platform):
    model_id = int(sql("select id from adi_ai_model where name='s1c-chat' and is_enable"))
    lab.data(lab.request("/admin/model/edit", admin, json={"id": model_id, "platform": platform}))
    assert sql(f"select platform from adi_ai_model where id={model_id}") == platform


def chat(token, platform, prompt):
    body = lab.chat(token, prompt)
    body.update(modelPlatform=platform, modelName="s1c-chat")
    return body


def workflow(user, platform):
    flow = lab.data(lab.request("/workflow/add", user, json={
        "title": "S1-C", "remark": "Two model calls", "isPublic": False}))
    start = flow["nodes"][0]["uuid"]
    nodes, edges = [], []
    for kind, config in [
        ("Answer", {"prompt": "S1C_STEP_ONE", "model_name": "s1c-chat", "model_platform": platform}),
        ("Answer", {"prompt": "S1C_STEP_TWO", "model_name": "s1c-chat", "model_platform": platform}),
        ("End", {"result": "completed-s1c"}),
    ]:
        component = int(sql(f"select id from adi_workflow_component where name='{kind}'"))
        target = uuid.uuid4().hex
        nodes.append(dict(uuid=target, workflowComponentId=component, title=kind + str(len(nodes)),
                          inputConfig={"user_inputs": [], "ref_inputs": []}, nodeConfig=config,
                          positionX=200 * (1 + len(nodes)), positionY=100))
        edges.append(dict(uuid=uuid.uuid4().hex, sourceNodeUuid=start, targetNodeUuid=target,
                          sourceHandle="", isNew=True))
        start = target
    lab.data(lab.request("/workflow/update", user, json=dict(uuid=flow["uuid"], nodes=nodes, edges=edges,
                                                             deleteNodes=[], deleteEdges=[])))
    return lab.data(lab.request("/external-api-key/workflow/" + flow["uuid"], user, json={}))["rawKey"]


def stream(user, platform, kb, scenario):
    if scenario in ("kb", "kb_error"):
        question = lab.QUESTION if scenario == "kb" else "S1C_ERROR " + lab.QUESTION
        qa = lab.data(lab.request("/knowledge-base/qa/add/" + kb, user,
                                  json={"question": question, "modelName": "s1c-chat"}))
        path, body = "/knowledge-base/qa/process/" + qa["uuid"], {}
    else:
        prompt = {"error": "S1C_ERROR", "failover": "thanks"}.get(scenario, "hello")
        path, body = "/chat/process", chat(user, platform, prompt)
    started = time.monotonic()
    events, chunks, times = [], [], []
    with lab.request(path, user, json=body, stream=True) as response:
        trace = response.headers["X-Trace-Id"]
        assert response.status_code == 200 and response.headers["Content-Type"].startswith("text/event-stream")
        for raw in response.iter_lines(chunk_size=1):
            line = raw.decode()
            if line.startswith("event:"):
                events.append(line[6:])
            error_data = line.startswith("data:") and events[-1:] == ["[ERROR]"]
            if (line.startswith("data: ") or error_data) and not line.startswith("data: [META]"):
                chunks.append(line[5:].strip())
                times.append(round((time.monotonic() - started) * 1000))
    print(platform, scenario, trace, events, times, chunks)
    if scenario in REJECTIONS:
        assert "[ERROR]" in events and "[DONE]" not in events
        if scenario == "quota":
            assert len(chunks) == 1 and not chunks[0].startswith("{")
            assert "quota" in chunks[0].lower() or "配额" in chunks[0]
        else:
            assert len(chunks) == 1
            error = json.loads(chunks[0])["error"]
            assert error["message"]
            expected = ("400", "test_error") if platform == "stub" else ("BAD_REQUEST", "invalid_request_error")
            assert (error["code"], error["type"]) == expected
    else:
        assert events[0] == "[START]" and events[-1] == "[DONE]"
        assert chunks == ["first", "second", "ORBIT729" if scenario == "kb" else "hello"]
        assert all(b - a >= 100 for a, b in zip(times, times[1:]))
    return trace


def exercise(user, platform, kb, scenario):
    start_id = int(sql("select coalesce(max(id),0) from adi_llm_call_record"))
    start_calls = len(provider_calls(lab.compose))
    if scenario == "workflow":
        key = workflow(user, platform)
        response = lab.request("/ext/v1/workflow/run", key, json={"inputs": [], "response_mode": "blocking"})
        trace = response.headers["X-Trace-Id"]
        result = lab.data(response)
        print("workflow", trace, result["status"])
        assert result["status"] == "completed" and "completed-s1c" in str(result["outputs"])
    else:
        trace = stream(user, platform, kb, scenario)
    reconcile(lab.compose, sql, platform, scenario, trace, start_id, start_calls)


def quota(limit):
    os.environ["S1C_LIMIT"] = str(limit)
    lab.compose("up", "-d", "--wait", "--no-deps", "argusgate")


def quota_probe():
    # Send credentials only on stdin, never in argv, and use a separate trace.
    probe = """
import json, sys, urllib.request, urllib.error, uuid
trace = uuid.uuid4().hex
request = urllib.request.Request("http://argusgate:8080/v1/chat/completions",
    data=json.dumps({"model":"s1c-chat","messages":[{"role":"user","content":"hello"}]}).encode(),
    headers={"Content-Type":"application/json","X-Trace-Id":trace,"Authorization":"Bearer " + sys.stdin.read()})
try:
    urllib.request.urlopen(request, timeout=10)
except urllib.error.HTTPError as error:
    assert error.code == 429
    assert json.load(error)["error"]["code"] == "LLM_QUOTA_EXCEEDED"
    delay = int(error.headers["Retry-After"])
    assert 0 < delay <= 86400
    print("quota_probe", trace, error.code, "retry_after_s", delay)
else:
    raise AssertionError("Expected quota rejection")
"""
    subprocess.run(["docker", "compose", "exec", "-T", "stub", "python", "-c", probe],
                   input=os.environ["S1C_API_KEY"], text=True, check=True)


def run():
    setup()
    admin, user = lab.login("admin"), lab.login("user")
    platform_id = register(admin)
    kb = lab.create_kb(user, "S1-C", "ORBIT729")
    deadline = time.monotonic() + 60
    while sql("select count(*) from adi_knowledge_base_index_task "
              "where index_type='FULLTEXT' and status='SUCCEEDED'") != "2":
        assert time.monotonic() < deadline, "Indexing timed out"
        time.sleep(0.5)
    for platform in ("stub", "argusgate"):
        bind(admin, platform)
        for scenario in ("chat", "kb", "workflow", "error", "kb_error"):
            exercise(user, platform, kb, scenario)
    exercise(user, "argusgate", kb, "failover")
    quota(1)
    quota_probe()
    exercise(user, "argusgate", kb, "quota")
    quota(1000000)
    exercise(user, "argusgate", kb, "recovered")
    started = time.monotonic()
    bind(admin, "stub")
    exercise(user, "stub", kb, "rollback")
    lab.data(lab.request(f"/admin/model-platform/del/{platform_id}", admin, json={}))
    assert sql("select count(*) from adi_model_platform where name='argusgate' and not is_deleted") == "0"
    print("rollback_ms", round((time.monotonic() - started) * 1000))
    logs = lab.compose("logs", "--no-log-prefix") + lab.compose("exec", "-T", "api", "cat",
                                                                "/data/zhimesh-logs/app.log")
    for name in ("S1C_API_KEY", "S1C_PROVIDER_KEY", "S1B_PASSWORD", "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
                 "ZHIMESH_CORE_DB_PASSWORD", "ZHIMESH_REDIS_PASSWORD", "ZHIMESH_ENCRYPT_AES_KEY"):
        assert os.environ[name] not in logs, f"Credential appeared in logs: {name}"
    assert sql("select count(*) from adi_llm_call_record") == "11"
    print("credential_scan clean")


if __name__ == "__main__":
    configure()
    from s1b import verify as lab

    try:
        run()
    finally:
        lab.compose("down", "--volumes")
