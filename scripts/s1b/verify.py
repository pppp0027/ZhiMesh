"""Replay S1-B against the local Compose lab from docker/."""
import os
import subprocess
import sys
import time
import uuid
from concurrent.futures import ThreadPoolExecutor

import requests


BASE = "http://127.0.0.1:" + os.environ["HTTP_PORT"] + "/api"
ADMIN = "/admin/model/search?currentPage=1&pageSize=10"
EXT = "/ext/v1/knowledge"
QUESTION = "What is the observatory project archive number?"
PASSWORD = os.environ["S1B_PASSWORD"]


def compose(*args):
    return subprocess.check_output(["docker", "compose", *args], text=True).strip()


def redis(*args):
    return compose("exec", "-T", "redis", "redis-cli", "--raw", *args)


def request(path, token=None, method="POST", **kwargs):
    headers = kwargs.pop("headers", {})
    if token:
        headers["Authorization"] = token
    headers.setdefault("X-Trace-Id", uuid.uuid4().hex)
    return requests.request(method, BASE + path, headers=headers, timeout=90, **kwargs)


def data(response):
    assert response.status_code == 200, response.status_code
    result = response.json()
    assert result["success"], (result.get("code"), result.get("msg"))
    return result.get("data")


def login(name):
    email = os.environ["S1B_ADMIN_EMAIL"] if name == "admin" else "user@s1b.invalid"
    return data(request("/auth/login", json={"email": email, "password": PASSWORD}))["token"]


def chat(token, prompt):
    character = os.environ["S1B_CHARACTER"]
    conversation = data(request("/conversation/add", token, json={
        "characterUuid": character, "title": "S1-B"
    }))
    return {"conversationUuid": conversation["uuid"], "prompt": prompt,
            "modelPlatform": "stub", "modelName": "local-test"}


def create_kb(token, title, marker):
    kb = data(request("/knowledge-base/saveOrUpdate", token, json={
        "title": title, "ownerType": "PERSONAL", "ingestTokenEstimator": "openai", "isStrict": False
    }))["uuid"]
    files = [("files", ("observatory.txt", f"The observatory project archive number is {marker}.",
                        "text/plain")), ("files", ("info.txt", "The observatory telescope is blue.", "text/plain"))]
    uploaded = data(request("/knowledge-base/uploadDocs/" + kb, token, files=files,
                            data={"indexAfterUpload": "true", "indexTypes": "fulltext"}))
    assert len(uploaded) == 2 and all(item["indexQueued"] and item["parsed"] for item in uploaded)
    data(request("/external-api-key/knowledge/" + kb, token))
    return kb


def timed_stream(token, path, body, expected, count=1):
    started = time.monotonic()
    with request(path, token, json=body, stream=True) as response:
        assert response.status_code == 200, response.status_code
        assert response.headers["Content-Type"].startswith("text/event-stream")
        events = []
        text = []
        for line in response.iter_lines(chunk_size=1):
            if line.startswith(b"event:") or line.startswith(b":"):
                events.append(line.decode())
            if line.startswith(b"data: ") and not line.startswith(b"data: [META]"):
                text.append((line[6:].decode(), round((time.monotonic() - started) * 1000)))
        ms = round((time.monotonic() - started) * 1000)
        print(path, response.headers["X-Trace-Id"], "ms", ms, "events", events,
              "chunks", len(text), "first_ms", [t for _, t in text[:3]])
        assert events[0] == "event:[START]" and events[-1] == "event:[DONE]"
        assert [part for part, _ in text] == expected * count
        assert text[1][1] - text[0][1] >= 150
        if count > 1:
            assert ms > 60000


def sockets(service):
    tcp = compose("exec", "-T", service, "cat", "/proc/net/tcp", "/proc/net/tcp6")
    return {row.split()[1] for row in tcp.splitlines()
            if row.split()[2].endswith(":270F") and row.split()[3] == "01"}


def abort(token, service, concurrent=False):
    active = "user:active-sse:" + os.environ["S1B_USER_ID"]
    payload = chat(token, "s1b-abort")
    extra = chat(token, "second") if concurrent else None
    with request("/chat/process", token, json=payload, stream=True) as response:
        trace = response.headers["X-Trace-Id"]
        # Keep the iterator alive until the deliberate client disconnect.
        lines = response.iter_lines(chunk_size=512)
        assert any(line.startswith(b"data: xxx") for line in lines)
        assert redis("SCARD", active) == "1"
        if concurrent:
            second = request("/chat/process", token, json=extra)
            print("concurrent", second.status_code, second.content[:120].decode())
            assert b"event:[ERROR]" in second.content
        before = sockets(service)
        assert before
    started = time.monotonic()
    evidence = {}
    while time.monotonic() - started < 10:
        if "closed" not in evidence:
            closed = before - sockets(service)
            if closed:
                evidence["closed"] = sorted(closed)
        if "redis" not in evidence and redis("SCARD", active) == "0":
            evidence["redis"] = "1->0"
        if "stub" not in evidence and "cancelled " + trace in compose("logs", "--tail=100", "stub"):
            evidence["stub"] = "cancelled"
        if len(evidence) == 3:
            break
        time.sleep(0.2)
    print("disconnect", trace, evidence, "ms", round(1000 * (time.monotonic() - started)))
    assert len(evidence) == 3


def streams(token, gateway):
    service = "argusgate" if gateway else "gateway"
    timed_stream(token, "/chat/process", chat(token, "s1b-chat"), ["first", "second", "[]"])
    timed_stream(token, "/chat/process", chat(token, "s1b-long"), ["tick"], 65)
    abort(token, service)
    abort(token, service, concurrent=True)
    qa = data(request("/knowledge-base/qa/add/" + os.environ["S1B_A"], token,
                      json={"question": QUESTION, "modelName": "local-test"}))
    timed_stream(token, "/knowledge-base/qa/process/" + qa["uuid"], {},
                 ["first", "second", "ORBIT729"])


def business(token):
    for path in ("/", "/admin/"):
        page = requests.get(BASE[:-4] + path, timeout=10)
        assert page.status_code == 200 and "text/html" in page.headers["Content-Type"]
    captcha_id = uuid.uuid4().hex
    captcha = request("/auth/register/captcha", method="GET", params={"captchaId": captcha_id})
    assert captcha.status_code == 200 and captcha.headers["Content-Type"].startswith("image/")
    code = redis("GET", "auth:register:captcha:" + captcha_id)
    data(request("/auth/register", json={"email": captcha_id[:12] + "@s1b.invalid",
                                         "password": PASSWORD, "captchaId": captcha_id,
                                         "captchaCode": code}))
    admin = login("admin")
    assert data(request(ADMIN, admin, json={}))["total"] > 0
    spoof = {"X-User-Id": "1", "X-Caller-Admin": "true", "X-Role": "ADMIN",
             "X-Team-Id": "1", "X-Is-Admin": "true", "X-Gateway-Owner": "admin"}
    for credential in (None, token):
        response = request(ADMIN, credential, headers=spoof.copy(), json={})
        assert response.status_code == 401
    print("frontends, signup, login, admin search and spoof rejection OK")


def uploads(token):
    for size in (2 * 1024**2, 10 * 1024**2 - 1024):
        content = b"x" * size
        info = data(request("/file/upload", token, files={"file": ("sample.txt", content)}))
        downloaded = request("/file/" + info["uuid"] + ".txt", method="GET",
                             params={"token": token, "source": "s1b a+b"})
        assert downloaded.status_code == 200 and downloaded.content == content
        print("upload and query download", size, downloaded.status_code)
    for size, count in ((10 * 1024**2 + 1, 1), (7 * 1024**2, 3), (8 * 1024**2, 3)):
        files = [("file", ("big.txt", b"x" * size))] * count
        result = request("/file/upload", token, files=files)
        print("oversize", size, count, result.status_code, result.json().get("code"))
        if result.status_code == 413:
            assert count * size > 22 * 1024**2
        else:
            assert result.status_code == 200 and result.json()["code"] == "B0003"


def keys(token):
    def reveal(resource, identifier):
        path = f"/external-api-key/{resource}/{identifier}/reveal"
        return data(request(path, token))["rawKey"]

    return (reveal("knowledge", os.environ["S1B_A"]),
            reveal("knowledge", os.environ["S1B_B"]),
            reveal("character", os.environ["S1B_CHARACTER"]))


def ext_call(key, gateway_key):
    payload = {"query": QUESTION, "model": "local-test", "response_mode": "blocking"}
    headers = {"X-API-Key": os.environ["S1B_EXT_KEY"]} if gateway_key else {}
    return request(EXT, key, headers=headers, json=payload)


def ext(token, gateway):
    a, b, other = keys(token)
    cases = [("E2", "ext-" + uuid.uuid4().hex, None), ("E3a", other, None),
             ("E3b-A", a, "ORBIT729"), ("E3b-B", b, "LUNAR483"), ("E4", a, "ORBIT729")]
    for name, key, answer in cases:
        result = ext_call(key, gateway)
        trace = result.request.headers["X-Trace-Id"]
        print(name, trace, result.status_code)
        if answer:
            assert data(result)["answer"] == answer
        else:
            assert result.status_code == 401
        assert trace in compose("exec", "-T", "api", "cat", "/data/zhimesh-logs/app.log")


def methods():
    for path in (EXT, ADMIN, "/chat/process"):
        result = request(path, method="DELETE")
        print("DELETE", path, result.status_code, result.request.headers["X-Trace-Id"])
        assert result.status_code == 405


def limits(token):
    def burst(path, count, gateway_key=False):
        def one(i):
            headers = {"X-Forwarded-For": f"192.0.2.{i + 1}", "X-Real-IP": f"192.0.2.{i + 1}"}
            if gateway_key:
                headers["X-API-Key"] = os.environ["S1B_EXT_KEY"]
            method = "GET" if path == "/model/llms" else "POST"
            response = request(path, token, method, headers=headers, json={})
            return response.status_code, response.headers.get("Content-Type", "")
        with ThreadPoolExecutor(max_workers=16) as pool:
            results = list(pool.map(one, range(count)))
        counts = {status: results.count(status) for status in set(results)}
        print("burst", path, counts)
        return results

    admin = burst(ADMIN, 18)
    assert any(status == 429 for status, _ in admin)
    assert all(status == 200 for status, _ in burst("/model/llms", 18))
    ext_results = burst(EXT, 55, gateway_key=True)
    assert any(status == 429 and "json" in mime for status, mime in ext_results)
    assert any(status == 429 and "html" in mime for status, mime in ext_results)


def missing_key(token, label):
    result = ext_call(keys(token)[0], False)
    trace = result.request.headers["X-Trace-Id"]
    reached_core = trace in compose("exec", "-T", "api", "cat", "/data/zhimesh-logs/app.log")
    print(label, result.status_code, trace, "reached_core", reached_core)
    assert result.status_code == 401 and not reached_core
    access = compose("logs", "--tail=200", "argusgate")
    assert any(trace in line and "upstreamAttempts=0" in line and "authFailure=missing" in line
               for line in access.splitlines())


def main(mode):
    if os.environ["COMPOSE_PROJECT_NAME"] != "zhimesh-s1b" or not __debug__:
        sys.exit("Use the zhimesh-s1b lab with Python assertions enabled")
    if mode in ("gateway", "legacy"):
        assert "argusgate:8080" in compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")
    else:
        assert "api:9999/" in compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")
    token = login("user")
    if mode == "prepare":
        data(request("/external-api-key/character/" + os.environ["S1B_CHARACTER"], token))
        print("S1B_A=" + create_kb(token, "S1B-A", "ORBIT729"))
        print("S1B_B=" + create_kb(token, "S1B-B", "LUNAR483"))
        return
    if mode == "legacy":
        missing_key(token, "legacy Authorization only")
        return
    assert mode in ("direct", "gateway", "rollback")
    gateway = mode == "gateway"
    business(token)
    uploads(token)
    if mode == "rollback":
        assert data(ext_call(keys(token)[0], False))["answer"] == "ORBIT729"
        timed_stream(token, "/chat/process", chat(token, "s1b-chat"), ["first", "second", "[]"])
        return
    create_kb(token, "batch-" + uuid.uuid4().hex[:8], "BATCH")
    print("batch 2/2 parsed and queued")
    streams(token, gateway)
    ext(token, gateway)
    if gateway:
        methods()
        missing_key(token, "E1")
        limits(token)


if __name__ == "__main__":
    main(sys.argv[1])
