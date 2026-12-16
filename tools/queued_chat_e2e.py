"""Check a correction during an Android action batch with a synthetic local provider.

Use the speech_replay.py setup on the disposable API 37 emulator. This exercises
typed chat without microphone input, stored credentials or external requests.
"""
import json
import queue
import shlex
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from e2e import adb
from read_only_e2e import memory_state
from speech_replay import APP, DISPLAY, SIDE, display, event, focus, idle, require_emulator, start_fixture, wait


class Planner(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        payload = json.loads(self.rfile.read(int(self.headers["content-length"])))
        parts = payload["contents"][-1]["parts"]
        if payload.get("generationConfig", {}).get("responseMimeType") == "application/json":
            self.server.transcriptions.put(self.path)
            self.send_response(429)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if any(part.get("text") == "fixture-quota" for part in parts):
            self.server.quota.put(self.path)
            self.send_response(429)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        responses = [part["functionResponse"]["response"] for part in parts if "functionResponse" in part]
        changed = any(part.get("text") == "fixture-correction" for part in parts)
        if any(part.get("inline_data", {}).get("mime_type") == "audio/wav" for part in parts):
            self.server.audio_chat.put(True)
            reply = {"text": "Fixture finished"}
        elif responses:
            # Keep only fixed flags, never screen data or generated text.
            receipt = responses[0]
            self.server.results.put((changed, receipt.get("ok"), len(receipt.get("done", [])),
                                     "Request changed" in receipt.get("error", "")))
            reply = {"text": "Fixture finished"}
        else:
            self.server.requests.put(True)
            reply = {"functionCall": {"name": "act", "args": {
                "lines": ["settings display", "wait 2500", "settings about"]}}}
        body = json.dumps({"candidates": [{"finishReason": "STOP", "content": {
            "role": "model", "parts": [reply]}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def ask(text):
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP, "--es", "text", shlex.quote(text))


def exercise(server):
    pid = start_fixture()

    def begin_batch():
        adb("shell", "am", "start", "-W", "-n", SIDE)
        assert SIDE.encode() in focus()
        ask("fixture-batch")
        server.requests.get(timeout=10)
        wait(display)

    for correct in (False, True):
        begin_batch()
        if correct:
            ask("fixture-correction")
        changed, ok, count, rejected = server.results.get(timeout=15)
        wait(idle)
        if correct:
            assert changed and ok is False and count in (1, 2) and rejected
            assert display(), "superseded navigation ran"
        else:
            assert not changed and ok is True and count == 3 and not rejected
            assert b"com.android.settings.Settings$MyDeviceInfoActivity" in focus()
        assert server.requests.empty() and server.results.empty()
        assert adb("shell", "pidof", APP).decode().strip() == pid

    corrections = (
        "Open Battery settings,no,I meant…", "افتح إعدادات البطارية،لا،قصدي…",
        "Open Battery settings, no, I meant…", "افتح إعدادات البطارية، لا، قصدي…",
        "Open Battery settings no I meant", "افتح إعدادات البطارية لا قصدي",
        "Open Battery settings no I meant,", "افتح إعدادات البطارية لا قصدي،",
        "Open Battery settings… no, I meant…", "افتح إعدادات البطارية…لا،قصدي…",
        "Open Battery settings no I mean open", "افتح إعدادات البطارية لا قصدي افتح لي",
        "Open Battery settings. No. I meant…", "افتح إعدادات البطارية. لا. قصدي…",
    )
    for correction in corrections:
        begin_batch()
        ask(correction)
        wait(idle)
        # Wait past the original 2500 ms delay to catch a late action or retry.
        time.sleep(3)
        # WindowManager can briefly report null focus. Never retry a different activity.
        window = focus()
        if not window or window.strip().endswith(b"=null"):
            time.sleep(.2)
            window = focus()
        assert DISPLAY in window, "an unfinished correction did not leave Display in front"
        assert server.requests.empty() and server.results.empty(), "unexpected provider follow-up"
        assert adb("shell", "pidof", APP).decode().strip() == pid
    # Each distinct model can report quota once. A new turn can try again.
    for _ in range(2):
        ask("fixture-quota")
        first = server.quota.get(timeout=10)
        wait(idle)
        attempted = [first]
        while not server.quota.empty():
            attempted.append(server.quota.get_nowait())
        assert len(attempted) == len(set(attempted)), "retried a rate-limited model in the same turn"
        assert server.requests.empty() and server.results.empty()
        assert display() and adb("shell", "pidof", APP).decode().strip() == pid
    # The audio chat and its optional transcript are separate requests.
    assert event("silence")
    first = server.transcriptions.get(timeout=10)
    server.audio_chat.get(timeout=10)
    wait(idle)
    paths = [first]
    while not server.transcriptions.empty():
        paths.append(server.transcriptions.get_nowait())
    assert len(paths) == len(set(paths)), "repeated transcription after quota rejection"
    assert server.audio_chat.empty() and server.requests.empty() and server.results.empty()
    assert display() and adb("shell", "pidof", APP).decode().strip() == pid
    return 5 + len(corrections)


def main():
    require_emulator()
    before = memory_state()
    with ThreadingHTTPServer(("127.0.0.1", 28766), Planner) as server:
        server.requests = queue.Queue()
        server.results = queue.Queue()
        server.quota = queue.Queue()
        server.transcriptions = queue.Queue()
        server.audio_chat = queue.Queue()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            adb("reverse", "tcp:8766", "tcp:28766")
            assert b"tcp:8766 tcp:28766" in adb("reverse", "--list")
            count = exercise(server)
        finally:
            adb("shell", "am", "force-stop", APP)
            adb("reverse", "--remove", "tcp:8766")
            server.shutdown()
    assert before == memory_state(), "unexpected persistent write"
    print(f"{count}/{count} chat batch checks passed")


if __name__ == "__main__":
    main()
