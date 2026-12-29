"""Replay fixed bilingual recognition events on the disposable Jusvoq_QA API 37 emulator.
Set JUSVOQ_QA_AVD to use another disposable AVD name.

Install matching debug and SideTest builds. Enable accessibility, use control mode
with guidance off, and leave credentials empty. No microphone or live provider.
"""
import argparse
import math
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from e2e import ADB, adb, fixture_notifications_denied, on_qa_avd, qa_avd, start_call
from read_only_e2e import memory_state
from speech_evidence import read_samples, verify_change

APP = "app.jusvoq.android.debug"
SIDE = "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"
DISPLAY = b"com.android.settings/com.android.settings.Settings$DisplaySettingsActivity"


class Trap(BaseHTTPRequestHandler):
    def handle(self):
        self.server.hit.set()


def event(name):
    response = adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK",
                   "-p", APP, "--es", "replay", name)
    return b"result=1\n" in response.replace(b"\r", b"")


def focus():
    return next((line for line in adb("shell", "dumpsys", "window").splitlines()
                 if b"mCurrentFocus=" in line), b"")


def settled_focus(look=focus, sleep=time.sleep):
    """The focused window. While a page opens, WindowManager can briefly report none, so only that is
    looked at again. A different window is returned at once and fails the check."""
    for _ in range(10):
        window = look()
        if window.strip() and not window.strip().endswith(b"=null"):
            break
        sleep(.1)
    return window


def wait(check):
    end = time.monotonic() + 5
    while not check():
        if time.monotonic() >= end:
            raise RuntimeError("Timed out waiting for " + check.__name__)
        time.sleep(.1)


def idle():
    return event("idle")


def display():
    return DISPLAY in focus()


def start_fixture():
    adb("shell", "am", "start", "-W", "-n", APP + "/app.jusvoq.android.MainActivity",
        "--es", "ws", "ws://127.0.0.1:8765/speech")
    time.sleep(3)
    start_call()
    wait(idle)
    pid = adb("shell", "pidof", APP).decode().strip()
    assert pid.isdigit()
    return pid


def exercise(server, rounds, *, saver_only=False):
    pid = start_fixture()

    def dispatches():
        current = read_samples(ADB, pid)
        if adb("shell", "pidof", APP).decode().strip() != pid:
            raise RuntimeError("Debug process changed or unavailable")
        return current

    samples = {"en": [], "ar": []}
    previous = dispatches()
    for index in range(0 if saver_only else rounds + 1):
        # Two stable warmups verify draft reuse. Each round adds four challenge cases.
        for lang in samples:
            adb("shell", "am", "start", "-W", "-n", SIDE)
            assert SIDE.encode() in focus(), "fixture unavailable"
            if not index:
                # Both a pause and an unfinished correction withdraw a prepared shortcut.
                for ending in ("hesitate-", "correct-", "plain-"):
                    assert event("stable-" + lang) and event(ending + lang)
                    wait(idle)
                    assert SIDE.encode() in focus(), "action after hesitation or correction"
                    verify_change(previous, dispatches(), final=False)
                    assert not server.hit.is_set(), "unexpected HTTP connection"
            if index:
                assert event("partial-" + lang)
                assert event("cancel") and idle()
                assert SIDE.encode() in focus(), "action after cancellation"
                verify_change(previous, dispatches(), final=False)
                assert fixture_notifications_denied(), "fixture permission changed"
            assert event(("partial-" if index else "stable-") + lang)
            assert SIDE.encode() in focus(), "action before final"
            verify_change(previous, dispatches(), final=False)
            assert event("final-" + lang)
            wait(idle)
            wait(display)
            current = dispatches()
            verify_change(previous, current, final=True)
            _, ms, reused = current[-1]
            assert reused == (index == 0), "wrong draft"
            assert not server.hit.is_set(), "unexpected HTTP connection"
            assert fixture_notifications_denied(), "fixture permission changed"
            if index:
                samples[lang].append(ms)
            previous = current
    # Mute interrupts the About phone draft. Its late result must leave Display intact.
    if not saver_only:
        for lang in samples:
            adb("shell", "am", "start", "-W", "-n", SIDE)
            assert SIDE.encode() in focus(), "fixture unavailable"
            for name in ("partial-" + lang, "mute-cycle", "stable-" + lang, "late-final-" + lang):
                assert event(name), f"replay rejected {name}"
                if name == "mute-cycle":
                    assert idle(), "draft survived mute"
                assert SIDE.encode() in focus(), f"unexpected navigation after {name}"
                verify_change(previous, dispatches(), final=False)
                assert not server.hit.is_set(), "unexpected HTTP connection"
                assert fixture_notifications_denied(), "fixture permission changed"
            assert event("final-" + lang)
            wait(idle)
            wait(display)
            current = dispatches()
            verify_change(previous, current, final=True)
            assert current[-1][2], "fresh draft lost after stale final"
            assert not server.hit.is_set(), "unexpected HTTP connection"
            assert fixture_notifications_denied(), "fixture permission changed"
            previous = current
    # Keep destination checks outside the Display latency distribution.
    destinations = (
            ("partial", "network", b"NetworkDashboardActivity"),
            ("partial", "keyboard", b"AvailableVirtualKeyboardActivity"),
            ("stable", "revised", b"NetworkDashboardActivity"),
            ("stable", "reopen", b"NetworkDashboardActivity"))
    saver = ("partial", "saver", b"BatterySaverSettingsActivity")
    for partial, final, activity in ((saver,) if saver_only else (*destinations, saver)):
        destination = b"com.android.settings/com.android.settings.Settings$" + activity
        for lang in samples:
            adb("shell", "am", "start", "-W", "-n", SIDE)
            assert SIDE.encode() in focus(), "fixture unavailable"
            assert event(partial + "-" + lang)
            assert SIDE.encode() in focus(), "action before corrected destination"
            verify_change(previous, dispatches(), final=False)
            assert event(final + "-" + lang)
            wait(idle)
            assert destination in settled_focus(), "wrong corrected destination"
            current = dispatches()
            verify_change(previous, current, final=True)
            assert not current[-1][2], "stale destination draft reused"
            assert not server.hit.is_set(), "unexpected HTTP connection"
            assert fixture_notifications_denied(), "fixture permission changed"
            previous = current
    assert adb("shell", "pidof", APP).decode().strip() == pid
    return samples


def require_emulator():
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    if (adb("shell", "getprop", "ro.hardware").strip() != b"ranchu"
            or not on_qa_avd()
            or adb("shell", "getprop", "ro.build.version.sdk").strip() != b"37"):
        raise RuntimeError(f"Select the disposable {qa_avd()} API 37 emulator")
    assert APP.encode() in adb("shell", "settings", "get", "secure", "enabled_accessibility_services")
    assert b".CallService" not in adb("shell", "dumpsys", "activity", "services", APP)
    assert fixture_notifications_denied(), "start with fixture notifications denied"
    version = re.search(rb"versionName=(\S+)", adb("shell", "dumpsys", "package", APP))
    assert version
    print(f"{qa_avd()} API 37 debug {version[1].decode()}")


def main(rounds, *, saver_only=False):
    require_emulator()
    before = memory_state()
    with ThreadingHTTPServer(("127.0.0.1", 28766), Trap) as server:
        server.hit = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            adb("reverse", "tcp:8766", "tcp:28766")
            assert b"tcp:8766 tcp:28766" in adb("reverse", "--list")
            samples = exercise(server, rounds, saver_only=saver_only)
        finally:
            adb("shell", "am", "force-stop", APP)
            adb("reverse", "--remove", "tcp:8766")
            server.shutdown()
    assert not server.hit.is_set() and before == memory_state()
    print("2/2 battery saver destinations passed without HTTP connections")
    if saver_only:
        return
    for lang, times in samples.items():
        times.sort()
        p50, p95 = (times[math.ceil(rounds * q) - 1] for q in (.5, .95))
        print(f"{lang} corrected final to first dispatch n={rounds} p50={p50}ms p95={p95}ms")
    print(f"{4 * rounds} trials passed, zero failures, premature dispatches, fixture grants or HTTP connections")
    print("2/2 mute cycles rejected late results and reused the fresh Display draft")
    print("8/8 corrected network and keyboard destinations passed without HTTP connections")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--smoke", action="store_true", help="Run one round after warmup")
    mode.add_argument("--battery-saver", action="store_true", help="Only test battery saver navigation in both languages")
    args = parser.parse_args()
    main(1 if args.smoke else 25, saver_only=args.battery_saver)
