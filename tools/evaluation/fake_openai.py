"""A local stand-in for the Responses API. It checks each request against the app's own and plays scripted replies."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading
import urllib.request

import chat
from phone import CONTRACT, Phone

KEY = "sk-fake"


class FakeOpenAi:
    def __init__(self, cases, scripts=None, status=200, cut=False):
        """[scripts] replaces the perfect replies of a case, by name. [status] and [cut] make every request fail."""
        self.scripts = {}
        for case in cases:
            body = chat.Conversation("", case.request, Phone(case).screen()).body
            self.scripts[self.key(body)] = (scripts or {}).get(case.name, case.ideal)
        self.status, self.cut = status, cut
        self.problems, self.bodies = [], []
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                fake.answer(self)

            def log_message(self, *_):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_port}/v1/responses"

    def __enter__(self):
        # The short poll only makes the shutdown quick.
        threading.Thread(target=self.server.serve_forever, args=(0.01,), daemon=True).start()
        return self

    def __exit__(self, *_):
        self.server.shutdown()
        self.server.server_close()

    def client(self, max_requests=10_000, max_cost=1_000.0):
        # No proxy: nothing may leave this computer.
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), chat.NoRedirect)
        return chat.Client(KEY, max_requests, max_cost, self.url, opener)

    @staticmethod
    def key(body):
        """The first user message: the request and the first screen."""
        return json.dumps(next(i for i in body["input"] if i.get("role") == "user"), sort_keys=True)

    def check(self, body):
        first = CONTRACT["first"]
        same = [k for k in {*first, *body} - {"input", "model"} if body.get(k) != first.get(k)]
        if same or body["model"] not in CONTRACT["models"] or body["input"][0] != first["input"][0]:
            return f"not the app's request: {same}"
        open_calls = []
        for item in body["input"]:
            if item["type"] == "function_call":
                open_calls.append(item["call_id"])
            elif item["type"] == "function_call_output":
                if not open_calls or item["call_id"] != open_calls.pop(0):
                    return "an output without its call"
        return "a call without its output" if open_calls else None

    def answer(self, http):
        raw = http.rfile.read(int(http.headers["Content-Length"]))
        body = json.loads(raw)
        self.bodies.append(body)
        problem = self.check(body)
        if http.path != "/v1/responses" or http.headers["Authorization"] != f"Bearer {KEY}":
            problem = "wrong address or key"
        if problem:
            self.problems.append(problem)
        status = 400 if problem else self.status
        http.send_response(status)
        if status != 200:
            http.send_header("Location", "https://other.invalid/")
            http.end_headers()
            http.wfile.write(b'{"error": {"message": "SERVER TEXT"}}')
            return
        http.send_header("Content-Type", "text/event-stream")
        http.end_headers()
        # Each reply starts with one reasoning item, so the replayed ones count the steps so far.
        step = sum(i["type"] == "reasoning" for i in body["input"])
        script = self.scripts[self.key(body)]
        items = self.items(step, script[min(step, len(script) - 1)])
        for i, item in enumerate(items):
            self.event(http, {"type": "response.output_item.done", "output_index": i, "item": item})
        if not self.cut:
            self.event(http, {"type": "response.completed", "response": {"status": "completed", "usage": {
                "input_tokens": len(raw) // 4, "input_tokens_details": {"cached_tokens": 0}, "output_tokens": 50}}})

    @staticmethod
    def event(http, event):
        http.wfile.write(f"event: {event['type']}\ndata: {json.dumps(event, ensure_ascii=False)}\n\n".encode())

    @staticmethod
    def items(step, reply):
        items = [{"id": f"rs_{step}", "type": "reasoning", "summary": [], "encrypted_content": "OPAQUE"}]
        if reply["search"]:
            items.append({"id": f"ws_{step}", "type": "web_search_call", "status": "completed",
                          "action": {"type": "search", "queries": [reply["search"]]}})
        for i, (name, args) in enumerate(reply["calls"]):
            items.append({"id": f"fc_{step}_{i}", "type": "function_call", "status": "completed", "call_id": f"call_{step}_{i}",
                          "namespace": "phone", "name": name, "arguments": json.dumps(args, ensure_ascii=False)})
        if reply["text"]:
            items.append({"id": f"msg_{step}", "type": "message", "role": "assistant", "status": "completed",
                          "content": [{"type": "output_text", "text": reply["text"], "annotations": []}]})
        return items
