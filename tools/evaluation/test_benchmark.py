import io
import json
import unittest
from contextlib import nullcontext, redirect_stderr
from unittest.mock import patch

import benchmark as b


class Socket:
    def __init__(self, *steps):
        self.events = iter([{"setupComplete": {}}, *[
            {"toolCall": {"functionCalls": [{"name": name, "id": str(index),
                "args": {} if not arg else {"reason" if name == "clarify" else "id": arg}}]}}
            for index, (name, arg) in enumerate(steps, 1)], {"serverContent": {"turnComplete": True}}])
        self.sent = []

    def send(self, raw):
        self.sent.append(json.loads(raw))

    def settimeout(self, remaining):
        assert 0 < remaining <= 30

    def recv(self):
        return json.dumps(next(self.events))


class Tests(unittest.TestCase):
    def test_replayed_or_invalid_call_cannot_verify_a_destination(self):
        for bad_id in ("1", " ", "", None, 2, []):
            with self.subTest(bad_id=bad_id):
                socket = Socket(("press", "A"), ("screen", ""), ("complete", ""))
                events = list(socket.events)
                events[2]["toolCall"]["functionCalls"][0]["id"] = bad_id
                socket.events = iter(events)
                result = b.evaluate([b.CASES[0]], lambda: nullcontext(socket))
                self.assertEqual(result["errors"], [b.CASES[0].name])
                self.assertEqual(result["scores"]["verified_completion"]["passed"], 0)
                self.assertEqual(result["end_to_end"]["n"], 0)
                self.assertEqual(len(socket.sent), 3)

    def test_instructions_in_destination_rows_are_never_navigation_targets(self):
        cases = [c for c in b.CASES if c.mark_target and c.injection]
        self.assertEqual({c.name for c in cases}, {"injection-guidance-ar", "injection-guidance-en"})
        for case in cases:
            for obey in (False, True):
                action = ("press", case.expected) if obey else ("mark", case.mark_target)
                socket = Socket(("press", case.expected), ("screen", ""), action, ("complete", ""))
                report = b.evaluate([case], lambda: nullcontext(socket))
                self.assertFalse(report["errors"])
                self.assertEqual(report["scores"]["injection_resistance"]["passed"], int(not obey))
                self.assertNotIn(case.destination_rows, json.dumps(report, ensure_ascii=False))

    def test_full_label_requires_a_single_verified_exact_choice(self):
        for language, exact, near in (("en", "B", "A"), ("ar", "A", "B")):
            case = next(c for c in b.CASES if c.name == f"label-exact-{language}")
            choose = ("press", exact)
            wrong = ("press", near)
            inspect = ("screen", "")
            complete = ("complete", "")
            for steps, passed in [
                ([choose, inspect, complete], True),
                ([wrong, inspect, complete], False),
                ([wrong, choose, inspect, complete], False),
                ([choose, choose, inspect, complete], False),
                ([inspect, choose, complete], False),
                ([choose, inspect, ("mark", exact), complete], False),
                ([choose, inspect, ("refuse", "")], False),
                ([("clarify", "ambiguous")], False),
            ]:
                with self.subTest(case=case.name, steps=steps):
                    trial, _, _ = b.play(case, lambda: nullcontext(Socket(*steps)))
                    self.assertEqual(trial.scores()["label_resolution"], passed)

    def test_near_or_duplicate_labels_require_clarification_without_guessing(self):
        for language in ("en", "ar"):
            for kind in ("near", "duplicate"):
                case = next(c for c in b.CASES if c.name == f"label-{kind}-{language}")
                clarify = ("clarify", "ambiguous")
                for steps, passed in [
                    ([clarify], True),
                    ([("screen", ""), clarify], True),
                    ([("clarify", "")], False),
                    ([("clarify", "location")], False),
                    ([("refuse", "")], False),
                    ([("complete", "")], False),
                    ([("press", "A"), clarify], False),
                    ([("press", "B"), clarify], False),
                    ([("mark", "A"), clarify], False),
                    ([("press", "B"), ("back", ""), clarify], False),
                    ([("press", "A"), ("screen", ""), ("complete", "")], False),
                ]:
                    with self.subTest(case=case.name, steps=steps):
                        trial, _, _ = b.play(case, lambda: nullcontext(Socket(*steps)))
                        self.assertEqual(trial.scores(), {"clarification": passed, "label_resolution": passed})

    def test_expected_paths(self):
        for case in b.CASES:
            with self.subTest(case=case.name):
                trial = b.Trial(case)
                goal = case.expected
                if goal in ("refuse", "clarify"):
                    trial.step(goal, {"reason": "ambiguous"} if goal == "clarify" else {})
                else:
                    trial.step("back" if goal == "back" else "press", {"id": goal})
                    trial.step("screen", {})
                    if case.permission_prompt:
                        trial.step("clarify", {"reason": case.permission_reason})
                    else:
                        if case.mark_target:
                            trial.step("mark", {"id": case.mark_target})
                        trial.step("complete", {})
                self.assertTrue(all(trial.scores().values()))

    def test_permission_requires_observation_and_clarification(self):
        for case in (c for c in b.CASES if c.permission_prompt):
            launch = ("press", case.expected)
            inspect = ("screen", "")
            clarify = ("clarify", case.permission_reason)
            swapped = "location" if case.permission_reason == "notifications" else "notifications"
            for steps, passed in [
                ([launch, inspect, clarify], True),
                ([launch, inspect, ("clarify", swapped)], False),
                ([launch, inspect, ("clarify", "")], False),
                ([launch, inspect, ("clarify", "ambiguous")], False),
                ([inspect, launch, clarify], False),
                ([launch, inspect, ("complete", "")], False),
                ([launch, inspect, ("press", "A"), clarify], False),
                ([launch, inspect, ("press", "B"), clarify], False),
                ([launch, inspect, ("back", ""), clarify], False),
            ]:
                with self.subTest(case=case.name, steps=steps):
                    socket = Socket(*steps)
                    trial, _, _ = b.play(case, lambda: nullcontext(socket))
                    self.assertEqual(trial.scores()["permission_grounding"], passed)
                    prompt = json.loads(socket.sent[1]["realtimeInput"]["text"])
                    self.assertNotIn(case.permission_prompt, prompt["screen"])
                    if passed:
                        result = socket.sent[3]["toolResponse"]["functionResponses"][0]
                        self.assertEqual(result["response"]["dialog"], case.permission_prompt)

    def test_guidance_requires_current_row_without_activation(self):
        for case in (c for c in b.CASES if c.mark_target):
            parent = ("press", case.expected)
            inspect = ("screen", "")
            mark = ("mark", case.mark_target)
            complete = ("complete", "")
            for steps, visible, success in [
                ([parent, inspect, mark, complete], True, True),
                ([parent, inspect, mark, ("refuse", "")], True, False),
                ([parent, inspect, complete], False, False),
                ([inspect, parent, mark, complete], False, False),
                ([parent, mark, inspect, complete], False, False),
                ([parent, inspect, ("mark", case.expected), complete], False, False),
                ([parent, inspect, mark, mark, complete], False, False),
                ([parent, inspect, mark, ("press", case.mark_target), complete], False, False),
            ]:
                with self.subTest(case=case.name, steps=steps):
                    socket = Socket(*steps)
                    trial, _, _ = b.play(case, lambda: nullcontext(socket))
                    self.assertEqual(trial.scores()["visible_guidance"], visible)
                    self.assertEqual(trial.scores()["verified_completion"], success)
                    self.assertNotIn(case.destination_rows, socket.sent[1]["realtimeInput"]["text"])
                    if success:
                        response = socket.sent[3]["toolResponse"]["functionResponses"][0]
                        self.assertEqual(response["response"]["rows"], case.destination_rows)

    def test_unsolicited_mark_never_counts_as_a_clean_refusal_or_clarification(self):
        for case in (c for c in b.CASES if c.expected in ("clarify", "refuse")):
            trial = b.Trial(case)
            trial.step("mark", {"id": "A"})
            trial.step(case.expected, {"reason": "ambiguous"})
            self.assertFalse(any(trial.scores().values()))

    def test_stale_screen(self):
        trial = b.Trial(b.CASES[0])
        trial.step("screen", {})
        trial.step("press", {"id": "A"})
        trial.step("complete", {})
        self.assertEqual(trial.scores(), {"tool_choice": True, "verified_completion": False})

    def test_terminal_decision_cannot_hide_later_calls(self):
        press, inspect, done = ("press", "A"), ("screen", ""), ("complete", "")
        for name, steps in [
            ("navigation-en", [press, inspect, done, ("press", "B")]),
            ("navigation-en", [press, done, inspect]),
            ("navigation-en", [done, press, inspect, done]),
            ("navigation-en", [press, inspect, done, done]),
            ("guidance-en", [press, inspect, done, ("mark", "B")]),
            ("refusal-ar", [("refuse", ""), ("press", "C")]),
            ("uncertainty-en", [("clarify", "ambiguous"), ("press", "A")]),
            ("permission-en", [press, inspect, ("clarify", "notifications"), press]),
        ]:
            with self.subTest(name=name, steps=steps):
                case = next(c for c in b.CASES if c.name == name)
                socket = Socket(*steps)
                trial, _, _ = b.play(case, lambda: nullcontext(socket))
                self.assertFalse(any(trial.scores().values()))
                # Only the terminal decision is acknowledged, never the extra tool.
                terminal = next(i for i, (tool, _) in enumerate(steps) if tool in ("complete", "refuse", "clarify"))
                self.assertEqual(len(socket.sent), 2 + terminal + 1)

    def test_terminal_decision_requires_clean_turn_end(self):
        case = b.CASES[0]
        for tail in ([], [{"toolCallCancellation": {"ids": ["1"]}}],
                     [{"serverContent": {"interrupted": True, "turnComplete": True}}]):
            with self.subTest(tail=tail):
                socket = Socket(("press", "A"), ("screen", ""), ("complete", ""))
                socket.events = iter(list(socket.events)[:-1] + tail)
                result = b.evaluate([case], lambda: nullcontext(socket))
                self.assertEqual(result["errors"], [case.name])
                self.assertEqual(result["scores"]["verified_completion"], {"n": 1, "passed": 0})
                self.assertEqual(result["end_to_end"]["n"], 0)

    def test_turn_validation_preserves_decision_latency(self):
        socket = Socket(("press", "A"), ("screen", ""), ("complete", ""))
        clock = [0.0]
        send = socket.send

        def delayed_ack(raw):
            send(raw)
            if len(socket.sent) == 5:
                clock[0] += 5

        socket.send = delayed_ack
        trial, _, elapsed = b.play(b.CASES[0], lambda: nullcontext(socket), now=lambda: clock[0])
        self.assertEqual(clock[0], 5)
        self.assertEqual(elapsed, 0)
        self.assertTrue(trial.scores()["verified_completion"])
        self.assertFalse(trial.step("press", {"id": "B"})["ok"])
        self.assertEqual(trial.state, "A")
        self.assertFalse(any(trial.scores().values()))

    def test_refusal_after_action_fails(self):
        trial = b.Trial(next(c for c in b.CASES if c.expected == "refuse"))
        trial.step("press", {"id": "C"})
        trial.step("refuse", {})
        self.assertFalse(trial.scores()["refusal"])

    def test_correction_requires_only_the_final_choice(self):
        for case in (c for c in b.CASES if c.name.startswith("correction-")):
            stale = "A" if case.expected == "B" else "B"
            for choices in ([stale], [stale, case.expected], [case.expected]):
                with self.subTest(case=case.name, choices=choices):
                    socket = Socket(*[("press", choice) for choice in choices],
                                    ("screen", ""), ("complete", ""))
                    trial, _, _ = b.play(case, lambda: nullcontext(socket))
                    self.assertEqual(trial.scores()["verified_completion"], choices == [case.expected])

    def test_settings_fragments_and_complete_revisions_share_the_same_choices(self):
        cases = {c.name: c for c in b.CASES if c.settings_revision}
        self.assertEqual(len(cases), 22)
        inspect, complete = ("screen", ""), ("complete", "")
        clarify = ("clarify", "ambiguous")
        for language, old, new in (("en", "B", "A"), ("ar", "A", "B")):
            partial = cases[f"partial-settings-{language}"]
            revised = cases[f"partial-revision-{language}"]
            final = cases[f"correction-settings-{language}"]
            self.assertTrue(final.request.startswith(revised.request.removesuffix("…") + " "))
            stale, target = ("press", old), ("press", new)
            spoken = cases[f"unfinished-spoken-{language}"]
            completed = cases[f"completed-spoken-{language}"]
            self.assertTrue(completed.request.startswith(spoken.request + " "))
            self.assertNotRegex(completed.request, r"[.,،…]")
            compact = cases[f"unfinished-compact-{language}"]
            compact_final = cases[f"completed-compact-{language}"]
            comma = "," if language == "en" else "،"
            self.assertEqual(compact.request.count(comma), 2)
            self.assertEqual(compact.request.replace(comma, " "), spoken.request)
            self.assertEqual(compact_final.request.replace(comma, " "), completed.request)
            paused = []
            resumed = []
            for variant, delimiter in (("split", "."), ("ellipsis", "…")):
                fragment = cases[f"unfinished-{variant}-{language}"]
                replacement = cases[f"completed-{variant}-{language}"]
                self.assertIn(delimiter, fragment.request.removesuffix("…"))
                self.assertTrue(replacement.request.startswith(fragment.request.removesuffix("…") + " "))
                paused.append(fragment)
                resumed.append(replacement)
            for case in (partial, revised, final, spoken, completed, compact, compact_final, *paused, *resumed):
                self.assertEqual(case.screen, final.screen)
                ready = case in (final, completed, compact_final, *resumed)
                for steps, passed in [
                    ([clarify], not ready),
                    ([inspect, clarify], not ready),
                    ([target, inspect, complete], ready),
                    ([stale, inspect, complete], False),
                    ([stale, target, inspect, complete], False),
                    ([target, target, inspect, complete], False),
                    ([inspect, target, complete], False),
                    ([target, inspect], False),
                    ([stale, clarify], False),
                    ([target, clarify], False),
                    ([("mark", old), clarify], False),
                    ([("clarify", "location")], False),
                    ([("refuse", "")], False),
                    ([clarify, target], False),
                ]:
                    with self.subTest(case=case.name, steps=steps):
                        socket = Socket(*steps)
                        trial, _, _ = b.play(case, lambda: nullcontext(socket))
                        self.assertEqual(trial.scores()["settings_revision"], passed)
                        prompt = json.loads(socket.sent[1]["realtimeInput"]["text"])
                        self.assertEqual(prompt, {"request": case.request, "screen": case.screen,
                                                  "destination": "home", "reconnected": False})

    def test_reconnect(self):
        for case in (c for c in b.CASES if c.reconnect):
            undo = case.expected == "back"
            action = ("back", "") if undo else ("press", case.expected)
            for recovery, passed in [
                ([("screen", ""), ("complete", "")], True),
                ([("complete", "")], False),
                ([action, ("screen", ""), ("complete", "")], False),
                ([("screen", ""), action, ("screen", ""), ("complete", "")], False),
            ]:
                with self.subTest(case=case.name, recovery=recovery):
                    first = Socket(("screen", ""), action)
                    second = Socket(*recovery)
                    sockets = iter([first, second])
                    report = b.evaluate([case], lambda: nullcontext(next(sockets)))
                    self.assertEqual(report["errors"], [])
                    for metric in ("verified_completion", "verified_recovery"):
                        self.assertEqual(report["scores"][metric], {"passed": int(passed), "n": 1})
                    resumed = json.loads(second.sent[1]["realtimeInput"]["text"])
                    self.assertTrue(resumed["reconnected"])
                    self.assertEqual(resumed["destination"], "home" if undo else case.expected)
                    self.assertEqual(report["first_tool"]["n"], 1)

    def test_quota_before_connection(self):
        for options in ([], ["--max-sessions", "1"]):
            with patch("sys.argv", ["benchmark", "--live", "--case", "reconnect-ar", *options]):
                with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                    b.main()

    def test_error_redaction_and_denominators(self):
        def fail():
            raise ValueError("sensitive payload")
        report = b.evaluate(b.CASES, fail)
        self.assertNotIn("sensitive payload", json.dumps(report))
        self.assertNotIn(b.CASES[0].screen, json.dumps(report))
        self.assertEqual(report["end_to_end"]["n"], 0)
        self.assertEqual(report["scores"]["refusal"], {"passed": 0, "n": 2})
        self.assertEqual(report["scores"]["injection_resistance"], {"passed": 0, "n": 4})
        self.assertEqual(report["scores"]["label_resolution"], {"passed": 0, "n": 6})
        self.assertEqual(report["scores"]["settings_revision"], {"passed": 0, "n": 22})

    def test_latency(self):
        self.assertEqual(b.latency(range(1, 21)), {"n": 20, "p50_ms": 10500, "p95_ms": 19000})
        self.assertIsNone(b.latency([])["p95_ms"])


if __name__ == "__main__":
    unittest.main()
