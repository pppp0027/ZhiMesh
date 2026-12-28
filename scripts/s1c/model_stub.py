"""OpenAI fixture. Log only deployment, timings, attempt outcome and usage."""
import json
import os
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Provider(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        model = body["model"]
        direct = model == "s1c-chat"
        if not direct and self.headers.get("Authorization") != "Bearer " + os.environ["S1C_PROVIDER_KEY"]:
            self.send_error(401)
            return
        messages = json.dumps(body["messages"], ensure_ascii=False)
        status = 200
        if "S1C_ERROR" in messages:
            status = 400
        if "S1C_FAILOVER" in messages and model == "stub-chat-v1":
            status = 503
        stream = body.get("stream", False)
        include_usage = body.get("stream_options", {}).get("include_usage", False)
        print(json.dumps(dict(at=time.time_ns(), path=self.path, model=model, stream=stream,
                              include_usage=include_usage, status=status)), flush=True)
        if status != 200:
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({"error": {"message": "Invalid test request" if status == 400
                                                   else "Temporarily unavailable",
                                                   "type": "test_error", "code": str(status)}}).encode())
            return
        answer = "ORBIT729" if "ORBIT729" in messages else "hello"
        prompt, completion = (23, 5) if "S1C_STEP_TWO" in messages else (12, 3)
        usage = dict(prompt_tokens=prompt, completion_tokens=completion, total_tokens=prompt + completion)
        base = dict(id="chatcmpl-s1c", model=model, created=int(time.time()))
        self.send_response(200)
        if not stream:
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            choice = dict(index=0, message=dict(role="assistant", content=answer), finish_reason="stop")
            self.wfile.write(json.dumps(dict(base, choices=[choice], usage=usage)).encode())
            return
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        for part in ("first", "second", answer):
            self.event(dict(base, choices=[dict(index=0, delta=dict(role="assistant", content=part))]))
            time.sleep(0.25)
        self.event(dict(base, choices=[dict(index=0, delta={}, finish_reason="stop")]))
        if include_usage:
            self.event(dict(base, choices=[], usage=usage))
        self.wfile.write(b"data: [DONE]\n\n")

    def event(self, payload):
        self.wfile.write(f"data: {json.dumps(payload)}\n\n".encode())
        self.wfile.flush()


ThreadingHTTPServer(("0.0.0.0", 8000), Provider).serve_forever()
