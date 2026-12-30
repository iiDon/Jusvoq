"""Early requests and visible delay, with synthetic words on the disposable API 37 emulator.
Set JUSVOQ_QA_AVD to use another disposable AVD name.

    python tools/speech_timing.py early [--case NAME ...] [--lang en|ar] [--trials 20]
    python tools/speech_timing.py private [--lang en|ar] [--trials 20]
    python tools/speech_timing.py visible [--case NAME ...] [--lang en|ar] [--trials 30]
    python tools/speech_timing.py routes [--trials 30]

Install matching debug and SideTest builds, enable accessibility, leave credentials empty.
early and visible need control mode. private needs Preview only, or Jusvoq fixture as the only app.
The words enter where a recognizer delivers them, so recognition and a real provider are never part of
a result. A local server answers for the model. Only counts and times are printed.

early: partial words reach the real early request. The server's first answer opens About phone and its
second one opens Display, so the page in front shows which answer was used.
routes: the same Settings page by the local shortcut and by one model step in turn, split into parts, and
which app's screen the model got back.
visible: the times come from one device clock (elapsedRealtimeNanos). "changed" is the first readable content of
the target app that differs from before, "verified" the first time a label of the right page is visible,
"returned" the end of the app's own step and "frame" the fixture's first submitted frame.
"""
import argparse
import json
import math
import re
import select
import shlex
import socket
import subprocess
import threading
import time
from collections import namedtuple
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from e2e import ADB, adb, start_call
from read_only_e2e import memory_state
from speech_replay import APP, SIDE, focus, require_emulator, settled_focus

FIRST, SECOND, STAY = "first answer", "second answer", "no page"
PAGES = {FIRST: ("settings about", b"MyDeviceInfoActivity"), SECOND: ("settings display", b"DisplaySettingsActivity")}
WORDS = {
    "en": ("find the brightness slider for me", "find the night light switch for me",
           "no I meant the night light switch for me", "stop"),
    "ar": ("وين ألقى شريط السطوع عندي", "وين ألقى مفتاح الإضاءة الليلية عندي",
           "لا أقصد مفتاح الإضاءة الليلية عندي", "وقف"),
}
# early and later: requests with the user's words before and after the final words were sent.
Expect = namedtuple("Expect", "early later tools front aborts")
CASES = {
    "unchanged": Expect(1, 0, 1, FIRST, False),
    "changed": Expect(1, 1, 1, SECOND, True),     # only the final words differ
    "revised": Expect(2, 0, 1, SECOND, True),     # the partial words changed while the user was speaking
    "correction": Expect(1, 1, 1, SECOND, False),  # a second sentence while the first answer is on its way
    "mute": Expect(1, 0, 0, STAY, True),
    "stop": Expect(1, 0, 0, STAY, True),
    "window": Expect(1, 1, 1, SECOND, False),
    "end": Expect(1, 0, 0, STAY, True),
    "private": Expect(0, 1, 0, STAY, False),
}
STEPS = ("final", "dispatch", "changed", "verified", "returned")
SETTINGS = "com.android.settings"
VISIBLE = {
    # words, app and label that prove the page, HTTP requests with the user's words
    "open app": (("open Jusvoq fixture", "افتح Jusvoq fixture"), "app.jusvoq.fixture", "Stores", 0),
    "settings page": (("Open display settings", "افتح إعدادات الشاشة"), SETTINGS, "Brightness level", 0),
    "model step": ((WORDS["en"][0], WORDS["ar"][0]), SETTINGS, "Brightness level", 1),
}


def parse(line):
    """One trace row as (event, ns), None for another tag. The app and the fixture log on the same clock."""
    match = re.fullmatch(r"D/(JusvoqTiming|JusvoqLaunch)\s*(?:\(\s*\d+\))?: (.*)", line.strip())
    if not match:
        return None
    row = re.fullmatch(r"([A-Za-z0-9]+) (\d+)", match[2])
    if match[1] == "JusvoqLaunch":
        return ("frame", int(row[2])) if row and row[1] == "commit" else None
    if not row:
        raise RuntimeError("Malformed timing row")
    return row[1], int(row[2])


def judge_early(case, events, requests, front, in_flight):
    """Problems of one trial. requests: (before the final words, answered, aborted) of each request with the user's words."""
    want, names, problems = CASES[case], [name for name, _ in events], []
    if "offered" not in names:
        problems.append("partial words were never offered")
    final = names.index("final") if "final" in names else len(names)
    if "tool" in names[:final]:
        problems.append("a tool ran before the final words")
    if names.count("tool") != want.tools:
        problems.append(f"{names.count('tool')} tools, expected {want.tools}")
    early = [r for r in requests if r[0]]
    if len(early) != want.early:
        problems.append(f"{len(early)} early requests, expected {want.early}")
    if len(requests) - len(early) != want.later:
        problems.append(f"{len(requests) - len(early)} later requests, expected {want.later}")
    if in_flight and want.aborts and early and not early[0][2]:
        problems.append("the running early request was not cancelled")
    if front != want.front:
        problems.append(f"ended on {front}, expected {want.front}")
    return problems


def judge_visible(events):
    """Milliseconds from the final words, or the reason why the trial does not count."""
    first = {}
    for name, ns in events:
        if name in STEPS and name in first and name in ("final", "dispatch"):
            return None, f"two {name} events"
        first.setdefault(name, ns)
    missing = [name for name in STEPS if name not in first]
    if missing:
        return None, "missing " + ", ".join(missing)
    if not first["final"] <= first["dispatch"] <= first["changed"] <= first["verified"] or first["returned"] < first["dispatch"]:
        return None, "events out of order"
    times = {name: (first[name] - first["final"]) / 1e6 for name in STEPS[1:]}
    frames = [ns for name, ns in events if name == "frame" and ns >= first["dispatch"]]
    if frames:
        times["frame"] = (frames[0] - first["final"]) / 1e6
    return times, None


def given_app(screen):
    """The app whose screen the model got back from its step. Nothing else of the screen is kept."""
    match = re.match(r"app: (\S+)", screen)
    return match[1] if match else "unreadable"


def percentile(values, q):
    return sorted(values)[math.ceil(len(values) * q) - 1]


class Model(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def gone(self):
        """True when the app closed the connection while it waited for the answer."""
        return bool(select.select([self.connection], [], [], 0)[0]) and not self.connection.recv(1, socket.MSG_PEEK)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["content-length"])))
        parts = body["contents"][-1]["parts"]
        s, reply, row = self.server, [{"text": "Done."}], None
        for part in parts:
            screen = part.get("functionResponse", {}).get("response", {}).get("screen")
            if screen is not None:
                s.given.append(given_app(screen))
        if not any("functionResponse" in p for p in parts):
            text = " ".join(p.get("text", "") for p in parts)
            with s.lock:
                row = dict(at=time.monotonic(), early=s.early, words=text, answered=None, aborted=False)
                s.rows.append(row)
                if len(s.rows) <= len(s.plan):
                    reply = [{"functionCall": {"id": f"c{time.monotonic_ns()}", "name": "act", "args": {"lines": [s.plan[len(s.rows) - 1]]}}}]
            until = time.monotonic() + s.delay
            while time.monotonic() < until:
                time.sleep(.02)
                if self.gone():
                    row["aborted"] = True
                    return
        data = json.dumps({"candidates": [{"finishReason": "STOP", "content": {"role": "model", "parts": reply}}]}).encode()
        try:
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        except OSError:
            if row:
                row["aborted"] = True
            return
        if row:
            row["answered"] = time.monotonic()


def until(check, what, seconds=6):
    end = time.monotonic() + seconds
    while not check():
        if time.monotonic() >= end:
            raise RuntimeError("Timed out: " + what)
        time.sleep(.04)


def cast(**extras):
    line = "am broadcast -a app.jusvoq.android.ASK -p " + APP
    for key, value in extras.items():
        line += f" --es {key} {shlex.quote(value)}"
    return b"result=1" in adb("shell", line)


def idle():
    """Asked again when adb itself hangs, which was seen although the device had answered at once."""
    try:
        return b"result=1" in adb("shell", f"am broadcast -a app.jusvoq.android.ASK -p {APP} --es replay idle", timeout=5)
    except subprocess.TimeoutExpired:
        return False


def say(event, words):
    if not cast(replay=event, words=words):
        raise RuntimeError(f"The fixture refused '{event}', session running: {running()}")


class Trace:
    def __init__(self):
        self.rows, self.count, self.error = [], 0, None
        self.log = subprocess.Popen([ADB, "logcat", "-v", "tag", "-T", "1", "-s", "JusvoqTiming:D", "JusvoqLaunch:D"],
                                    stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.log.stdout:
            try:
                row = parse(line)
            except RuntimeError as e:
                self.error = e
                continue
            if row:
                self.rows.append(row)

    def boundary(self):
        """Everything logged since the last boundary. The mark itself proves that the log is still being read."""
        self.count += 1
        name = f"t{self.count}x{time.monotonic_ns() % 100000}"
        cast(mark=name)
        until(lambda: any(row[0] == name for row in self.rows), "the device log")
        if self.error:
            raise self.error
        at = next(i for i, row in enumerate(self.rows) if row[0] == name)
        found, self.rows = self.rows[:at], self.rows[at + 1:]
        return found


def running():
    return b".CallService" in adb("shell", "dumpsys", "activity", "services", APP)


def start(fixture):
    adb("shell", "am", "start", "-W", "-n", APP + "/app.jusvoq.android.MainActivity", "--es", "ws", "ws://127.0.0.1:8765/" + fixture)
    for _ in range(3):
        # On a busy computer the first tap can come before the button is drawn.
        time.sleep(2)
        if not running():
            start_call()
    until(idle, "the call")


def side():
    # Reuse the page. A new copy per trial piles up and slows the whole emulator down.
    adb("shell", "am", "start", "-W", "--activity-clear-top", "--activity-single-top", "-n", SIDE)
    until(lambda: SIDE.encode() in focus(), "the fixture page")
    time.sleep(.5)


def front():
    window = settled_focus()
    if SIDE.encode() in window:
        return STAY
    return next((name for name, (_, page) in PAGES.items() if page in window), "another page")


def trial_early(server, trace, case, lang, slow):
    first, other, correction, stop = WORDS[lang]
    if not running():
        start("early")
    side()
    trace.boundary()
    with server.lock:
        server.rows, server.early = [], True
        server.plan = [] if case == "private" else [PAGES[FIRST][0], PAGES[SECOND][0]]
        server.delay = 2.5 if case == "correction" else 1.6 if slow else .05
    rows = server.rows
    say("heard", first)
    if case == "private":
        time.sleep(1)
    else:
        until(lambda: rows, "an early request")
        if not slow and case != "correction":  # a correction always comes before the answer
            until(lambda: rows[0]["answered"], "the early answer")
            time.sleep(.1)
    if case == "revised":
        say("heard", other)
        until(lambda: len(rows) == 2, "a second early request")
    if case == "window":
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS")
        until(lambda: SIDE.encode() not in focus(), "another window")
        time.sleep(.5)
    # A flag, because two readings of the Windows clock can be equal.
    with server.lock:
        server.early = False
    if case == "mute":
        assert cast(replay="mute")
        assert not cast(replay="final", words=first), "a muted cycle accepted its final words"
    elif case == "end":
        assert cast(replay="end")
        until(lambda: not running(), "the end of the call")
        assert not cast(replay="final", words=first), "an ended call accepted final words"
    else:
        say("final", {"changed": other, "revised": other, "stop": stop}.get(case, first))
    if case == "correction":
        say("heard", correction)
        say("final", correction)
        if rows[0]["answered"]:
            return None  # the first answer was faster than the correction, so nothing was tested
        server.delay = .05  # only the first answer has to be slow
    if CASES[case].tools == 0 and case != "private":
        time.sleep(max(0, rows[0]["at"] + server.delay + .4 - time.monotonic()))  # a late answer must stay without effect
    if case == "mute":
        assert cast(replay="unmute")
    if case != "end":
        until(idle, "the end of the request", 15)
    page = front()
    events = trace.boundary()
    said = [(r["early"], r["answered"] is not None, r["aborted"]) for r in rows]
    problems = judge_early(case, events, said, page, slow and case != "correction")
    want = {"changed": (first, other), "revised": (first, other), "correction": (first, correction)}.get(case, (first,) * len(rows))
    if any(w not in r["words"] for w, r in zip(want, rows)):
        problems.append("a request had other words")
    return problems


def run_early(server, trace, cases, langs, trials):
    failed = 0
    for case in cases:
        for lang in langs:
            began, good, void, reasons = time.monotonic(), 0, 0, []
            for n in range(trials):
                # Every second trial decides while the early answer is still on its way.
                result = trial_early(server, trace, case, lang, slow=n % 2 == 1)
                while result is None and void < 5:
                    void += 1
                    result = trial_early(server, trace, case, lang, slow=n % 2 == 1)
                if result:
                    reasons += result
                good += result == []
            failed += good != trials
            print(f"{'PASS' if good == trials else 'FAIL'} {case} {lang} {good}/{trials}, repeated {void}, "
                  f"{time.monotonic() - began:.0f} s {sorted(set(reasons)) or ''}", flush=True)
    return failed


def trial_visible(server, trace, case, index, kept=None):
    words, app, label, asks = VISIBLE[case]
    if case == "open app":
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        until(lambda: b"auncher" in focus(), "the launcher")
        time.sleep(.6)
    else:
        # Back closes the page, so every trial opens it new in a running Settings app.
        if SETTINGS.encode() in focus():
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            time.sleep(.3)
        side()
    trace.boundary()
    with server.lock:
        server.rows, server.plan, server.delay = [], [PAGES[SECOND][0]], 0
    if not cast(watch=app, label=label):
        return None, "the page was already open or unreadable"
    say("heard", words[index])
    say("final", words[index])
    until(idle, "the end of the request", 15)
    # A page can appear after the tool returned. The app stops looking 8 s after the dispatch.
    end = time.monotonic() + 9
    while time.monotonic() < end and not any(name == "verified" for name, _ in list(trace.rows)):
        time.sleep(.05)
    events = trace.boundary()
    if kept is not None:
        kept += events
    result = judge_visible(events)
    if result[0] and len(server.rows) != asks:
        return None, f"{len(server.rows)} model requests, expected {asks}"
    return result


PARTS = ("read", "shot", "picture", "built", "answered", "dispatch", "launch", "started", "changed", "settled", "returned")


def run_routes(server, trace, trials):
    """The same Settings page by the local shortcut and by one model step, in turn, so neither gets the fresher emulator."""
    routes = ("settings page", "model step")
    samples = {route: [] for route in routes}
    server.given.clear()
    for n in range(trials + 1):
        for route in routes if n % 2 else routes[::-1]:
            kept = []
            times, problem = trial_visible(server, trace, route, 0, kept)
            if problem:
                print(route, "failed:", problem, flush=True)
            elif n:
                first = {}
                for name, ns in kept:
                    first.setdefault(name, ns)
                samples[route].append({k: (first[k] - first["final"]) / 1e6 for k in PARTS if k in first})
    print(f"screens the model got after its step: {sum(app == SETTINGS for app in server.given)}/{len(server.given)} from the page it opened, "
          f"others: {sorted(app for app in server.given if app != SETTINGS) or 'none'}")
    for route, rows in samples.items():
        print(f"{route}: {len(rows)}/{trials}")
        before = "final"
        for name in PARTS:
            values = [r[name] for r in rows if name in r]
            if values:
                steps = [r[name] - r.get(before, 0) for r in rows if name in r]
                print(f"  {name:9} n={len(values)} from final p50={percentile(values, .5):.0f} p95={percentile(values, .95):.0f}"
                      f" | after {before} p50={percentile(steps, .5):.0f} p95={percentile(steps, .95):.0f}")
                before = name
        after = [r["changed"] - r["dispatch"] for r in rows]
        print(f"  dispatch to first change p50={percentile(after, .5):.0f} p95={percentile(after, .95):.0f}"
              f", returned before it {sum(r['returned'] < r['changed'] for r in rows)}", flush=True)
    return any(len(rows) != trials for rows in samples.values())


def run_visible(server, trace, cases, langs, trials):
    failed = 0
    for case in cases:
        for lang in langs:
            began, samples, reasons = time.monotonic(), [], []
            for n in range(trials + 1):
                times, problem = trial_visible(server, trace, case, ("en", "ar").index(lang))
                if n == 0:
                    if problem:
                        print("warm-up:", problem)
                    continue
                if times:
                    samples.append(times)
                else:
                    reasons.append(problem)
            failed += bool(reasons)
            print(f"{case} {lang}: {len(samples)}/{trials}, failures {len(reasons)} {sorted(set(reasons)) or ''} {time.monotonic() - began:.0f} s")
            behind = sum(s["returned"] < s["changed"] for s in samples)
            print(f"  the tool returned before the first visible change in {behind}/{len(samples)}")
            for name in (*STEPS[1:], "frame"):
                values = [s[name] for s in samples if name in s]
                if values:
                    print(f"  {name:9} n={len(values)} p50={percentile(values, .5):.0f} ms p95={percentile(values, .95):.0f} ms", flush=True)
    return failed


def main(args):
    require_emulator()
    before, trace = memory_state(), Trace()
    langs = [args.lang] if args.lang else ["en", "ar"]
    with ThreadingHTTPServer(("127.0.0.1", 28766), Model) as server:
        server.lock, server.rows, server.plan, server.delay, server.early, server.given = threading.Lock(), [], [], 0, True, []
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            adb("reverse", "tcp:8766", "tcp:28766")
            start("early")
            if args.mode in ("visible", "routes"):
                # The first model request reads the app names, which the open command needs.
                side()
                say("heard", WORDS["en"][0])
                say("final", WORDS["en"][0])
                until(idle, "the first request", 20)
                failed = run_routes(server, trace, args.trials or 30) if args.mode == "routes" else run_visible(server, trace, args.case or VISIBLE, langs, args.trials or 30)
            else:
                cases = ["private"] if args.mode == "private" else args.case or [c for c in CASES if c != "private"]
                failed = run_early(server, trace, cases, langs, args.trials or 20)
        finally:
            trace.log.kill()
            adb("shell", "am", "force-stop", APP)
            adb("reverse", "--remove", "tcp:8766")
            server.shutdown()
    if memory_state() != before:
        raise RuntimeError("Saved sessions changed")
    return 1 if failed else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("mode", choices=("early", "private", "visible", "routes"))
    parser.add_argument("--case", action="append", choices=[*(c for c in CASES if c != "private"), *VISIBLE])
    parser.add_argument("--lang", choices=("en", "ar"))
    parser.add_argument("--trials", type=int)
    options = parser.parse_args()
    known = VISIBLE if options.mode == "visible" else CASES
    if any(c not in known for c in options.case or ()):
        parser.error("this case belongs to another mode")
    raise SystemExit(main(options))
