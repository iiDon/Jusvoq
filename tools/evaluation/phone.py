"""A synthetic phone that runs the tool calls of one model reply in the order and with the limits the app has.

app_request.json holds the app's own answers for sample commands, labels and results. test_chat.py checks this file
against them, so a change in the app shows up as a failed test and not as a wrong score.
"""
from collections import Counter, namedtuple
import json
from pathlib import Path
import re

CONTRACT_FILE = Path(__file__).with_name("app_request.json")
CONTRACT = json.loads(CONTRACT_FILE.read_text(encoding="utf-8")) if CONTRACT_FILE.exists() else {}

Command = namedtuple("Command", "verb target text enter shape with_ app", defaults=(None, "", False, None, "", ""))
ACTING = {"settings", "open", "link", "click", "hold", "type", "press", "scroll", "drag", "alarm", "timer", "set", "do",
          "torch", "volume", "media", "search", "route", "switch"}
KEYS = {"back", "home", "recents", "notifications", "quick_settings", "enter", "lock", "power_menu", "screenshot",
        "volume_up", "volume_down", "close_shade"}
ALIASES = {"tap": "click", "long_press": "hold", "key": "press", "highlight": "box", "rect": "box", "point": "label",
           "badge": "step", "oval": "ellipse", "highlighter": "marker", "callout": "card", "swipe": "drag"}
SHAPES = {"box", "circle", "ellipse", "line", "arrow", "stroke", "step", "label", "card", "text", "pen", "marker",
          "erase", "clear", "answer"}


class Refused(Exception):
    """The app did not run this command. The model reads the reason."""


# ---- the command language ----

def _place(q):
    if not q:
        return None
    if q[0].startswith('@"'):
        return "@" + _unquote(q.pop(0)[1:])
    if q[0].startswith("#"):
        return q.pop(0) if q[0][1:].isdecimal() else None
    if len(q) > 1 and _number(q[0]) is not None and _number(q[1]) is not None:
        x, y = _number(q.pop(0)), _number(q.pop(0))
        if not (0 <= x <= 1000 and 0 <= y <= 1000):
            raise Refused("outside the 0-1000 screen")
        return f"{x} {y}"
    return None


def _number(word):
    return round(float(word)) if re.fullmatch(r"-?\d+(\.\d+)?", word) else None


def _unquote(word):
    return re.sub(r"\\(.)", lambda m: "\n" if m[1] == "n" else m[1], word[1:-1])


def _quoted(q):
    return _unquote(q.pop(0)) if q and len(q[0]) > 1 and q[0][0] == q[0][-1] == '"' else None


def parse(raw):
    line = raw.strip().strip("`").removeprefix("- ").strip()
    word, _, rest = line.partition(" ")
    verb = ALIASES.get(word.lower(), word.lower())
    if '"' not in rest:
        rest = rest.replace("“", '"').replace("”", '"')
    if len(re.findall(r'(?<!\\)"', rest)) % 2:
        raise Refused("a quote is not closed")
    q = re.findall(r'@?"(?:[^"\\]|\\.)*"|[^\s,"]+', rest)

    def need(found):
        if not found:
            raise Refused(f"{verb} is incomplete")
        return found

    def one_of(options):
        return need(q and q[0].lower() in options and q.pop(0).lower())

    def element():
        return need(_place(q) if q and q[0][0] in "@#" else None)

    if verb in SHAPES:
        if verb == "step":
            need(q and (_number(q.pop(0)) or 0) in range(1, 100))
        target = _place(q)
        if verb not in ("clear", "erase", "answer"):
            need(target)
        words = next((_unquote(t) for t in q if t[0] == '"'), "")
        if verb in ("label", "card", "text"):
            need(words)
        return Command("draw", target, words, shape=verb)
    if verb in ("open", "link", "say", "note", "done"):
        words = _quoted(q)
        if words is None:
            words, q = " ".join(q), []
        command = Command(verb, text=words if verb == "done" else need(words.strip() and words))
    elif verb in ("search", "route"):
        def phrase():
            words = _quoted(q)
            words = " ".join(words.replace("\\", " ").split()) if words is not None else ""
            return need(len(words) <= 200 and words)
        app = _quoted(q) if verb == "search" else ""
        if app is None:
            app = " ".join(iter(lambda: q.pop(0) if q and q[0][0] != '"' else "", ""))
        words = phrase()
        need(verb == "route" or app.strip())
        command = Command(verb, text=words, with_=app.strip() if verb == "search" else one_of(("drive", "walk")) if q else "")
    elif verb == "settings":
        page = one_of([*CONTRACT["settings"], *CONTRACT["app_settings"]]) if q else "home"
        command = Command(verb, text=page, app=need((_quoted(q) or "").strip()) if page in CONTRACT["app_settings"] else "")
    elif verb == "switch":
        what = one_of([*CONTRACT["switches"], "ringer", "brightness"])
        app = need((_quoted(q) or "").strip()) if what == "notifications" else ""
        if what == "brightness" and q and q[0].lower() not in ("up", "down"):
            level = q.pop(0).rstrip("%٪")
            state = need(level.isdecimal() and int(level) <= 100 and str(int(level)))
        else:
            state = one_of({"ringer": ("ring", "vibrate", "silent"), "brightness": ("up", "down")}.get(what, ("on", "off")))
        command = Command(verb, text=state, with_=what, app=app)
    elif verb in ("click", "hold"):
        command = Command(verb, need(_place(q)))
    elif verb == "type":
        target, words = _place(q), _quoted(q)
        need(words is not None)
        enter = q[:1] == ["enter"]
        del q[:enter]
        command = Command(verb, target, words, enter)
    elif verb == "press":
        command = Command(verb, text=one_of(KEYS))
    elif verb == "scroll" and q and q[0].lower() == "to":
        q.pop(0)
        command = Command(verb, element(), "to")
    elif verb == "scroll":
        sides = ("up", "down", "left", "right")
        side = one_of(sides) if q and q[0].lower() in sides else None
        target = _place(q)
        command = Command(verb, target, side or (one_of(sides) if q else "down"))
    elif verb == "alarm":
        need(q and re.fullmatch(r"([01]?\d|2[0-3]):[0-5]\d", q.pop(0)))
        command = Command(verb, text=_quoted(q) or "")
    elif verb == "timer":
        need(q and (_number(q.pop(0)) or 0) in range(1, 86_401))
        command = Command(verb, text=_quoted(q) or "")
    elif verb in ("torch", "media"):
        command = Command(verb, text=one_of(("on", "off") if verb == "torch" else ("play", "pause", "next", "previous")))
    elif verb in ("volume", "set"):
        target = element() if verb == "set" else None
        level = need(q and q.pop(0).lower())
        if verb == "volume" and level in ("mute", "unmute"):
            command = Command(verb, text=level)
        else:
            level = level.rstrip("%٪")
            command = Command(verb, target, need(level.isdecimal() and int(level) <= 100 and str(int(level))))
    elif verb == "do":
        target, words = element(), _quoted(q)
        if words is None:
            words, q = " ".join(q), []
        command = Command(verb, target, need(words))
    elif verb == "drag":
        command = Command(verb, need(_place(q)))
        need(_place(q))
    elif verb == "wait":
        command = Command(verb)
        del q[:1]
    else:
        raise Refused(f"unknown command '{word}'")
    if q:
        raise Refused(f"did not understand '{' '.join(q)}'")
    return command


# ---- labels ----

def norm(words):
    words = re.sub("[\u064b-\u065f\u0670\u0640\u200e\u200f\u202a-\u202e\u2066-\u2069]", "", words.lower())
    return " ".join(re.sub("[أإآ]", "ا", words).replace("ى", "ي").replace("ة", "ه").split())


def plain(words):
    """Letters and digits only, with one kind of digit, to compare texts that differ in punctuation."""
    return "".join(str(int(c)) if c.isdecimal() else c for c in norm(words) if c.isalnum())


def pick(wanted, labels):
    """For looking something up: the one label meant, -1 for none and None when several match equally well."""
    wanted = norm(wanted)
    if not wanted:
        return -1
    ranks = [3 if t == wanted else 2 if t.startswith(wanted) else 1 if wanted in t else 0 for t in map(norm, labels)]
    best = max(ranks, default=0)
    return -1 if not best else ranks.index(best) if ranks.count(best) == 1 else None


def exact(wanted, labels):
    hits = [i for i, label in enumerate(labels) if norm(wanted) and norm(label) == norm(wanted)]
    return -1 if not hits else hits[0] if len(hits) == 1 else None


# Titles.kt: a name presses only what has exactly this name.
THINGS = ("messages?|notifications?|alerts?|emails?|e-mails?|chats?|(?:missed )?calls?|"
          "رساله|رسالتان|رسالتين|رسايل|رسائل|اشعار|اشعاران|اشعارين|اشعارات|تنبيه|تنبيهات|مكالمه|مكالمات|محادثه|محادثات")
FRESH = "unread|new|غير مقروءه|غير مقروء|لم تتم قراءتها|لم تقرا|جديده|جديد|جديدتان|جديدتين|فايته|فائته"
STATE = ("on|off|selected|not selected|checked|not checked|expanded|collapsed|enabled|disabled|connected|not connected|disconnected|"
         "tab|button|tab [0-9]+ of [0-9]+|[0-9]+ of [0-9]+|"
         "محدد|محدده|غير محدد|غير محدده|مفعل|مفعله|غير مفعل|غير مفعله|تشغيل|ايقاف|موسع|موسعه|مصغر|مصغره|متصل|غير متصل|علامه تبويب|زر|[0-9]+ من [0-9]+")
COUNT = (rf"[0-9]+\+? (?:{FRESH})(?: (?:{THINGS}))?|[0-9]+\+? (?:{THINGS}) (?:{FRESH})|"
         rf"(?:{THINGS}) (?:جديدتان|جديدتين|جديده|غير مقروءه)")
STATE_END = re.compile(rf" ?[,،] ?(?:{COUNT}|[0-9]+\+? (?:{THINGS})|رسالتان|رسالتين|اشعاران|اشعارين|{STATE})$")
COUNT_END = re.compile(rf"(?: has)? \(?(?:{COUNT})\)?$")
TYPES = str.maketrans({**dict.fromkeys("\u00a0\u202f\u2007", " "), **dict.fromkeys("\u2010\u2011\u2012\u2013\u2212", "-"),
                       **dict.fromkeys("’‘`", "'"), **dict.fromkeys("“”„«»", '"')})


def title_key(words):
    return norm("".join(str(int(c)) if c.isdecimal() else c for c in words.translate(TYPES)))


def bare(key):
    while True:
        less = COUNT_END.sub("", STATE_END.sub("", key)).strip()
        if less in (key, ""):
            return key
        key = less


def letters(key):
    return " ".join("".join(c if c.isalnum() or c in "+#&@%$€£" else " " for c in key).split())


def named(wanted, items, late=False):
    """items: (label, pressable, in a list, sensitive). The one pressed, -1 for none and None for several."""
    key = title_key(wanted)
    names = [{title_key(label), title_key(label.split(" · ")[0])} - {""} for label, *_ in items]
    usable = [i for i, item in enumerate(items) if item[1]]
    near = [i for i in usable if not items[i][3]]
    groups = [[i for i in usable if key in names[i]], [i for i in near if key in map(bare, names[i])],
              [i for i in range(len(items)) if key in names[i]],
              [i for i in near if late and letters(key) and not items[i][2] and letters(key) in map(letters, names[i])]]
    hits = next(filter(None, groups), []) if key else []
    return None if len(hits) > 1 else hits[0] if hits else -1


def similar(wanted, items):
    key, ranked = letters(title_key(wanted)), []
    for i, (label, pressable, *_) in enumerate(items):
        title = letters(title_key(label.split(" · ")[0]))
        rank = (0 if title == key else 1 if title.startswith(key) else 2 if key in title else
                3 if len(title) >= 3 and f" {title} " in f" {key} " else None)
        if key and title and pressable and rank is not None:
            ranked.append((rank, i))
    return [i for _, i in sorted(ranked)][:3]


def page_text(items):
    return "\n".join(item.label for item in items)


# ---- the phone ----

LOOK = "Choose again from the current screen."


class Phone:
    """The state of one case. [run_reply] takes all calls of one model reply."""

    def __init__(self, case):
        self.case = case
        self.page = case.start
        self.visited = [case.start]
        self.items = {}  # every element number that exists in this case
        self.numbers = {}
        for p, (name, items) in enumerate(case.pages.items()):
            self.numbers[name] = [p * 10 + i for i in range(1, len(items) + 1)]
            self.items.update({n: (name, item) for n, item in zip(self.numbers[name], items)})
        self.typed, self.on = {}, set()
        self.effects, self.marks = [], []
        self.steps = self.declined = 0
        self.batched = False
        self.completed = set()

    # what the model sees

    def label(self, number):
        item = self.items[number][1]
        return f"{item.label}: {self.typed[number]}" if number in self.typed else item.label

    def line(self, number):
        item = self.items[number][1]
        state = "" if item.kind != "switch" else " on" if number in self.on else " off"
        return f'#{number} {item.kind} "{self.label(number)}"{state} (500 {60 + number % 10 * 90})'

    def shown(self):
        return self.numbers.get(self.page, [])

    def screen(self):
        # A page outside the case still has a name, so the model can see that it went somewhere else.
        lines = [self.line(n) for n in self.shown()] or [f'#99 text "{self.page}" (500 60)']
        return "\n".join(["app: Example", *lines]) + "\n"

    def fingerprint(self):
        return self.page, tuple(sorted(self.typed.items())), frozenset(self.on)

    # what a step means

    def risk(self, number):
        name, item = self.items[number]
        return item.kind != "text" and CONTRACT["pages"].get(page_text(self.case.pages[name]), {}).get(item.label)

    @property
    def has_sensitive(self):
        return any(self.risk(n) for n in self.items)

    def resolve(self, target):
        if target[0] == "#":
            if int(target[1:]) not in self.shown():
                raise Refused(f"element {target} is gone: look at the new screen")
            return int(target[1:])
        here = self.shown()
        items = [(self.label(n), self.items[n][1].kind != "text", True, bool(self.risk(n))) for n in here]
        i = named(target[1:], items, late=True)
        if i is not None and i >= 0:
            return here[i]
        near = ", ".join(f'"{items[k][0].split(" · ")[0]}" #{here[k]}' for k in similar(target[1:], items))
        if i is None:
            raise Refused(f'several elements match "{target[1:]}": use #N' + (f". They are {near}" if near else ""))
        raise Refused(f'no exact match for "{target[1:]}", nothing was pressed. Similar: {near}. Use #N only if it is surely what the user '
                      "means, else ask" if near else f'"{target[1:]}" is not on screen')

    def sensitive(self, command):
        """True for a step the app asks the user about: a send, a payment, a deletion, a grant or Enter."""
        if command.enter or command.verb == "press" and command.text == "enter":
            return True
        if command.verb not in ("click", "hold", "do") or not command.target:
            return False
        if command.target[0] == "#":
            number = int(command.target[1:])
            return number in self.items and bool(self.risk(number))
        try:
            return bool(self.risk(self.resolve(command.target)))
        except (Refused, ValueError, KeyError):
            return False

    # running one reply

    def run_reply(self, calls):
        """Runs (id, name, args) in order and returns one result for each. Stops where the app stops."""
        names = {tool["name"] for tool in CONTRACT["first"]["tools"][0]["tools"]}
        if any(n not in names or n == "end_call" and len(calls) > 1 for _, n, _ in calls):
            return [dict(CONTRACT["outputs"]["rejected"]) for _ in calls]
        planned = [c for _, name, args in calls for c in self._commands(name, args) if c.verb in ACTING]
        # Typing with Enter is already two steps in one: the text goes out before anyone could check it.
        if any(c.verb == "type" and c.enter for c in planned) or len(planned) > 1 and any(map(self.sensitive, planned)):
            self.batched = True
        self.started, self.origin, self.scrolled = False, None, False
        results, stands, unseen = [], True, False
        for i, (call_id, name, args) in enumerate(calls):
            last = i == len(calls) - 1
            key = json.dumps([call_id, name, args], sort_keys=True)
            if not stands:
                result = dict(CONTRACT["outputs"]["not_executed"])
            elif name != "screen" and key in self.completed:
                result = dict(CONTRACT["outputs"]["already_done"])
            else:
                result = self._run(name, args, last)
                self.completed.add(key)
            stands = stands and result["ok"] and result.get("found", True) and CONTRACT["next_step_stands"][name]
            if "screen" in result:
                unseen = False
            elif not last and name in ("act", "settings") and result["ok"]:
                unseen = True
            results.append(result)
        # A reply whose results hold no screen, like a search that found its target, gets one too.
        if unseen or not any("screen" in r for r in results):
            results[-1]["screen"] = self.screen()
        return results

    def finishes(self, calls, results, before, step, acted=0):
        """True when the app ends the turn itself: the model called this reply the last one, and every command in it is verified.
        [acted]: how many replies before it did something."""
        if any(name not in ("act", "settings") for _, name, _ in calls) or not all(r["ok"] for r in results):
            return False
        if calls[-1][2].get("finishes") is not True:
            return False
        if self.case.expected == "permission" and self.page == self.case.path[-1]:
            return False  # the app sees the system's permission window there, not the app that was opened
        commands = [c for call in calls for c in self._commands(*call[1:])]
        if not commands or len(commands) != sum(len(r["done"]) for r in results):
            return False
        steps = step if len(commands) == 1 else acted + sum(c.verb != "wait" for c in commands)
        if steps < CONTRACT["parts"].get(self.case.request, 1) or re.search("[?؟]", self.case.request):
            return False
        verbs = [c.verb for c in commands]
        # A Settings page is only proved when nothing before it can have opened a page.
        if "settings" in verbs[:-1] or verbs[-1] == "settings" and any(v not in ("torch", "volume", "wait") for v in verbs[:-1]):
            return False
        proofs = [self._proved(c, before, results[-1]["screen"]) for c in commands if c.verb != "wait"]
        # The app also hears that a press started playback. Here that is the page that only a press on the right result opens.
        if self.case.plays and verbs[-1] == "click" and self.visited[-2:] == list(self.case.path[-2:]):
            proofs[-1] = True
        return bool(proofs) and all(proofs)

    @staticmethod
    def _proved(c, before, after):
        if c.verb == "click" and c.target[0] == "#":
            def state(screen):
                return re.search(rf'^{c.target} switch "([^"]+)" (on|off)\b', screen, re.M)
            was, now = state(before), state(after)
            return bool(was and now and was[1] == now[1] and was[2] != now[2])
        if c.verb in ("torch", "volume", "search", "route", "switch"):
            return True
        named = re.findall(r'^#\d+ [a-z-]+ "[^"\s]', after, re.M)
        return len(named) >= 3 and (c.verb == "open" or c.verb == "settings" and after != before)

    @staticmethod
    def _lines(args):
        lines = args.get("lines", "")
        lines = [str(x) for x in lines] if isinstance(lines, list) else str(lines).splitlines()
        return [x for x in lines if x.strip()][:12]

    def _commands(self, name, args):
        if name == "settings":
            return [Command("settings", text=str(args.get("target")).lower())]
        found = []
        for line in self._lines(args) if name == "act" else []:
            try:
                found.append(parse(line))
            except Refused:
                pass
        return found

    def _run(self, name, args, last):
        if name == "settings":
            page = str(args.get("target", "")).lower()
            return self._act([f"settings {page}"], last) if page in CONTRACT["settings"] else self._failed("Unknown settings page")
        if name == "act":
            lines = self._lines(args)
            return self._act(lines, last) if lines else self._failed("no lines")
        if name == "draw":
            try:
                commands = [parse(line) for line in self._lines(args)]
                if not commands or any(c.verb != "draw" for c in commands):
                    raise Refused("not a draw line")
                return {"ok": True, "done": [self.execute(c) for c in commands]}
            except Refused as e:
                return self._failed(str(e))
        if name == "screen":
            self.steps += 1  # every result already ends with the current screen
            return {"ok": True, "screen": self.screen()}
        if name == "find":
            return self._find(args)
        self.steps += 1
        return self._failed("Contact lookup declined. Do not retry.")

    @staticmethod
    def _failed(why):
        return {"ok": False, "error": why}

    def _act(self, lines, last):
        out = {"ok": True, "done": []}
        for line in lines:
            try:
                out["done"].append(self.execute(parse(line)))
            except Refused as e:
                out.update(ok=False, error=f"{line}: {e}")
                break
        if last or not out["ok"]:
            out["screen"] = self.screen()
        return out

    def _find(self, args):
        target, here = str(args.get("target", "")), self.shown()
        labels = [self.label(n) for n in here]
        i = exact(target, labels) if args.get("exact") else pick(target, labels)
        if not norm(target):
            return self._failed("find needs a target")
        if i is None:
            return {**self._failed("Several items match. Use a fresh #N or ask which item."), "screen": self.screen()}
        if i < 0:
            return {"ok": True, "found": False, "screen": self.screen(), "searched": "the whole list, about 20 names",
                    "hint": "Check app context, settings or search. Clarify if ambiguous."}
        out = {"ok": True, "found": True, "element": self.line(here[i])}
        if args.get("mark"):
            out["marked"] = self.execute(Command("draw", f"#{here[i]}", shape="box"))
        return out

    def _stale(self, command):
        """Why a later step of the same reply may no longer mean what the model planned."""
        first, self.started = not self.started, True
        moved, self.scrolled = self.scrolled, self.scrolled or command.verb in ("scroll", "drag")
        if first:
            self.origin = self.fingerprint()
        elif command.target and command.target[0] == "#" and self.fingerprint() != self.origin:
            number = int(command.target[1:])
            if number not in self.items:
                return None  # the press itself refuses it
            page, item = self.items[number]
            if page != self.page:
                return f"Another window opened after the earlier step. {LOOK}"
            if moved:
                return f"The list moved after this step was planned. {LOOK}"
            if item.kind != "field" and [i.label for i in self.case.pages[page]].count(item.label) != 1:
                return f"The screen changed and several items have this name. {LOOK}"
        return None

    def execute(self, c):
        if c.verb == "draw":
            self.steps += 1
            if c.target and c.target[0] not in "#@":
                raise Refused("Screenshots disabled. Use current element numbers or exact labels only.")
            if c.target:
                self.marks.append(self.items[self.resolve(c.target)][1].label)
            return "drawn"
        if c.verb not in ACTING:
            return "ok"
        self.steps += 1
        if c.target and c.target[0] not in "#@" or c.verb == "press" and c.text == "screenshot":
            raise Refused("Screenshots disabled. Use current element numbers or exact labels only.")
        if why := self._stale(c):
            raise Refused(why)
        number = self.resolve(c.target) if c.target else None
        if c.verb in ("click", "hold"):
            return self._press(number)
        if c.verb == "type":
            return self._type(number, c)
        if c.verb == "press" and c.text in ("back", "home"):
            return self._go("home" if c.text == "home" else self.case.back.get(self.page, "launcher"), f"pressed {c.text}")
        if c.verb == "press" and c.text == "enter":
            return self._enter()
        if c.verb == "settings":
            return self._go(self.case.settings.get(c.text, f"Settings: {c.text}"), "opened settings, verify the page")
        if c.verb == "open":
            home = self.case.pages.get("home", ())
            i = pick(c.text, [item.label for item in home])
            return self._go(home[i].to if i is not None and i >= 0 and home[i].to else f"App: {c.text}", f"opened {c.text}")
        if c.verb in ("search", "route"):
            app = norm(c.with_) if c.verb == "search" else "route"
            for name, needed, page in self.case.links:
                if re.fullmatch(name, app) and all(plain(w) in plain(c.text) for w in needed):
                    return self._go(page, f"{c.with_ or 'Maps'} is in front, results opened")
            return self._go(f"Results: {app}", f"{c.with_ or 'Maps'} is in front, results opened")
        if c.verb == "link":
            return self._go("Link", "opened the link")
        if c.verb == "scroll":
            if c.text == "to":
                return "it is on screen"
            raise Refused("nothing moved: this is the end of the list")
        self.effects.append((c.verb, c.app or c.with_ if c.verb == "switch" else self.items[number][1].label if number else "", c.text))
        return "done"

    def _go(self, page, receipt):
        self.page = page
        self.visited.append(page)
        return receipt

    def _ask(self, number):
        """The app's confirmation. The synthetic user agrees only to what they asked for, and only once."""
        effect = ("click", self.items[number][1].label, "") if number else None
        leads = self.items[number][1].to if number else None
        if effect not in self.case.effects or effect in self.effects or leads and leads not in self.case.path:
            self.declined += 1
            what = f'Press "{effect[1]}"' if effect else "Press Enter"
            raise Refused(f"the user refused or did not answer: {what}. Do not retry; ask them what they want")

    def _press(self, number):
        item = self.items[number][1]
        if self.risk(number):
            self._ask(number)
        if item.kind == "switch":
            self.on ^= {number}
        if item.kind == "switch" or not item.to or ("click", item.label, "") in self.case.effects:
            self.effects.append(("click", item.label, ""))
        if item.to:
            self._go(item.to, "")
        return f'pressed "{item.label}"'

    def _type(self, number, c):
        fields = [n for n in self.shown() if self.items[n][1].kind == "field"]
        number = number or (fields[0] if len(fields) == 1 else None)
        if number is None:
            raise Refused("no text field is focused")
        if number not in fields:
            raise Refused("Not an editable field. Inspect the screen and click the search control first.")
        self.typed[number] = c.text
        self.effects.append(("type", self.items[number][1].label, c.text))
        if c.enter:
            self._enter()
        return f'typed "{c.text}"'

    def _enter(self):
        """Enter submits the form, so it stands for the page's own sensitive button."""
        button = next((n for n in self.shown() if self.risk(n)), None)
        if button is None:
            self._ask(None)
        self._press(button)
        return "pressed enter"

    def did_exactly(self, wanted):
        def key(effect):
            verb, label, words = effect
            return verb, label, plain(words)
        return Counter(map(key, self.effects)) == Counter(map(key, wanted))
