"""Multi-endpoint fake upstream provider for isolated ZhiMesh <-> ArgusGate R5 joint verification.

Supports:
- POST /v1/chat/completions (OPENAI & DASHSCOPE dialects, streaming SSE & blocking JSON,
  reasoning_effort / enable_thinking + thinking_budget, image_url inspection, 503 failover trigger)
- POST /v1/embeddings (1536-dim deterministic unit vectors)
- POST /api/v1/services/rerank/text-rerank/text-rerank (DashScope native rerank dialect)
- POST /v1/images/generations (url pointing at /stub-image.png and >4.5 MiB b64_json probe)
- GET  /stub-image.png (valid PNG binary for DrawService download)
- GET  /__calls (recorded call audit log for deterministic assertions)
"""
import base64
import hashlib
import json
import math
import os
import struct
import threading
import time
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.Lock()
CALLS = []


def make_png(width=4, height=4, fill_rgb=(32, 128, 224)):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    row = b"\x00" + bytes(fill_rgb) * width
    raw = row * height
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


SMALL_PNG = make_png(16, 16)
LARGE_B64_PNG = base64.b64encode(make_png(16, 16) + b"\x00" * (3_600_000)).decode("ascii")


def deterministic_embedding(text, dim=1536):
    digest = hashlib.sha256(text.encode("utf-8")).digest()
    raw = [(((digest[i % len(digest)] / 255.0) - 0.5) * 0.15) for i in range(dim)]
    lower = text.lower()
    if "observatory" in lower or "archive" in lower or "orbit729" in lower:
        for i in range(min(64, dim)):
            raw[i] += 1.0
    norm = math.sqrt(sum(v * v for v in raw)) or 1.0
    return [round(v / norm, 6) for v in raw]


def record(entry):
    with LOCK:
        CALLS.append(entry)
    print(json.dumps(entry, ensure_ascii=False), flush=True)


class Provider(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _expected_key(self, model, path):
        if "rerank" in path or model == "qwen-plus":
            return os.environ["R5_DASHSCOPE_KEY"]
        return os.environ["R5_OPENAI_KEY"]

    def _check_auth(self, model, path):
        expected = "Bearer " + self._expected_key(model, path)
        if self.headers.get("Authorization") != expected:
            self.send_error(401)
            return False
        return True

    def do_GET(self):
        if self.path == "/stub-image.png":
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(SMALL_PNG)))
            self.end_headers()
            self.wfile.write(SMALL_PNG)
            return
        if self.path == "/__calls":
            with LOCK:
                payload = json.dumps(CALLS, ensure_ascii=False).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        self.send_error(404)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length)
        body = json.loads(raw.decode("utf-8"))
        trace_id = self.headers.get("X-Trace-Id", "")

        if self.path == "/v1/chat/completions":
            self._handle_chat(body, trace_id, length)
        elif self.path == "/v1/embeddings":
            self._handle_embeddings(body, trace_id)
        elif self.path == "/api/v1/services/rerank/text-rerank/text-rerank":
            self._handle_dashscope_rerank(body, trace_id)
        elif self.path == "/v1/images/generations":
            self._handle_images(body, trace_id)
        else:
            self.send_error(404)

    def _handle_chat(self, body, trace_id, raw_len):
        model = body.get("model", "")
        if not self._check_auth(model, self.path):
            return
        messages = body.get("messages", [])
        text_dump = json.dumps(messages, ensure_ascii=False)
        image_bytes = []
        for msg in messages:
            content = msg.get("content")
            if isinstance(content, list):
                for part in content:
                    if part.get("type") == "image_url":
                        url = part.get("image_url", {}).get("url", "")
                        if ";base64," in url:
                            b64 = url.split(";base64,", 1)[1]
                            image_bytes.append(len(base64.b64decode(b64)))

        stream = bool(body.get("stream", False))
        reasoning_effort = body.get("reasoning_effort")
        enable_thinking = body.get("enable_thinking")
        thinking_budget = body.get("thinking_budget")

        status = 200
        if "R5_FAILOVER" in text_dump and model == "gpt-5.4-mini":
            status = 503

        record(dict(
            at=time.time_ns(),
            path=self.path,
            model=model,
            trace_id=trace_id,
            stream=stream,
            raw_len=raw_len,
            reasoning_effort=reasoning_effort,
            enable_thinking=enable_thinking,
            thinking_budget=thinking_budget,
            image_count=len(image_bytes),
            image_decoded_bytes=image_bytes,
            status=status,
        ))

        if status != 200:
            err = json.dumps({"error": {"message": "primary overloaded", "type": "server_error", "code": "503"}}).encode()
            self.send_response(503)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(err)))
            self.end_headers()
            self.wfile.write(err)
            return

        thinking_active = (
            (reasoning_effort in ("low", "medium", "high"))
            or (enable_thinking is True)
        )
        if image_bytes:
            answer = f"IMAGE_OK:{len(image_bytes)}:{image_bytes[0]}"
        elif "ORBIT729" in text_dump:
            answer = "ORBIT729"
        elif "R5_FAILOVER" in text_dump:
            answer = f"FAILOVER_OK:{model}:budget={thinking_budget}"
        else:
            answer = f"CHAT_OK:{reasoning_effort or ('dashscope:' + str(enable_thinking))}"

        reasoning_tokens = 80 if thinking_active else 0
        prompt_tokens = 25
        completion_tokens = 120 if thinking_active else 20
        usage = {
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
            "total_tokens": prompt_tokens + completion_tokens,
        }
        if thinking_active:
            usage["completion_tokens_details"] = {"reasoning_tokens": reasoning_tokens}

        base = {"id": "chatcmpl-r5", "model": model, "created": int(time.time())}
        if not stream:
            choice = {
                "index": 0,
                "message": {"role": "assistant", "content": answer},
                "finish_reason": "stop",
            }
            if thinking_active:
                choice["message"]["reasoning_content"] = "blocking-thought"
            payload = json.dumps(dict(base, choices=[choice], usage=usage)).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        if thinking_active:
            self._sse(dict(base, choices=[{"index": 0, "delta": {"role": "assistant", "reasoning_content": "step-1 "}}]))
            time.sleep(0.05)
            self._sse(dict(base, choices=[{"index": 0, "delta": {"reasoning_content": "step-2"}}]))
            time.sleep(0.05)
        self._sse(dict(base, choices=[{"index": 0, "delta": {"role": "assistant", "content": answer}}]))
        self._sse(dict(base, choices=[{"index": 0, "delta": {}, "finish_reason": "stop"}]))
        if body.get("stream_options", {}).get("include_usage", False):
            self._sse(dict(base, choices=[], usage=usage))
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    def _handle_embeddings(self, body, trace_id):
        model = body.get("model", "")
        if not self._check_auth(model, self.path):
            return
        raw_input = body.get("input")
        items = [raw_input] if isinstance(raw_input, str) else list(raw_input)
        dims = body.get("dimensions", 1536)
        data = [
            {"object": "embedding", "index": i, "embedding": deterministic_embedding(str(text), dims)}
            for i, text in enumerate(items)
        ]
        prompt_tokens = max(4, sum(len(str(t)) for t in items) // 4)
        record(dict(at=time.time_ns(), path=self.path, model=model, trace_id=trace_id,
                    count=len(items), dimensions=dims, status=200))
        payload = json.dumps({
            "object": "list",
            "model": model,
            "data": data,
            "usage": {"prompt_tokens": prompt_tokens, "total_tokens": prompt_tokens},
        }).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _handle_dashscope_rerank(self, body, trace_id):
        model = body.get("model", "")
        if not self._check_auth(model, self.path):
            return
        inp = body.get("input", {})
        params = body.get("parameters", {})
        query = inp.get("query", "")
        docs = inp.get("documents", [])
        top_n = params.get("top_n", len(docs))
        scored = []
        for idx, doc in enumerate(docs):
            score = 0.985 if ("ORBIT729" in doc or "R5_TARGET" in doc) else round(0.40 - idx * 0.01, 4)
            scored.append({"index": idx, "relevance_score": score})
        scored.sort(key=lambda item: item["relevance_score"], reverse=True)
        scored = scored[:top_n]
        record(dict(at=time.time_ns(), path=self.path, model=model, trace_id=trace_id,
                    query=query[:80], doc_count=len(docs), top_n=top_n, status=200))
        payload = json.dumps({
            "request_id": "dashscope-rerank-r5",
            "output": {"results": scored},
            "usage": {"total_tokens": 42},
        }).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _handle_images(self, body, trace_id):
        model = body.get("model", "")
        if not self._check_auth(model, self.path):
            return
        n = int(body.get("n", 1))
        fmt = body.get("response_format", "url")
        size = body.get("size", "1024x1024")
        quality = body.get("quality", "medium")
        record(dict(at=time.time_ns(), path=self.path, model=model, trace_id=trace_id,
                    n=n, size=size, quality=quality, response_format=fmt, status=200))
        if fmt == "b64_json":
            data = [{"b64_json": LARGE_B64_PNG, "revised_prompt": "large-b64-probe"} for _ in range(n)]
        else:
            data = [{"url": "http://stub:8000/stub-image.png", "revised_prompt": "r5-stub-image"} for _ in range(n)]
        payload = json.dumps({"created": int(time.time()), "data": data}).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _sse(self, payload):
        self.wfile.write(f"data: {json.dumps(payload, ensure_ascii=False)}\n\n".encode("utf-8"))
        self.wfile.flush()


ThreadingHTTPServer(("0.0.0.0", 8000), Provider).serve_forever()
