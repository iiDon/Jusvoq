"""Accessibility matrix for Jusvoq screens on a disposable emulator, read from the UI tree.

    pip install websockets
    python tools/a11y_audit.py [--config NAME ...] [--lang en|ar ...]

Visits setup, the ready home screen, the profile picker, settings with advanced
settings and the model picker, an active call (listening and working) and the
call error panel, in English and Arabic. By default each screen is checked in four
configurations: default, 200% font at 320 dp wide, 200% font in landscape at
320 dp high, and dark mode with animator scales 0. Pick others with --config:
landscape, compact (320 dp wide) and large (200% font at full width) isolate
one change each.

From node bounds and the display density it counts:
  * actionable nodes smaller than 48 x 48 dp (nodes cut by a scroll edge are skipped),
  * actionable nodes with no spoken label (own text, description or child text),
  * focus stops that go back up the screen or against the reading direction
    within a row, in node traversal order,
  * text that leaves its parent or the window, collapses to nothing, is squeezed
    to a few letters per line, or overlaps other text,
  * Arabic text with a Latin model or host identifier outside a Unicode isolate,
  * Arabic app text on an English screen, such as a message kept from before a language switch.
TalkBack speech is not checked. Content and keys are synthetic: the call uses a
local mock server, as in e2e.py.

Requires the debug build with microphone granted and its accessibility service on,
on the AVD named by JUSVOQ_QA_AVD (default Jusvoq_QA). The emulator's font scale,
density, rotation, night mode, animator scales and the app language are restored
to the defaults afterwards: 100% font, portrait, light, scale 1, English.
"""
import argparse
import base64
import asyncio
import json
import os
import re
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ElementTree
from dataclasses import dataclass, field

ADB = os.environ.get("ADB") or "adb"
PKG = "app.jusvoq.android.debug"
SERVICE = PKG + "/app.jusvoq.android.PhoneControl"
ACTIVITY = PKG + "/app.jusvoq.android.MainActivity"
FIXTURE = "ws://127.0.0.1:8765"
ARABIC = re.compile("[\u0600-\u06ff]")
# A Latin identifier with a digit, dot, slash or hyphen: a model ID or a host.
IDENTIFIER = re.compile(r"[A-Za-z][A-Za-z0-9]*(?:[-./:][A-Za-z0-9]+)+|[A-Za-z]+[0-9][A-Za-z0-9]*")
ISOLATE = re.compile("[\u2066\u2067\u2068][^\u2069]*\u2069")
# Synthetic transcript. The model ID is the mixed-direction case in Arabic.
USER_LINE = {"en": "Which model is answering?", "ar": "أي نموذج يرد علي؟"}
AGENT_LINE = {"en": "This call uses gemini-live-2.5-flash-preview. Ask me anything.",
              "ar": "هذه المكالمة تستخدم gemini-live-2.5-flash-preview. اسألني ما تريد."}

CONFIGS = {
    "default": dict(font="1.0", compact=False, rotation=0, dark=False, motion="1"),
    "large-compact": dict(font="2.0", compact=True, rotation=0, dark=False, motion="1"),
    "large-landscape": dict(font="2.0", compact=True, rotation=1, dark=False, motion="1"),
    "dark-still": dict(font="1.0", compact=False, rotation=0, dark=True, motion="0"),
    # One change each, for --config: they are not in the default run.
    "landscape": dict(font="1.0", compact=False, rotation=1, dark=False, motion="1"),
    "compact": dict(font="1.0", compact=True, rotation=0, dark=False, motion="1"),
    "large": dict(font="2.0", compact=False, rotation=0, dark=False, motion="1"),
}
DEFAULT_RUN = ("default", "large-compact", "large-landscape", "dark-still")


@dataclass
class Node:
    text: str
    desc: str
    cls: str
    package: str
    bounds: tuple
    actionable: bool
    enabled: bool
    scrollable: bool
    parent: int | None
    window: int
    ident: str = ""
    before: str = ""
    after: str = ""
    merged: bool = False
    hint: str = ""
    # False for a view marked not important for accessibility: TalkBack never stops on it.
    important: bool = True
    children: list = field(default_factory=list)

    @property
    def width(self):
        return self.bounds[2] - self.bounds[0]

    @property
    def height(self):
        return self.bounds[3] - self.bounds[1]


def parse(xml, package=PKG):
    """All nodes of the package in preorder, which is the order exposed to accessibility services."""
    nodes = []
    root = ElementTree.fromstring(xml)

    def walk(element, parent, window):
        for child in element.findall("node"):
            a = child.attrib
            numbers = list(map(int, re.findall(r"-?\d+", a.get("bounds", "[0,0][0,0]"))))
            index = None
            if a.get("package") == package:
                index = len(nodes)
                nodes.append(Node(a.get("text", ""), a.get("content-desc", ""), a.get("class", ""), package,
                                  tuple(numbers), any(a.get(k) == "true" for k in ("clickable", "long-clickable", "checkable")),
                                  a.get("enabled") == "true", a.get("scrollable") == "true", parent, window,
                                  a.get("id", ""), a.get("before", ""), a.get("after", ""),
                                  a.get("screen-reader-focusable") == "true", a.get("hint", ""),
                                  a.get("important") != "false"))
                if parent is not None:
                    nodes[parent].children.append(index)
            walk(child, index if index is not None else parent, window)

    for window, top in enumerate(root.findall("node")):
        holder = ElementTree.Element("window")
        holder.append(top)
        walk(holder, None, window)
    return nodes


def ancestors(nodes, i):
    while (i := nodes[i].parent) is not None:
        yield i


def label(nodes, i):
    """What a screen reader announces for a node: its own text or description, else merged child text."""
    node = nodes[i]
    own = " ".join(t for t in (node.desc, node.text or node.hint) if t)
    if own:
        return own
    parts = []

    def collect(j):
        for k in nodes[j].children:
            if nodes[k].actionable:
                continue
            if nodes[k].desc or nodes[k].text:
                parts.append(nodes[k].desc or nodes[k].text)
            collect(k)

    collect(i)
    return " ".join(parts)


def cut_by_edge(nodes, i, screen):
    """A node at a scroll container or window edge may be partly scrolled away."""
    l, t, r, b = nodes[i].bounds
    edges = [screen] + [nodes[a].bounds for a in ancestors(nodes, i) if nodes[a].scrollable]
    return any(t <= e[1] or b >= e[3] for e in edges)


def small_targets(nodes, density, screen):
    limit = 48 * density - 1  # one pixel of rounding
    return [(label(nodes, i) or nodes[i].cls, round(n.width / density), round(n.height / density))
            for i, n in enumerate(nodes)
            if n.actionable and n.enabled and min(n.width, n.height) < limit and not cut_by_edge(nodes, i, screen)]


def unlabeled(nodes):
    return [nodes[i].bounds for i, n in enumerate(nodes) if n.actionable and n.enabled and not label(nodes, i).strip()]


def traversal(nodes):
    """Preorder moved by traversalBefore and traversalAfter links, as a screen reader walks the tree."""
    index = {n.ident: i for i, n in enumerate(nodes) if n.ident}
    needs = [set() for _ in nodes]
    for i, n in enumerate(nodes):
        if n.before in index and index[n.before] != i:
            needs[index[n.before]].add(i)
        if n.after in index and index[n.after] != i:
            needs[i].add(index[n.after])
    done, order, pending = set(), [], list(range(len(nodes)))
    while pending:
        # A link cycle falls back to preorder instead of dropping nodes.
        k = next((k for k, i in enumerate(pending) if needs[i] <= done), 0)
        done.add(pending[k])
        order.append(pending.pop(k))
    return order


def focus_stops(nodes):
    """Nodes a screen reader stops on, in traversal order: actionable or merging nodes, and text outside them."""
    stops = []
    for i in traversal(nodes):
        n = nodes[i]
        inside = any(nodes[a].actionable or nodes[a].merged for a in ancestors(nodes, i))
        # The call island's 1 px root view is clickable but not important: real TalkBack skips it.
        if n.width <= 0 or n.height <= 0 or not n.important:
            continue
        if n.actionable or (not inside and (n.merged or n.text or n.desc)):
            stops.append(i)
    return stops


def order_breaks(nodes, rtl, screen, slack=8):
    """Consecutive focus stops in one window must move down, or along the reading direction in a row.
    A two-column screen may go up once, from the first column to a stop wholly past it.
    A stop half under a scroll edge keeps unclipped bounds, so its position proves nothing."""
    breaks, next_column = [], set()
    stops = focus_stops(nodes)
    for a, b in zip(stops, stops[1:]):
        x, y = nodes[a], nodes[b]
        if (x.window != y.window or a in ancestors(nodes, b)
                or cut_by_edge(nodes, a, screen) or cut_by_edge(nodes, b, screen)):
            continue
        overlap = min(x.bounds[3], y.bounds[3]) - max(x.bounds[1], y.bounds[1])
        same_row = overlap >= min(x.height, y.height) / 2
        if same_row:
            backwards = (y.bounds[0] > x.bounds[0] + slack) if rtl else (y.bounds[0] < x.bounds[0] - slack)
        else:
            backwards = y.bounds[3] <= x.bounds[1] + slack
            past = y.bounds[2] <= x.bounds[0] if rtl else y.bounds[0] >= x.bounds[2]
            if backwards and past and x.window not in next_column:
                next_column.add(x.window)
                backwards = False
        if backwards:
            breaks.append((label(nodes, a), label(nodes, b)))
    return breaks


def inside(inner, outer, slack=1):
    return (inner[0] >= outer[0] - slack and inner[1] >= outer[1] - slack
            and inner[2] <= outer[2] + slack and inner[3] <= outer[3] + slack)


def text_breaks(nodes, screen):
    """Text that leaves its parent or the window, collapses, or overlaps other text.
    Text at a scroll edge is skipped: scrolling reveals it, and its bounds may run under a footer."""
    found = []
    texts = [i for i, n in enumerate(nodes) if n.text and not cut_by_edge(nodes, i, screen)]
    for i in texts:
        n = nodes[i]
        parent = nodes[n.parent].bounds if n.parent is not None else screen
        if n.width <= 1 or n.height <= 1:
            found.append(("collapsed", n.text))
        elif n.height > n.width and n.width < screen[2] * .3 and len(n.text.strip()) >= 4:
            # A narrow column taller than wide: a few letters per line, words broken by a crowded row.
            found.append(("squeezed", n.text))
        elif not inside(n.bounds, parent) or not inside(n.bounds, screen):
            found.append(("clipped", n.text))
    for p, i in enumerate(texts):
        for j in texts[p + 1:]:
            a, b = nodes[i], nodes[j]
            if a.window != b.window or i in ancestors(nodes, j) or j in ancestors(nodes, i):
                continue
            w = min(a.bounds[2], b.bounds[2]) - max(a.bounds[0], b.bounds[0])
            h = min(a.bounds[3], b.bounds[3]) - max(a.bounds[1], b.bounds[1])
            if w > 2 and h > 2:
                found.append(("overlap", a.text + " | " + b.text))
    return found


def bidi_breaks(text, transcript=()):
    """Latin identifiers in Arabic app text must sit inside an isolate. Model transcript is free text."""
    if not ARABIC.search(text) or text in transcript:
        return []
    bare = ISOLATE.sub(" ", text)
    return IDENTIFIER.findall(bare)


# The language switch names the other language on purpose.
OTHER_LANGUAGE = {"العربية"}


def language_breaks(texts, rtl, transcript=()):
    """App text on an English screen must be English. The model transcript may be in any language."""
    if rtl:
        return []
    return [t for t in texts if ARABIC.search(t) and t.strip() not in OTHER_LANGUAGE and t not in transcript]


def audit(xml, density, rtl, transcript=()):
    nodes = parse(xml)
    if not nodes:
        raise RuntimeError("Jusvoq is not on screen")
    screen = (0, 0, max(n.bounds[2] for n in nodes), max(n.bounds[3] for n in nodes))
    return {
        "targets": small_targets(nodes, density, screen),
        "labels": unlabeled(nodes),
        "order": order_breaks(nodes, rtl, screen),
        "text": text_breaks(nodes, screen),
        "bidi": [(n.text, ids) for n in nodes if (ids := bidi_breaks(n.text, transcript))],
        "language": language_breaks([n.text or n.desc for n in nodes], rtl, transcript),
        "stops": len(focus_stops(nodes)),
        "actionable": sum(n.actionable and n.enabled for n in nodes),
        "texts": [n.text for n in nodes if n.text],
    }


# --- Device driver -------------------------------------------------------------------------

def adb(*a, timeout=60):
    return subprocess.run([ADB, *a], capture_output=True, timeout=timeout).stdout


def shell(*a):
    return adb("shell", *a).decode("utf-8", "replace").strip()


def dump():
    """Jusvoq's own windows from its debug accessibility service. uiautomator dump would unbind
    that service, which resets setup readiness and ends a running call."""
    seen = b""
    # A service rebind after TalkBack is switched off, or an adb server restart, can take seconds.
    for _ in range(12):
        out = adb("shell", "am", "broadcast", "-a", "app.jusvoq.android.ASK", "-p", PKG, "--ez", "tree", "true")
        found = re.search(rb'result=1, data="([A-Za-z0-9+/=]+)"', out)
        seen = out[-120:]
        if found:
            xml = base64.b64decode(found[1]).decode("utf-8")
            if PKG in xml:
                return xml
            seen = " ".join(sorted(set(re.findall(r'package="([^"]+)"', xml)))).encode()
        time.sleep(1 if out else 3)
    raise RuntimeError("UI dump failed: " + (seen.decode("utf-8", "replace") or "no Jusvoq window"))


def density():
    return int(shell("wm", "density").split()[-1]) / 160


def find(xml, match, whole=False):
    """Center of the actionable node (or the node itself) whose text or description matches.
    With whole, skip a target with almost nothing visible."""
    nodes = parse(xml)
    screen = (0, 0, max(n.bounds[2] for n in nodes), max(n.bounds[3] for n in nodes))
    for i, n in enumerate(nodes):
        if match(n.text) or match(n.desc):
            target = next((a for a in [i, *ancestors(nodes, i)] if nodes[a].actionable), i)
            # Tap the part inside every scroll viewport: a half hidden row may extend under a footer.
            l, t, r, b = nodes[target].bounds
            for e in [screen] + [nodes[a].bounds for a in ancestors(nodes, target) if nodes[a].scrollable]:
                l, t, r, b = max(l, e[0]), max(t, e[1]), min(r, e[2]), min(b, e[3])
            if whole and (r - l < 24 or b - t < 24):
                continue
            return (l + r) // 2, (t + b) // 2
    return None


def swipe(up=True):
    """Drag inside the largest scroll container, so a fixed header or footer never takes the gesture."""
    nodes = parse(dump())
    scrolls = [n for n in nodes if n.scrollable and n.width > 0 and n.height > 0]
    # The whole screen, not nodes[0]: during a call that is the 1 px island at the top edge.
    height = max(n.bounds[3] for n in nodes)
    if scrolls:
        l, t, r, b = max(scrolls, key=lambda n: n.width * n.height).bounds
    else:
        l, t, r, b = 0, 0, max(n.bounds[2] for n in nodes), height
    # A drag that starts near the top edge opens the notification shade instead of scrolling.
    x, low, high = (l + r) // 2, t + (b - t) * 9 // 10, max(t + (b - t) // 10, height // 6)
    y = (low, high) if up else (high, low)
    adb("shell", "input", "swipe", str(x), str(y[0]), str(x), str(y[1]), "500")
    time.sleep(1)

def tap_text(*names, wait=1.5, scroll=0, up=True):
    point = find(dump(), lambda s: s in names, whole=scroll > 0)
    for _ in range(3):
        # Just after a rotation or font change the activity is rebuilt and its tree is briefly empty.
        if point is not None:
            break
        time.sleep(1)
        point = find(dump(), lambda s: s in names, whole=scroll > 0)
    for _ in range(scroll):
        if point is not None:
            break
        swipe(up)
        point = find(dump(), lambda s: s in names, whole=True)
    if point is None:
        raise RuntimeError("Missing " + " / ".join(names) + " in " + repr(audit(dump(), 1, False)["texts"]))
    adb("shell", "input", "tap", *map(str, point))
    time.sleep(wait)


def crashed_service(state):
    """Android 11 lists a service whose app was force-stopped as crashed and leaves it off. The setting still names it."""
    return re.search(r"Crashed services:\{[^\n]*" + re.escape(SERVICE), state) is not None


def ensure_service():
    if crashed_service(shell("dumpsys", "accessibility")):
        # Only another value connects it again. Android 11 does not notice that the setting was deleted.
        adb("shell", "settings", "put", "secure", "enabled_accessibility_services", "none/none")
        time.sleep(2)
    if SERVICE not in shell("settings", "get", "secure", "enabled_accessibility_services"):
        adb("shell", "settings", "put", "secure", "enabled_accessibility_services", SERVICE)
        adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        time.sleep(2)


def leave_settings():
    for _ in range(6):
        xml = dump()
        if 'content-desc="Settings"' in xml or 'content-desc="الإعدادات"' in xml:
            return
        point = find(xml, lambda s: s in ("Discard", "تجاهل", "Cancel", "إلغاء", "Close", "إغلاق"))
        if point:
            adb("shell", "input", "tap", *map(str, point))
            time.sleep(1.2)
            continue
        if any(n.scrollable for n in parse(xml)):
            # In landscape or at a large font the header with the Settings button scrolls away;
            # Back there would close the app.
            swipe(up=False)
            if dump() != xml:
                continue
        adb("shell", "input", "keyevent", "4")
        time.sleep(1.2)


def launch(ws=None):
    extra = ["--es", "ws", ws] if ws else []
    adb("shell", "am", "start", "-W", "-n", ACTIVITY, *extra)
    time.sleep(2.5)
    # During a call the 1 px island window is always there; wait for the activity's own window,
    # which can lag after a rotation or font change.
    for _ in range(10):
        if any(n.width > 1 and n.height > 1 and (n.text or n.desc) for n in parse(dump())):
            return
        time.sleep(1)


def set_language(lang):
    xml = dump()
    english = 'content-desc="Settings"' in xml
    if english != (lang == "en"):
        tap_text("العربية", "English")


def configure(c):
    adb("shell", "settings", "put", "system", "font_scale", c["font"])
    if c["compact"]:
        width = min(map(int, re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[0]))
        adb("shell", "wm", "density", str(round(width / 320 * 160)))
    else:
        adb("shell", "wm", "density", "reset")
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "user_rotation", str(c["rotation"]))
    adb("shell", "cmd", "uimode", "night", "yes" if c["dark"] else "no")
    for key in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        adb("shell", "settings", "put", "global", key, c["motion"])
    time.sleep(3)


def restore():
    configure(CONFIGS["default"])
    ensure_service()
    launch()
    leave_settings()
    set_language("en")


class Mock:
    """Local Live server: a short transcript, an optional working phase, or a rejected key."""
    def __init__(self):
        self.mode, self.ws, self.lang = "call", None, "en"

    async def handler(self, ws):
        self.ws = ws
        from websockets.exceptions import ConnectionClosed
        try:
            await self.session(ws)
        except ConnectionClosed:
            pass  # The app hangs up without a close frame when a call ends.

    async def session(self, ws):
        await ws.recv()
        if self.mode == "error":
            await ws.send(json.dumps({"error": {"message": "API key not valid (synthetic)"}}))
            await ws.close()
            return
        await ws.send(json.dumps({"setupComplete": {}}).encode())
        await asyncio.sleep(.5)
        await ws.send(json.dumps({"serverContent": {"inputTranscription": {"text": USER_LINE[self.lang]}}}))
        await ws.send(json.dumps({"serverContent": {"outputTranscription": {"text": AGENT_LINE[self.lang]}}}))
        await ws.send(json.dumps({"serverContent": {"turnComplete": True}}))
        async for _ in ws:
            pass

    def act(self):
        call = {"id": "a11y-wait", "name": "act", "args": {"lines": ["wait 9000"]}}
        asyncio.run_coroutine_threadsafe(self.ws.send(json.dumps({"toolCall": {"functionCalls": [call]}})),
                                         self.loop).result(5)

    def serve(self):
        """The server runs on its own thread while the device steps block."""
        from websockets.asyncio.server import serve
        ready = threading.Event()

        async def run():
            self.loop, self.stop = asyncio.get_running_loop(), asyncio.Event()
            async with serve(self.handler, "127.0.0.1", 28765, max_size=None):
                ready.set()
                await self.stop.wait()

        thread = threading.Thread(target=asyncio.run, args=(run(),), daemon=True)
        thread.start()
        if not ready.wait(10):
            raise RuntimeError("Mock server did not start")
        return lambda: self.loop.call_soon_threadsafe(self.stop.set)


def visit(lang, mock, record):
    """Each screen in one language. record(screen, xml, transcript) runs the checks."""
    launch()
    leave_settings()
    set_language(lang)
    record("setup", dump())
    launch(FIXTURE)
    record("home", dump())
    tap_text("Everyday", "يومي", scroll=30)
    record("profiles", dump())
    adb("shell", "input", "keyevent", "4")
    time.sleep(1)
    tap_text("Privacy & controls", "الخصوصية والتحكّم", scroll=30)
    record("privacy", dump())
    tap_text("Done", "تم")
    tap_text("Settings", "الإعدادات", scroll=30, up=False)
    record("settings", dump())
    tap_text("Advanced settings", "الإعدادات المتقدمة", wait=.6, scroll=30)
    record("advanced", dump())
    for page in range(40):
        before = dump()
        swipe()
        after = dump()
        if after == before:
            break
        record("advanced", after)
    # Back to the very top, where the model row is: Advanced settings opened mid-page, so as many
    # pages up as down stops short of it in landscape and at 200% font.
    for _ in range(page + 40):
        before = dump()
        swipe(up=False)
        if dump() == before:
            break
    # Mixed direction: English model IDs listed inside the Arabic picker.
    point = find(dump(), lambda s: "\u2066" in s, whole=True)
    for _ in range(6):
        # At 200% font in landscape the list shows about one row; the model row is below it.
        if point:
            break
        swipe()
        point = find(dump(), lambda s: "\u2066" in s, whole=True)
    if point:
        adb("shell", "input", "tap", *map(str, point))
        time.sleep(1.2)
        xml = dump()
        if find(xml, lambda s: s in ("Close", "إغلاق")):  # the picker opened
            record("models", xml)
            adb("shell", "input", "keyevent", "4")
            time.sleep(1)
    # A dialog window: its button row must also follow the reading direction.
    tap_text("Save as new", "حفظ كملف جديد")
    record("new-profile", dump())
    leave_settings()
    mock.mode, mock.lang = "call", lang
    launch(FIXTURE)
    tap_text("Start call", "ابدأ المكالمة", wait=5, scroll=30)
    transcript = (USER_LINE[lang], AGENT_LINE[lang])
    # Behind the launcher only the call island overlay remains.
    adb("shell", "input", "keyevent", "3")
    time.sleep(2)
    record("call-island", dump(), transcript)
    launch()
    record("call", dump(), transcript)
    mock.act()
    time.sleep(1.5)
    record("call-working", dump(), transcript)
    tap_text("End call", "إنهاء المكالمة", wait=2)
    mock.mode = "error"
    launch(FIXTURE)
    tap_text("Start call", "ابدأ المكالمة", wait=5, scroll=30)
    launch()
    record("error", dump())
    ensure_service()


def summarize(results):
    keys = ("targets", "labels", "order", "text", "bidi", "language")
    print("config           lang screen        pages stops small unlabeled order text bidi language")
    failed = 0
    for (config, lang, screen), pages in results.items():
        counts = {k: len({json.dumps(x, ensure_ascii=False) for p in pages for x in p[k]}) for k in keys}
        failed += sum(counts.values())
        print(f"{config:16} {lang:4} {screen:13} {len(pages):5} {max(p['stops'] for p in pages):5} "
              + " ".join(f"{counts[k]:>{w}}" for k, w in zip(keys, (5, 9, 5, 4, 4, 8))), flush=True)
        for k in keys:
            for item in {json.dumps(x, ensure_ascii=False) for p in pages for x in p[k]}:
                print("   ", k, item, flush=True)
    return failed


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--config", action="append", choices=CONFIGS)
    parser.add_argument("--lang", action="append", choices=("en", "ar"))
    args = parser.parse_args(argv)
    if shell("getprop", "ro.hardware") != "ranchu":
        raise RuntimeError("Use a disposable emulator")
    qa = os.environ.get("JUSVOQ_QA_AVD", "Jusvoq_QA")
    if adb("emu", "avd", "name").decode().splitlines()[:1] != [qa]:
        raise RuntimeError(f"Use the {qa} AVD")
    adb("shell", "pm", "grant", PKG, "android.permission.RECORD_AUDIO")
    ensure_service()
    mock, results = Mock(), {}
    stop = mock.serve()
    adb("reverse", "tcp:8765", "tcp:28765")
    try:
        for config in args.config or DEFAULT_RUN:
            configure(CONFIGS[config])
            for lang in args.lang or ["en", "ar"]:
                scale = density()

                def record(screen, xml, transcript=()):
                    results.setdefault((config, lang, screen), []).append(
                        audit(xml, scale, lang == "ar", transcript))
                visit(lang, mock, record)
    finally:
        adb("reverse", "--remove", "tcp:8765")
        restore()
        stop()
        # Print what was measured even when a later screen fails to open.
        failed = summarize(results)
    print(f"{len(results)} screen states, {failed} findings")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
