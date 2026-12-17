"""Delayed Gemini chat exercise on the English Jusvoq_QA emulator with no secure lock.
Set JUSVOQ_QA_AVD to use another disposable AVD name.

Install the matching debug APK and SideTest. Select Android Settings as the
only allowed app. Use python tools/private_chat_e2e.py with no credentials.
For --keyboard, select only Jusvoq fixture and enable the software keyboard.
The fixture opens an empty editor. No typing or credentials are required.
Only pass counts are printed. No screen data is recorded.
"""
import argparse
import asyncio
import json
import queue
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from e2e import adb, on_qa_avd, qa_avd, start_call
from read_only_e2e import EDITOR, expect_keyboard, memory_state, selected_split


APP = "app.jusvoq.android.debug"
SETTINGS_MARKER = "Network & internet"
EDITOR_MARKER = "Keyboard fixture marker"


class Chat(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if not self.path.endswith(":generateContent"):
            # Private chat must never delegate to a streaming planner.
            self.server.unexpected_route.set()
            self.send_error(400)
            return
        # Hand the request to the verifier before releasing the delayed response.
        payload = json.loads(self.rfile.read(int(self.headers["content-length"])))
        release = queue.Queue(maxsize=1)
        sent = threading.Event()
        self.server.calls.put((payload, release, sent))
        try:
            response = release.get(timeout=20)
        except queue.Empty:
            return
        status = response if isinstance(response, int) else 200
        parts = response if isinstance(response, list) else [
            response if isinstance(response, dict) else {"text": "Synthetic reply"}]
        body = json.dumps({"candidates": [{"finishReason": "STOP", "content": {
            "role": "model", "parts": parts}}]}).encode()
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


def check_envelope(payload):
    tools = payload["tools"][0]["functionDeclarations"]
    assert {t["name"] for t in tools} == {"screen", "end_call"}, "unexpected tools"
    wire = json.dumps(payload, ensure_ascii=False)
    assert all(x not in wire for x in ("Stores", "Picked:", "inline_data", "inlineData", "image/jpeg"))
    return wire


def inspect(payload, visible, marker=SETTINGS_MARKER):
    wire = check_envelope(payload)
    assert (marker in wire) == visible, "wrong observation scope"
    assert all(other not in wire for other in (EDITOR_MARKER, SETTINGS_MARKER) if other != marker)
    if not visible:
        assert "Fixture editor" not in wire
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


def probe(server, text, visible, marker=SETTINGS_MARKER):
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", text)
    payload, release, _ = server.calls.get(timeout=12)
    try:
        inspect(payload, visible, marker)
        if visible:
            # Returning to the app must start a new turn, never resume an old tool request.
            turns = payload["contents"]
            assert len(turns) == 1 and turns[0]["role"] == "user", "unexpected private history"
            parts = turns[0]["parts"]
            assert len(parts) == 2 and parts[0] == {"text": text}, "unexpected previous request"
            assert set(parts[1]) == {"text"} and parts[1]["text"].startswith("[the screen now]\n")
        else:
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


def stale_tool_after_return(server, pid, name):
    """An old response cannot inspect a new Settings window or end its call."""
    settings()
    count = replies(pid)
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixturePending")
    payload, release, sent = server.calls.get(timeout=12)
    try:
        inspect(payload, visible=True)
        adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest")
        wait_for_focus(b"app.jusvoq.fixture/")
        settings()
        wait_for_focus(b"com.android.settings/")
    finally:
        release.put({"functionCall": {"id": "stale-" + name, "name": name, "args": {}}})
    assert sent.wait(4), "delayed response was not delivered"
    time.sleep(1)  # Beyond the chat hang-up delay, before any fresh input can cancel it.
    assert server.calls.empty() and replies(pid) == count, "stale tool produced output"
    assert adb("shell", "pidof", APP).decode().strip() == pid
    probe(server, "fixtureRestored", visible=True)
    assert replies(pid) == count + 1, "fresh request did not reach the restored screen"


def scheduled_end(server, pid, switch):
    """Only an uninterrupted window should allow an accepted hang-up to run."""
    settings()
    count = replies(pid)
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixtureDelayedEnd")
    payload, release, sent = server.calls.get(timeout=12)
    try:
        inspect(payload, visible=True)
    finally:
        release.put([{"text": "Synthetic reply"},
                     {"functionCall": {"id": "scheduled", "name": "end_call", "args": {}}}])
    assert sent.wait(4), "end response was not delivered"
    # Chat publishes the accompanying reply only after posting the delayed hang-up.
    deadline = time.monotonic() + 1
    while time.monotonic() < deadline:
        if replies(pid) == count + 1:
            break
        time.sleep(.01)
    else:
        raise AssertionError("end response was not accepted")
    if not switch:
        time.sleep(1)
        services = adb("shell", "dumpsys", "activity", "services", APP)
        assert services and b".CallService" not in services, "valid end did not close call"
        assert server.calls.empty()
        return
    adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest")
    wait_for_focus(b"app.jusvoq.fixture/")
    assert server.calls.empty(), "unexpected follow-up"
    assert b".CallService" in adb("shell", "dumpsys", "activity", "services", APP), "stale end closed call"
    settings()
    probe(server, "fixtureStillActive", visible=True)
    assert replies(pid) == count + 2, "fresh request failed after window change"


def stale_receipt_retry(server, pid):
    """A busy response to an already submitted screen receipt cannot replay it."""
    settings()
    count = replies(pid)
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixtureReceipt")
    payload, release, _ = server.calls.get(timeout=12)
    try:
        inspect(payload, visible=True)
    finally:
        release.put({"functionCall": {"id": "observed", "name": "screen", "args": {}}})
    followup, release, sent = server.calls.get(timeout=12)
    try:
        check_envelope(followup)
        parts = followup["contents"][-1]["parts"]
        assert len(parts) == 1
        receipt = parts[0]["functionResponse"]
        assert receipt["id"] == "observed" and receipt["name"] == "screen"
        assert receipt["response"]["ok"] is True and SETTINGS_MARKER in receipt["response"]["screen"]
        adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest")
        wait_for_focus(b"app.jusvoq.fixture/")
        settings()
        wait_for_focus(b"com.android.settings/")
    finally:
        release.put(503)
    assert sent.wait(4), "busy response was not delivered"
    time.sleep(3)
    assert server.calls.empty() and replies(pid) == count, "stale receipt produced a retry or reply"
    probe(server, "fixtureAfterReceipt", visible=True)
    assert replies(pid) == count + 1


def reject_delegation(server, pid):
    settings()
    count = replies(pid)
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixtureDelegation")
    payload, release, _ = server.calls.get(timeout=12)
    try:
        inspect(payload, visible=True)
    finally:
        release.put({"functionCall": {"id": "forbidden", "name": "task",
                                      "args": {"op": "delegate", "text": "Go home"}}})
    followup, release, _ = server.calls.get(timeout=12)
    try:
        wire = check_envelope(followup)
        assert SETTINGS_MARKER not in wire and EDITOR_MARKER not in wire
        parts = followup["contents"][-1]["parts"]
        assert len(parts) == 1
        receipt = parts[0]["functionResponse"]
        assert receipt["id"] == "forbidden" and receipt["name"] == "task"
        result = receipt["response"]
        assert result.get("ok") is False and set(result) == {"ok", "error"}
        assert not server.unexpected_route.is_set()
    finally:
        release.put(200)
    wait_for_focus(b"com.android.settings")
    assert replies(pid) == count + 1 and server.calls.empty()


def keyboard_boundary(server, pid):
    adb("shell", "am", "force-stop", "app.jusvoq.fixture")
    adb("shell", "am", "start", "-W", "-n", EDITOR)
    asyncio.run(expect_keyboard(True))
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    asyncio.run(expect_keyboard(False))
    count = replies(pid)
    for status in (503, 200):
        adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
            "--es", "text", "fixtureBeforeKeyboard" + str(status))
        payload, release, sent = server.calls.get(timeout=12)
        try:
            inspect(payload, True, EDITOR_MARKER)
            adb("shell", "am", "start", "-W", "--activity-single-top", "-n", EDITOR)
            asyncio.run(expect_keyboard(True))
            if status == 503:
                # A return to the same editor must not revive an outdated retry.
                adb("shell", "input", "keyevent", "KEYCODE_BACK")
                asyncio.run(expect_keyboard(False))
        finally:
            release.put(status)
        assert sent.wait(4), "delayed reply not sent"
        time.sleep(3 if status == 503 else 1)
        assert replies(pid) == count and server.calls.empty(), "reply or retry crossed IME boundary"
    probe(server, "fixtureKeyboard", False, EDITOR_MARKER)
    asyncio.run(expect_keyboard(True))
    assert replies(pid) == count + 1, "missing hidden-screen reply"
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    asyncio.run(expect_keyboard(False))
    probe(server, "fixtureAfterKeyboard", True, EDITOR_MARKER)
    assert replies(pid) == count + 2, "missing restored-screen reply"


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
            or not on_qa_avd()):
        raise RuntimeError(f"Select the disposable {qa_avd()} emulator")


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


def exercise(server, keyboard):
    adb("shell", "am", "start", "-W", "-n", APP + "/app.jusvoq.android.MainActivity",
        "--es", "ws", "ws://127.0.0.1:8765/chat")
    time.sleep(3)
    start_call()
    time.sleep(2)
    pid = adb("shell", "pidof", APP).decode().strip()
    assert pid.isdigit(), "debug app unavailable"
    if keyboard:
        keyboard_boundary(server, pid)
        assert adb("shell", "pidof", APP).decode().strip() == pid
        return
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
    reject_delegation(server, pid)
    for name in ("screen", "end_call"):
        stale_tool_after_return(server, pid, name)
    stale_receipt_retry(server, pid)
    scheduled_end(server, pid, switch=True)
    scheduled_end(server, pid, switch=False)
    assert adb("shell", "pidof", APP).decode().strip() == pid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--keyboard", action="store_true", help="Restrict to Jusvoq fixture")
    args = parser.parse_args()
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    require_nonsecure()
    before = memory_state()
    with ThreadingHTTPServer(("127.0.0.1", 28766), Chat) as server:
        server.calls = queue.Queue()
        server.unexpected_route = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            adb("reverse", "tcp:8766", "tcp:28766")
            exercise(server, args.keyboard)
        finally:
            adb("shell", "am", "force-stop", APP)
            if args.keyboard:
                adb("shell", "am", "force-stop", "app.jusvoq.fixture")
            adb("reverse", "--remove", "tcp:8766")
            server.shutdown()
    assert not server.unexpected_route.is_set(), "unexpected provider route"
    assert before == memory_state(), "unexpected persistent write"
    print("4/4 private keyboard checks passed" if args.keyboard else "17/17 private chat checks passed")


if __name__ == "__main__":
    main()
