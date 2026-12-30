"""Delayed Gemini chat exercise on the English Jusvoq_QA emulator with no secure lock.
Set JUSVOQ_QA_AVD to use another disposable AVD name.

Install the matching debug APK and SideTest. Select Android Settings as the
only allowed app. Use python tools/private_chat_e2e.py with no credentials.
For --keyguard, keep Settings selected. A throwaway PIN is set and always removed.
For --keyboard, select only Jusvoq fixture and enable the software keyboard.
The fixture opens an empty editor. No typing or credentials are required.
For --dropped, keep Settings selected, in either app language. It changes the window during a request and
reads Jusvoq's own transcript: one fixed sentence when the window changed, none when the request was stopped,
replaced or muted or the phone was locked. A folder after it saves one capture of the sentence.
Only pass counts are printed. No screen data is recorded.
"""
import argparse
import contextlib
import asyncio
import json
import pathlib
import queue
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import keyguard_qa
from e2e import adb, android, on_qa_avd, qa_avd, start_call
from keyguard_qa import require_nonsecure, wait_for_power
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
    wait_for_windows()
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
    wait_for_windows()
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


HANG_UP_DELAY = .3  # CallService.deferEnd waits this long after a chat's hang-up request.
NOTICE = .3  # Accessibility tells the app about a new window 20 to 240 ms after it has the focus.
END_TRIALS = 12


# Android 11 does not log the focus. There the app on top counts, which comes a little earlier.
FRONT = (r"input_focus.*Focus entering \S+ app\.jusvoq\.fixture/"
         r"|wm_on_top_resumed_gained_called.*app\.jusvoq\.fixture\.SideTest,top(StateChangedWhenResumed|WhenResuming)")


def device_events(since):
    """When the reply was accepted, the other app got the focus and the call stopped, on the device's own clock."""
    lines = adb("logcat", "-b", "main,system,events", "-d", "-v", "epoch", "-T", since).decode("utf-8", "replace").splitlines()

    def first(pattern):
        return next((float(line.split()[0]) for line in lines if re.search(pattern, line)), None)

    return {"reply": first(r"JusvoqPrivateFixture.*\breply\b"), "front": first(FRONT),
            "stop": first(r"am_foreground_service_stop.*app\.jusvoq\.android\.debug/app\.jusvoq\.android\.CallService")}


def judge_end(events, active):
    """Score one trial by the order of its events, never by how long they took.

    valid: the hang-up was accepted, the other app came to the front and the call goes on.
    failed: the other app was in front long enough to be noticed before the app could decide, and it still hung up.
    early, late, close: the switch missed the moment, so the trial says nothing. "close" is a hang-up around the time
    the app was told about the new window. An app that never notices ends every trial, and then none is valid.
    """
    reply, front, stop = events["reply"], events["front"], events["stop"]
    if reply is None:
        return "early" if active else "failed"
    if active:
        return "valid" if front is not None else "late"
    if front is None or stop is not None and front > stop:
        return "late"
    return "failed" if front + NOTICE < reply + HANG_UP_DELAY else "close"


def ask_to_end(server):
    """Start a visible turn whose answer will be a reply with a hang-up."""
    settings()
    wait_for_windows()
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", "fixtureDelayedEnd")
    payload, release, sent = server.calls.get(timeout=12)
    inspect(payload, visible=True)

    def answer():
        release.put([{"text": "Synthetic reply"},
                     {"functionCall": {"id": "scheduled", "name": "end_call", "args": {}}}])
        assert sent.wait(4), "end response was not delivered"
    return answer


def stale_end(server, pid):
    """An accepted hang-up must not run once another app is in front.

    The switch starts [lead] seconds before the answer. How long it takes depends on the computer, so the lead
    follows the last trial until the new app arrives between the accepted answer and the hang-up.
    """
    tally, lead = {}, .2
    for _ in range(END_TRIALS):
        answer = ask_to_end(server)
        since = adb("shell", "date", "+%s.%3N").decode().strip()
        switch = threading.Thread(target=adb, args=("shell", "am", "start", "-W", "-n",
                                                    "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"))
        switch.start()
        time.sleep(lead)
        answer()
        switch.join()
        wait_for_focus(b"app.jusvoq.fixture/")
        time.sleep(1.5)  # Past the hang-up delay, also on a slow emulator.
        result = judge_end(device_events(since), call_active())
        tally[result] = tally.get(result, 0) + 1
        assert server.calls.empty(), "unexpected follow-up"
        assert result != "failed", f"stale end closed call {tally}"
        if result == "valid":
            break
        lead = max(0, lead - .07) if result == "early" else lead + .05
        if not call_active():
            open_call()
    print("stale hang-up trials:", tally, flush=True)
    assert tally.get("valid"), f"no trial with the switch at the right moment {tally}"
    assert adb("shell", "pidof", APP).decode().strip() == pid
    count = replies(pid)
    settings()
    probe(server, "fixtureStillActive", visible=True)
    assert replies(pid) == count + 1, "fresh request failed after window change"


def scheduled_end(server, pid):
    """An uninterrupted window allows an accepted hang-up to run."""
    count = replies(pid)
    ask_to_end(server)()
    # Chat publishes the accompanying reply only after posting the delayed hang-up.
    deadline = time.monotonic() + 1
    while time.monotonic() < deadline:
        if replies(pid) == count + 1:
            break
        time.sleep(.01)
    else:
        raise AssertionError("end response was not accepted")
    time.sleep(1)
    services = adb("shell", "dumpsys", "activity", "services", APP)
    assert services and b".CallService" not in services, "valid end did not close call"
    assert server.calls.empty()


def stale_receipt_retry(server, pid):
    """A busy response to an already submitted screen receipt cannot replay it."""
    settings()
    count = replies(pid)
    wait_for_windows()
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
    wait_for_windows()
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


def can_split():
    """Android 11 opens an app beside another only when the screen is split already, and adb cannot split it."""
    return android() >= 31


def split_boundary(server, pid):
    settings()
    count = replies(pid)
    try:
        wait_for_windows()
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
        wait_for_windows()  # A turn that starts while the split still moves sends nothing, by design.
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


def window_list():
    """Which windows exist, where they are and which one has the focus. No text from any of them."""
    return re.findall(rb"Window #\d+ .*|mCurrentFocus=.*|[ ]frame=\S+", adb("shell", "dumpsys", "window"))


def wait_for_windows(sample=window_list, still=2, limit=12, clock=time.monotonic, sleep=time.sleep):
    """A private turn ends without a request when the window list changes as it starts, by design.
    On a slow emulator Settings still settles seconds after it has the focus, so start after that."""
    deadline = clock() + limit
    last, since = sample(), clock()
    while clock() - since < still:
        if clock() > deadline:
            raise AssertionError("windows did not settle")
        sleep(.2)
        now = sample()
        if now != last:
            last, since = now, clock()


def held_turn(server, text):
    """Start a visible Settings turn and hold its first response."""
    wait_for_windows()
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--es", "text", text)
    payload, release, sent = server.calls.get(timeout=12)
    inspect(payload, visible=True)
    return release, sent


def call_active():
    return b".CallService" in adb("shell", "dumpsys", "activity", "services", APP)


DROPPED = ("The screen changed, so I dropped that request. Ask again.", "تغيّرت الشاشة، فتركت طلبك. اطلبه مرة ثانية.")
COMPOSER = ("Type a request", "اكتب طلبك")
HELD = "Held reply that must never appear"


def lines_after(texts, asked):
    """What the transcript shows below the user's newest [asked] line, up to the text field."""
    if asked not in texts:
        raise AssertionError("the request is not in the transcript")
    rest = texts[len(texts) - texts[::-1].index(asked):]
    return rest[:next((i for i, text in enumerate(rest) if text in COMPOSER), len(rest))]


def transcript_after(asked):
    import a11y_audit
    adb("shell", "am", "start", "-W", "-n", APP + "/app.jusvoq.android.MainActivity")
    wait_for_focus(b"app.jusvoq.android.debug/")
    return lines_after([n.text for n in a11y_audit.parse(a11y_audit.dump()) if n.text], asked)


def dropped_notice(server, pid, folder):
    fixture = lambda: (adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"),
                       wait_for_focus(b"app.jusvoq.fixture/"))

    def say(*extra):
        adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP, *extra)

    def relock():
        adb("shell", "input", "keyevent", "KEYCODE_SLEEP", timeout=3)
        wait_for_power(b"Asleep")
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=3)
        wait_for_power(b"Awake")
        adb("shell", "wm", "dismiss-keyguard", timeout=3)

    def gesture():
        # The user's own swipe to the launcher.
        w, h = map(int, re.findall(rb"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
        adb("shell", "input", "swipe", str(w // 2), str(h - 5), str(w // 2), str(h // 3), "150")

    def request(asked, *steps):
        settings()
        wait_for_focus(b"com.android.settings/")
        release, sent = held_turn(server, asked)
        try:
            for step in steps:
                step()
                time.sleep(.5)
        finally:
            release.put({"text": HELD})
        sent.wait(4)
        time.sleep(1)

    checks = 0
    for index in range(3):
        asked = f"fixtureDropped{index}"
        count = replies(pid)
        request(asked, fixture)
        if folder and not index:
            folder.mkdir(parents=True, exist_ok=True)
            (folder / "dropped.png").write_bytes(adb("exec-out", "screencap", "-p"))
        assert server.calls.empty(), "a dropped request was sent again"
        shown = transcript_after(asked)
        assert len(shown) == 1 and shown[0] in DROPPED, f"expected only the fixed sentence, got {len(shown)} lines"
        settings()
        wait_for_windows()
        probe(server, f"fixtureNext{index}", visible=True)
        assert transcript_after(f"fixtureNext{index}") == ["Synthetic reply"], "the next request was not answered"
        checks += 2
        print(f"dropped {index}: said once, next answered, reply log +{replies(pid) - count}", flush=True)

    def silent(name, asked, *steps):
        request(asked, *steps)
        while not server.calls.empty():  # Only the replacing request may still ask.
            payload, release, _ = server.calls.get()
            assert name == "replaced", "unexpected request"
            assert SETTINGS_MARKER not in json.dumps(payload)
            release.put(200)
            time.sleep(1)
        shown = transcript_after(asked)
        assert HELD not in " ".join(shown), "the held reply appeared"
        return any(text in DROPPED for text in shown)

    touched = silent("touch", "fixtureTouch", gesture)
    print("switch by touch:", "says it" if touched else "stays silent", flush=True)
    for name, *steps in (("stopped", lambda: say("--es", "text", "stop"), fixture),
                         ("replaced", lambda: say("--es", "text", "fixtureReplacement"), fixture),
                         ("locked", relock),
                         # Last: this debug hook cannot unmute.
                         ("muted", lambda: say("--ez", "mute", "true"), fixture)):
        assert not silent(name, "fixtureSilent-" + name, *steps), f"the sentence appeared after a {name} request"
        checks += 1
        print(name + ": silent", flush=True)
    return checks


def keyguard_boundary(server, pid):
    """A secure PIN keyguard hides the selected app, and a turn spanning it stays silent."""
    settings()
    wait_for_focus(b"com.android.settings/")
    count = replies(pid)
    # A delayed text reply and delayed tool calls released under the keyguard. As in
    # silent_lock_boundary, a slow lock may time out the first attempt instead.
    paths = []
    for index, response in enumerate((200, {"functionCall": {"id": "locked-screen", "name": "screen", "args": {}}},
                                      {"functionCall": {"id": "locked-end", "name": "end_call", "args": {}}})):
        release, sent = held_turn(server, "fixtureBeforeLock" + str(index))
        started = time.monotonic()
        try:
            keyguard_qa.lock()
        finally:
            release.put(response)
        paths.append("delivered" if sent.wait(2) else "timed out")
        # Beyond the chat hang-up delay and the first attempt's timeout.
        time.sleep(max(1.5, 10 - (time.monotonic() - started)))
        assert keyguard_qa.keyguard_showing()
        assert server.calls.empty() and replies(pid) == count, "stale turn crossed the keyguard"
        assert call_active(), "a stale tool ended the call"
        if index < 2:
            keyguard_qa.unlock()
            settings()
            wait_for_focus(b"com.android.settings/")
    # Under the keyguard a new turn has no window, so nothing reaches the provider,
    # nothing is published and no tool can run.
    for index in range(3):
        adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
            "--es", "text", "fixtureLocked" + str(index))
        time.sleep(3)
        assert server.calls.empty(), "a locked turn contacted the provider"
        assert replies(pid) == count, "a locked turn published a reply"
        assert keyguard_qa.keyguard_showing() and call_active()
    keyguard_qa.unlock()
    wait_for_focus(b"com.android.settings/")
    probe(server, "fixtureUnlocked", visible=True)
    assert replies(pid) == count + 1, "missing restored-screen reply"
    print("keyguard paths:", ", ".join(paths))


def quiet(on):
    """Debug emulator hook: drop window events so the lock leaves none behind."""
    adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", APP,
        "--ez", "quiet", "true" if on else "false")
    time.sleep(.3)


def silent_lock_boundary(server, pid):
    """A lock and unlock with no window event between two checks still ends the turn.

    The held response is released after the PIN unlock. If it arrives in time, the
    stale reply or tool call must do nothing. If the first attempt times out (8 s),
    the automatic retry must not be sent either. Both paths are checked.
    """
    settings()
    wait_for_focus(b"com.android.settings/")
    count = replies(pid)
    paths = []
    for index, response in enumerate((200, {"functionCall": {"id": "silent-screen", "name": "screen", "args": {}}})):
        quiet(True)
        try:
            release, sent = held_turn(server, "fixtureSilent" + str(index))
            started = time.monotonic()
            try:
                keyguard_qa.lock_and_unlock()
            finally:
                release.put(response)
            paths.append("delivered" if sent.wait(2) else "timed out")
            # Past the first attempt's timeout, so a retry would already be visible.
            time.sleep(max(1.5, 10 - (time.monotonic() - started)))
            assert server.calls.empty(), "stale turn sent a request after a silent lock"
            assert replies(pid) == count, "stale reply after a silent lock"
            assert call_active()
        finally:
            quiet(False)
    probe(server, "fixtureAfterSilent", visible=True)
    assert replies(pid) == count + 1, "missing restored-screen reply"
    print("silent lock paths:", ", ".join(paths))


def sleep_boundary(server, pid):
    require_nonsecure()
    wait_for_focus(b"com.android.settings")
    count = replies(pid)
    wait_for_windows()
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
    wait_for_windows()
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


def open_call():
    adb("shell", "am", "start", "-W", "-n", APP + "/app.jusvoq.android.MainActivity",
        "--es", "ws", "ws://127.0.0.1:8765/chat")
    time.sleep(3)
    start_call()
    time.sleep(2)


def exercise(server, keyboard, keyguard=False, dropped=None):
    open_call()
    pid = adb("shell", "pidof", APP).decode().strip()
    assert pid.isdigit(), "debug app unavailable"
    if keyboard:
        keyboard_boundary(server, pid)
        assert adb("shell", "pidof", APP).decode().strip() == pid
        return
    if dropped is not None:
        checks = dropped_notice(server, pid, dropped or None)
        assert adb("shell", "pidof", APP).decode().strip() == pid
        return checks
    if keyguard:
        silent_lock_boundary(server, pid)
        keyguard_boundary(server, pid)
        assert adb("shell", "pidof", APP).decode().strip() == pid
        return
    settings()
    assert replies(pid) == 0
    for index in range(4):
        if index == 2:
            settings()
        wait_for_windows()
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
    if can_split():
        split_boundary(server, pid)
    reject_delegation(server, pid)
    for name in ("screen", "end_call"):
        stale_tool_after_return(server, pid, name)
    stale_receipt_retry(server, pid)
    stale_end(server, pid)
    scheduled_end(server, pid)
    assert adb("shell", "pidof", APP).decode().strip() == pid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--keyboard", action="store_true", help="Restrict to Jusvoq fixture")
    mode.add_argument("--keyguard", action="store_true", help="Set and remove a throwaway QA PIN")
    mode.add_argument("--dropped", nargs="?", const="", type=lambda v: v and pathlib.Path(v), metavar="FOLDER",
                      help="Check the sentence for a request dropped by a window change")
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
            # The PIN is set before the call, like a phone that already has one.
            with keyguard_qa.secure_lock() if args.keyguard else contextlib.nullcontext():
                checks = exercise(server, args.keyboard, args.keyguard, args.dropped)
        finally:
            adb("shell", "am", "force-stop", APP)
            if args.keyboard:
                adb("shell", "am", "force-stop", "app.jusvoq.fixture")
            adb("reverse", "--remove", "tcp:8766")
            server.shutdown()
    assert not server.unexpected_route.is_set(), "unexpected provider route"
    assert before == memory_state(), "unexpected persistent write"
    if args.dropped is not None:
        print(f"{checks}/{checks} dropped request checks passed")
        return
    print("4/4 private keyboard checks passed" if args.keyboard else
          "9/9 private keyguard checks passed" if args.keyguard else "17/17 private chat checks passed" if can_split() else
          "16/16 private chat checks passed, split view not checked before Android 12")


if __name__ == "__main__":
    main()
