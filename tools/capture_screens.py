"""Save synthetic pictures of Jusvoq's screens for a visual review, on a disposable emulator.

    pip install websockets pillow
    python tools/capture_screens.py FOLDER [--look NAME ...] [--lang en|ar]

FOLDER must be outside the repository. Each run saves one picture per screen and one contact sheet:
setup, home, a call with web sources, the overlay with a reply, the question card and an error, in light
and dark, English and Arabic, at 100% and 200% text. Home and the call also at 320 dp width and in landscape.
Settings are left out, because the app blocks pictures of them.

Every word is synthetic, the model is a local mock server and no key is needed. Use the setup of
a11y_audit.py, with the SideTest build and Jusvoq in control mode. The text checks of a11y_audit.py run on each
screen, and their findings are printed. Look at the pictures as well: contrast is not checked here.
The display and language go back to the defaults afterwards.
"""
import argparse
import asyncio
import json
import pathlib
import shlex
import sys
import time

import a11y_audit as a

SIDE = "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"
SCREENS = ("setup", "home", "call", "overlay", "question", "error")
BASE = dict(font="1.0", compact=False, rotation=0, dark=False, motion="1")
LOOKS = {
    "light": BASE, "dark": dict(BASE, dark=True),
    "light-200": dict(BASE, font="2.0"), "dark-200": dict(BASE, font="2.0", dark=True),
    "compact": dict(BASE, compact=True), "landscape": dict(BASE, rotation=1),
}
ONLY = {"compact": ("home", "call"), "landscape": ("home", "call")}
REPLY = {"en": "The weekend looks warm and dry. Expect some wind on Sunday evening.",
         "ar": "الطقس دافئ وجاف نهاية الأسبوع، مع رياح خفيفة مساء الأحد."}
# The overlay needs other words: the same text twice does not show the caption again.
CAPTION = {"en": "I opened the store page. Which shop would you like to see?",
           "ar": "فتحت صفحة المتاجر. أي متجر تبغى تشوف؟"}
SOURCES = "https://weather.example.com/weekend https://news.example.org/forecast"


def wanted(look, langs):
    """The (look, language, screen) of every picture, in contact sheet order."""
    return [(name, lang, screen) for name in look for lang in langs for screen in ONLY.get(name, SCREENS)]


def outside(folder, repository=pathlib.Path(__file__).resolve().parent.parent):
    """Pictures never belong in the repository."""
    folder = pathlib.Path(folder).resolve()
    if folder == repository or repository in folder.parents:
        raise ValueError("Choose a folder outside the repository")
    return folder


def reply(text, sources=""):
    a.adb("shell", f"am broadcast -a app.jusvoq.android.ASK -p {a.PKG} --es reply {shlex.quote(text)} --es sources {shlex.quote(sources)}")
    time.sleep(1.2)


def ask(mock):
    """The model asks to press Delete, so Jusvoq asks the user first."""
    call = {"id": f"q{time.monotonic_ns()}", "name": "act", "args": {"lines": ['click @"Delete"']}}
    asyncio.run_coroutine_threadsafe(
        mock.ws.send(json.dumps({"toolCall": {"functionCalls": [call]}})), mock.loop).result(5)


def visit(lang, mock, screens, save):
    # A fresh process: the last error stays on the home screen until the next call.
    a.adb("shell", "am", "force-stop", a.PKG)
    a.ensure_service()
    a.launch()
    a.leave_settings()
    a.set_language(lang)
    if "setup" in screens:
        save("setup")
    a.launch(a.FIXTURE)
    if "home" in screens:
        save("home")
    mock.mode, mock.lang = "call", lang
    a.tap_text("Start call", "ابدأ المكالمة", wait=4, scroll=30)
    a.launch()
    reply(REPLY[lang], SOURCES)
    save("call")
    if "overlay" in screens:
        a.adb("shell", "am", "start", "-W", "--activity-clear-top", "--activity-single-top", "-n", SIDE)
        time.sleep(1.5)
        reply(CAPTION[lang])
        save("overlay")
        ask(mock)
        time.sleep(2.5)
        save("question")
        a.launch()
    a.tap_text("End call", "إنهاء المكالمة", wait=2, scroll=5)
    if "error" in screens:
        mock.mode = "error"
        a.launch(a.FIXTURE)
        a.tap_text("Start call", "ابدأ المكالمة", wait=4, scroll=30)
        a.launch()
        save("error")
    a.ensure_service()


def sheet(folder, pictures, width=210):
    """One row per look, English beside Arabic."""
    from PIL import Image, ImageDraw
    rows = {}
    for look, lang, screen in pictures:
        with Image.open(folder / f"{look}-{lang}-{screen}.png") as image:
            tall = image.height > image.width
            size = (width, width * image.height // image.width) if tall else (width * 2, width * 2 * image.height // image.width)
            rows.setdefault(look, []).append((f"{look} {lang} {screen}", image.convert("RGB").resize(size)))
    gap, title = 10, 18
    wide = max(sum(i.width + gap for _, i in row) for row in rows.values()) + gap
    high = sum(max(i.height for _, i in row) + title + gap for row in rows.values()) + gap
    page = Image.new("RGB", (wide, high), "#8a8f98")
    draw, y = ImageDraw.Draw(page), gap
    for row in rows.values():
        x = gap
        for name, image in row:
            draw.text((x, y), name, fill="white")
            page.paste(image, (x, y + title))
            x += image.width + gap
        y += max(i.height for _, i in row) + title + gap
    page.save(folder / "contact-sheet.png")


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=outside)
    parser.add_argument("--look", action="append", choices=LOOKS)
    parser.add_argument("--lang", choices=("en", "ar"))
    args = parser.parse_args(argv)
    if a.shell("getprop", "ro.hardware") != "ranchu":
        raise RuntimeError("Use a disposable emulator")
    looks, langs = args.look or list(LOOKS), [args.lang] if args.lang else ["en", "ar"]
    args.folder.mkdir(parents=True, exist_ok=True)
    a.adb("shell", "pm", "grant", a.PKG, "android.permission.RECORD_AUDIO")
    a.ensure_service()
    mock, done, findings = a.Mock(), [], 0
    stop = mock.serve()
    a.adb("reverse", "tcp:8765", "tcp:28765")
    try:
        for look in looks:
            a.configure(LOOKS[look])
            for lang in langs:
                def save(screen):
                    nonlocal findings
                    data = a.adb("exec-out", "screencap", "-p")
                    (args.folder / f"{look}-{lang}-{screen}.png").write_bytes(data)
                    done.append((look, lang, screen))
                    found = a.audit(a.dump(), a.density(), lang == "ar", (REPLY[lang], CAPTION[lang], a.USER_LINE[lang], a.AGENT_LINE[lang]))
                    for kind in ("text", "bidi", "language"):
                        for item in found[kind]:
                            findings += 1
                            print(look, lang, screen, kind, json.dumps(item, ensure_ascii=False), flush=True)
                visit(lang, mock, ONLY.get(look, SCREENS), save)
    finally:
        a.adb("reverse", "--remove", "tcp:8765")
        a.restore()
        stop()
    missing = set(wanted(looks, langs)) - set(done)
    sheet(args.folder, done)
    print(f"{len(done)} pictures, {len(missing)} missing, {findings} text findings")
    return 1 if missing or findings else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
