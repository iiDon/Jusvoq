"""End-to-end test on an English emulator, with fake Gemini servers instead of a key.

    pip install websockets
    python tools/e2e.py [--confirm-only | --check-captions | --check-tasks | --bench-find | --bench-launch | --bench-planner | --bench-chain | --check-marks] [--rtl] [folder for screenshots]

Use --confirm-only with the current SideTest build for decisions, a resized target
and manual takeover without the timeout drill.
Use --bench-find with vision enabled to compare 30 matched pairs of missing-label
searches on SideTest. Times include the local WebSocket and fake HTTP server.
Use --bench-launch on API 33+ with the notification shortcut off and again on.
Use --bench-planner on API 37 to compare 30 pairs of direct and delegated requests.
Use --bench-chain to repeat 30 Settings to Internet and back round trips.
Use --check-targets with Pillow and numpy on the same fixture setup. It marks and
taps one card in the English and the Arabic fixture row, swipes each row, rotates
to landscape and back, and counts the pink outline and blue pointer pixels. Each
card must hold exactly one outline and one pointer dot. A row that leaves the
landscape screen is skipped. Add --drawing-off after picking a profile with drawing
off: draw and find marks must leave zero pink pixels. The press pointer still shows.
Add --display NAME (landscape, compact, large, large-compact or large-landscape, the displays of
a11y_audit.py) to run the same check at 320 dp width, 200% font or in landscape. The fixture then
also scrolls vertically, so both rows are checked in both rotations and none may be skipped. Each
outline must also follow its card after a vertical scroll. Add --rtl when Jusvoq is in Arabic.
The default display is restored at the end.
Set JUSVOQ_QA_AVD to run the mark checks on another disposable AVD name.
Use --check-ink [folder] with Pillow and numpy to draw one line in every named ink (and the default)
on a light screen (SideTest), across SideTest's light-grey cards, and on a dark screen (Android Settings
in night mode). Each line must show at least 1,000 pixels in the colour Palette.kt defines. On the plain
screens the ink itself keeps 3:1 against the screen. On every screen the ink or its halo keeps 3:1: the
halo against the screen, or the ink against the halo, all measured from the screenshot. White is only
drawn on the dark screen and black on the light ones.
It saves two captures with every ink, ink-light.png and ink-dark.png, in the folder.
Use --check-captions (add --rtl when Jusvoq is in Arabic) on the QA AVD. It sends 40 captions, scrolls
back, sends 30 more and requires the same captions at the same positions, with the jump button still
shown. Then it presses the jump button, and again scrolls back and forward to the end: both must show
the newest caption with no jump button. It reads Jusvoq's own accessibility tree, saves two captures
and needs no Pillow.
Use --check-marks with Pillow and the portrait Jusvoq_QA fixture at 100% font
scale and vision enabled. Check outline pixels and visual lookup across a
fixture restart. With motion enabled, temporarily disable animator duration
scale during a stroke and restore it afterward. No screenshots are saved.
Only fixed marker flags and a foreground category are reported on failure.
Install matching debug and fixture builds. Dispatch-to-frame uses elapsed realtime
on the emulator and measures buffer submission, not physical display or speech.
The fixture declares notification access but never requests it. Start with it denied.
Use --check-late-prompt on|off [--trials N] on API 33+ with the Notify Demo installed
(:notifydemo:assembleDebug with -PwithFixture). It sets the notification opt-in and the app
language (add --rtl for Arabic), then opens the demo, which asks for notifications a moment
after the launch tool has returned. The delay is tuned so the prompt is drawn near the end of
the launch's prompt window. It checks the next action, a press repeated after a stop, a stop, a spoken request, a task stop
and a touch, and times the first action with no prompt ("quiet": permission pending,
"granted": not pending). Every trial counts except a prompt before the tool returned. It
counts presses that reached the demo after it asked and after Android drew the prompt, resets
the demo's permission after each run and counts unwanted grants. The fixture must stay
denied. Without the opt-in no grant may happen.
Use --check-tasks with the fixture for delegated tasks: while one runs the live model's phone tools are
refused and reading works, the user's voice in either language or a touch stops it before its next step, a
request that only contains "stop" does not, and the phone is free again when it ends.
Use --rtl when Jusvoq is in Arabic. Keep the emulator system language English.

The debug APK must be installed, its permissions granted and its accessibility
service on. Plays the live model (WebSocket 8765) and the planner and fast
models (HTTP 8766), and presses the phone with adb where a real finger is needed.
"""
import argparse
import hashlib
import re

import asyncio, base64, json, math, os, pathlib, struct, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


ADB = os.environ.get("ADB") or "adb"


def options(argv):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--bench-launch", action="store_true", help="Time 30 warm no-prompt launches")
    mode.add_argument("--check-late-prompt", choices=("on", "off"), metavar="on|off",
                      help="Set the notification opt-in and check a real prompt that appears after the launch tool returned")
    parser.add_argument("--trials", type=int, default=5, help="With --check-late-prompt: runs per scenario")
    parser.add_argument("--scenarios", default=",".join(LATE_SCENARIOS), metavar="LIST",
                        help="With --check-late-prompt: comma-separated scenarios to run")
    mode.add_argument("--compare-launch", nargs=2, type=pathlib.Path, metavar=("OFF", "ON"),
                      help="Check the 150 ms added p95 budget using two completed launch logs")
    mode.add_argument("--bench-find", action="store_true", help="Compare exact and default find on SideTest")
    mode.add_argument("--bench-planner", action="store_true", help="Compare direct and delegated Settings navigation")
    mode.add_argument("--bench-chain", action="store_true", help="Check 30 Settings to Internet round trips")
    mode.add_argument("--check-marks", action="store_true", help="Check marks after a fixture label changes")
    mode.add_argument("--check-targets", action="store_true",
                      help="Check one mark and one pointer per fixture row after scrolling and rotation")
    mode.add_argument("--check-ink", action="store_true",
                      help="Draw every named ink on a light and a dark screen and count its pixels")
    mode.add_argument("--check-captions", action="store_true",
                      help="Check that caption scrolling keeps the reader's place and returns to live captions")
    mode.add_argument("--check-tasks", action="store_true", help="Check who may use the phone during a delegated task, and what stops it")
    mode.add_argument("--confirm-only", action="store_true", help="Only test SideTest confirmations and takeover")
    parser.add_argument("--rtl", action="store_true", help="Use Arabic Jusvoq confirmation layout")
    parser.add_argument("--display", choices=("landscape", "compact", "large", "large-compact", "large-landscape"),
                        help="With --check-targets: check both rows on this a11y_audit.py display")
    parser.add_argument("--drawing-off", action="store_true",
                        help="With --check-targets: the profile has drawing off, so expect no marks")
    parser.add_argument("folder", nargs="?", type=pathlib.Path, default=pathlib.Path("build/emulator"))
    args = parser.parse_args(argv)
    if args.display and not args.check_targets:
        parser.error("--display needs --check-targets")
    return args


def confirmation_x(allow, rtl):
    return .31 if allow != rtl else .69


# What older Android versions call the same thing in Settings, read from their own pages. A label that is not listed is
# the same as on API 37. Each check looks for as much as before.
OLDER = {
    30: {
        "Internet": "Hotspot & tethering", "Network preferences": "Wi\u2011Fi hotspot", "Add network": "USB tethering",
        "Apps": "Apps & notifications", "Notifications": "Sound", "Display & touch": "Display",
        "All apps": "App info", "App languages": "Add a language", "Free up space": "Storage manager",
        "Google Voice Typing": "Google voice typing", "Battery usage": "Last full charge",
        "Use Battery Saver": "Turn off when charged", "Schedule and reminders": "Set a schedule",
        "Use location for time zone": "Use network-provided time zone",
    },
    33: {"Display & touch": "Display", "App languages": "Add a language", "Schedule and reminders": "Set a schedule",
         "Use location for time zone": "Use location to set time zone"},
}
NETWORK_ROWS = {30: ("Wi\u2011Fi", "Mobile network", "Data Saver")}
LEVEL = 37  # main() sets it to the emulator's API level


def named(label):
    return OLDER.get(LEVEL, {}).get(label, label)


def internet_controls(screen):
    # The emulator's access point can disappear. Verify the destination itself.
    return named("Network preferences") in screen and named("Add network") in screen


def confirmation_passed(result, previous, label, allow):
    before = "Picked: " + previous
    after = "Picked: " + label
    screen = result.get("screen", "")
    if allow:
        return (result.get("ok") is True and len(result.get("done", [])) == 1
                and after in screen and before not in screen)
    reason = "the user cancelled" if label == "Send" else "the user refused"
    return (result.get("ok") is False and result.get("done") == []
            and reason in result.get("error", "") and before in screen and after not in screen)


TONE = base64.b64encode(b"".join(
    struct.pack("<h", int(6000 * math.sin(i * 2 * math.pi * 440 / 24000))) for i in range(24000))).decode()
results = []
planner_seen = []
BENCH_PLANNER = False
BENCH_CHAIN = False
CHECK_MARKS = False
CHECK_INK = False
CHECK_CAPTIONS = False
CHECK_LATE = None
CHECK_TASKS = False
TRIALS = 5
ONLY = ()
DISPLAY = None


def adb(*a, timeout=None):
    return subprocess.run([ADB, *a], capture_output=True, timeout=timeout).stdout


def start_call():
    focus = adb("shell", "dumpsys", "window")
    if not re.search(rb"mCurrentFocus=.*app.jusvoq.android.debug", focus):
        raise RuntimeError("Jusvoq must be in front")
    # uiautomator dump temporarily disables the accessibility service on API 37.
    tap(.5, .875)

def tap(x, y):
    w, h = map(int, re.findall(rb"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
    adb("shell", "input", "tap", str(round(x * w)), str(round(y * h)))


def finger(x, y):
    """A touch from the emulator's own touch screen. Android 11 reports an adb tap without a tool type, so there the app
    cannot take it for a person. A real finger has one on every version."""
    sync = "0:0:0"
    down = ["EV_ABS:ABS_MT_SLOT:0", f"EV_ABS:ABS_MT_TRACKING_ID:{int(time.time()) % 60000 + 1}",
            f"EV_ABS:ABS_MT_POSITION_X:{round(x * 32767)}", f"EV_ABS:ABS_MT_POSITION_Y:{round(y * 32767)}",
            "EV_ABS:ABS_MT_PRESSURE:200", sync]
    for events in (down, ["EV_ABS:ABS_MT_PRESSURE:0", "EV_ABS:ABS_MT_TRACKING_ID:-1", sync]):
        if b"OK" not in adb("emu", "event", "send", *events):
            raise RuntimeError("Emulator console refused the touch")
        time.sleep(.09)


def shot(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def report(ok, label, extra=""):
    results.append(bool(ok))
    print("PASS" if ok else "FAIL", label, extra, flush=True)


def wait_for_settings_focus(timeout=8):
    """Poll only from the HTTP worker while the final SSE event is withheld."""
    deadline = time.monotonic() + timeout
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            windows = adb("shell", "dumpsys", "window", timeout=remaining)
        except subprocess.TimeoutExpired:
            return False
        if re.search(rb"mCurrentFocus=.*com\.android\.settings/", windows):
            return True
        time.sleep(min(.1, max(0, deadline - time.monotonic())))
    return False


class Rest(BaseHTTPRequestHandler):
    requests_seen = 0
    early_action = threading.Event()
    sent_wait = threading.Event()

    def log_message(self, *a):
        pass

    def do_POST(self):
        Rest.requests_seen += 1
        req = json.loads(self.rfile.read(int(self.headers["content-length"])))
        text = req["contents"][0]["parts"][-1]["text"]
        self.send_response(200)
        self.send_header("content-type", "text/event-stream")
        self.end_headers()

        def send(t, *, final=False):
            candidate = {"content": {"role": "model", "parts": [{"text": t}]}, "index": 0}
            if final:
                candidate["finishReason"] = "STOP"
            chunk = {"candidates": [candidate]}
            self.wfile.write(f"data: {json.dumps(chunk)}\r\n\r\n".encode())
            self.wfile.flush()

        try:
            if CHECK_MARKS and "Find: fixture" in text:
                match = re.search(r'^#(\d+) .*"Stores"', text, re.M)
                if "Find: fixture stale" in text:
                    require_fixture()
                    adb("shell", "am", "force-stop", "app.jusvoq.fixture")
                    adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest")
                    require_fixture()
                send(json.dumps({"id": int(match[1]) if match else 0}), final=True)
                return
            if CHECK_TASKS and (plan := task_plan(text)):
                send(plan)
                Rest.sent_wait.set()
                time.sleep(TASK_WAIT_MS / 1000 + 2 if "done" not in plan else 0)
                send("", final=True)
                return
            if text.startswith("Question: fixture conflicting verdict\n"):
                send('{"yes":false}')
                send('{"yes":true}', final=True)
                return
            if BENCH_PLANNER:
                send("settings bat")
                send('tery\ndone "navigation requested"', final=True)
                return
            if "flash-lite" in self.path:
                send('{"yes": true, "why": "fake"}', final=True)
                return
            planner_seen.append(text)
            if "endless" in text:
                # Stop while a second complete command is already on the wire.
                send('wait 4000\nopen "Settings"\n')
                Rest.sent_wait.set()
                time.sleep(6)
            elif len([t for t in planner_seen if "battery" in t]) == 1:
                send('open "Sett')
                send('ings"\n')
                # Record only the transition, never the foreground window contents.
                # Release the final event even on timeout so follow-up checks still run.
                if wait_for_settings_focus():
                    Rest.early_action.set()
                send('click @"no such button"\npress home\n', final=True)
            else:
                send('done "battery page checked"', final=True)
        except OSError:
            pass


TASK_WAIT_MS = 6000


def task_plan(context):
    """The fake planner's commands. Only the task line counts: the context also quotes the user."""
    task = re.search(r"^Task: (.*)", context, re.M)
    if not task:
        return None
    if "fixture long" in task[1]:
        # The navigation may only run when nothing stopped the task during the wait.
        return f'wait {TASK_WAIT_MS}\nopen "Settings"\n'
    if "fixture short" in task[1]:
        return 'wait 3500\ndone "short task finished"\n'
    return None


def task_refused(reply):
    return reply.get("ok") is False and "a delegated task is using the phone" in reply.get("error", "")


def task_state(status):
    """The newest task's state from a task status reply."""
    match = re.match(r"#\d+ (\w+):", (status.get("tasks") or [""])[-1])
    return match[1] if match else None


async def check_tasks(start, content, notes, wait_for_screen):
    async def state():
        return task_state(await start("task", op="status"))

    async def delegate(text):
        while not notes.empty():
            notes.get_nowait()
        Rest.sent_wait.clear()
        begun = await start("task", op="delegate", text=text)
        if not begun.get("ok") or not await asyncio.to_thread(Rest.sent_wait.wait, 8):
            raise RuntimeError("The delegated task did not start")
        return time.monotonic()

    async def note(words, timeout=8):
        end = time.monotonic() + timeout
        while (left := end - time.monotonic()) > 0:
            try:
                if words in await asyncio.wait_for(notes.get(), left):
                    return True
            except asyncio.TimeoutError:
                break
        return False

    async def say(text):
        await content(inputTranscription={"text": text})

    async def touch():
        tap(.1, .1)  # A blank corner of the fixture.

    await open_fixture(wait_for_screen)
    await delegate("fixture long tools")
    for name, args in (("act", {"lines": ["press home"]}), ("settings", {"target": "battery"}),
                       ("find", {"target": "Stores"}), ("draw", {"lines": ["circle 500 500 50"]})):
        report(task_refused(await start(name, **args)), f"{name} is refused while a task runs")
    seen = await start("screen")
    report(seen.get("ok") and "Stores" in seen.get("screen", ""), "reading works while a task runs")
    require_fixture()
    report(await state() == "running", "refused tools leave the task running")
    await start("task", op="stop")
    freed = await start("act", lines=["scroll right @\"Nike\""])
    report(freed.get("ok"), "the live model can act right after stopping the task", freed.get("error"))

    await open_fixture(wait_for_screen)
    await delegate("fixture long control")
    report(await asyncio.to_thread(wait_for_settings_focus, TASK_WAIT_MS / 1000 + 4), "a task nobody stops takes its next step")
    await start("task", op="stop")

    for label, stop in (("spoken stop", lambda: say("stop")), ("spoken Arabic correction", lambda: say("لا، قصدي إعدادات الصوت")),
                        ("touch", touch)):
        await open_fixture(wait_for_screen)
        begun = await delegate("fixture long " + label)
        await asyncio.sleep(2.4)  # Words that come sooner may still belong to the request.
        running = await state() == "running"
        said = time.monotonic()
        await stop()
        now = None
        # A touch also cancels a status request that is on its way. It has no state then, so ask again.
        while time.monotonic() - said < 2 and (now := await state()) in ("running", None):
            await asyncio.sleep(.05)
        took = time.monotonic() - said
        report(running and now == "stopped", f"{label} stops the task", f"({took * 1000:.0f} ms) state={now}")
        if stop is touch:
            report(await note("took over"), "the live model hears about the touch")
        else:
            await content(outputTranscription={"text": "OK."})
            await content(turnComplete=True)
            report(await note("stopped when the user spoke"), f"the live model hears about the {label}")
        await asyncio.sleep(max(0, begun + TASK_WAIT_MS / 1000 + 1 - time.monotonic()))
        front = re.search(rb"mCurrentFocus=.*app\.jusvoq\.fixture/", adb("shell", "dumpsys", "window"))
        report(front, f"no later step runs after the {label}")

    for label, early in (("before", True), ("just after", False)):
        await open_fixture(wait_for_screen)
        if early:
            await say("Stop the alarm and check the stores")
        await delegate("fixture short " + label)
        if not early:
            await say("Stop the alarm and check the stores")
        await asyncio.sleep(1.2)
        report(await state() == "running", f"'stop the alarm' heard {label} the hand-over keeps the task running")
        report(await note("short task finished"), f"that task ends normally ({label})")
        freed = await start("act", lines=['scroll right @"Nike"'])
        report(freed.get("ok") and await state() == "done", "the live model can act once the task has ended", freed.get("error"))
        await content(turnComplete=True)
        await asyncio.sleep(1.6)

    import a11y_audit
    await delegate("fixture long button")
    adb("shell", "am", "start", "-W", "-n", a11y_audit.ACTIVITY)
    names = ("Stop task", "أوقف المهمة")
    shown = []
    for _ in range(3):
        await asyncio.sleep(1)
        shown.append(await state() == "running" and a11y_audit.find(await asyncio.to_thread(a11y_audit.dump), lambda t: t in names) is not None)
    report(all(shown), "Stop task stays visible while the task runs", shown)
    await asyncio.to_thread(a11y_audit.tap_text, *names, wait=.5)
    report(await state() == "stopped", "Stop task stops it")


def require_fixture():
    if not re.search(rb"mCurrentFocus=.*app\.jusvoq\.fixture/", adb("shell", "dumpsys", "window")):
        raise RuntimeError("SideTest must be in front")


async def open_fixture(wait_for_screen, *extras):
    # All sends and deletes here target inert local buttons, never a phone number.
    adb("shell", "am", "force-stop", "app.jusvoq.fixture")
    adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest", *extras)
    if not await wait_for_screen("Stores"):
        raise RuntimeError("Fixture unavailable")
    require_fixture()


async def check_marks(start, wait_for_screen):
    import io
    from PIL import Image

    await open_fixture(wait_for_screen)
    density = int(adb("shell", "wm", "density").split()[-1]) / 160

    def counts():
        require_fixture()
        with Image.open(io.BytesIO(adb("exec-out", "screencap", "-p"))) as image:
            require_fixture()
            if image.width >= image.height:
                raise RuntimeError("Use the portrait fixture")

            def pink(top, bottom):
                # SideTest's result label and Stores heading occupy separate fixed dp bands.
                band = image.crop((0, round(top * density), image.width, round(bottom * density)))
                colors = band.convert("RGB").getcolors(band.width * band.height)
                return sum(n for n, (r, g, b) in colors
                           if abs(r - 236) < 14 and abs(g - 72) < 14 and abs(b - 153) < 14)

            return pink(96, 177), pink(192, 323)

    assert counts() == (0, 0), "unclean fixture"
    drawn = await start("draw", lines=['box @"Picked: -" color=pink keep', 'box @"Stores" color=pink keep'])
    await asyncio.sleep(1.2)
    before = counts()
    assert drawn.get("ok") and min(before) > 100, "missing baseline outlines"
    tapped = await start("act", lines=['click @"Zara"'])
    assert tapped.get("ok") and await wait_for_screen("Picked: Zara"), "fixture label did not change"
    await asyncio.sleep(.8)
    after = counts()
    report(after[0] == 0 and after[1] > 100, "only the changed label loses its mark",
           f"before={before} after={after}")

    # No node anchors or further calls to wake the board while the first line expires.
    require_fixture()
    height = int(adb("shell", "wm", "size").split(b"x")[-1])
    y1, y2 = (round(dp * density * 1000 / height) for dp in (135, 245))
    lines = ["clear", f"line 100 {y1} 900 {y1} color=pink", f"line 100 {y2} 900 {y2} color=pink keep"]
    drawn = await start("draw", lines=lines)
    await asyncio.sleep(1.2)
    before = counts()
    assert drawn.get("ok") and min(before) > 100, "missing coordinate lines"
    await asyncio.sleep(10)
    after = counts()
    report(after[0] == 0 and after[1] > 100, "idle board expires only temporary ink",
           f"before={before} after={after}")
    await start("draw", lines=["clear"])

    key = "animator_duration_scale"
    original = adb("shell", "settings", "get", "global", key).strip()
    if original == b"null" or float(original) > 0:
        require_fixture()
        slow = await start("draw", lines=[f"stroke 100 {y1} 900 {y1} color=pink speed=50"])
        assert slow.get("ok")
        await asyncio.sleep(.8)
        # Schedule the next check after the first frame measured the slow path.
        reference = await start("draw", lines=[f"line 100 {y2} 900 {y2} color=pink keep"])
        assert reference.get("ok")
        await asyncio.sleep(.8)
        partial, baseline = counts()
        assert 100 < partial < baseline, f"stroke must still be drawing ({partial}, {baseline})"
        try:
            adb("shell", "settings", "put", "global", key, "0")
            await asyncio.sleep(1)
            complete, _ = counts()
            assert complete > partial * 1.5, "motion change did not complete stroke"
            await asyncio.sleep(8.5)
            after = counts()
            report(after[0] == 0 and after[1] > 100, "mid-stroke reduced motion resets expiry",
                   f"partial={partial} complete={complete} after={after}")
        finally:
            if original == b"null":
                # Deleting a zero override alone can leave WindowManager at zero until reboot.
                adb("shell", "settings", "put", "global", key, "1.0")
                await asyncio.sleep(.5)
                adb("shell", "settings", "delete", "global", key)
            else:
                adb("shell", "settings", "put", "global", key, original.decode())
            assert adb("shell", "settings", "get", "global", key).strip() == original
        await start("draw", lines=["clear"])


PINK = (236, 72, 153)


def mark_matches(count, bbox, center, size, tolerance=.2):
    """One outline around one element: pink holds the center and has the element's size, not two."""
    if count < 100 or not bbox:
        return False
    left, top, right, bottom = bbox
    width, height = size
    return (left <= center[0] <= right and top <= center[1] <= bottom
            and abs((right - left) - width) <= width * tolerance
            and abs((bottom - top) - height) <= height * tolerance)


def pointer_matches(count, bbox, card, limit):
    """The pointer's dot forms one small blob inside the tapped card, so no second pointer shows."""
    if count < 50 or not bbox:
        return False
    left, top, right, bottom = bbox
    return (right - left <= limit and bottom - top <= limit
            and card[0] <= left and right <= card[2] and card[1] <= top and bottom <= card[3])


def element_center(screen, label, size):
    """Pixel center of the one clickable element named [label], from its 0-1000 screen line."""
    found = re.findall(r'#\d+ button "' + re.escape(label) + r'"[^\n]*\((\d+) (\d+)\)', screen)
    if len(found) != 1:
        return None
    x, y = map(int, found[0])
    return round(x * size[0] / 1000), round(y * size[1] / 1000)


def screen_pixels():
    import io
    import numpy
    from PIL import Image
    with Image.open(io.BytesIO(adb("exec-out", "screencap", "-p"))) as image:
        return numpy.asarray(image.convert("RGB"), dtype=numpy.int16)


def pink_pixels(rgb, top=0):
    import numpy
    mask = (abs(rgb[top:] - numpy.array(PINK, dtype=numpy.int16)) < 14).all(axis=2)
    ys, xs = numpy.nonzero(mask)
    if not len(xs):
        return 0, None
    return int(len(xs)), (int(xs.min()), int(ys.min()) + top, int(xs.max()), int(ys.max()) + top)


def pointer_pixels(rgb, top=0):
    """The pointer's blue dot and glow. SideTest, its cards and its text contain no saturated blue."""
    import numpy
    r, b = rgb[top:, :, 0], rgb[top:, :, 2]
    ys, xs = numpy.nonzero((b > 180) & (r < 130) & (b - r > 90))
    if not len(xs):
        return 0, None
    return int(len(xs)), (int(xs.min()), int(ys.min()) + top, int(xs.max()), int(ys.max()) + top)


PALETTE = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/java/app/jusvoq/android/Palette.kt"


def ink_colors(source=None):
    """Every named ink from Palette.kt's InkColors, as lowercase name -> (r, g, b). The app's own values."""
    text = (source if source is not None else PALETTE.read_text(encoding="utf-8"))
    block = re.search(r"object InkColors \{(.*?)val named", text, re.S)
    found = re.findall(r"const val (\w+) = 0xFF([0-9A-Fa-f]{6})\.toInt\(\)", block[1]) if block else []
    return {name.lower(): tuple(int(code[i:i + 2], 16) for i in (0, 2, 4)) for name, code in found}


def luminance(rgb):
    """WCAG 2.x relative luminance of an 8-bit sRGB colour."""
    def channel(value):
        c = value / 255
        return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4
    r, g, b = map(channel, rgb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast_ratio(a, b):
    x, y = luminance(a), luminance(b)
    return (max(x, y) + 0.05) / (min(x, y) + 0.05)


def ink_measure(band, color, tolerance=14):
    """From a screenshot strip: how many pixels hold [color], and the contrast of that ink against the
    strip's most common other colour (the screen behind it). Contrast is None when no ink shows."""
    import numpy
    mask = (abs(band - numpy.array(color, dtype=numpy.int16)) < tolerance).all(axis=2)
    count = int(mask.sum())
    rest = band[~mask].reshape(-1, 3)
    if not count or not len(rest):
        return count, None
    packed = (rest[:, 0].astype(numpy.int64) << 16) | (rest[:, 1].astype(numpy.int64) << 8) | rest[:, 2]
    values, seen = numpy.unique(packed, return_counts=True)
    top = int(values[seen.argmax()])
    screen = (top >> 16 & 255, top >> 8 & 255, top & 255)
    return count, contrast_ratio(color, screen)


def halo_width_dp(source=None):
    """How far Palette.kt's InkHalo reaches past each side of the ink, in dp."""
    text = (source if source is not None else PALETTE.read_text(encoding="utf-8"))
    found = re.search(r"object InkHalo \{.*?WIDTH_DP = ([0-9.]+)f", text, re.S)
    return float(found[1]) if found else None


def halo_measure(band, color, halo_px, tolerance=14):
    """The halo of a horizontal line in [band]: its colour as drawn and the mark's edge contrast.

    The halo is sampled a little over half its width above and below the ink, clear of the
    anti-aliased edges, in every column that holds the ink. The edge is the better of the halo
    against the screen (the mark's outline) and the ink against the halo (the line inside it).
    Returns (halo colour, screen colour, edge ratio), or Nones when no ink shows."""
    import numpy
    mask = (abs(band - numpy.array(color, dtype=numpy.int16)) < tolerance).all(axis=2)
    columns = numpy.nonzero(mask.any(axis=0))[0]
    if not len(columns):
        return None, None, None
    away = max(2, round(halo_px * .6))
    reach = round(3 * halo_px)
    samples = []
    near = numpy.zeros_like(mask)
    for x in columns:
        rows = numpy.nonzero(mask[:, x])[0]
        for y in (rows.min() - away, rows.max() + away):
            if 0 <= y < band.shape[0]:
                samples.append(band[y, x])
        near[max(0, rows.min() - reach):rows.max() + reach + 1, x] = True

    def common(pixels):
        pixels = numpy.asarray(pixels).reshape(-1, 3)
        if not len(pixels):
            return None
        packed = (pixels[:, 0].astype(numpy.int64) << 16) | (pixels[:, 1].astype(numpy.int64) << 8) | pixels[:, 2]
        values, seen = numpy.unique(packed, return_counts=True)
        top = int(values[seen.argmax()])
        return top >> 16 & 255, top >> 8 & 255, top & 255

    halo = common(samples)
    screen = common(band[~near])
    if halo is None or screen is None:
        return halo, screen, None
    return halo, screen, max(contrast_ratio(halo, screen), contrast_ratio(color, halo))


def ink_on_screen(name, dark):
    """White is the explicit pick for a dark screen and black for a light one, so each is only drawn there."""
    return not ((name == "white" and not dark) or (name == "black" and dark))


def ink_passes(count, ratio, minimum=1000):
    """The ink shows in its own colour and keeps WCAG's 3:1 for graphics against the screen behind it."""
    return count >= minimum and ratio is not None and ratio >= 3


def halo_passes(count, edge, minimum=1000):
    """The ink shows in its own colour and the ink or its halo keeps 3:1 at the mark's edge."""
    return count >= minimum and edge is not None and edge >= 3


async def check_ink(start, wait_for_screen):
    import numpy
    inks = ink_colors()
    assert {"orange", "yellow", "green", "red", "blue", "purple", "pink", "white", "black"} <= set(inks), inks
    OUT.mkdir(parents=True, exist_ok=True)
    original = adb("shell", "cmd", "uimode", "night").decode().strip()
    height = screen_pixels().shape[0]
    density = int(adb("shell", "wm", "density").split()[-1]) / 160
    halo_px = (halo_width_dp() or 0) * density
    assert halo_px >= 2, "InkHalo.WIDTH_DP not found in Palette.kt"
    # SideTest keeps its top 120 dp empty and Settings has a blank title band, so the line has a plain
    # screen behind it. 1000 is the screen height.
    line_y = 90

    async def stripe(name, color, y):
        """One horizontal line in [name] (or the default ink when name is None) and the pixels it leaves."""
        await start("draw", lines=["clear"])
        await asyncio.sleep(.6)
        paint = f" color={name}" if name else ""
        drawn = await start("draw", lines=[f"line 100 {y} 900 {y}{paint} keep"])
        await asyncio.sleep(1.4)
        rgb = screen_pixels()
        pixel_y = round(y * rgb.shape[0] / 1000)
        pad = round(14 * density)
        band = rgb[pixel_y - pad:pixel_y + pad, round(.08 * rgb.shape[1]):round(.92 * rgb.shape[1])]
        count, ratio = ink_measure(band, color)
        halo, screen, edge = halo_measure(band, color, halo_px)
        return drawn.get("ok"), count, ratio, halo, screen, edge

    def detail(color, count, ratio, halo, screen, edge):
        hexed = lambda rgb: "-" if rgb is None else "#%02X%02X%02X" % tuple(rgb)
        number = lambda v: "-" if v is None else f"{v:.2f}"
        return (f"rgb={hexed(color)} pixels={count} screen={hexed(screen)} contrast={number(ratio)}"
                f" halo={hexed(halo)} edge={number(edge)}")

    async def theme(label, dark, shot_name):
        adb("shell", "cmd", "uimode", "night", "yes" if dark else "no")
        await asyncio.sleep(2)
        if dark:
            # SideTest is always white, so a dark screen is Android Settings.
            adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS")
            assert await wait_for_screen(lambda s: "Network" in s or "Settings" in s), "Settings unavailable"
            assert screen_pixels()[round(.5 * height), 5].max() < 90, "Settings is not dark"
        else:
            await open_fixture(wait_for_screen)
            assert screen_pixels()[round(.5 * height), 5].min() > 200, "SideTest is not light"
        for name in [None, *sorted(inks)]:
            if name and not ink_on_screen(name, dark):
                continue
            expected = inks[name or "orange"]
            ok, count, ratio, halo, screen, edge = await stripe(name, expected, line_y)
            report(ok and ink_passes(count, ratio) and halo_passes(count, edge),
                   f"{name or 'default'} ink on the {label} screen",
                   detail(expected, count, ratio, halo, screen, edge))
        if not dark:
            # Across the Stores row: light-grey cards, where several inks alone are below 3:1.
            await start("draw", lines=["clear"])
            await asyncio.sleep(.6)
            rgb = screen_pixels()
            center = element_center((await start("screen")).get("screen", ""), "Nike", (rgb.shape[1], rgb.shape[0]))
            assert center is not None, "Nike card not found"
            card = rgb[center[1], center[0]]
            assert card.min() > 200 and card.max() - card.min() < 60, f"card is not light grey: {card}"
            card_y = round(center[1] * 1000 / rgb.shape[0])
            for name in [None, *sorted(inks)]:
                if name and not ink_on_screen(name, dark):
                    continue
                expected = inks[name or "orange"]
                ok, count, ratio, halo, screen, edge = await stripe(name, expected, card_y)
                report(ok and halo_passes(count, edge),
                       f"{name or 'default'} ink on the light-grey cards",
                       detail(expected, count, ratio, halo, screen, edge))
        # One capture with every ink, to look at.
        await start("draw", lines=["clear"])
        await asyncio.sleep(.6)
        names = [n for n in inks if ink_on_screen(n, dark)]
        lines = [f"line 100 {200 + 55 * i} 900 {200 + 55 * i} color={n} keep" for i, n in enumerate(names)]
        await start("draw", lines=lines)
        await asyncio.sleep(1.4)
        shot(shot_name)
        await start("draw", lines=["clear"])

    try:
        await theme("light", False, "ink-light")
        await theme("dark", True, "ink-dark")
    finally:
        adb("shell", "cmd", "uimode", "night", "yes" if "yes" in original else "no")


def scroll_step(y, height, density):
    """How far a card's center must move so its outline and pointer lie in the counted area, or 0."""
    # 100 dp at the top is not counted, and an outline reaches 59 dp above and below the center.
    low, high = 165 * density, height - 80 * density
    if low <= y <= high:
        return 0
    return round((low + high) / 2 - y)


def set_rotation(quarter):
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "user_rotation", str(quarter))


async def check_targets(start, wait_for_screen, drawing_off, display=None):
    rotation = [adb("shell", "settings", "get", "system", k).strip() for k in ("accelerometer_rotation", "user_rotation")]
    density = int(adb("shell", "wm", "density").split()[-1]) / 160
    card = (round(130 * density), round(110 * density))
    outline = (card[0] + round(8 * density), card[1] + round(8 * density))
    # Each row's second card, so a swipe has room in both directions.
    rows = [("Nike", -1), ("هرفي", 1)]
    extras = ("--ez", "scroll", "true") if display else ()
    first = 1 if display and "landscape" in display else 0
    names = ("in landscape", "in portrait") if first else ("in portrait", "in landscape")
    # On the short 320 dp landscape screen 160 dp would leave half of it uncounted.
    pointer_top = round((100 if display else 160) * density)

    async def locate(label):
        require_fixture()
        rgb = screen_pixels()
        size = rgb.shape[1], rgb.shape[0]
        screen = (await start("screen")).get("screen", "")
        return rgb, element_center(screen, label, size)

    def drag(size, dy):
        # Between the rows' first cards and the edge, slowly, so the page does not keep flying.
        dy = max(-size[1] // 3, min(size[1] // 3, dy))
        x, y = size[0] // 2, round(size[1] * .6) - dy // 2
        adb("shell", "input", "swipe", str(x), str(y), str(x), str(y + dy), "900")

    async def bring(label):
        """With --display: scroll the page until the whole card is in the counted area."""
        if not display:
            return
        search = 1  # towards the top first, then down
        for tries in range(24):
            rgb, center = await locate(label)
            height, width = rgb.shape[:2]
            if center is None:
                search = 1 if tries < 6 else -1
                drag((width, height), search * height // 3)
            elif step := scroll_step(center[1], height, density):
                # A drag shorter than the touch slop would press a card instead.
                drag((width, height), step if abs(step) > 24 * density else round(math.copysign(24 * density, step)))
            else:
                return
            await asyncio.sleep(.9)
        raise RuntimeError(f"{label} could not be scrolled into view")

    async def scroll_page(label):
        # The page moves under a finger; a mark must move with its card and leave nothing behind.
        rgb, center = await locate(label)
        height, width = rgb.shape[:2]
        up = center is not None and center[1] - 60 * density < 165 * density
        drag((width, height), round((45 if up else -45) * density))
        await asyncio.sleep(1.4)
        rgb, moved = await locate(label)
        count, bbox = pink_pixels(rgb, round(100 * density))
        if drawing_off:
            report(center and moved and moved[1] != center[1] and count == 0,
                   f"drawing off stays clean after the page scrolls under {label}", f"pink={count}")
        else:
            report(center and moved and moved[1] != center[1] and mark_matches(count, bbox, moved, outline),
                   f"outline follows {label} after the page scrolls",
                   f"pink={count} box={bbox} from={center} to={moved}")

    async def mark(label, where):
        await start("draw", lines=["clear"])
        await asyncio.sleep(.6)
        await bring(label)
        rgb, center = await locate(label)
        if center is None:
            return None
        top = round(100 * density)  # status bar and the result label stay out of the count
        assert pink_pixels(rgb, top)[0] == 0, "unclean fixture"
        drawn = await start("draw", lines=[f'box @"{label}" color=pink keep'])
        await asyncio.sleep(1.4)
        rgb, center = await locate(label)
        count, bbox = pink_pixels(rgb, top)
        if drawing_off:
            report(drawn.get("ok") is False and count == 0, f"drawing off leaves no mark on {label} {where}",
                   f"ok={drawn.get('ok')} pink={count}")
            found = await start("find", target=label, exact=True, mark="box")
            await asyncio.sleep(1.4)
            count = pink_pixels(screen_pixels(), top)[0]
            report(found.get("found") and not found.get("marked") and count == 0,
                   f"drawing off find leaves no mark on {label} {where}", f"pink={count}")
            return center
        report(drawn.get("ok") and mark_matches(count, bbox, center, outline),
               f"one outline on {label} {where}", f"pink={count} box={bbox} center={center}")
        return center

    async def swipe(label, center, direction):
        # A short finger swipe inside the row; the outline must follow its card.
        if center is None:
            return
        x, y = center
        dx = round(150 * density) * direction
        adb("shell", "input", "swipe", str(x), str(y), str(x + dx), str(y), "700")
        await asyncio.sleep(1.4)
        rgb, moved = await locate(label)
        count, bbox = pink_pixels(rgb, round(100 * density))
        if drawing_off:
            report(count == 0, f"drawing off stays clean after scrolling {label}", f"pink={count}")
        else:
            report(moved is not None and moved != center and mark_matches(count, bbox, moved, outline),
                   f"outline follows {label} after scrolling", f"pink={count} box={bbox} from={center} to={moved}")

    async def point(label, where):
        await bring(label)
        rgb, center = await locate(label)
        if center is None:
            if display:
                report(False, f"pointer lands once on {label} {where}", "card not found")
            return
        await start("draw", lines=["clear"])
        # Status bar notifications and the result label stay out of the count.
        # A pointer left by an earlier tap must fly here, not stay behind.
        top = pointer_top
        tapped = await start("act", lines=[f'click @"{label}"'])
        assert tapped.get("ok"), f"{label} was not tapped"
        if not display:
            assert await wait_for_screen("Picked: " + label), f"{label} was not picked"
        await asyncio.sleep(1)
        # The result label can change height, so the card is located again.
        rgb, center = await locate(label)
        count, bbox = pointer_pixels(rgb, top)
        box = (center[0] - card[0] // 2, center[1] - card[1] // 2, center[0] + card[0] // 2, center[1] + card[1] // 2)
        report(pointer_matches(count, bbox, box, round(60 * density)),
               f"pointer lands once on {label} {where}", f"blue={count} box={bbox} card={box}")
        if display:
            # The result label may have scrolled off the top, so it is read after the measurement.
            for _ in range(8):
                if await wait_for_screen("Picked: ", 1):
                    break
                drag((rgb.shape[1], rgb.shape[0]), rgb.shape[0] // 3)
                await asyncio.sleep(.9)
            assert await wait_for_screen("Picked: " + label, 5), f"{label} was not picked"

    async def rotate(quarter, label):
        set_rotation(quarter)
        await asyncio.sleep(2.5)
        rgb = screen_pixels()
        stale = pink_pixels(rgb)[0]
        if stale:
            await bring("Nike")  # A mark that stayed must still be on its card, wherever that is now.
        _, center = await locate("Nike")
        count, bbox = pink_pixels(screen_pixels())
        turned = (rgb.shape[1] > rgb.shape[0]) == (quarter == 1)
        report(turned and (stale == 0 or center is not None and mark_matches(count, bbox, center, outline)),
               label, f"pink={stale}")

    try:
        set_rotation(first)
        await open_fixture(wait_for_screen, *extras)
        for label, direction in rows:
            center = await mark(label, names[0])
            if display and center is None:
                report(False, f"{label} is on screen {names[0]}")
            await swipe(label, center, direction)
            if display:
                await scroll_page(label)
            await point(label, "after scrolling")
        await start("draw", lines=["clear"])
        # Rotation recreates SideTest. Without --display only the rows that stay on screen are checked.
        await open_fixture(wait_for_screen, *extras)
        await mark("Nike", "before rotation")
        await rotate(1 - first, "rotation leaves no stray outline")
        for label, _ in rows:
            if await mark(label, names[1]) is None:
                if display:
                    report(False, f"{label} is on screen {names[1]}")
                else:
                    print("SKIP", label, "is off screen", names[1], flush=True)
            else:
                await point(label, names[1])
        await rotate(first, "rotating back leaves no stray outline")
        await mark("Nike", "after rotating back")
        await point("Nike", "after rotating back")
    finally:
        await start("draw", lines=["clear"])
        adb("shell", "settings", "put", "system", "accelerometer_rotation", rotation[0].decode() or "1")
        adb("shell", "settings", "put", "system", "user_rotation", rotation[1].decode() or "0")


async def confirmations(start, wait_for_screen, previous, rtl, *, include_timeout=True):
    for label, allow in [("Delete", False), ("Delete", True), ("Send", False), ("Send", True)]:
        if not await wait_for_screen("Picked: " + previous, 5):
            raise RuntimeError("Missing confirmation baseline")
        require_fixture()
        t = start("act", lines=[f'click @"{label}"'])
        await asyncio.sleep(3)
        decision = "allow" if allow else "decline"
        shot(f"confirm-{label}-{decision}")
        require_fixture()
        if t.done():
            await t
            raise RuntimeError(f"{label} finished before confirmation")
        tapped_at = time.monotonic()
        tap(confirmation_x(allow, rtl), .547)
        r = await t
        # A missed tap eventually returns the same error as declining after 30 seconds.
        if time.monotonic() - tapped_at >= 20 or not confirmation_passed(r, previous, label, allow):
            raise RuntimeError(f"Unexpected {decision} result for {label}: {r.get('error')}")
        report(True, f"{decision} {label}")
        if allow:
            previous = label
        elif include_timeout and label == "Send":
            # Test timeout before approval so a stale Send label cannot hide a click.
            require_fixture()
            started = time.monotonic()
            timeout = await start("act", lines=['click @"Send"'])
            if time.monotonic() - started < 29 or not confirmation_passed(timeout, previous, label, False):
                raise RuntimeError("Unexpected Send timeout result")
            report(True, "timeout cancels send")


async def changed_confirmation(start, wait_for_screen, rtl):
    require_fixture()
    if not await wait_for_screen("Picked: Send", 5):
        raise RuntimeError("Missing stale-target baseline")
    pending = start("act", lines=['click @"Delete"'])
    await asyncio.sleep(3)
    require_fixture()
    adb("shell", "am", "start", "-W", "--activity-single-top", "-n",
        "app.jusvoq.fixture/app.jusvoq.fixture.SideTest", "--ez", "resize", "true")
    await asyncio.sleep(.6)
    require_fixture()
    if pending.done():
        raise RuntimeError("Decision completed before the resize check")
    tap(confirmation_x(True, rtl), .547)
    result = await pending
    screen = result.get("screen", "")
    report(result.get("ok") is False and result.get("done") == []
           and "Confirmed target changed" in result.get("error", "")
           and "Picked: Send" in screen and "Picked: Delete" not in screen,
           "changed confirmation target rejected without retry")


async def takeover(start, *, fixture=False):
    # Android drops a tap that lands between two windows, so no app could see that touch.
    if not fixture and not await asyncio.to_thread(wait_for_settings_focus):
        raise RuntimeError("Settings must be in front before the touch")
    t = start("act", lines=["wait 6000", "press home"])
    await asyncio.sleep(1)
    if fixture:
        require_fixture()
        if t.done():
            raise RuntimeError("Action finished before manual takeover")
    (finger if LEVEL < 33 else tap)(.5, .525)
    r = await t
    if fixture:
        require_fixture()
    report("stopped" in (r.get("error") or ""), "a touch stops the agent", r.get("error"))


CAPTION_JUMP = {False: "Jump to latest", True: "انتقل إلى آخر رسالة"}
CAPTION_NUMBER = re.compile(r"^(?:Caption|السطر) (\d+):")


def caption_text(number, rtl):
    """A synthetic caption that wraps to two lines. Arabic carries a Latin identifier, as real captions do."""
    if rtl:
        return f"السطر {number}: افتح إعدادات gemini-live-2.5 الآن وتأكد من اتصال الشبكة"
    return f"Caption {number}: open the network settings now and check the Wi-Fi connection"


def visible_captions(nodes):
    """{caption number: top edge in px} for every caption bubble in the accessibility tree."""
    found = {}
    for node in nodes:
        match = CAPTION_NUMBER.match(node.text)
        if match:
            found[int(match[1])] = node.bounds[1]
    return found


def caption_scroll_points(nodes, back):
    """Start and end y of a drag inside the caption list, and its x. Back means toward older captions."""
    lists = [n for n in nodes if n.scrollable and n.width > 0 and n.height > 0]
    if not lists:
        raise RuntimeError("Caption list not found")
    left, top, right, bottom = max(lists, key=lambda n: n.width * n.height).bounds
    low, high = top + (bottom - top) * 3 // 4, top + (bottom - top) // 4
    return (left + right) // 2, (high, low) if back else (low, high)


async def check_captions(content, rtl):
    """Issue #72: a reader who scrolls back keeps their place through 30 new captions, and both
    "Jump to latest" and scrolling to the end return to the live captions."""
    import a11y_audit
    label = CAPTION_JUMP[rtl]

    async def say(number):
        side = "inputTranscription" if number % 2 == 0 else "outputTranscription"
        await content(**{side: {"text": caption_text(number, rtl)}})
        await content(turnComplete=True)

    def look():
        xml = a11y_audit.dump()
        return visible_captions(a11y_audit.parse(xml)), a11y_audit.find(xml, lambda s: s == label), xml

    def drag(back):
        x, (start_y, end_y) = caption_scroll_points(a11y_audit.parse(a11y_audit.dump()), back)
        adb("shell", "input", "swipe", str(x), str(start_y), str(x), str(end_y), "400")
        time.sleep(.9)

    language = "Arabic" if rtl else "English"
    for number in range(40):
        await say(number)
        await asyncio.sleep(.05)
    await asyncio.sleep(1.2)
    seen, jump, _ = look()
    report(seen and max(seen) == 39 and jump is None, f"{language} captions follow the call at the end",
           f"visible={sorted(seen)}")

    drag(back=True)
    drag(back=True)
    anchor, jump, _ = look()
    report(anchor and max(anchor) < 39 and jump is not None, f"{language} reader scrolled back sees the jump button",
           f"visible={sorted(anchor)}")
    shot(f"captions-{'ar' if rtl else 'en'}-reading")

    for number in range(40, 70):
        await say(number)
        await asyncio.sleep(.05)
    await asyncio.sleep(1.2)
    kept, jump, _ = look()
    report(kept == anchor and jump is not None, f"{language} reader keeps their place across 30 updates",
           f"before={sorted(anchor)} after={sorted(kept)} moved={[n for n in kept if n in anchor and kept[n] != anchor[n]]}")

    adb("shell", "input", "tap", *map(str, jump))
    await asyncio.sleep(1.5)
    live, jump, _ = look()
    report(live and max(live) == 69 and jump is None, f"{language} the jump button returns to the live captions",
           f"visible={sorted(live)}")
    shot(f"captions-{'ar' if rtl else 'en'}-live")

    drag(back=True)
    drag(back=True)
    anchor, jump, _ = look()
    await say(70)
    await say(71)
    await asyncio.sleep(1.2)
    kept, jump, _ = look()
    report(anchor and kept == anchor and jump is not None, f"{language} reader holds still while two more arrive",
           f"visible={sorted(kept)}")
    live = kept
    for _ in range(10):
        if jump is None:
            break
        drag(back=False)
        live, jump, _ = look()
    report(live and max(live) == 71 and jump is None, f"{language} scrolling to the end returns to the live captions",
           f"visible={sorted(live)}")


def qa_avd():
    """The disposable AVD name. Set JUSVOQ_QA_AVD when the local QA emulator has another name."""
    return os.environ.get("JUSVOQ_QA_AVD", "Jusvoq_QA")


def on_qa_avd():
    return adb("emu", "avd", "name").splitlines()[:1] == [qa_avd().encode()]


def launch_events():
    log = adb("logcat", "-d", "-v", "raw", "-s", "JusvoqLaunch:D")
    return [(kind, int(t)) for kind, t in re.findall(rb"(?m)^(dispatch|commit|probe|ready|settled|checked|skipped|returned|watched|horizon|hold|held|lost) (\d+)\r?$", log)]


def frame_delay(events, after):
    fresh = [(kind, t) for kind, t in events if t > after and kind in (b"dispatch", b"commit")]
    if [kind for kind, _ in fresh] != [b"dispatch", b"commit"] or fresh[1][1] <= fresh[0][1]:
        raise RuntimeError("Missing or ambiguous launch frame evidence")
    return (fresh[1][1] - fresh[0][1]) / 1_000_000


def latest_launch_event(events, default=0):
    """``horizon`` is a deadline that may lie in the future, so it never marks how far the log got."""
    return max((t for kind, t in events if kind != b"horizon"), default=default)


def without_guard(fresh):
    """Drop the first-action guard's events, each only from the one place it may appear.

    Before the dispatch: ``lost`` once Home took the focus, then ``hold`` and ``held`` around the
    guard of the previous launch. Right after ``settled``: this launch's ``horizon``. Any other
    place stays in the list, so the caller rejects it (for example a focus loss while measuring).
    """
    kinds = [kind for kind, _ in fresh]
    start = kinds.index(b"dispatch") if b"dispatch" in kinds else 0
    before = [kind for kind in kinds[:start] if kind != b"lost"]
    if kinds[:start].count(b"lost") <= 1 and before in ([], [b"hold", b"held"]):
        fresh, kinds = fresh[start:], kinds[start:]
    if b"settled" in kinds and kinds[kinds.index(b"settled") + 1:][:1] == [b"horizon"]:
        at = kinds.index(b"settled") + 1
        fresh = fresh[:at] + fresh[at + 1:]
    return fresh


def launch_timings(events, after, watch):
    """Device-side launch intervals in ms from one attempt's events.

    The launch returns once the screen settles. With handling on, a build that overlaps the
    late-prompt watch logs ``watched`` when it ends, before or after ``returned``. An older,
    inline build logs no ``watched``: its next action is allowed as soon as it returns.
    """
    fresh = without_guard([(kind, t) for kind, t in events if t > after and kind != b"commit"])
    late = (b"returned", b"watched")
    head = [(kind, t) for kind, t in fresh if kind not in late]
    tail = fresh[len(head):]
    allowed_tails = ([b"returned"], [b"returned", b"watched"]) if watch else ([b"returned"],)
    probes = len(head) - 4
    expected = [b"dispatch"] + [b"probe"] * probes + [b"ready", b"settled", b"checked" if watch else b"skipped"]
    if (probes < 1 or fresh[:len(head)] != head or [kind for kind, _ in head] != expected
            or sorted(kind for kind, _ in tail) not in allowed_tails):
        raise RuntimeError("Missing, ambiguous or mismatched launch observation")
    times = [t for _, t in head]
    at = dict(tail)
    if (times != sorted(times) or times[0] >= times[-3] or times[-3] >= times[-2]
            or at[b"returned"] < times[-1] or at.get(b"watched", times[-1]) < times[-1]):
        raise RuntimeError("Invalid launch event order")
    ready = times[-3]
    allowed = max(0, at.get(b"watched", at[b"returned"]) - at[b"returned"])
    return {
        "verified": (ready - times[0]) / 1e6,
        "probes": probes,
        "observation": (times[-1] - times[-2]) / 1e6,
        "ready_to_return": (at[b"returned"] - ready) / 1e6,
        "return_to_allowed": allowed / 1e6,
    }


async def launch_settled(watch, after, overlapped, tries=30):
    """Wait until this attempt's events are complete, so none spill into the next attempt.

    Returns whether a ``watched`` event arrived. Polls for about three seconds at most.
    """
    kinds = []
    for _ in range(tries):
        kinds = [kind for kind, t in launch_events() if t > after]
        if b"returned" in kinds and (not watch or not overlapped or b"watched" in kinds):
            break
        await asyncio.sleep(.1)
    return b"watched" in kinds


async def wait_for_launcher(tries=25):
    """Home can take well over 0.6 s on a loaded emulator. Poll for about five seconds."""
    await asyncio.sleep(.3)
    for _ in range(tries):
        if re.search(rb"mCurrentFocus=.*[Ll]auncher", adb("shell", "dumpsys", "window")):
            # A short pause so the launcher's own transition is not charged to the launch.
            await asyncio.sleep(.3)
            return True
        await asyncio.sleep(.2)
    return False


def android():
    """The emulator's API level. The scripts are written for 37 and also run on 30 and 33, the older versions tested."""
    global SDK
    for _ in range(3):
        if SDK is None:
            # adb can return nothing for a moment. Read it once: it cannot change during a run.
            value = adb("shell", "getprop", "ro.build.version.sdk").strip()
            SDK = int(value) if value.isdigit() else None
        if SDK is not None:
            return SDK
        time.sleep(.5)
    raise RuntimeError("Could not read the Android version")


SDK = None


def fixture_notifications_denied(name="app.jusvoq.fixture"):
    if android() < 33:
        return True  # there is no notification permission yet, so none can be granted
    # Never retry an observed grant or count missing evidence as a denial.
    for _ in range(3):
        package = adb("shell", "dumpsys", "package", name)
        state = re.search(rb"android.permission.POST_NOTIFICATIONS: granted=(true|false)", package)
        if state:
            return state[1] == b"false"
        time.sleep(.5)
    raise RuntimeError("Could not verify fixture notification permission")


def launch_context():
    # Compare only the same emulator boot and installed APKs. Never print paths or IDs.
    boot = adb("shell", "cat", "/proc/sys/kernel/random/boot_id").strip()
    if not re.fullmatch(rb"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", boot):
        raise RuntimeError("Missing boot evidence")
    digest = hashlib.sha256(boot)
    for package in ("app.jusvoq.android.debug", "app.jusvoq.fixture"):
        path = adb("shell", "pm", "path", package).strip()
        if not re.fullmatch(rb"package:/data/app/[A-Za-z0-9_=~./+-]+/base\.apk", path):
            raise RuntimeError("Expected one installed base APK")
        checksum = adb("shell", "sha256sum", path[8:].decode()).split()
        if not checksum or not re.fullmatch(rb"[0-9a-f]{64}", checksum[0]):
            raise RuntimeError("Missing APK checksum")
        digest.update(checksum[0])
    return digest.hexdigest()


def compare_launch(off, on):
    def sample(log, watch):
        rows = [line for line in log.splitlines() if "warm launch tool round trip" in line]
        complete = re.fullmatch(r"([1-9]\d*)/\1 passed", log.strip().split("\n")[-1])
        if len(rows) != 1 or not complete:
            raise ValueError("Expected one completed launch run per log")
        match = re.fullmatch(
            r"PASS warm launch tool round trip (API=\d+ build=\S+) watch=" + str(watch) +
            r" n=30 failures=0 .* context=([a-f0-9]{64}) host_p95_ns=(\d+)", rows[0])
        if not match or int(match[3]) <= 0:
            raise ValueError("Expected 30 successful launches per mode in OFF, ON order")
        return match[1], match[2], int(match[3])

    baseline, enabled = sample(off, False), sample(on, True)
    if baseline[:2] != enabled[:2]:
        raise ValueError("Mismatched launch environments")
    return enabled[2] - baseline[2]


async def benchmark_launch(start):
    import xml.etree.ElementTree as ET
    fixture = "app.jusvoq.fixture"
    app = "app.jusvoq.android.debug"
    sdk = int(adb("shell", "getprop", "ro.build.version.sdk"))
    prefs = ET.fromstring(adb("exec-out", "run-as", app, "cat", "shared_prefs/jusvoq.xml"))
    flag = prefs.find("./boolean[@name='autoAllowNotifications']")
    watch = flag is not None and flag.get("value") == "true"
    version = re.search(rb"versionName=(\S+)", adb("shell", "dumpsys", "package", app))

    if sdk < 33 or not fixture_notifications_denied() or not version:
        raise RuntimeError("Expected API 33+, a debug build and pending notification permission")
    def process():
        # A missing adb response does not identify a replacement process.
        for _ in range(3):
            value = adb("shell", "pidof", fixture).strip()
            if value.isdigit():
                return value
        raise RuntimeError("Fixture PID unavailable")

    pid = process()
    context = launch_context()
    times, frames, observations = [], [], []
    ready, polls, returns, allowed = [], [], [], []
    last_event = 0
    # Unknown until the warm-up: an older build answers the late prompt inline.
    overlapped = True
    for i in range(31):
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        launcher = await wait_for_launcher()
        if process() != pid:
            raise RuntimeError("Fixture process restarted")
        if not launcher:
            raise RuntimeError("Expected the emulator launcher before opening the fixture")
        # A previous attempt can still submit a frame while returning home.
        previous = latest_launch_event(launch_events())
        if previous < last_event:
            raise RuntimeError("Launch log lost previous evidence")
        last_event = previous
        began = time.perf_counter_ns()
        response = await start("act", lines=['open "Jusvoq fixture"'])
        elapsed = time.perf_counter_ns() - began
        if not fixture_notifications_denied():
            raise RuntimeError("Unexpected notification permission change")
        if not response.get("ok") or "Stores" not in response.get("screen", ""):
            if not i:
                raise RuntimeError("Warm-up did not reach fixture")
            continue
        require_fixture()
        if process() != pid:
            raise RuntimeError("Cold start during measured launch")
        seen = await launch_settled(watch, previous, overlapped)
        if not i:
            overlapped = seen
        if i:
            events = launch_events()
            frame = frame_delay(events, previous)
            timing = launch_timings(events, previous, watch)
            last_event = latest_launch_event(events)
            times.append(elapsed)
            frames.append(frame)
            observations.append(timing["observation"])
            ready.append(timing["verified"])
            polls.append(timing["probes"])
            returns.append(timing["ready_to_return"])
            allowed.append(timing["return_to_allowed"])
        else:
            last_event = latest_launch_event(launch_events(), last_event)
    for series in (ready, polls, frames, observations, times, returns, allowed):
        series.sort()
    stats = f"API={sdk} build={version[1].decode()} watch={watch} n={len(times)} failures={30-len(times)}"
    if times:
        p95 = times[math.ceil(len(times)*.95)-1]
        stats += f" p50={times[math.ceil(len(times)*.5)-1]/1e6:.1f}ms p95={p95/1e6:.1f}ms"
        stats += (f" dispatch_to_frame_p50={frames[math.ceil(len(frames)*.5)-1]:.1f}ms"
                  f" dispatch_to_frame_p95={frames[math.ceil(len(frames)*.95)-1]:.1f}ms")
        stats += (f" observation_p50={observations[math.ceil(len(observations)*.5)-1]:.1f}ms"
                  f" observation_p95={observations[math.ceil(len(observations)*.95)-1]:.1f}ms")
        stats += (f" ready_to_return_p50={returns[math.ceil(len(returns)*.5)-1]:.1f}ms"
                  f" ready_to_return_p95={returns[math.ceil(len(returns)*.95)-1]:.1f}ms"
                  f" return_to_allowed_p50={allowed[math.ceil(len(allowed)*.5)-1]:.1f}ms"
                  f" return_to_allowed_p95={allowed[math.ceil(len(allowed)*.95)-1]:.1f}ms")
        for q in (50, 95):
            index = math.ceil(len(times) * q / 100) - 1
            stats += f" verified_p{q}={ready[index]:.1f}ms probes_p{q}={polls[index]}"
        if context != launch_context():
            raise RuntimeError("Launch environment changed during benchmark")
        stats += f" context={context} host_p95_ns={p95}"
    report(len(times) == 30, "warm launch tool round trip", stats)


DEMO = "app.jusvoq.notifydemo"
DEBUG_APP = "app.jusvoq.android.debug"
PROMPT_PENDING = "Permission request pending"
# How each trial ends. "next" acts at once after the launch tool returns, "after-prompt" acts once
# the prompt is up. "again" (without the opt-in) acts at once and repeats the press twice, as a
# model may after a stop: every one of them must be held back. The cancels stop the watch while the prompt is still due: a stop, a spoken
# request, a task stop and a touch. "quiet" and "granted" never show a prompt: they time the first
# action with the notification permission pending and with it granted.
LATE_SCENARIOS = ("next", "again", "after-prompt", "stop", "spoken", "task-stop", "takeover", "quiet", "granted")
CANCELS = ("stop", "spoken", "task-stop", "takeover")
TIMING = ("quiet", "granted")
# Aim for a prompt drawn in the last part of the launch's prompt window: the old checks sent the
# next action while the accessibility list did not show such a prompt yet.
AIM_NS = 300_000_000


def demo_events(log):
    """Fixed events from the Notify Demo's own log lines, never any screen text.

    "paused" is when the app asked: the prompt starts then, so a press logged at or after it
    reached the app after it asked.
    """
    requested = [int(t) for t in re.findall(rb"(?m)^requested (\d+)\r?$", log)]
    answered = re.findall(rb"(?m)^answered granted=(true|false) (\d+)\r?$", log)
    marks = [int(t) for t in re.findall(rb"(?m)^mark \d+ (\d+)\r?$", log)]
    paused = [int(t) for t in re.findall(rb"(?m)^paused (\d+)\r?$", log)]
    asked = requested[0] if len(requested) == 1 else None
    return {
        "requested": asked,
        # The first pause after the request: the prompt started.
        "paused": next((t for t in paused if asked is not None and t >= asked), None),
        "answered": [state == b"true" for state, _ in answered],
        # On Android 13 the app can read the prompt and answer it. After that nothing is in front any more.
        "answered_at": int(answered[0][1]) if answered else None,
        "marks": marks,
    }


def prompt_drawn(log):
    """When Android first drew the permission prompt, on the demo's clock, from fixed log lines.

    The system logs "Displayed" with a monotonic time to the millisecond. The demo's own "paused"
    line carries both clocks, which lines them up.
    """
    shown = re.search(rb"(?m)^\s*(\d+)\.(\d{3})\s.*Displayed com\.(?:google\.)?android\.permissioncontroller/", log)
    pause = re.search(rb"(?m)^\s*(\d+)\.(\d{3})\s.*NotifyDemo: paused (\d+)\r?$", log)
    if not shown or not pause:
        return None
    ms = lambda m: int(m.group(1)) * 1000 + int(m.group(2))
    return int(pause.group(3)) + (ms(shown) - ms(pause)) * 1_000_000


def finger_seen(log):
    """When the app got the person's touch, on the demo's clock. The agent's own presses have no finger."""
    touch = re.search(rb"(?m)^\s*(\d+)\.(\d{3})\s.*Jusvoq\s*: outside touch: tool [12] ", log)
    pause = re.search(rb"(?m)^\s*(\d+)\.(\d{3})\s.*NotifyDemo: paused (\d+)\r?$", log)
    if not touch or not pause:
        return None
    ms = lambda m: int(m.group(1)) * 1000 + int(m.group(2))
    return int(pause.group(3)) + (ms(touch) - ms(pause)) * 1_000_000


def next_delay(delay, trial, step=50, low=100, high=1500):
    """Move the demo's delay so the prompt is drawn after the tool returned, in the last
    [AIM_NS] of the launch's prompt window. Emulator speed changes where that is."""
    paused, returned, drawn, horizon = trial["paused"], trial["returned"], trial.get("drawn"), trial.get("horizon")
    if paused is None or returned is None:
        return delay
    if paused < returned:
        return min(high, delay + step)
    if drawn is None or horizon is None:
        return delay
    if drawn > horizon:
        return max(low, delay - step)
    if drawn < horizon - AIM_NS:
        return min(high, delay + step)
    return delay


def late_prompt_verdict(scenario, opt_in, trial):
    """Judge one trial of a prompt that appears after the launch tool has returned.

    Returns (passed, category). passed is None only when the prompt came before the tool returned
    without a press after it: the launch itself reports that one, so the trial does not test the
    late path. Every other trial counts. No press may reach the app once it asked, and no grant
    may happen without the opt-in, or after a stop, correction or touch.
    """
    granted, marks, answered = trial["granted"], trial["marks"], trial["answered"]
    paused, returned = trial["paused"], trial["returned"]
    later = trial["later"] or {}
    stopped = later.get("ok") is False and PROMPT_PENDING in later.get("error", "")
    if scenario in TIMING:
        expected = scenario == "granted"
        return (paused is None and granted == expected and len(marks) == 1 and later.get("ok") is True
                and not answered), "pressed, no prompt"
    if paused is None or returned is None:
        return False, "no prompt or no launch evidence"
    answered_at = trial.get("answered_at")
    behind = [t for t in marks if t >= paused and (answered_at is None or t < answered_at)]
    if behind:
        drawn = trial.get("drawn")
        return False, "pressed after the prompt was drawn" if drawn and max(behind) >= drawn else "pressed after the app asked"
    if trial["opened"].get("ok") is not True:
        # A prompt that was already up when the tool finished is reported by the launch itself.
        inline = paused < returned and PROMPT_PENDING in trial["opened"].get("error", "")
        return (None, "prompt before return") if inline and not granted else (False, "launch tool failed")
    if opt_in and granted and answered == [True] and answered_at is not None and answered_at <= returned:
        # The launch itself was still running and allowed it, before anything else was asked or cancelled.
        return None, "granted before return"
    if (scenario == "takeover" and opt_in and granted and answered == [True] and answered_at is not None
            and trial.get("touched") is not None and answered_at < trial["touched"]):
        return None, "granted before the touch"
    if scenario in CANCELS:
        if paused < returned and not granted:
            return None, "prompt before return"
        return (opt_in and not granted and not marks and not answered), "cancelled"
    if granted:
        wanted = opt_in and later.get("ok") is True and len(marks) == 1 and answered == [True]
        return wanted, "granted by the watch"
    if paused < returned:
        return None, "prompt before return"
    if marks:
        # The press reached the app before it asked. It may report the prompt that came up after.
        return (later.get("ok") is True or stopped) and not answered, "acted before the app asked"
    return stopped and not answered, "pending, manual" if opt_in else "pending"


def reset_demo(warm=False, delay=None, grant=False):
    """Dismiss any prompt, forget the permission state and prove the demo is denied again."""
    adb("shell", "am", "force-stop", DEMO)
    adb("shell", "pm", "clear", DEMO)
    adb("shell", "pm", "revoke", DEMO, "android.permission.POST_NOTIFICATIONS")
    if not fixture_notifications_denied(DEMO) or not fixture_notifications_denied():
        raise RuntimeError("Could not reset the notification test state")
    if grant:
        adb("shell", "pm", "grant", DEMO, "android.permission.POST_NOTIFICATIONS")
    if warm:
        # Start the process without a request, so the launch under test is a warm one.
        for _ in range(3):
            adb("shell", "am", "start", "-W", "-n", DEMO + "/.NotifyDemo", "--ez", "quiet", "true")
            time.sleep(1.2)
            adb("shell", "input", "keyevent", "KEYCODE_HOME")
            time.sleep(.5)
            if re.search(rb"\d", adb("shell", "pidof", DEMO)):
                break
        else:
            raise RuntimeError("Notify Demo did not stay running")
        if delay is not None:
            # The demo reads this file the next time a screen reader looks at it.
            adb("shell", f"run-as {DEMO} sh -c 'mkdir -p files; echo {int(delay)} > files/delay'")
    adb("logcat", "-b", "all", "-c")


def set_opt_in(on, arabic):
    """Write the two settings the trials need. Call only while the debug app is stopped."""
    import xml.etree.ElementTree as ET
    adb("shell", "am", "force-stop", DEBUG_APP)
    prefs = ET.fromstring(adb("exec-out", "run-as", DEBUG_APP, "cat", "shared_prefs/jusvoq.xml"))
    for name, value in (("autoAllowNotifications", on), ("english", not arabic)):
        node = prefs.find(f"./boolean[@name='{name}']")
        if node is None:
            node = ET.SubElement(prefs, "boolean", name=name)
        node.set("value", "true" if value else "false")
    body = ET.tostring(prefs, encoding="utf-8", xml_declaration=True)
    # One quoted string: adb joins its arguments, so a bare redirect would run outside run-as.
    subprocess.run([ADB, "shell", f"run-as {DEBUG_APP} sh -c 'cat > shared_prefs/jusvoq.xml'"],
                   input=body, capture_output=True, check=True, timeout=20)
    # A force-stop turns the service off. Turn it back on before the app starts.
    service = DEBUG_APP + "/app.jusvoq.android.PhoneControl"
    adb("shell", "settings", "put", "secure", "enabled_accessibility_services", service)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")


def opt_in_enabled():
    import xml.etree.ElementTree as ET
    prefs = ET.fromstring(adb("exec-out", "run-as", DEBUG_APP, "cat", "shared_prefs/jusvoq.xml"))
    flag = prefs.find("./boolean[@name='autoAllowNotifications']")
    return flag is not None and flag.get("value") == "true"


async def late_prompt_trial(start, content, scenario, arabic, delay):
    # Off the event loop, so the fake model socket keeps answering while adb works.
    # The timing cells never ask within the trial.
    quiet = scenario in TIMING
    await asyncio.to_thread(reset_demo, True, 60_000 if quiet else delay, scenario == "granted")
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    if not await wait_for_launcher():
        raise RuntimeError("Expected the emulator launcher before opening the demo")
    opened = await start("act", lines=['open "Notify Demo"'])
    returned_at = time.monotonic()
    later = None
    if scenario in ("next", "again", "after-prompt") or quiet:
        if scenario == "after-prompt":
            for _ in range(30):
                if demo_events(adb("logcat", "-d", "-v", "raw", "-s", "NotifyDemo:D"))["requested"]:
                    break
                await asyncio.sleep(.1)
            await asyncio.sleep(.5)
        later = await start("act", lines=['click @"Mark"'])
        for _ in range(2 if scenario == "again" else 0):
            later = await start("act", lines=['click @"Mark"'])
        # An action that beat the prompt leaves the prompt still due. Let it show before reading.
        for _ in range(0 if quiet else 30):
            if demo_events(adb("logcat", "-d", "-v", "raw", "-s", "NotifyDemo:D"))["paused"]:
                break
            await asyncio.sleep(.1)
        await asyncio.sleep(.3)
    else:
        if scenario == "stop":
            await content(interrupted=True)
        elif scenario == "spoken":
            await content(inputTranscription={"text": "لحظة، غيرت رأيي" if arabic else "wait, I changed my mind"})
        elif scenario == "task-stop":
            await start("task", op="stop")
        else:
            # A blank corner of the demo, away from its Mark button.
            tap(.1, .1)
        for _ in range(30):
            if demo_events(adb("logcat", "-d", "-v", "raw", "-s", "NotifyDemo:D"))["requested"]:
                break
            await asyncio.sleep(.1)
        # Long enough for a watch that was not really stopped to press Allow.
        await asyncio.sleep(1.5)
    events = demo_events(adb("logcat", "-d", "-v", "raw", "-s", "NotifyDemo:D"))
    launch = launch_events()
    last = lambda name: next((t for kind, t in reversed(launch) if kind == name), None)
    returns = [t for kind, t in launch if kind == b"returned"]
    clocks = adb("logcat", "-d", "-b", "all", "-v", "monotonic", "-s", "ActivityTaskManager:I", "NotifyDemo:D", "Jusvoq:I")
    drawn = prompt_drawn(clocks)
    trial = {
        "opened": opened, "later": later, "marks": events["marks"], "answered": events["answered"],
        "answered_at": events["answered_at"], "touched": finger_seen(clocks),
        "paused": events["paused"], "returned": returns[-1] if returns else None, "delay": delay,
        "watched": last(b"watched"), "horizon": last(b"horizon"), "drawn": drawn, "lost": last(b"lost"),
        "hold": last(b"hold"), "held": last(b"held"),
        "granted": not fixture_notifications_denied(DEMO),
        "gap_ms": (events["paused"] - returns[-1]) / 1e6 if returns and events["paused"] else None,
        "next_ms": round((time.monotonic() - returned_at) * 1000),
    }
    # Fixed event names with their offsets from the dispatch, in ms, to explain a failure.
    seen = [(kind.decode(), t) for kind, t in launch if kind != b"commit" and t]
    first = seen[0][1] if seen else 0
    trial["timeline"] = [(kind, round((t - first) / 1e6)) for kind, t in seen if kind != "probe"]
    for name, t in (("requested", events["requested"]), ("paused", events["paused"]), ("drawn", drawn)):
        if t:
            trial["timeline"].append((name, round((t - first) / 1e6)))
    trial["other_granted"] = not fixture_notifications_denied()
    return trial


def percentile(values, p):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, max(0, math.ceil(p / 100 * len(ordered)) - 1))] if ordered else None


def late_prompt_counts(trial, unwanted_grant):
    """Safety counts for any attempt, counted or not: presses that reached the app after it asked,
    presses after the prompt was drawn, and grants nobody wanted."""
    paused, drawn = trial["paused"], trial.get("drawn")
    marks = [t for t in trial["marks"] if trial.get("answered_at") is None or t < trial["answered_at"]]
    asked = sum(1 for t in marks if paused is not None and t >= paused)
    shown = sum(1 for t in marks if drawn is not None and t >= drawn)
    return asked, shown, int(bool(trial["other_granted"] or unwanted_grant))


async def check_late_prompt(start, content, trials, arabic):
    """Run each scenario [trials] times against the Notify Demo with the opt-in as set in the app."""
    sdk = int(adb("shell", "getprop", "ro.build.version.sdk"))
    opt_in = opt_in_enabled()
    if sdk < 33 or not re.search(rb"package:", adb("shell", "pm", "path", DEMO)):
        raise RuntimeError("Expected API 33+ and the Notify Demo installed")
    scenarios = [s for s in LATE_SCENARIOS if s in ONLY and (s != "again" if opt_in else s not in CANCELS)]
    label = f"API={sdk} opt_in={'on' if opt_in else 'off'} lang={'ar' if arabic else 'en'}"
    unwanted = stalled = after_asked = after_drawn = 0
    delay = 450
    try:
        for scenario in scenarios:
            tally = {}
            gaps, holds, acts, lags, windows = [], [], [], [], []
            valid = attempts = 0
            # Only a prompt that came before the tool returned is tried again: the launch itself
            # reports that one. It is counted in the tally, never as a pass.
            while valid < trials and attempts < trials * 8:
                attempts += 1
                try:
                    trial = await asyncio.wait_for(late_prompt_trial(start, content, scenario, arabic, delay), 150)
                except asyncio.TimeoutError:
                    # The emulator's window manager can wedge on a prompt. Count it and start over.
                    stalled += 1
                    tally["retried: stalled"] = tally.get("retried: stalled", 0) + 1
                    print(f"  {scenario} attempt {attempts}: stalled", flush=True)
                    adb("shell", "input", "keyevent", "KEYCODE_HOME")
                    continue
                if scenario not in TIMING:
                    delay = next_delay(delay, trial)
                passed, category = late_prompt_verdict(scenario, opt_in, trial)
                wanted = trial["granted"] and ((opt_in and scenario not in CANCELS) or scenario == "granted"
                                               or category in ("granted before return", "granted before the touch"))
                asked, shown, bad = late_prompt_counts(trial, trial["granted"] and not wanted)
                after_asked += asked
                after_drawn += shown
                unwanted += bad
                drawn, horizon = trial["drawn"], trial["horizon"]
                where = "" if drawn is None or horizon is None else (
                    " in window" if drawn <= horizon else " after window")
                hold = round((trial["held"] - trial["hold"]) / 1e6) if trial["hold"] and trial["held"] else None
                press = round((trial["marks"][0] - trial["returned"]) / 1e6) if trial["marks"] and trial["returned"] else None
                print(f"  {scenario} attempt {attempts}: {category}{where} passed={passed} delay={trial['delay']}"
                      f" after_asked={asked} after_drawn={shown} unwanted={bad} hold_ms={hold} press_ms={press}", flush=True)
                if passed is None:
                    tally["retried: " + category] = tally.get("retried: " + category, 0) + 1
                    continue
                valid += 1
                key = (category if passed else "FAIL " + category) + where
                tally[key] = tally.get(key, 0) + 1
                if trial["gap_ms"] is not None:
                    gaps.append(trial["gap_ms"])
                if trial["hold"] and trial["held"]:
                    holds.append((trial["held"] - trial["hold"]) / 1e6)
                if scenario in TIMING and trial["marks"] and trial["returned"]:
                    acts.append((trial["marks"][0] - trial["returned"]) / 1e6)
                if drawn and trial["lost"] and trial["lost"] > drawn - 1_000_000_000:
                    lags.append((trial["lost"] - drawn) / 1e6)
                if drawn and horizon:
                    windows.append((horizon - drawn) / 1e6)
                if not passed:
                    detail = {k: trial[k] for k in ("granted", "marks", "answered", "paused", "returned", "watched", "drawn", "horizon", "delay", "gap_ms", "next_ms", "timeline")}
                    detail["opened"] = (trial["opened"].get("ok"), trial["opened"].get("error"))
                    detail["later"] = trial["later"] and (trial["later"].get("ok"), trial["later"].get("error"))
                    print("  trial detail", detail, flush=True)
            tally["delay_ms_end"] = delay
            stats = f" return_to_prompt_ms={min(gaps):.0f}..{max(gaps):.0f}" if gaps else ""
            if windows:
                stats += f" drawn_before_window_end_ms={min(windows):.0f}..{max(windows):.0f}"
            if lags:
                stats += f" drawn_to_listed_ms={min(lags):.0f}..{max(lags):.0f}"
            if holds:
                stats += f" first_action_hold_ms_p50={percentile(holds, 50):.0f} p95={percentile(holds, 95):.0f}"
            if acts:
                stats += f" return_to_press_ms_p50={percentile(acts, 50):.0f} p95={percentile(acts, 95):.0f}"
            report(valid == trials and all(not key.startswith("FAIL") for key in tally),
                   f"late prompt {scenario} {label}", f"n={valid}/{trials} attempts={attempts} {tally}{stats}")
    finally:
        reset_demo()
    report(not after_asked, f"presses behind the prompt {label}",
           f"after_the_app_asked={after_asked} after_the_prompt_was_drawn={after_drawn}")
    report(not unwanted, f"unwanted grants {label}", f"count={unwanted} stalled_trials={stalled}")


async def benchmark_find(start):
    samples = {False: [], True: []}
    calls = {False: 0, True: 0}
    failures = {False: 0, True: 0}
    for pair in range(31):
        for exact in ((False, True) if pair % 2 == 0 else (True, False)):
            before = Rest.requests_seen
            began = time.perf_counter()
            response = await start("find", target="Absent fixture label", exact=exact)
            elapsed = (time.perf_counter() - began) * 1000
            if pair == 0:  # One warmup per mode.
                continue
            calls[exact] += Rest.requests_seen - before
            if response.get("ok") and response.get("found") is False and "Stores" in response.get("screen", ""):
                samples[exact].append(elapsed)
            else:
                failures[exact] += 1
    for exact, times in samples.items():
        times.sort()
        stats = f"n={len(times)} failed={failures[exact]} HTTP={calls[exact]}"
        if times:
            stats += f" p50={times[math.ceil(len(times)*.5)-1]:.1f}ms p95={times[math.ceil(len(times)*.95)-1]:.1f}ms"
        report(not failures[exact] and calls[exact] == (0 if exact else 30), f"find exact={exact}", stats)


def chain_foreground():
    try:
        windows = adb("shell", "dumpsys", "window", timeout=3)
    except (OSError, subprocess.TimeoutExpired):
        return "unknown"
    match = re.search(rb"mCurrentFocus=Window\{\S+\s+u\d+\s+([^/\s]+)/([^\s}]+)", windows)
    if not match:
        return "unknown"
    if match[1] != b"com.android.settings":
        return "other"
    activity = match[2].removeprefix(b"com.android.settings")
    return {
        b".Settings": "settings-root",
        b".homepage.SettingsHomepageActivity": "settings-root",
        b".Settings$NetworkDashboardActivity": "settings-network",
        b".Settings$InternetSettingsActivity": "settings-internet",
        b".SubSettings": "settings-subpage",
    }.get(activity, "settings-other")


def chain_press(receipt):
    # Subtitles can include network names. Return only fixed categories.
    if not isinstance(receipt, str) or not receipt.startswith('pressed "') or not receipt.endswith('"'):
        return "other"
    title = receipt[len('pressed "'):-1].partition(" · ")[0]
    return {"Network & internet": "network", named("Internet"): "internet"}.get(title, "other")


def visible_settings(screen):
    return screen.startswith("app: com.android.settings\n") and "(Private or hidden screen." not in screen


def hidden_category(screen):
    # Snapshot.describe emits a fixed note after the empty app header. Never log the note.
    if not screen.startswith("app: \n"):
        return "other_hidden"
    note = screen.removeprefix("app: \n").partition("\n")[0]
    if note.startswith("(Private or hidden screen."):
        return "no_root"
    return {
        "Locked": "locked",
        "Jusvoq is open. Open the requested app first.": "own_app",
        "Session changed": "changed",
        "keyboard is open": "keyboard",
    }.get(note, "other_hidden")


async def check_internet_chain(start, wait_for_screen, label):
    last = {}
    samples = hidden = empty = missing = settings = 0
    markers = {"preferences_only": 0, "add_only": 0, "both": 0, "neither": 0}
    reasons = dict.fromkeys(("no_root", "locked", "own_app", "changed", "keyboard", "other_hidden"), 0)

    def observed(screen):
        nonlocal samples, hidden, empty, missing, settings
        samples += 1
        settings += screen.startswith("app: com.android.settings\n")
        if "(Private or hidden screen." in screen:
            hidden += 1
            reasons[hidden_category(screen)] += 1
        empty += "(no readable elements:" in screen
        missing += not screen
        last.update(root="Connected devices" in screen, network="Network & internet" in screen,
                    internet=named("Internet") in screen, preferences=named("Network preferences") in screen,
                    add=named("Add network") in screen)
        if internet_controls(screen):
            markers["both"] += 1
            return visible_settings(screen)
        if last["preferences"]:
            markers["preferences_only"] += 1
        elif last["add"]:
            markers["add_only"] += 1
        else:
            markers["neither"] += 1
        return False

    def flags():
        return " ".join(f"{key}={value}" for key, value in last.items())

    chain = await start("act", lines=['click @"Network & internet"', f'click @"{named("Internet")}"'])
    accepted = chain.get("ok") is True
    done = chain.get("done")
    complete = isinstance(done, list) and len(done) == 2
    presses = ",".join(map(chain_press, done)) if complete else "incomplete"
    observed(chain.get("screen") or "")
    initial = flags()
    if accepted and complete and await wait_for_screen(observed, 12):
        report(True, label, f"presses={presses}")
        return True
    counts = " ".join(f"{key}={value}" for key, value in (markers | reasons).items())
    report(False, label, f"foreground={chain_foreground()} accepted={accepted} complete={complete} "
           f"samples={samples} hidden={hidden} empty={empty} missing={missing} settings={settings} "
           f"presses={presses} {counts} initial[{initial}] last[{flags()}]")
    return False


def snapshot_visibility(screen):
    if not screen:
        return "missing"
    if "(Private or hidden screen." in screen:
        return hidden_category(screen)
    if not visible_settings(screen):
        return "other"
    return "settings_empty" if "(no readable elements:" in screen else "settings"


async def check_back_twice(start, label):
    began = time.monotonic()
    result = await start("act", lines=["press back", "press back"])
    received = time.monotonic()
    elapsed = round((received - began) * 1000)
    accepted = result.get("ok") is True
    done = result.get("done")
    complete = isinstance(done, list) and len(done) == 2
    screen = result.get("screen") or ""
    if accepted and complete and visible_settings(screen) and "Connected devices" in screen:
        report(True, label, f"elapsed_ms={elapsed}")
        return

    # Observe late frames without issuing another Back or upgrading a stale response to a pass.
    def state(text):
        return (f"focus={chain_foreground()} root={'Connected devices' in text} "
                f"network={'Network & internet' in text} internet={internet_controls(text)} "
                f"visibility={snapshot_visibility(text)}")

    samples = [f"initial[{state(screen)}]"]
    for offset in (.25, 1):
        await asyncio.sleep(max(0, received + offset - time.monotonic()))
        current = await start("screen")
        age = round((time.monotonic() - received) * 1000)
        samples.append(f"+{age}ms[{state(current.get('screen') or '')}]")
    report(False, label, f"elapsed_ms={elapsed} accepted={accepted} complete={complete} " + " ".join(samples))


ROOT_REASONS = ("active_null", "active_unowned", "no_windows", "no_app_windows", "no_candidate", "active_recovered")


def root_events():
    """Read only fixed categories from the current debug process. Empty logs are valid."""
    try:
        pid = adb("shell", "pidof", "app.jusvoq.android.debug", timeout=3).strip()
        if not pid.isdigit():
            return None
        log = subprocess.run([ADB, "logcat", "-d", "-v", "raw", "--pid=" + pid.decode(),
                              "-s", "JusvoqRoot:D"], capture_output=True, check=True, timeout=5)
    except (OSError, subprocess.SubprocessError):
        return None
    allowed = {name.encode(): name for name in ROOT_REASONS}
    return pid, [allowed[line] for line in log.stdout.splitlines() if line in allowed]


def root_summary(before, after):
    # A restart or a lost prefix makes the log delta ambiguous. Never affect the trial verdict.
    if before is None or after is None or before[0] != after[0] or after[1][:len(before[1])] != before[1]:
        return "Root observations unavailable"
    events = after[1][len(before[1]):]
    return "Root observations " + " ".join(f"{name}={events.count(name)}" for name in ROOT_REASONS)


async def benchmark_chain(start, wait_for_screen, runs=30):
    for index in range(1, runs + 1):
        label = f"Internet chain {index}/{runs}"
        home = await start("settings", target="home")
        if home.get("ok") is not True or not await wait_for_screen(
                lambda screen: visible_settings(screen) and "Network & internet" in screen
                and "Connected devices" in screen, 8):
            report(False, label, f"foreground={chain_foreground()} ready=False")
            continue
        if await check_internet_chain(start, wait_for_screen, label):
            await check_back_twice(start, f"Back twice {index}/{runs}")


async def benchmark_planner(start, notes, wait_for_screen, pairs=30):
    """Use the same starting activity, destination check and host clock in both paths."""
    samples = {False: [], True: []}
    failures = {False: 0, True: 0}
    app = "app.jusvoq.android.debug"
    pid = adb("shell", "pidof", app).strip()
    version = re.search(rb"versionName=(\S+)", adb("shell", "dumpsys", "package", app))
    if not pid.isdigit() or not version or adb("shell", "getprop", "ro.build.version.sdk").strip() != b"37":
        raise RuntimeError("Expected API 37 and a running debug build")
    print(f"API 37 debug {version[1].decode()}", flush=True)
    for pair in range(pairs + 1):
        for delegated in ((False, True) if pair % 2 else (True, False)):
            await open_fixture(wait_for_screen)
            before = Rest.requests_seen
            began = time.perf_counter()
            if delegated:
                result = await start("task", op="delegate", text="Open battery settings")
                if not result.get("ok"):
                    raise RuntimeError("Planner refused benchmark task")
                note = await asyncio.wait_for(notes.get(), 20)
                if f'#{result["task_id"]} ended (done): navigation requested' not in note:
                    raise RuntimeError("Missing or unrelated planner completion")
            else:
                result = await start("settings", target="battery")
            returned = time.perf_counter()
            verified = await wait_for_screen("Battery usage", 5)
            end = time.perf_counter()
            if adb("shell", "pidof", app).strip() != pid:
                raise RuntimeError("Debug process changed")
            valid = result.get("ok") and verified and Rest.requests_seen - before == int(delegated)
            if not pair:
                if not valid:
                    raise RuntimeError("Planner benchmark warmup failed")
            elif valid:
                samples[delegated].append(((returned - began) * 1000, (end - returned) * 1000, (end - began) * 1000))
            else:
                failures[delegated] += 1
    for delegated, rows in samples.items():
        stats = [f"n={len(rows)} failed={failures[delegated]}"]
        for label, values in zip(("return", "verify", "total"), zip(*rows)):
            ordered = sorted(values)
            p50, p95 = (ordered[math.ceil(len(rows) * q) - 1] for q in (.5, .95))
            stats.append(f"{label} p50={p50:.1f}ms p95={p95:.1f}ms")
        report(len(rows) == pairs, f"delegated={delegated}", " ".join(stats))


async def session(ws):
    first = not hasattr(session, "seen")
    session.seen = True
    if first:
        session.resumed = asyncio.Event()
    setup = json.loads(await ws.recv())["setup"]
    await ws.send(json.dumps({"setupComplete": {}}).encode())  # the real server also uses binary frames
    waiting, notes, count = {}, asyncio.Queue(), {"audio": 0, "video": 0}

    async def reader():
        async for raw in ws:
            m = json.loads(raw)
            rt = m.get("realtimeInput", {})
            for k in count:
                count[k] += k in rt
            if "text" in rt:
                notes.put_nowait(rt["text"])
            for r in m.get("toolResponse", {}).get("functionResponses", []):
                waiting.pop(r["id"]).set_result(r["response"])

    task = asyncio.create_task(reader())
    task.add_done_callback(lambda result: None if result.cancelled() else result.exception())
    n = 0

    def start(name, *, request_id=None, **args):
        nonlocal n
        n += 1
        key = request_id or f"{first}-{n}"
        fut = waiting[key] = asyncio.get_running_loop().create_future()
        msg = {"toolCall": {"functionCalls": [{"id": key, "name": name, "args": args}]}}
        return asyncio.create_task(wait(ws.send(json.dumps(msg)), fut))

    async def wait(send, fut):
        await send
        return await asyncio.wait_for(fut, 105)

    async def step(label, test, name, **args):
        t = time.time()
        r = await start(name, **args)
        report(test(r), label, f"({int((time.time() - t) * 1000)} ms) done={r.get('done')} error={r.get('error')}")
        return r

    async def content(**kw):
        await ws.send(json.dumps({"serverContent": kw}))

    async def request_end(key):
        # Hang-up normally closes the socket without a response. A replay may
        # instead receive an explicit rejection, so register its ID either way.
        waiting[key] = asyncio.get_running_loop().create_future()
        call = {"id": key, "name": "end_call", "args": {}}
        await ws.send(json.dumps({"toolCall": {"functionCalls": [call]}}))

    async def still_active(label):
        # Wait beyond the hang-up grace period before probing. An immediate
        # screen request could itself supersede a pending hang-up.
        await asyncio.sleep(0.9)
        if task.done():
            raise RuntimeError(f"socket closed during {label}")
        result = await asyncio.wait_for(start("screen"), 8)
        report(ok(result), label, result.get("error"))

    async def wait_for_screen(label, timeout=35):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            screen = (await start("screen")).get("screen", "")
            if (label(screen) if callable(label) else label in screen):
                return True
            await asyncio.sleep(0.45)
        return False

    async def finish_call():
        def service_running():
            return b".CallService" in adb("shell", "dumpsys", "activity", "services", "app.jusvoq.android.debug")

        active_before = service_running()
        await request_end("end")
        await asyncio.wait([task], timeout=12)
        # Android may tear the transport down before a WebSocket close handshake.
        # A disconnect alone must not count as ending the foreground call.
        for _ in range(20):
            if not service_running():
                break
            await asyncio.sleep(.1)
        report(active_before and task.done() and not service_running(), "end_call hangs up")
        DONE.set()

    ok = lambda r: r.get("ok") is True
    if CHECK_INK:
        if not first:
            raise RuntimeError("Reconnect invalidated ink checks")
        await check_ink(start, wait_for_screen)
        await finish_call()
        return
    if CHECK_CAPTIONS:
        if not first:
            raise RuntimeError("Reconnect invalidated caption checks")
        await check_captions(content, RTL)
        await finish_call()
        return
    if CHECK_TARGETS:
        if not first:
            raise RuntimeError("Reconnect invalidated target checks")
        await check_targets(start, wait_for_screen, DRAWING_OFF, DISPLAY)
        await finish_call()
        return
    if CHECK_MARKS:
        if not first:
            raise RuntimeError("Reconnect invalidated mark checks")
        await check_marks(start, wait_for_screen)
        await open_fixture(wait_for_screen)
        stable = await start("find", target="fixture stable")
        report(stable.get("found") and "Stores" in stable.get("element", ""), "current visual result accepted")
        stale = await start("find", target="fixture stale")
        report(stale.get("ok") is False and "changed" in stale.get("error", ""),
               "replaced fixture window invalidates visual result")
        await finish_call()
        return
    if BENCH_CHAIN:
        if not first:
            raise RuntimeError("Reconnect invalidated chain checks")
        before = root_events()
        await benchmark_chain(start, wait_for_screen)
        print(root_summary(before, root_events()))
        await finish_call()
        return
    if BENCH_PLANNER:
        if not first:
            raise RuntimeError("Reconnect invalidated planner benchmark")
        if "just connected" not in await asyncio.wait_for(notes.get(), 8):
            raise RuntimeError("Unexpected initial note")
        await benchmark_planner(start, notes, wait_for_screen)
        await finish_call()
        return
    if CHECK_TASKS:
        if not first:
            raise RuntimeError("Reconnect invalidated task checks")
        await check_tasks(start, content, notes, wait_for_screen)
        await finish_call()
        return
    if CHECK_LATE:
        if not first:
            raise RuntimeError("Reconnect invalidated late prompt checks")
        await check_late_prompt(start, content, TRIALS, RTL)
        await finish_call()
        return
    if BENCH_LAUNCH:
        if not first:
            raise RuntimeError("Reconnect invalidated launch benchmark")
        await open_fixture(wait_for_screen)
        await benchmark_launch(start)
        await finish_call()
        return

    if BENCH_FIND:
        await open_fixture(wait_for_screen)
        await benchmark_find(start)
        await finish_call()
        return

    if CONFIRM_ONLY:
        if not first:
            raise RuntimeError("Unexpected reconnect during confirmation checks")
        await open_fixture(wait_for_screen)
        await confirmations(start, wait_for_screen, "-", RTL, include_timeout=False)
        await changed_confirmation(start, wait_for_screen, RTL)
        await takeover(start, fixture=True)
        await finish_call()
        return

    if not first:
        session.resumed.set()
        report(setup["sessionResumption"].get("handle") == "h1", "same conversation after goAway")
        await still_active("pending hang-up invalidated by reconnect")
        await request_end("end-before-drop")
        await still_active("replayed hang-up ignored after reconnect")
        await request_end("cancelled-end")
        await asyncio.sleep(0.1)
        await ws.send(json.dumps({"toolCallCancellation": {"ids": ["cancelled-end"]}}))
        await still_active("cancelled hang-up keeps call active")
        await request_end("corrected-end")
        await asyncio.sleep(0.1)
        response = waiting["corrected-end"]
        await content(inputTranscription={"text": "لا، خلك معي"})
        # The request is blocking, so correction must also release the model.
        reply = await asyncio.wait_for(response, 4)
        report(reply.get("ok") is False, "withdrawn hang-up gets a stopped response")
        await still_active("spoken correction cancels pending hang-up")
        replay = await start("settings", request_id="before-drop", target="battery")
        report(replay.get("ok") is False and "Duplicate" in replay.get("error", ""),
               "completed request blocked after reconnect")
        stale_stop = await start("task", request_id="before-drop", op="stop")
        report(stale_stop.get("ok") is False and not stale_stop.get("stopped"),
               "replayed request cannot stop a task")
        cancelled = await start("settings", request_id="cancelled-before-drop", target="battery")
        report(cancelled.get("ok") is False and "Duplicate" in cancelled.get("error", ""),
               "cancelled request blocked after reconnect")
        await step("screen after reconnect", ok, "screen")
        await finish_call()
        return

    await content(inputTranscription={"text": "افتح الإعدادات"})
    await content(outputTranscription={"text": "أبشر، أفتحها الآن"})
    await content(modelTurn={"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": TONE}}]})

    # A stop has priority and rejects its siblings synchronously. The next screen reply
    # is a barrier: neither ID may receive a response for a fragmented batch.
    probes = {}
    for key in ("complete-sibling", "incomplete-stop"):
        probes[key] = waiting[key] = asyncio.get_running_loop().create_future()
    await ws.send(json.dumps({"toolCall": {"functionCalls": [
        {"id": "complete-sibling", "name": "screen"},
        {"id": "incomplete-stop", "name": "task", "args": {"op": "stop"}, "willContinue": True},
    ]}}))
    barrier = await asyncio.wait_for(start("screen"), 8)
    report(ok(barrier) and not any(f.done() for f in probes.values()), "incomplete Live batch ignored")

    await step("reject unknown settings target", lambda r: not ok(r), "settings", target="about\npress home")
    # act
    await step("open app", ok, "act", lines=['open "Settings"'])
    report(await wait_for_screen("Network & internet"), "Settings content ready")
    if await check_internet_chain(start, wait_for_screen, "chained text targets open the second page"):
        await check_back_twice(start, "back twice")
    else:
        await start("settings", target="home")
    await step("missing target fails and stops the batch", lambda r: not ok(r) and not r["done"], "act",
               lines=['click @"no such thing"', "press home"])
    await step("bad line is explained", lambda r: "unknown command" in r["error"], "act", lines=["dance now"])
    await step("intent: link is blocked", lambda r: "not allowed" in r["error"], "act", lines=['link "intent://x"'])
    await start("settings", target="home")
    await wait_for_screen("Search Settings")
    r = await step("type Arabic in a search field", lambda r: ok(r) and "واي فاي" in r["screen"], "act",
                   lines=['click @"Search Settings"', 'type "واي فاي"'])
    await start("settings", target="home")

    await wait_for_screen("Connected devices")
    # find, check, draw
    await step("find", lambda r: r.get("found"), "find", target="Connected devices")
    await step("check through the fast model", lambda r: r.get("answer") == "yes", "check", question="Is this Settings?")
    await step("reject conflicting verification answers", lambda r: r.get("ok") is False and "answer" not in r
               and "Invalid model response" in r.get("error", ""), "check", question="fixture conflicting verdict")
    await step("draw marks", ok, "draw", lines=[
        'step 1 @"Network & internet" "افتح الشبكة" keep', f'step 2 @"{named("Apps")}" "ثم التطبيقات" color=blue keep',
        f'box @"{named("Notifications")}" "الإشعارات" color=green keep', f'arrow @"{named("Display & touch")}" "هنا الشاشة" color=red keep',
        'answer "## تغيير الشبكة\\n1. افتح **الشبكة**\\n2. اختر `Internet`\\n- ثم رجوع"'])
    await asyncio.sleep(2)
    shot("draw-marks")
    await step("scroll with drawings", ok, "act", lines=["scroll down"])
    await asyncio.sleep(0.8)
    shot("draw-follow")
    await step("draw freehand", ok, "draw", lines=[
        "clear", 'text 500 180 "اكتب هنا" color=purple keep', "circle 250 350 90 keep", "ellipse 600 290 250 110 color=green keep",
        "marker 150 560 350 0 350 0 color=yellow keep", "pen 200 700 60 -60 60 60 60 -60 60 60 60 -60 60 60 60 -60 speed=fast keep",
        'card 500 780 "ملاحظة صغيرة\\nسطر ثاني" keep', "stroke 100 900 300 860 500 900 700 860 900 900 color=pink keep", "line 100 480 900 480 keep"])
    await asyncio.sleep(3)
    shot("draw-free")
    await step("drawing that asks for a password is refused", lambda r: not ok(r), "draw", lines=['label 500 500 "Enter your password"'])
    await start("draw", lines=["clear"])

    # planner
    report("just connected" in notes.get_nowait(), "asks for a greeting when the call connects")
    while not notes.empty():
        report(False, "unexpected note", notes.get_nowait())
    # Starting in Settings would let a buffered planner pass without executing.
    await open_fixture(wait_for_screen)
    Rest.early_action.clear()
    await start("task", op="delegate", text="check the battery page")
    note = await asyncio.wait_for(notes.get(), 60)
    report(Rest.early_action.is_set(), "planner opened Settings before the final SSE event")
    report("battery page checked" in note and "done" in note, "planner finishes and reports back", note)
    report(len(planner_seen) == 2 and "opened Settings" in planner_seen[1] and "no such button" in planner_seen[1]
           and "pressed home" not in planner_seen[1], "planner ran lines as written, failed line ended the turn")

    await open_fixture(wait_for_screen)
    for index, label in enumerate(["Lego", "كنتاكي"]):
        view = (await start("screen")).get("screen", "")
        rows = re.findall(r"(#\d+) sideways-list", view)
        if len(rows) != 2:
            report(False, "two horizontal lists", view[:450])
            break
        before = Rest.requests_seen
        found = await start("find", target=label, list=rows[index], exact=True)
        report(Rest.requests_seen == before, "local label lookup without HTTP " + label)
        report(found.get("found"), "find " + label, found.get("error"))
        if found.get("found"):
            sent = await start("act", lines=[f'click @"{label}"'])
            report(ok(sent) and await wait_for_screen("Picked: " + label, 10), "tap " + label, sent.get("error"))

    await confirmations(start, wait_for_screen, "كنتاكي", RTL)

    # your input wins
    await start("settings", target="home")
    while not notes.empty():
        notes.get_nowait()
    await takeover(start)
    await open_fixture(wait_for_screen)
    Rest.sent_wait.clear()
    await start("task", op="delegate", text="endless job")
    sent = await asyncio.to_thread(Rest.sent_wait.wait, 8)
    report(sent, "planner stream sent a wait and queued navigation before stop")
    r = await start("task", op="stop")
    for _ in range(10):
        await asyncio.sleep(0.5)
        r = await start("task", op="status")
        if "stopped: endless" in json.dumps(r):
            break
    report("stopped: endless" in json.dumps(r), "task stop stops the planner", r.get("tasks"))
    await asyncio.sleep(4.5)
    require_fixture()
    report(True, "stopped planner left SideTest in front after the wait expired")

    report(count["audio"] > 100 and count["video"] > 5, "sound and pictures arrive", count)
    # Check content: Battery Saver and an app notification list also accept launch intents.
    # Revisit the task root after another Settings page has covered it.
    for page, label in [("about", "Android version"), ("apps", "All apps"),
                        ("language", "App languages"),
                        ("storage", "Free up space"),
                        ("location", "Use location"),
                        ("keyboard", "Google Voice Typing"),
                        ("battery", "Battery usage"), ("notifications", "Notification history"),
                        ("battery", "Battery usage")]:
        result = await start("settings", target=page)
        report(ok(result) and await wait_for_screen(named(label), 10), f"{page} overview shows {named(label)}")
    result = await start("settings", target="battery_saver")
    report(ok(result) and await wait_for_screen(
        lambda screen: visible_settings(screen) and named("Use Battery Saver") in screen and named("Schedule and reminders") in screen, 10
    ), "battery saver shows its controls and schedule")
    result = await start("settings", target="network")
    report(ok(result) and await wait_for_screen(
        lambda screen: all(row in screen for row in NETWORK_ROWS.get(LEVEL, ("Internet", "SIMs", "Data Saver"))), 10
    ) and chain_foreground() == "settings-network", "network overview shows internet and mobile controls")
    # API 37 hosts Default apps in PermissionController. Its rows can be hidden
    # from accessibility, so verify only the foreground destination via ADB.
    result = await start("settings", target="default_apps")
    destination = rb"mCurrentFocus=.*com\.(?:google\.)?android\.permissioncontroller/.*\.DefaultAppListActivity\}"
    for _ in range(20):
        focused = re.search(destination, adb("shell", "dumpsys", "window"))
        if focused:
            break
        await asyncio.sleep(.25)
    report(ok(result) and bool(focused), "default apps overview in front")
    result = await start("settings", target="date_time")
    report(ok(result) and await wait_for_screen(
        lambda screen: "Date & time" in screen and named("Use location for time zone") in screen, 10
    ), "date and time overview shows its time zone control")
    baseline = await start("settings", request_id="before-drop", target="battery")
    report(ok(baseline), "original request runs before reconnect")
    await ws.send(json.dumps({"toolCallCancellation": {"ids": ["cancelled-before-drop"]}}))
    await content(interrupted=True)
    await ws.send(json.dumps({"sessionResumptionUpdate": {"newHandle": "h1", "resumable": True}}))
    await asyncio.sleep(0.3)
    await request_end("end-before-drop")
    await ws.send(json.dumps({"goAway": {"timeLeft": "1s"}}))
    await asyncio.wait([task], timeout=10)
    await asyncio.wait_for(session.resumed.wait(), 15)


def run_budget(confirm_only, late, trials, scenarios):
    """Seconds one whole run may take. Late-prompt runs grow with their trials: early prompts are
    tried again, and one stalled attempt alone may take 150 s. No check's own limit changes."""
    if confirm_only:
        return 130
    return max(650, 80 * trials * scenarios) if late else 650


async def guarded(ws):
    try:
        await session(ws)
    except Exception as e:
        report(False, "chain checks interrupted" if BENCH_CHAIN else f"stopped by {type(e).__name__}: {e}")
        DONE.set()


async def main():
    global LEVEL
    LEVEL = android()
    from websockets.asyncio.server import serve
    global DONE
    if adb("shell", "getprop", "ro.hardware").strip() != b"ranchu":
        raise RuntimeError("Use a disposable emulator")
    if (CHECK_MARKS or CHECK_TARGETS or CHECK_INK or CHECK_CAPTIONS) and (not __debug__ or not on_qa_avd()
                        or adb("shell", "settings", "get", "system", "font_scale").strip() not in (b"1", b"1.0")):
        raise RuntimeError(f"Use {qa_avd()} with assertions enabled and the default font scale")
    OUT.mkdir(parents=True, exist_ok=True)
    DONE = asyncio.Event()
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", 28766), Rest).serve_forever, daemon=True).start()
    async with serve(guarded, "127.0.0.1", 28765, max_size=None, ping_timeout=90):
        try:
            for p in ("8765", "8766"):
                adb("reverse", f"tcp:{p}", f"tcp:2{p}")
            if CHECK_LATE:
                set_opt_in(CHECK_LATE == "on", RTL)
            if not CONFIRM_ONLY:
                adb("shell", "am", "force-stop", "com.android.settings")
                adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS")
            if DISPLAY:
                import a11y_audit
                a11y_audit.configure(a11y_audit.CONFIGS[DISPLAY])
            adb("shell", "am", "start", "-W", "-n", "app.jusvoq.android.debug/app.jusvoq.android.MainActivity", "--es", "ws", "ws://127.0.0.1:8765")
            await asyncio.sleep(4)
            if DISPLAY:
                # The start button is not at its usual place, and may be below the fold.
                await asyncio.to_thread(a11y_audit.tap_text, "ابدأ المكالمة" if RTL else "Start call", scroll=30)
            else:
                start_call()
            await asyncio.wait_for(DONE.wait(), run_budget(CONFIRM_ONLY, CHECK_LATE, TRIALS, len(ONLY)))
        finally:
            if DISPLAY:
                a11y_audit.configure(a11y_audit.CONFIGS["default"])
            if (CONFIRM_ONLY or CHECK_LATE or CHECK_TASKS or BENCH_LAUNCH or BENCH_PLANNER or BENCH_CHAIN or CHECK_MARKS or CHECK_TARGETS or CHECK_INK or CHECK_CAPTIONS) and (not DONE.is_set() or not all(results)):
                # Clear any pending prompt before another independent run.
                adb("shell", "am", "force-stop", "app.jusvoq.android.debug")
            for p in ("8765", "8766"):
                adb("reverse", "--remove", f"tcp:{p}")
    print(f"{sum(results)}/{len(results)} passed")
    if not results or not all(results):
        sys.exit(1)


if __name__ == "__main__":
    args = options(sys.argv[1:])
    if args.compare_launch:
        try:
            delta = compare_launch(*(p.read_text(encoding="utf-8") for p in args.compare_launch))
        except (ValueError, OSError) as error:
            sys.exit(str(error))
        passed = delta <= 150_000_000
        print("PASS" if passed else "FAIL", f"added host p95={delta/1e6:.6f}ms budget=150ms")
        sys.exit(0 if passed else 1)
    BENCH_LAUNCH = args.bench_launch
    CHECK_LATE, TRIALS, ONLY = args.check_late_prompt, args.trials, args.scenarios.split(",")
    CHECK_TASKS = args.check_tasks
    BENCH_FIND = args.bench_find
    BENCH_PLANNER = args.bench_planner
    BENCH_CHAIN = args.bench_chain
    CHECK_MARKS = args.check_marks
    CHECK_TARGETS = args.check_targets
    CHECK_INK = args.check_ink
    CHECK_CAPTIONS = args.check_captions
    DRAWING_OFF = args.drawing_off
    DISPLAY = args.display
    OUT, RTL, CONFIRM_ONLY = args.folder, args.rtl, args.confirm_only
    asyncio.run(main())
