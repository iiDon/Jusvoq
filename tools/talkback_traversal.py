"""Real TalkBack focus order on the setup screen and the active call screen, English and Arabic.

    pip install websockets
    python tools/talkback_traversal.py [--lang en|ar ...] [--screen setup|call ...]
        [--config default|landscape|compact|large|large-compact|large-landscape ...]

Turns TalkBack on, sends one-finger swipe-right gestures with adb (TalkBack's "next item"), and after
each one finds TalkBack's green focus ring in a screenshot and matches its box to the node in
Jusvoq's own tree (DebugTree) that has the same bounds. Another service's accessibility focus is not
visible to Jusvoq's service (findFocus returns nothing), so the ring is the observation. The
sequence of spoken labels is then compared with what tools/a11y_audit.py predicts from the same
tree. --config uses a11y_audit.py's display configurations (font scale, width, rotation); the
default is the default configuration only. Settings is not walked: it sets FLAG_SECURE, so its
screenshots are black and the ring cannot be seen; a11y_audit.py checks it from the tree. Nothing
is activated, no audio is recorded, and TalkBack's microphone permission stays denied.

Requires the debug build, an AVD named by JUSVOQ_QA_AVD (default Jusvoq_QA) with the TalkBack image,
and the same setup as a11y_audit.py. Afterwards TalkBack is off, the service is on, English, light.
"""
import argparse
import difflib
import os
import re
import sys
import time

import a11y_audit as audit

TALKBACK = "com.google.android.marvin.talkback"
TALKBACK_SERVICE = TALKBACK + "/" + TALKBACK + ".TalkBackService"
MAX_STOPS = 40


def squash(text):
    """One line, with the live call timer replaced so two reads of the same stop compare equal."""
    return re.sub(r"\b\d+:\d\d\b", "<timer>", " ".join(text.split()))


def predicted_order(nodes):
    """What a11y_audit.py expects a screen reader to stop on, in order."""
    return [squash(audit.label(nodes, i)) for i in audit.focus_stops(nodes)]


def merge_pages(pages):
    """Stops of a screen taller than the display, from one prediction per scroll position.
    Rows scrolled out of view are not in the tree, so the pages overlap; each label is kept once."""
    merged = []
    for page in pages:
        merged += [label for label in page if label not in merged]
    return merged


def to_top(pages=20):
    """Scroll back to the top. TalkBack scrolls a long screen as it walks, and the header with the
    Settings button must be in view again before the next step looks for it."""
    for _ in range(pages):
        before = audit.dump()
        if not any(n.scrollable for n in audit.parse(before)):
            return
        audit.swipe(up=False)
        if audit.dump() == before:
            return


def predict_all(pages=20):
    """Predicted stops of the whole screen: scroll down page by page, then back to the top."""
    first = audit.dump()
    seen = [predicted_order(audit.parse(first))]
    if not any(n.scrollable for n in audit.parse(first)):
        return seen[0]
    for _ in range(pages):
        before = audit.dump()
        audit.swipe()
        after = audit.dump()
        if after == before:
            break
        seen.append(predicted_order(audit.parse(after)))
    to_top(pages)
    return merge_pages(seen)


RING = (104, 198, 63)  # TalkBack's focus ring on API 37


def ring_box(rgb, tolerance=12, minimum=400):
    """Bounding box (left, top, right, bottom) of TalkBack's focus ring in a screenshot, or None."""
    import numpy
    mask = (abs(rgb - numpy.array(RING, dtype=numpy.int16)) < tolerance).all(axis=2)
    ys, xs = numpy.nonzero(mask)
    if len(xs) < minimum:
        return None
    return int(xs.min()), int(ys.min()), int(xs.max()), int(ys.max())


def match_ring(nodes, box, limit=40):
    """The node whose bounds the focus ring surrounds: the smallest total edge distance, and within
    [limit] pixels. Among equal fits a node TalkBack can stop on wins."""
    if box is None:
        return None
    stops = set(audit.focus_stops(nodes))
    best = None
    for i, n in enumerate(nodes):
        if n.width <= 0 or n.height <= 0:
            continue
        distance = sum(abs(a - b) for a, b in zip(box, n.bounds))
        key = (distance, i not in stops)
        if distance <= limit and (best is None or key < best[0]):
            best = (key, i)
    return best[1] if best else None


def focused_label(nodes, rgb):
    """The spoken label of the node TalkBack has focused, or None when no ring matches a node."""
    i = match_ring(nodes, ring_box(rgb))
    return None if i is None else squash(audit.label(nodes, i))


def screenshot():
    import io
    import numpy
    from PIL import Image
    with Image.open(io.BytesIO(audit.adb("exec-out", "screencap", "-p"))) as image:
        return numpy.asarray(image.convert("RGB"), dtype=numpy.int16)


def compare(predicted, observed):
    """Differences between the predicted stops and the stops TalkBack really made, as readable lines.
    An empty list means the same labels in the same order."""
    if predicted == observed:
        return []
    lines = []
    for tag, a, b, c, d in difflib.SequenceMatcher(None, predicted, observed, autojunk=False).get_opcodes():
        if tag == "equal":
            continue
        lines.append(f"{tag}: predicted {predicted[a:b]} observed {observed[c:d]}")
    return lines


def talkback(on):
    services = audit.SERVICE + (":" + TALKBACK_SERVICE if on else "")
    audit.adb("shell", "settings", "put", "secure", "enabled_accessibility_services", services)
    audit.adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
    time.sleep(8 if on else 3)
    if not on:
        # Jusvoq's service rebinds after TalkBack leaves; the next dump needs it.
        for _ in range(10):
            try:
                audit.launch()
                audit.dump()
                return
            except RuntimeError:
                time.sleep(2)


def panel_point(x, y, rotation):
    """Screen fractions as seen by the user mapped to the touch panel, which keeps its portrait axes.
    Rotation 1 turns the screen 90 degrees counterclockwise: the screen's top is the panel's right."""
    if rotation == 1:
        return 1 - y, x
    if rotation == 2:
        return 1 - x, 1 - y
    if rotation == 3:
        return y, 1 - x
    return x, y


def swipe_events(x0=.2, x1=.7, y=.75, steps=8, rotation=0):
    """One finger moving right on screen, as emulator console touch events. adb's `input swipe` is
    injected past the touch explorer, so TalkBack never sees it; these arrive like a real finger."""
    def at(fraction):
        return round(fraction * 32767)  # the virtio touch screen's axis range

    def position(x):
        px, py = panel_point(x, y, rotation)
        return [f"EV_ABS:ABS_MT_POSITION_X:{at(px)}", f"EV_ABS:ABS_MT_POSITION_Y:{at(py)}", sync]

    sync = "0:0:0"
    events = ["EV_ABS:ABS_MT_SLOT:0", f"EV_ABS:ABS_MT_TRACKING_ID:{int(time.time()) % 60000 + 1}",
              *position(x0)[:2], "EV_ABS:ABS_MT_PRESSURE:200", sync]
    for k in range(1, steps + 1):
        events += position(x0 + (x1 - x0) * k / steps)
    return events + ["EV_ABS:ABS_MT_PRESSURE:0", "EV_ABS:ABS_MT_TRACKING_ID:-1", sync]


ROTATION = 0


def swipe_next():
    """TalkBack's next item: one finger, left to right, in either language."""
    reply = audit.adb("emu", "event", "send", *swipe_events(rotation=ROTATION))
    if b"OK" not in reply:
        raise RuntimeError("Emulator console refused the touch events: " + repr(reply[:80]))


def one_cycle(labels, first):
    """TalkBack's focus can start anywhere (usually on the heading) and wraps after the last stop.
    Turn the labels seen from the start into one full pass that begins at [first], the predicted first stop."""
    if first in labels:
        k = labels.index(first)
        return labels[k:] + labels[:k]
    return labels


def walk(predicted):
    """Observed stops of the screen that is in front, plus where TalkBack put its first focus.
    Swipes until the focus returns to a stop it already made. A swipe that moves nothing is
    TalkBack's end of screen; the next one wraps to the first row still in view, which is not the
    top of a scrolled screen."""
    initial = focused_label(audit.parse(audit.dump()), screenshot())
    seen = [initial] if initial is not None else []
    bumps = misses = 0
    for _ in range(MAX_STOPS + 6):
        swipe_next()
        time.sleep(1)
        rgb = screenshot()
        label = focused_label(audit.parse(audit.dump()), rgb)
        if label is None:
            misses += 1
            if misses >= 3:
                break
            continue
        misses = 0
        if seen and label == seen[-1]:
            bumps += 1
            if bumps >= 3:
                break
            continue
        bumps = 0
        if label in seen:
            break
        seen.append(label)
    return one_cycle(seen, predicted[0] if predicted else None), initial


def report(config, lang, screen, predicted, observed, initial, found):
    print(f"{config} {lang} {screen}: predicted {len(predicted)} stops, TalkBack made {len(observed)}; first focus: {initial}", flush=True)
    print("  predicted:", " | ".join(predicted), flush=True)
    print("  observed: ", " | ".join(observed), flush=True)
    for line in compare(predicted, observed):
        print("  DIFF", line, flush=True)
        found.append((config, lang, screen, line))


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--lang", action="append", choices=("en", "ar"))
    parser.add_argument("--screen", action="append", choices=("setup", "call"))
    parser.add_argument("--config", action="append", choices=audit.CONFIGS)
    args = parser.parse_args(argv)
    screens = args.screen or ["setup", "call"]
    if audit.shell("getprop", "ro.hardware") != "ranchu":
        raise RuntimeError("Use a disposable emulator")
    qa = os.environ.get("JUSVOQ_QA_AVD", "Jusvoq_QA")
    if audit.adb("emu", "avd", "name").decode().splitlines()[:1] != [qa]:
        raise RuntimeError(f"Use the {qa} AVD")
    if TALKBACK not in audit.shell("pm", "list", "packages", TALKBACK):
        print("TalkBack: not available")
        return 0
    # Never let TalkBack ask for the microphone: a prompt would take the first gestures.
    audit.adb("shell", "pm", "grant", TALKBACK, "android.permission.POST_NOTIFICATIONS")
    audit.adb("shell", "pm", "set-permission-flags", TALKBACK, "android.permission.RECORD_AUDIO", "user-set", "user-fixed")
    audit.adb("shell", "pm", "grant", audit.PKG, "android.permission.RECORD_AUDIO")
    audit.ensure_service()
    mock, found = audit.Mock(), []
    stop = mock.serve()
    audit.adb("reverse", "tcp:8765", "tcp:28765")
    global ROTATION
    try:
        for config in args.config or ["default"]:
            audit.configure(audit.CONFIGS[config])
            ROTATION = audit.CONFIGS[config]["rotation"]
            for lang in args.lang or ["en", "ar"]:
                def run(screen):
                    predicted = predict_all()
                    talkback(True)
                    observed, initial = walk(predicted)
                    talkback(False)
                    to_top()
                    report(config, lang, screen, predicted, observed, initial, found)

                if "setup" in screens:
                    audit.launch()
                    audit.leave_settings()
                    audit.set_language(lang)
                    run("setup")
                if "call" in screens:
                    audit.launch()
                    audit.leave_settings()
                    audit.set_language(lang)
                    mock.mode, mock.lang = "call", lang
                    audit.launch(audit.FIXTURE)
                    audit.tap_text("Start call", "ابدأ المكالمة", wait=5, scroll=30)
                    audit.launch()
                    run("call")
                    audit.tap_text("End call", "إنهاء المكالمة", wait=2)
    finally:
        audit.adb("reverse", "--remove", "tcp:8765")
        audit.adb("shell", "settings", "put", "secure", "enabled_accessibility_services", audit.SERVICE)
        # A call left by a failed step would hide setup from restore().
        audit.launch()
        point = audit.find(audit.dump(), lambda s: s in ("End call", "إنهاء المكالمة"))
        if point:
            audit.adb("shell", "input", "tap", *map(str, point))
            time.sleep(2)
        audit.restore()
        stop()
    print(f"{len(found)} differences")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
