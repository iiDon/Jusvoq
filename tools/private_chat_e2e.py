"""Delayed Gemini chat exercise on the English Jusvoq_QA emulator with no secure lock.

Install the matching debug APK and SideTest. Select Android Settings as the
only allowed app. Use python tools/private_chat_e2e.py with no credentials.
Only pass counts are printed. No screen data is recorded.
"""
import json
import queue
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from e2e import adb, start_call
from read_only_e2e import memory_state, selected_split


APP = "app.jusvoq.android.debug"


class Chat(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        # Hand the request to the verifier before releasing the delayed response.
        payload = json.loads(self.rfile.read(int(self.headers["content-length"])))
        release = queue.Queue(maxsize=1)
        sent = threading.Event()
        self.server.calls.put((payload, release, sent))
        try:
            status = release.get(timeout=20)
        except queue.Empty:
            return
        body = json.dumps({"candidates": [{"finishReason": "STOP", "content": {
            "role": "model", "parts": [{"text": "Synthetic reply"}]}}]}).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        self.wfile.flush()
        sent.set()


def settings():
    adb("shell", "am", "force-stop", "com.android.settings")
    adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS")
    time.sleep(1)


def replies(pid):
    raw = adb("logcat", "--pid=" + pid, "-d", "-v", "raw", "-s", "JusvoqPrivateFixture:D")
    return raw.splitlines().count(b"reply")


def inspect(payload, visible):
    tools = payload["tools"][0]["functionDeclarations"]
    assert {t["name"] for t in tools} == {"screen", "end_call"}, "unexpected tools"
    wire = json.dumps(payload, ensure_ascii=False)
    assert all(x not in wire for x in ("Stores", "Picked:", "inline_data", "inlineData", "image/jpeg"))
    assert ("Network & internet" in wire) == visible, "wrong observation scope"
    assert ("Screen unavailable" in wire) != visible, "missing availability evidence"


def wait_for_focus(marker):
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        windows = adb("shell", "dumpsys", "window")
        if any(marker in line for line in windows.splitlines() if b"mCurrentFocus=" in line):
            time.sleep(.7)  # Let the shade animation and accessibility events settle.
            return
        time.sleep(.2)
    raise AssertionError("expected window did not gain focus")


def probe(server, text, visible):
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", text)
    payload, release, _ = server.calls.get(timeout=12)
    try:
        inspect(payload, visible)
        if not visible:
            # An exact match excludes arbitrary unrelated text, even if a
            # request also contains the expected unavailable marker.
            expected = [{"role": "user", "parts": [
                {"text": text}, {"text": "[the screen now]\nScreen unavailable"},
            ]}]
            assert payload["contents"] == expected, "unexpected hidden observation"
    finally:
        release.put(200)
    time.sleep(1)
    assert server.calls.empty(), "unexpected retry"


def split_boundary(server, pid):
    settings()
    count = replies(pid)
    try:
        adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
            "--es", "text", "fixtureBeforeSplit")
        payload, release, sent = server.calls.get(timeout=12)
        try:
            inspect(payload, visible=True)
            adb("shell", "am", "force-stop", "app.jusvoq.fixture")
            adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest",
                "--ez", "split", "true")
            for _ in range(20):
                if selected_split():
                    break
                time.sleep(.25)
            else:
                raise AssertionError("split view unavailable")
            time.sleep(.7)
            assert selected_split()
        finally:
            release.put(200)
        assert sent.wait(4), "delayed reply not sent"
        time.sleep(1)
        assert replies(pid) == count, "stale reply after entering split view"
        probe(server, "fixtureSplit", visible=False)
        assert selected_split()
        assert replies(pid) == count + 1
    finally:
        adb("shell", "am", "force-stop", "app.jusvoq.fixture")
    settings()
    probe(server, "fixtureAfterSplit", visible=True)
    assert replies(pid) == count + 2


def shade_boundary(server, pid):
    settings()
    count = replies(pid)

    try:
        adb("shell", "cmd", "statusbar", "expand-notifications")
        wait_for_focus(b"NotificationShade")
        probe(server, "fixtureShade", visible=False)
        assert replies(pid) == count + 1, "missing hidden-screen reply"
    finally:
        adb("shell", "cmd", "statusbar", "collapse")
    wait_for_focus(b"com.android.settings")
    probe(server, "fixtureReturn", visible=True)
    assert replies(pid) == count + 2, "missing restored-screen reply"


def require_qa():
    if (adb("shell", "getprop", "ro.hardware").strip() != b"ranchu"
            or adb("emu", "avd", "name").splitlines()[:1] != [b"Jusvoq_QA"]):
        raise RuntimeError("Select the disposable Jusvoq_QA emulator")


def require_nonsecure():
    require_qa()
    # API 37 no longer includes secure=false in the window policy dump.
    user = adb("shell", "am", "get-current-user", timeout=3).strip()
    types = adb("shell", "dumpsys lock_settings | grep CredentialType", timeout=3)
    if user != b"0" or types.strip() != b"CredentialType: NONE":
        raise RuntimeError("A verified nonsecure QA lock is required")


def wait_for_power(state):
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        power = adb("shell", "dumpsys", "power", timeout=3)
        if any(line.strip() == b"mWakefulness=" + state for line in power.splitlines()):
            return
        time.sleep(.2)
    raise AssertionError("expected QA power state unavailable")


def sleep_boundary(server, pid):
    require_nonsecure()
    wait_for_focus(b"com.android.settings")
    count = replies(pid)
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixtureSleep")
    payload, release, sent = server.calls.get(timeout=12)
    try:
        try:
            inspect(payload, visible=True)
            adb("shell", "input", "keyevent", "KEYCODE_SLEEP", timeout=3)
            wait_for_power(b"Asleep")
        finally:
            release.put(200)
        assert sent.wait(4), "delayed response was not sent"
        time.sleep(1)
        wait_for_power(b"Asleep")
        assert replies(pid) == count, "private reply during sleep"
        assert server.calls.empty(), "unexpected retry during sleep"
    finally:
        require_qa()
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=3)
        wait_for_power(b"Awake")
        require_nonsecure()
        adb("shell", "wm", "dismiss-keyguard", timeout=3)
    wait_for_focus(b"com.android.settings")
    assert replies(pid) == count, "stale reply after wake"
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixtureAwake")
    payload, release, _ = server.calls.get(timeout=12)
    try:
        inspect(payload, visible=True)
        assert "fixtureAwake" in json.dumps(payload["contents"]), "unexpected previous request"
    finally:
        release.put(200)
    time.sleep(1)
    assert replies(pid) == count + 1 and server.calls.empty(), "unexpected response after wake"


def exercise(server):
    adb("shell", "am", "start", "-W", "-n", APP + "/app.jusvoq.android.MainActivity",
        "--es", "ws", "ws://127.0.0.1:8765/chat")
    time.sleep(3)
    start_call()
    time.sleep(2)
    pid = adb("shell", "pidof", APP).decode().strip()
    assert pid.isdigit(), "debug app unavailable"
    settings()
    assert replies(pid) == 0
    for index in range(4):
        if index == 2:
            settings()
        adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
            "--es", "text", "fixture" + str(index))
        payload, release, _ = server.calls.get(timeout=12)
        try:
            inspect(payload, visible=index != 1)
            if index in (0, 3):
                adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest")
                time.sleep(1)
                assert b"app.jusvoq.fixture" in adb("shell", "dumpsys", "window").split(b"mCurrentFocus=")[-1][:180]
        finally:
            # A busy response normally causes an automatic retry. The app switch
            # must also invalidate that attempt before it reaches the server.
            release.put(503 if index == 3 else 200)
        time.sleep(3 if index == 3 else 1)
        assert replies(pid) == min(index, 2), f"unexpected reply count at step {index}"
        assert server.calls.empty(), "unexpected retry"
    shade_boundary(server, pid)
    sleep_boundary(server, pid)
    split_boundary(server, pid)
    assert adb("shell", "pidof", APP).decode().strip() == pid


def main():
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    require_nonsecure()
    before = memory_state()
    with ThreadingHTTPServer(("127.0.0.1", 28766), Chat) as server:
        server.calls = queue.Queue()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            adb("reverse", "tcp:8766", "tcp:28766")
            exercise(server)
        finally:
            adb("shell", "am", "force-stop", APP)
            adb("reverse", "--remove", "tcp:8766")
            server.shutdown()
    assert before == memory_state(), "unexpected persistent write"
    print("11/11 private chat checks passed")


if __name__ == "__main__":
    main()
