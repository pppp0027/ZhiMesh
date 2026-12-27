"""OpenAI-compatible fixture for the isolated S1-B network."""
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        messages = json.dumps(request["messages"], ensure_ascii=False)
        trace = self.headers.get("X-Trace-Id", "-")
        markers = [word for word in ("ORBIT729", "LUNAR483") if word in messages]
        answer = ",".join(markers) or "[]"
        print("trace", trace, "retrieved", answer, flush=True)
        if not request.get("stream"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({
                "model": "local-test",
                "choices": [{"index": 0, "message": {"role": "assistant", "content": answer},
                             "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 10, "completion_tokens": 2, "total_tokens": 12}
            }).encode())
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        if "s1b-long" in messages:
            chunks, delay = ["tick"] * 65, 1
        elif "s1b-abort" in messages:
            chunks, delay = ["x" * 4096] * 400, 0.05
        else:
            chunks, delay = ["first", "second", answer], 0.35
        try:
            for chunk in chunks:
                self.event({"role": "assistant", "content": chunk})
                time.sleep(delay)
            self.event({}, finish=True)
            self.wfile.write(b"data: [DONE]\n\n")
        except (BrokenPipeError, ConnectionResetError):
            print("cancelled", trace, flush=True)

    def event(self, delta, finish=False):
        choice = {"index": 0, "delta": delta}
        data = {"model": "local-test", "id": "chatcmpl-s1b", "choices": [choice]}
        if finish:
            choice["finish_reason"] = "stop"
            data["usage"] = {"prompt_tokens": 12, "completion_tokens": 3, "total_tokens": 15}
        self.wfile.write(f"data: {json.dumps(data)}\n\n".encode())


ThreadingHTTPServer(("0.0.0.0", 8000), Model).serve_forever()
