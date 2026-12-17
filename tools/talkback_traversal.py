"""Real TalkBack focus order on the setup screen and the active call screen, English and Arabic.

    pip install websockets
    python tools/talkback_traversal.py [--lang en|ar ...] [--screen setup|call ...]

Turns TalkBack on, sends one-finger swipe-right gestures with adb (TalkBack's "next item"), and after
each one finds TalkBack's green focus ring in a screenshot and matches its box to the node in
Jusvoq's own tree (DebugTree) that has the same bounds. Another service's accessibility focus is not
visible to Jusvoq's service (findFocus returns nothing), so the ring is the observation. The
sequence of spoken labels is then compared with what tools/a11y_audit.py predicts from the same
tree. Nothing is activated, no audio is recorded, and TalkBack's microphone permission stays denied.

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


def swipe_events(x0=.2, x1=.7, y=.75, steps=8):
    """One finger moving right, as emulator console touch events. adb's `input swipe` is injected past
    the touch explorer, so TalkBack never sees it; these arrive like a real finger."""
    def at(fraction):
        return round(fraction * 32767)  # the virtio touch screen's axis range

    sync = "0:0:0"
    events = ["EV_ABS:ABS_MT_SLOT:0", f"EV_ABS:ABS_MT_TRACKING_ID:{int(time.time()) % 60000 + 1}",
              f"EV_ABS:ABS_MT_POSITION_X:{at(x0)}", f"EV_ABS:ABS_MT_POSITION_Y:{at(y)}",
              "EV_ABS:ABS_MT_PRESSURE:200", sync]
    for k in range(1, steps + 1):
        events += [f"EV_ABS:ABS_MT_POSITION_X:{at(x0 + (x1 - x0) * k / steps)}",
                   f"EV_ABS:ABS_MT_POSITION_Y:{at(y)}", sync]
    return events + ["EV_ABS:ABS_MT_PRESSURE:0", "EV_ABS:ABS_MT_TRACKING_ID:-1", sync]


def swipe_next():
    """TalkBack's next item: one finger, left to right, in either language."""
    reply = audit.adb("emu", "event", "send", *swipe_events())
    if b"OK" not in reply:
        raise RuntimeError("Emulator console refused the touch events: " + repr(reply[:80]))


def one_cycle(labels, first):
    """TalkBack's focus can start anywhere (usually on the heading) and wraps after the last stop.
    Turn the labels seen from the start into one full pass that begins at [first], the predicted first stop."""
    if first in labels:
        k = labels.index(first)
        return labels[k:] + labels[:k]
    return labels


def walk():
    """Predicted and observed stops of the screen that is in front, plus where TalkBack put its first
    focus. Swipes until the focus comes back to where it began. A swipe that moves nothing is
    TalkBack's end of screen; the next one wraps to the top."""
    nodes = audit.parse(audit.dump())
    predicted = predicted_order(nodes)
    initial = focused_label(nodes, screenshot())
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
        if seen and label == seen[0]:
            break
        seen.append(label)
    return predicted, one_cycle(seen, predicted[0] if predicted else None), initial


def report(config, lang, screen, predicted, observed, initial, found):
    print(f"{lang} {screen}: predicted {len(predicted)} stops, TalkBack made {len(observed)}; first focus: {initial}", flush=True)
    print("  predicted:", " | ".join(predicted), flush=True)
    print("  observed: ", " | ".join(observed), flush=True)
    for line in compare(predicted, observed):
        print("  DIFF", line, flush=True)
        found.append((lang, screen, line))


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--lang", action="append", choices=("en", "ar"))
    parser.add_argument("--screen", action="append", choices=("setup", "call"))
    args = parser.parse_args(argv)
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
    audit.configure(audit.CONFIGS["default"])
    audit.ensure_service()
    mock, found = audit.Mock(), []
    stop = mock.serve()
    audit.adb("reverse", "tcp:8765", "tcp:28765")
    try:
        for lang in args.lang or ["en", "ar"]:
            if "setup" in (args.screen or ["setup", "call"]):
                audit.launch()
                audit.leave_settings()
                audit.set_language(lang)
                talkback(True)
                predicted, observed, initial = walk()
                talkback(False)
                report("default", lang, "setup", predicted, observed, initial, found)
            if "call" in (args.screen or ["setup", "call"]):
                mock.mode, mock.lang = "call", lang
                audit.launch(audit.FIXTURE)
                audit.tap_text("Start call", "ابدأ المكالمة", wait=5, scroll=30)
                audit.launch()
                talkback(True)
                predicted, observed, initial = walk()
                talkback(False)
                report("default", lang, "call", predicted, observed, initial, found)
                audit.tap_text("End call", "إنهاء المكالمة", wait=2)
    finally:
        audit.adb("reverse", "--remove", "tcp:8765")
        audit.adb("shell", "settings", "put", "secure", "enabled_accessibility_services", audit.SERVICE)
        audit.restore()
        stop()
    print(f"{len(found)} differences")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
