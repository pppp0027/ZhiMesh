"""OpenAI-compatible deterministic model stub for S6 isolated verification.

Runs only on the isolated Docker internal network. Supports fixed first-chunk
latency and chunk interval, cancellation detection, timeout/error/failover
injection, and structured event inspection without logging any credentials.
"""
import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.Lock()
EVENTS = []
CANCELLATIONS = []
CONFIG = {
    "first_chunk_ms": int(os.environ.get("S6_FIRST_CHUNK_MS", "50")),
    "chunk_interval_ms": int(os.environ.get("S6_CHUNK_INTERVAL_MS", "60")),
    "chunk_count": int(os.environ.get("S6_CHUNK_COUNT", "5")),
    "timeout_sleep_s": 20.0,
}
KNOWN_MARKERS = (
    "ORBIT729",
    "LUNAR483",
    "S6_ALPHA_01",
    "S6_ALPHA_02",
    "S6_BETA_01",
    "S6_REVOKED_99",
    "S6_DELETED_88",
    "S6_UPGRADE_77",
)


def record_event(entry):
    with LOCK:
        EVENTS.append(entry)
        if len(EVENTS) > 5000:
            del EVENTS[:1000]
    print(json.dumps(entry, ensure_ascii=False), flush=True)


def record_cancel(trace_id, model):
    entry = {"at_ns": time.time_ns(), "trace": trace_id, "model": model, "cancelled": True}
    with LOCK:
        CANCELLATIONS.append(entry)
        if len(CANCELLATIONS) > 1000:
            del CANCELLATIONS[:200]
    print("cancelled", trace_id, model, flush=True)


class StubHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _send_json(self, code, payload):
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)
        self.wfile.flush()

    def do_GET(self):
        if self.path == "/health":
            self._send_json(200, {"status": "ok"})
            return
        if self.path == "/events":
            with LOCK:
                payload = {
                    "config": dict(CONFIG),
                    "events": list(EVENTS),
                    "cancellations": list(CANCELLATIONS),
                }
            self._send_json(200, payload)
            return
        self.send_error(404)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        raw_body = self.rfile.read(length) if length > 0 else b"{}"
        if self.path == "/reset":
            with LOCK:
                EVENTS.clear()
                CANCELLATIONS.clear()
            self._send_json(200, {"reset": True})
            return
        if self.path == "/control":
            patch = json.loads(raw_body)
            with LOCK:
                for key in ("first_chunk_ms", "chunk_interval_ms", "chunk_count", "timeout_sleep_s"):
                    if key in patch:
                        CONFIG[key] = patch[key]
                snapshot = dict(CONFIG)
            self._send_json(200, snapshot)
            return
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return

        body = json.loads(raw_body)
        model = body.get("model", "s6-chat")
        trace = self.headers.get("X-Trace-Id", "-")
        # Gateway-proxied deployments authenticate with S6_PROVIDER_KEY.
        via_gateway = model in ("stub-chat-v1", "stub-chat-v2")
        expected_auth = "Bearer " + os.environ["S6_PROVIDER_KEY"]
        if via_gateway and self.headers.get("Authorization") != expected_auth:
            self._send_json(401, {"error": {"message": "Invalid provider key", "type": "auth_error", "code": "401"}})
            return

        raw_messages = body.get("messages", [])
        # Inspect the current turn's user message (including RAG context) rather than
        # historical assistant replies so control triggers and RAG marker checks reflect
        # only the current request's actual retrieval evidence.
        user_msgs = [m for m in raw_messages if m.get("role") == "user"]
        current_turn = json.dumps(user_msgs[-1] if user_msgs else raw_messages, ensure_ascii=False)
        messages = current_turn
        stream = bool(body.get("stream", False))
        include_usage = bool(body.get("stream_options", {}).get("include_usage", False))

        with LOCK:
            cfg = dict(CONFIG)

        if "S6_TIMEOUT" in messages:
            record_event({
                "at_ns": time.time_ns(), "trace": trace, "model": model,
                "stream": stream, "status": 504, "mode": "timeout",
            })
            try:
                time.sleep(float(cfg["timeout_sleep_s"]))
            except Exception:
                pass
            try:
                self._send_json(504, {"error": {"message": "Upstream model timeout", "type": "timeout_error", "code": "504"}})
            except (BrokenPipeError, ConnectionResetError, OSError):
                record_cancel(trace, model)
            return

        if "S6_ERROR_400" in messages:
            record_event({
                "at_ns": time.time_ns(), "trace": trace, "model": model,
                "stream": stream, "status": 400, "mode": "error400",
            })
            self._send_json(400, {"error": {"message": "Invalid test request", "type": "test_error", "code": "400"}})
            return

        if ("S6_FAILOVER" in messages or "thanks" in messages) and model == "stub-chat-v1":
            record_event({
                "at_ns": time.time_ns(), "trace": trace, "model": model,
                "stream": stream, "status": 503, "mode": "failover_primary_503",
            })
            self._send_json(503, {"error": {"message": "Primary temporarily unavailable", "type": "test_error", "code": "503"}})
            return

        markers = [m for m in KNOWN_MARKERS if m in messages]
        # Also detect dynamic doc markers like ARCHIVE_BASE_001
        for idx in range(1, 30):
            tag = f"ARCHIVE_BASE_{idx:03d}"
            if tag in messages:
                markers.append(tag)
        answer = ",".join(markers) if markers else "ok"

        prompt_tokens, completion_tokens = (23, 5) if "S6_STEP_TWO" in messages else (12, 3)
        usage = {
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
            "total_tokens": prompt_tokens + completion_tokens,
        }
        record_event({
            "at_ns": time.time_ns(), "trace": trace, "model": model,
            "stream": stream, "include_usage": include_usage,
            "status": 200, "answer": answer,
        })

        base = {"id": "chatcmpl-s6", "model": model, "created": int(time.time())}
        if not stream:
            if cfg["first_chunk_ms"] > 0:
                time.sleep(cfg["first_chunk_ms"] / 1000.0)
            payload = dict(base, choices=[{
                "index": 0,
                "message": {"role": "assistant", "content": answer},
                "finish_reason": "stop",
            }], usage=usage)
            self._send_json(200, payload)
            return

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        self.end_headers()

        if "s6-abort" in messages:
            first_delay = 0.02
            interval = 0.04
            chunks = ["x" * 4096] * 400
        elif "s6-hold" in messages:
            # Sustained SSE stream (~1.5s total) so 20 concurrent streams reliably overlap.
            first_delay = cfg["first_chunk_ms"] / 1000.0
            interval = 0.15
            chunks = [f"hold-{i}" for i in range(9)] + [answer]
        else:
            first_delay = cfg["first_chunk_ms"] / 1000.0
            interval = cfg["chunk_interval_ms"] / 1000.0
            n = max(2, int(cfg["chunk_count"]))
            chunks = [f"chunk-{i + 1}" for i in range(n - 1)] + [answer]

        try:
            if first_delay > 0:
                time.sleep(first_delay)
            for idx, part in enumerate(chunks):
                self._sse_event(dict(base, choices=[{
                    "index": 0,
                    "delta": {"role": "assistant", "content": part},
                }]))
                if idx < len(chunks) - 1 and interval > 0:
                    time.sleep(interval)
            self._sse_event(dict(base, choices=[{
                "index": 0,
                "delta": {},
                "finish_reason": "stop",
            }]))
            if include_usage:
                self._sse_event(dict(base, choices=[], usage=usage))
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            record_cancel(trace, model)

    def _sse_event(self, payload):
        self.wfile.write(f"data: {json.dumps(payload, ensure_ascii=False)}\n\n".encode("utf-8"))
        self.wfile.flush()


class ReusableThreadingHTTPServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True


if __name__ == "__main__":
    ReusableThreadingHTTPServer(("0.0.0.0", 8000), StubHandler).serve_forever()
