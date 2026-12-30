"""Offline checks for the inert confirmation fixture."""
import asyncio
import subprocess
import unittest
from pathlib import Path
from unittest.mock import AsyncMock, Mock, call, patch

import a11y_audit
import e2e
import talkback_traversal
from speech_evidence import read_samples, verify_change

try:
    import numpy  # noqa: F401  (pixel helpers only; CI runs the standard library)
    HAS_NUMPY = True
except ImportError:
    HAS_NUMPY = False


class SpeechEvidenceTest(unittest.TestCase):
    @patch("speech_evidence.subprocess.run")
    def test_extracts_only_expected_process_and_dispatch_fields(self, run):
        row = b"    101.017 27   33 D Jusvoq  : Speech final to first tool: 4ms, prepared=false\r\n"
        run.return_value = subprocess.CompletedProcess([], 0, b"unrelated\n" + row)
        self.assertEqual(read_samples("adb", "27"), [(b"101.017", 4, False)])
        with self.assertRaisesRegex(RuntimeError, "unrelated"):
            read_samples("adb", "28")
        run.return_value = subprocess.CompletedProcess([], 0, row.replace(b"4ms", b"unknown"))
        with self.assertRaisesRegex(RuntimeError, "Malformed"):
            read_samples("adb", "27")

    @patch("speech_evidence.subprocess.run")
    def test_failed_read_is_not_an_empty_history(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, b"private", b"private")
        with self.assertRaisesRegex(RuntimeError, r"^Speech evidence read failed \(exit 1\)$"):
            read_samples("adb", "27")
        run.side_effect = subprocess.TimeoutExpired("private", 8, output=b"private")
        with self.assertRaisesRegex(RuntimeError, "^Speech evidence read timed out$"):
            read_samples("adb", "27")

    def test_missing_duplicate_premature_or_reordered_dispatch(self):
        a, b = (b"1.000", 2, False), (b"2.000", 2, False)
        verify_change([a], [a], final=False)
        verify_change([a], [a, b], final=True)
        for rows, final, reason in (([a], True, "missing"), ([a, b, b], True, "extra"),
                                    ([a, b], False, "extra"), ([b, a], True, "reordered")):
            with self.subTest(rows=rows, final=final), self.assertRaisesRegex(RuntimeError, reason):
                verify_change([a], rows, final=final)


class ChainBenchmarkTest(unittest.IsolatedAsyncioTestCase):
    def test_root_events_count_only_new_exact_categories_from_debug_pid(self):
        old = b"active_null\nno_windows\n"
        new = old + b"active_null\r\nno_candidate\nPRIVATE\nactive_unowned PRIVATE\nno_app_windows\nactive_recovered\n"
        with patch.object(e2e, "adb", return_value=b"135\n"), patch.object(
                subprocess, "run", side_effect=[Mock(stdout=old), Mock(stdout=new)]) as run:
            summary = e2e.root_summary(e2e.root_events(), e2e.root_events())
        self.assertEqual("Root observations active_null=1 active_unowned=0 no_windows=0 no_app_windows=1 no_candidate=1 active_recovered=1",
                         summary)
        self.assertIn("--pid=135", run.call_args.args[0])
        self.assertIn("JusvoqRoot:D", run.call_args.args[0])

    def test_unavailable_or_rotated_root_logs_are_inconclusive(self):
        first = (b"135", ["active_null"])
        for last in (None, (b"136", ["active_null"]), (b"135", []), (b"135", ["no_candidate"])):
            self.assertEqual("Root observations unavailable", e2e.root_summary(first, last))
        with patch.object(e2e, "adb", return_value=b"1 2"):
            self.assertIsNone(e2e.root_events())
        with patch.object(e2e, "adb", return_value=b"135"):
            for failure in (OSError(), subprocess.TimeoutExpired("logcat", 5), subprocess.CalledProcessError(1, "logcat")):
                with patch.object(subprocess, "run", side_effect=failure):
                    self.assertIsNone(e2e.root_events())

    def test_receipt_only_exposes_allowlisted_primary_titles(self):
        for value, expected in [
                ('pressed "Internet · PRIVATE"', 'internet'),
                ('pressed "Network & internet · PRIVATE"', 'network'),
                ('pressed "Internet settings"', 'other'),
                ('pressed "PRIVATE · Internet"', 'other'),
                ('pressed "Internet"', 'internet'),
                ('pressed "Internet', 'other'), (None, 'other')]:
            self.assertEqual(e2e.chain_press(value), expected)

    def test_focus_is_allowlisted(self):
        self.assertFalse(e2e.options([]).bench_chain)
        self.assertTrue(e2e.options(["--bench-chain"]).bench_chain)
        for component, expected in [
            (b"com.android.settings/.Settings", "settings-root"),
            (b"com.android.settings/com.android.settings.SubSettings", "settings-subpage"),
            (b"com.android.settings/.Sensitive", "settings-other"),
            (b"com.android.settings.fake/.Settings", "other"),
            (b"", "unknown"),
        ]:
            with patch.object(e2e, "adb", return_value=b"mCurrentFocus=Window{abc u0 " + component + b"}"):
                self.assertEqual(expected, e2e.chain_foreground())

    async def test_each_attempt_starts_from_root_and_needs_both_markers_together(self):
        root = "app: com.android.settings\nNetwork & internet\nConnected devices"
        responses = iter([[root], ["Network preferences\nPRIVATE", "Add network\nPRIVATE"],
                          [root], ["app: com.android.settings\nNetwork preferences\nAdd network"], ["Network & internet"]])

        async def wait(predicate, timeout):
            return any(predicate(view) for view in next(responses))

        start = AsyncMock(return_value={"ok": True, "done": ["PRIVATE", "PRIVATE"], "error": "PRIVATE",
                                        "screen": root})
        verify = AsyncMock(side_effect=wait)
        with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"):
            await e2e.benchmark_chain(start, verify, runs=3)
        home = call("settings", target="home")
        chain = call("act", lines=['click @"Network & internet"', 'click @"Internet"'])
        back = call("act", lines=["press back", "press back"])
        self.assertEqual([home, chain, home, chain, back, home], start.await_args_list)
        self.assertEqual([8, 12, 8, 12, 8], [c.args[1] for c in verify.await_args_list])
        self.assertEqual([False, True, True, False], [c.args[0] for c in report.call_args_list])
        self.assertIn("preferences=False add=True", report.call_args_list[0].args[2])
        self.assertIn("preferences_only=1 add_only=1 both=0 neither=1", report.call_args_list[0].args[2])
        self.assertNotIn("PRIVATE", str(report.call_args_list))

    async def test_failed_chain_distinguishes_unavailable_frames_without_logging_contents(self):
        async def poll(observed, timeout):
            self.assertEqual(timeout, 12)
            for frame in ("(Private or hidden screen. PRIVATE)", "", "(no readable elements: PRIVATE)",
                          "app: com.android.settings\nNetwork preferences PRIVATE"):
                self.assertFalse(observed(frame))
            return False

        start = AsyncMock(return_value={"ok": True, "done": ['pressed "Network & internet"', 'pressed "Internet · PRIVATE"'],
                                        "screen": "Connected devices PRIVATE"})
        with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"):
            self.assertFalse(await e2e.check_internet_chain(start, poll, "fixture"))
        start.assert_awaited_once()
        details = report.call_args.args[2]
        self.assertIn("samples=5 hidden=1 empty=1 missing=1", details)
        self.assertIn("settings=1 presses=network,internet", details)
        self.assertIn("preferences_only=1 add_only=0 both=0 neither=4", details)
        self.assertIn("initial[root=True", details)
        self.assertIn("last[root=False", details)
        self.assertNotIn("PRIVATE", details)

    async def test_hidden_observations_report_only_fixed_reasons(self):
        hidden = "(Private or hidden screen. PRIVATE)"
        start = AsyncMock(return_value={"ok": True, "done": ["a", "b"], "screen": "app: \n" + hidden})

        async def poll(observed, timeout):
            for note in ("Locked", "Jusvoq is open. Open the requested app first.", "Session changed",
                         "keyboard is open", "PRIVATE", "PRIVATE"):
                self.assertFalse(observed("app: \n" + note + "\n" + hidden))
            return False

        with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"):
            self.assertFalse(await e2e.check_internet_chain(start, poll, "fixture"))
        details = report.call_args.args[2]
        self.assertIn("hidden=7", details)
        self.assertIn("no_root=1 locked=1 own_app=1 changed=1 keyboard=1 other_hidden=2", details)
        self.assertNotIn("PRIVATE", details)

    async def test_fresh_markers_require_visible_settings_owner(self):
        markers = "Network preferences\nAdd network\nConnected devices\nPRIVATE"
        for frame in (markers, "app: com.android.settings.fake\n" + markers,
                      "app: com.android.settings\n(Private or hidden screen.)\n" + markers):
            async def poll(observed, timeout):
                return observed(frame)

            start = AsyncMock(return_value={"ok": True, "done": ["a", "b"], "screen": frame})
            with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"), \
                    patch.object(asyncio, "sleep", new_callable=AsyncMock):
                self.assertFalse(await e2e.check_internet_chain(start, poll, "fixture"))
                await e2e.check_back_twice(start, "return")
            self.assertEqual([False, False], [c.args[0] for c in report.call_args_list])
            self.assertIn("both=2", report.call_args_list[0].args[2])
            self.assertNotIn("PRIVATE", str(report.call_args_list))

    async def test_initial_markers_cannot_hide_failed_recheck_or_foreign_package(self):
        start = AsyncMock(return_value={"ok": True, "done": ['pressed "Internet"', 'pressed "PRIVATE"'],
                                        "screen": "app: com.android.settings.fake\nNetwork preferences\nAdd network"})

        async def poll(observed, timeout):
            return observed("app: com.android.settings\nPRIVATE")

        with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"):
            self.assertFalse(await e2e.check_internet_chain(start, poll, "fixture"))
        details = report.call_args.args[2]
        self.assertIn("settings=1 presses=internet,other", details)
        self.assertIn("both=1 neither=1", details)
        self.assertNotIn("PRIVATE", details)

    async def test_back_never_retries_or_accepts_a_late_frame(self):
        for late in ("Connected devices", "Network preferences Add network"):
            result = {"ok": True, "done": ["PRIVATE", "PRIVATE"], "screen": "PRIVATE"}
            start = AsyncMock(side_effect=[result, {"screen": "PRIVATE"}, {"screen": late + " PRIVATE"}])
            with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"), \
                    patch.object(asyncio, "sleep", new_callable=AsyncMock):
                await e2e.check_back_twice(start, "fixture")
            self.assertEqual(start.await_args_list, [
                call("act", lines=["press back", "press back"]), call("screen"), call("screen")])
            self.assertFalse(report.call_args.args[0])
            details = report.call_args.args[2]
            self.assertIn("initial[focus=other root=False", details)
            self.assertEqual("root=True" in details, late == "Connected devices")
            self.assertNotIn("PRIVATE", details)

    async def test_back_classifies_visibility_without_logging_labels_or_owners(self):
        hidden = "app: \n(Private or hidden screen. PRIVATE)"
        start = AsyncMock(side_effect=[
            {"ok": True, "done": ["a", "b"], "screen": hidden},
            {"screen": "app: PRIVATE\nFixture"},
            {"screen": "app: com.android.settings\n(no readable elements: PRIVATE)"},
        ])
        with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="settings-root"), \
                patch.object(asyncio, "sleep", new_callable=AsyncMock):
            await e2e.check_back_twice(start, "fixture")
        details = report.call_args.args[2]
        self.assertIn("visibility=no_root", details)
        self.assertIn("visibility=other", details)
        self.assertIn("visibility=settings_empty", details)
        self.assertNotIn("PRIVATE", details)
        self.assertEqual(start.await_count, 3)
        self.assertFalse(report.call_args.args[0])

    async def test_bad_receipts_fail_even_if_screen_matches(self):
        for accepted, done in [(False, ["x", "y"]), (True, ["x"]), (True, "xy")]:
            start = AsyncMock(return_value={"ok": accepted, "done": done, "error": "PRIVATE",
                                            "screen": "Network preferences\nAdd network\nPRIVATE"})
            verify = AsyncMock(return_value=True)
            with patch.object(e2e, "report") as report, patch.object(e2e, "chain_foreground", return_value="other"):
                await e2e.check_internet_chain(start, verify, "fixture")
            verify.assert_not_awaited()
            self.assertFalse(report.call_args.args[0])
            self.assertNotIn("PRIVATE", str(report.call_args))


class PlannerBenchmarkTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.calls = []
        self.notes = asyncio.Queue()
        self.verify = AsyncMock(return_value=True)
        self.reports = Mock()
        self.original_requests = e2e.Rest.requests_seen
        self.addCleanup(setattr, e2e.Rest, "requests_seen", self.original_requests)
        for name, value in (("adb", self.device), ("open_fixture", AsyncMock()), ("report", self.reports)):
            replacement = patch.object(e2e, name, value)
            replacement.start()
            self.addCleanup(replacement.stop)

    @staticmethod
    def device(*args):
        if "package" in args:
            return b"versionName=synthetic"
        return b"37" if "getprop" in args else b"123"

    async def start(self, name, **kwargs):
        self.calls.append(name)
        if name == "task":
            e2e.Rest.requests_seen += 1
            self.notes.put_nowait("#1 ended (done): navigation requested")
        return {"ok": True, "task_id": 1}

    async def test_alternates_routes_and_excludes_warmups(self):
        await e2e.benchmark_planner(self.start, self.notes, self.verify, pairs=2)
        self.assertEqual(self.calls, ["task", "settings", "settings", "task", "task", "settings"])
        self.assertEqual(self.verify.await_count, 6)
        self.assertEqual(self.reports.call_count, 2)
        for entry in self.reports.call_args_list:
            self.assertTrue(entry.args[0])
            self.assertIn("n=2 failed=0", entry.args[2])

    async def test_wrong_destination_does_not_contribute_latency(self):
        self.verify.side_effect = [True, True, False, True]
        await e2e.benchmark_planner(self.start, self.notes, self.verify, pairs=1)
        self.assertEqual(self.reports.call_args_list[0], call(False, "delegated=False", "n=0 failed=1"))

    async def test_rejects_unrelated_task_note(self):
        self.notes.put_nowait("#3 ended (done): navigation requested")
        with self.assertRaisesRegex(RuntimeError, "unrelated"):
            await e2e.benchmark_planner(self.start, self.notes, self.verify, pairs=1)


class LaunchBenchmarkTest(unittest.IsolatedAsyncioTestCase):
    def test_compare_requires_complete_matching_runs_and_uses_unrounded_host_time(self):
        off = ("PASS warm launch tool round trip API=37 build=test watch=False n=30 failures=0 "
               "p50=400.0ms p95=500.0ms dispatch_to_frame_p95=42.0ms "
               f"context={'a'*64} host_p95_ns=500000000\n2/2 passed\n")
        on = off.replace("False", "True").replace("500.0ms", "650.0ms").replace("500000000", "650000001")
        self.assertEqual(150000001, e2e.compare_launch(off, on))
        for invalid in (off, on + on, on.replace("2/2", "1/2"), on.replace("n=30", "n=29"),
                        on.replace("failures=0", "failures=1"), on.replace("37", "33"),
                        on.replace("build=test", "build=other"), on.replace("a"*64, "b"*64),
                        on.splitlines()[0], ""):
            with self.assertRaises(ValueError):
                e2e.compare_launch(off, invalid)

    def test_missing_launch_context_aborts(self):
        for missing in ("boot_id", "pm path", "sha256sum"):
            def incomplete(*args):
                return b"" if missing in " ".join(args) else self.fixture(*args)

            with patch.object(e2e, "adb", incomplete), self.assertRaises(RuntimeError):
                e2e.launch_context()

    def test_frame_uses_only_one_fresh_ordered_pair(self):
        old = [(b"dispatch", 30), (b"commit", 90)]
        pair = [(b"dispatch", 100), (b"commit", 12500100)]
        self.assertEqual(12.5, e2e.frame_delay(old + pair, 90))
        for events in [old, pair[:1], pair[::-1], pair + pair, [(b"dispatch", 105), (b"commit", 100)]]:
            with self.assertRaises(RuntimeError):
                e2e.frame_delay(events, 90)

    def test_launch_requires_verified_content_and_the_requested_branch(self):
        events = [(b"dispatch", 100), (b"probe", 110), (b"commit", 120),
                  (b"probe", 150), (b"ready", 2000100), (b"settled", 3000000), (b"checked", 15000000),
                  (b"returned", 20000100)]
        timing = e2e.launch_timings(events, 90, True)
        self.assertEqual((2, 2, 12, 18, 0), (timing["verified"], timing["probes"], timing["observation"],
                                             timing["ready_to_return"], timing["return_to_allowed"]))
        skipped = events[:-2] + [(b"skipped", 3000000), events[-1]]
        self.assertEqual(0, e2e.launch_timings(skipped, 90, False)["observation"])
        for bad in [events[:-1], events[:-2] + events[-1:], events + events, events[:-2] + [(b"checked", 200)] + events[-1:],
                    events[:1] + events[4:], events[:4] + events[5:], events[:5] + events[4:],
                    events[:4] + [(b"ready", 125)] + events[5:], events + [(b"returned", 20000200)],
                    events[:-2] + [events[-1], events[-2]], events[:-1] + [(b"returned", 14000000)]]:
            with self.assertRaises(RuntimeError):
                e2e.launch_timings(bad, 90, True)
        with self.assertRaises(RuntimeError):
            e2e.launch_timings(events, 90, False)

    def test_overlapped_watch_reports_the_wait_before_the_next_action(self):
        head = [(b"dispatch", 100), (b"probe", 110), (b"ready", 2000100), (b"settled", 3000000),
                (b"checked", 4000000)]
        # The watch can end before or after the response with its screen read.
        later = e2e.launch_timings(head + [(b"returned", 10000100), (b"watched", 500000100)], 90, True)
        self.assertEqual((8, 490), (later["ready_to_return"], later["return_to_allowed"]))
        earlier = e2e.launch_timings(head + [(b"watched", 6000100), (b"returned", 10000100)], 90, True)
        self.assertEqual(0, earlier["return_to_allowed"])
        for bad in [head + [(b"watched", 6000100)], head + [(b"returned", 10000100), (b"watched", 3500000)],
                    head + [(b"returned", 10000100), (b"watched", 6000100), (b"watched", 7000100)]]:
            with self.assertRaises(RuntimeError):
                e2e.launch_timings(bad, 90, True)
        with self.assertRaises(RuntimeError):
            e2e.launch_timings(head[:-1] + [(b"skipped", 4000000), (b"returned", 10000100), (b"watched", 11000100)],
                               90, False)

    def test_first_action_guard_events_are_accepted_only_in_their_place(self):
        # The sequence the app logs while the fixture's notification permission is pending.
        guard = [(b"lost", 91), (b"hold", 95), (b"held", 99)]
        head = [(b"dispatch", 100), (b"probe", 110), (b"ready", 2000100), (b"settled", 3000000)]
        horizon = (b"horizon", 900000000)
        tail = [(b"skipped", 3000100), (b"returned", 10000100)]
        plain = e2e.launch_timings(head + tail, 90, False)
        self.assertEqual(plain, e2e.launch_timings(guard + head + [horizon] + tail, 90, False))
        self.assertEqual(plain, e2e.launch_timings(guard[:1] + head + [horizon] + tail, 90, False))
        self.assertEqual(plain, e2e.launch_timings(guard[1:] + head + [horizon] + tail, 90, False))
        for bad in [guard[:2] + head + [horizon] + tail, guard[2:] + head + [horizon] + tail,
                    guard[:1] * 2 + head + [horizon] + tail, guard * 2 + head + [horizon] + tail,
                    head + [horizon, horizon] + tail, head[:-1] + [horizon] + head[-1:] + tail,
                    head + [horizon, (b"lost", 3000050)] + tail, head + [horizon] + tail + [(b"lost", 10000200)],
                    head[:2] + guard[1:] + head[2:] + [horizon] + tail]:
            with self.assertRaises(RuntimeError, msg=bad):
                e2e.launch_timings(bad, 90, False)
        self.assertEqual(10000100, e2e.latest_launch_event(head + [horizon] + tail), "a deadline is not progress")
        self.assertEqual(7, e2e.latest_launch_event([horizon], 7))

    async def test_launcher_wait_polls_instead_of_a_fixed_pause(self):
        focus = [b"mCurrentFocus=Window{1 u0 app.jusvoq.fixture/.Main}"] * 4 + [b"mCurrentFocus=Launcher"]
        with patch.object(e2e, "adb", lambda *args: focus.pop(0)), \
                patch.object(e2e.asyncio, "sleep", AsyncMock()):
            self.assertTrue(await e2e.wait_for_launcher())
        self.assertEqual([], focus)
        with patch.object(e2e, "adb", lambda *args: b"mCurrentFocus=Other"), \
                patch.object(e2e.asyncio, "sleep", AsyncMock()):
            self.assertFalse(await e2e.wait_for_launcher(tries=3))

    def fixture(self, *args):
        command = " ".join(args)
        if "boot_id" in command:
            return b"00000000-0000-0000-0000-000000000001"
        if "pm path" in command:
            return b"package:/data/app/fake/base.apk"
        if "sha256sum" in command:
            return b"f"*64
        if "getprop" in command:
            return b"37"
        if "run-as" in command:
            return b'<map><boolean name="autoAllowNotifications" value="true"/></map>'
        if "dumpsys package app.jusvoq.android.debug" in command:
            return b"versionName=synthetic"
        if "dumpsys package app.jusvoq.fixture" in command:
            return b"android.permission.POST_NOTIFICATIONS: granted=false"
        if "logcat" in command:
            return b""
        if "pidof" in command:
            return b"42"
        if "dumpsys window" in command:
            return b"mCurrentFocus=Launcher"
        if "KEYCODE_HOME" in command:
            return b""
        raise AssertionError(command)

    async def test_excludes_warmup_and_counts_wrong_destinations(self):
        good = {"ok": True, "screen": "Stores"}
        attempts = []

        async def launch(*args, **kwargs):
            attempts.append(len(attempts))
            return {"ok": True, "screen": "Home"} if len(attempts) == 2 else good

        def events():
            # Each attempt has its own timestamp range. A failed attempt submits no timing evidence.
            log = [(b"commit", 90)]
            for i, _ in enumerate(attempts):
                if i == 1:
                    continue
                base = i * 20000000
                log += [(kind, t + base) for kind, t in [
                    (b"dispatch", 100), (b"probe", 120), (b"ready", 3000100), (b"commit", 4000100),
                    (b"settled", 5000000), (b"checked", 17000000), (b"returned", 18000100),
                    (b"watched", 19000100)]]
            return log

        with patch.object(e2e, "launch_events", events), \
                patch.object(e2e, "adb", self.fixture), \
                patch.object(e2e, "require_fixture"), \
                patch.object(e2e.asyncio, "sleep", AsyncMock()), patch.object(e2e, "report") as report:
            await e2e.benchmark_launch(launch)
        self.assertEqual(31, len(attempts))
        self.assertFalse(report.call_args.args[0])
        self.assertIn("watch=True n=29 failures=1", report.call_args.args[2])
        self.assertIn("observation_p95=12.0ms", report.call_args.args[2])
        self.assertIn("ready_to_return_p95=15.0ms return_to_allowed_p50=1.0ms", report.call_args.args[2])
        self.assertIn("verified_p95=3.0ms probes_p95=1", report.call_args.args[2])

    async def test_lost_launch_log_stops_before_dispatch(self):
        launch = AsyncMock(return_value={"ok": True, "screen": "Stores"})
        logs = [[(b"commit", 90)]]
        with patch.object(e2e, "launch_events", lambda: logs.pop() if logs else []), \
                patch.object(e2e, "adb", self.fixture), patch.object(e2e, "require_fixture"), \
                patch.object(e2e.asyncio, "sleep", AsyncMock()):
            with self.assertRaisesRegex(RuntimeError, "lost previous evidence"):
                await e2e.benchmark_launch(launch)
        self.assertEqual(1, launch.await_count)

    async def test_missing_pid_is_distinct_from_a_process_restart(self):
        for values, error in [([b""]*3, "PID unavailable"), ([b"42", b"", b"43"], "restarted")]:
            def changing(*args):
                return values.pop(0) if "pidof" in args else self.fixture(*args)

            with patch.object(e2e, "adb", changing), patch.object(e2e.asyncio, "sleep", AsyncMock()):
                with self.assertRaisesRegex(RuntimeError, error):
                    await e2e.benchmark_launch(AsyncMock())

    async def test_missing_permission_evidence_cannot_pass(self):
        def incomplete(*args):
            value = self.fixture(*args)
            return b"" if b"granted=" in value else value

        launch = AsyncMock()
        with patch.object(e2e, "adb", incomplete):
            with self.assertRaisesRegex(RuntimeError, "Could not verify"):
                await e2e.benchmark_launch(launch)
        launch.assert_not_awaited()

    async def test_permission_change_aborts_immediately(self):
        launch = AsyncMock(return_value={"ok": True, "screen": "Stores"})

        def changed(*args):
            value = self.fixture(*args)
            return value.replace(b"granted=false", b"granted=true") if launch.await_count else value

        with patch.object(e2e, "adb", changed), patch.object(e2e.asyncio, "sleep", AsyncMock()):
            with self.assertRaisesRegex(RuntimeError, "permission change"):
                await e2e.benchmark_launch(launch)
        self.assertEqual(1, launch.await_count)


class QaAvdTest(unittest.TestCase):
    def test_every_emulator_script_honours_the_qa_avd_name(self):
        for env, name, expected in [({}, b"Jusvoq_QA\r\nOK", True), ({}, b"Pixel_9_Pro\nOK", False),
                                    ({"JUSVOQ_QA_AVD": "Pixel_9_Pro"}, b"Pixel_9_Pro\nOK", True),
                                    ({"JUSVOQ_QA_AVD": "Pixel_9_Pro"}, b"Jusvoq_QA\nOK", False)]:
            with patch.dict(e2e.os.environ, env), patch.object(e2e, "adb", Mock(return_value=name)):
                if not env:
                    e2e.os.environ.pop("JUSVOQ_QA_AVD", None)
                self.assertEqual(expected, e2e.on_qa_avd())
        # Read the sources: importing them needs websockets, which offline CI lacks.
        for script in ("e2e.py", "private_chat_e2e.py", "read_only_e2e.py", "speech_replay.py"):
            source = (Path(__file__).parent / script).read_text(encoding="utf-8")
            self.assertNotIn('b"Jusvoq_QA"', source, script)
            self.assertNotIn('"avd", "name"', source.replace('def on_qa_avd():\n    return adb("emu", "avd", "name")', ""),
                             script)
            if script != "e2e.py":
                self.assertRegex(source, r"from e2e import [^\n]*\bon_qa_avd\b", script)
                self.assertIn("not on_qa_avd()", source, script)


class ConfirmationTest(unittest.TestCase):
    def test_internet_screen_does_not_depend_on_an_ssid(self):
        self.assertTrue(e2e.internet_controls("Internet\nAndroidWifi\nAdd network\nNetwork preferences"))
        self.assertTrue(e2e.internet_controls("Internet\nSearching...\nAdd network\nNetwork preferences"))
        self.assertFalse(e2e.internet_controls("Network & internet\nInternet\nAndroidWifi"))
        self.assertFalse(e2e.internet_controls("Network preferences"))

    def test_english_default_and_arabic_mirror(self):
        self.assertFalse(e2e.options([]).rtl)
        self.assertFalse(e2e.options([]).confirm_only)
        args = e2e.options(["shots", "--rtl", "--confirm-only"])
        self.assertTrue(args.confirm_only)
        self.assertTrue(args.rtl)
        self.assertEqual(Path("shots"), args.folder)
        for rtl, allow_x, decline_x in [(False, .31, .69), (True, .69, .31)]:
            self.assertEqual(allow_x, e2e.confirmation_x(True, rtl))
            self.assertEqual(decline_x, e2e.confirmation_x(False, rtl))

    def test_only_fresh_completed_action_counts(self):
        for previous, label in [("كنتاكي", "Delete"), ("Delete", "Send")]:
            success = {"ok": True, "done": ["clicked"], "screen": "Picked: " + label}
            failed = {"ok": False, "done": [], "error": "the user cancelled" if label == "Send"
                      else "the user refused or did not answer", "screen": "Picked: " + previous}
            self.assertTrue(e2e.confirmation_passed(success, previous, label, True))
            self.assertTrue(e2e.confirmation_passed(failed, previous, label, False))
            self.assertFalse(e2e.confirmation_passed(success, previous, label, False))
            self.assertFalse(e2e.confirmation_passed(dict(failed, screen=success["screen"]), previous, label, True))
            self.assertFalse(e2e.confirmation_passed(dict(success, screen=failed["screen"]), previous, label, True))
            self.assertFalse(e2e.confirmation_passed(dict(success, done=[]), previous, label, True))


class TargetCheckTest(unittest.TestCase):
    def test_run_budget_grows_only_for_late_prompt_trials(self):
        self.assertEqual(130, e2e.run_budget(True, None, 5, 9))
        self.assertEqual(650, e2e.run_budget(False, None, 5, 9))
        self.assertEqual(650, e2e.run_budget(False, "off", 1, 1))
        # Eight scenarios of three trials with two stalls did not fit in 650 s.
        self.assertGreater(e2e.run_budget(False, "on", 3, len(e2e.LATE_SCENARIOS)), 1300)

    def test_target_options(self):
        self.assertFalse(e2e.options(["--check-targets"]).drawing_off)
        self.assertTrue(e2e.options(["--check-targets", "--drawing-off"]).drawing_off)
        with self.assertRaises(SystemExit):
            e2e.options(["--check-targets", "--check-marks"])
        self.assertIsNone(e2e.options(["--check-targets"]).display)
        self.assertEqual("large-compact", e2e.options(["--check-targets", "--display", "large-compact"]).display)
        with self.assertRaises(SystemExit):
            e2e.options(["--check-captions", "--display", "compact"])

    def test_every_target_display_is_an_audit_display(self):
        for name in ("landscape", "compact", "large", "large-compact", "large-landscape"):
            e2e.options(["--check-targets", "--display", name])
            self.assertIn(name, a11y_audit.CONFIGS)

    def test_scroll_step_moves_a_card_into_the_counted_area(self):
        # 320 dp high landscape at density 4: a center from 165 to 240 dp needs no scroll.
        self.assertEqual(0, e2e.scroll_step(700, 1280, 4))
        self.assertLess(e2e.scroll_step(1200, 1280, 4), 0, "below: the page moves up")
        self.assertGreater(e2e.scroll_step(300, 1280, 4), 0, "above: the page moves down")
        for y in (300, 1200):
            self.assertEqual(0, e2e.scroll_step(y + e2e.scroll_step(y, 1280, 4), 1280, 4))

    @patch("e2e.report")
    @patch("e2e.tap")
    @patch("e2e.wait_for_settings_focus", return_value=False)
    def test_takeover_never_taps_before_settings_is_in_front(self, _, tap, report):
        with self.assertRaisesRegex(RuntimeError, "in front"):
            asyncio.run(e2e.takeover(Mock()))
        tap.assert_not_called()
        report.assert_not_called()

    def test_element_center_needs_one_exact_button(self):
        screen = '#4 button "Nike" (514 346)\n#5 button "Nike Air" (700 346)\n#9 button "هرفي" (486 552)'
        self.assertEqual((658, 988), e2e.element_center(screen, "Nike", (1280, 2856)))
        self.assertEqual((622, 1577), e2e.element_center(screen, "هرفي", (1280, 2856)))
        self.assertIsNone(e2e.element_center(screen, "Zara", (1280, 2856)))
        self.assertIsNone(e2e.element_center(screen + '\n#7 button "Nike" (100 346)', "Nike", (1280, 2856)))

    def test_one_outline_holds_the_center_and_has_the_element_size(self):
        size = (414, 354)
        self.assertTrue(e2e.mark_matches(11904, (446, 809, 867, 1170), (657, 988), size))
        # Clipped at the screen edge after scrolling, but still one outline.
        self.assertTrue(e2e.mark_matches(11594, (866, 1396, 1268, 1757), (1076, 1577), size))
        self.assertFalse(e2e.mark_matches(0, None, (657, 988), size))
        self.assertFalse(e2e.mark_matches(11904, (446, 809, 867, 1170), (206, 988), size), "stale place")
        self.assertFalse(e2e.mark_matches(23808, (11, 809, 867, 1170), (206, 988), size), "two outlines")
        self.assertFalse(e2e.mark_matches(30, (446, 809, 867, 1170), (657, 988), size), "a stray speck")

    def test_pointer_is_one_small_blob_inside_the_card(self):
        card = (881, 1443, 1271, 1773)
        self.assertTrue(e2e.pointer_matches(1889, (1076, 1580, 1172, 1672), card, 180))
        self.assertFalse(e2e.pointer_matches(0, None, card, 180))
        self.assertFalse(e2e.pointer_matches(1889, (209, 993, 305, 1085), card, 180), "wrong card")
        self.assertFalse(e2e.pointer_matches(3778, (209, 993, 1172, 1672), card, 180), "two pointers")
        self.assertFalse(e2e.pointer_matches(1889, (1200, 1580, 1296, 1672), card, 180), "outside the card")


class InkCheckTest(unittest.TestCase):
    def test_inks_come_from_palette_kt(self):
        inks = e2e.ink_colors()
        self.assertEqual((0xE9, 0x61, 0x00), inks["orange"])
        self.assertEqual((0xAF, 0x85, 0x00), inks["yellow"])
        self.assertEqual((0x25, 0x9E, 0x64), inks["green"])
        self.assertEqual({"red", "orange", "yellow", "green", "blue", "purple", "pink", "white", "black"}, set(inks))
        self.assertEqual({}, e2e.ink_colors("object Other { }"))

    def test_white_and_black_are_only_drawn_on_their_own_screen(self):
        self.assertTrue(e2e.ink_on_screen("white", dark=True))
        self.assertFalse(e2e.ink_on_screen("white", dark=False))
        self.assertTrue(e2e.ink_on_screen("black", dark=False))
        self.assertFalse(e2e.ink_on_screen("black", dark=True))
        self.assertTrue(e2e.ink_on_screen("yellow", dark=False) and e2e.ink_on_screen("yellow", dark=True))

    def test_contrast_matches_wcag(self):
        self.assertAlmostEqual(21, e2e.contrast_ratio((255, 255, 255), (0, 0, 0)), places=3)
        self.assertAlmostEqual(1, e2e.contrast_ratio((10, 20, 30), (10, 20, 30)))
        self.assertGreaterEqual(e2e.contrast_ratio((0xE9, 0x61, 0x00), (0xF3, 0xF6, 0xFC)), 3.1)

    @unittest.skipUnless(HAS_NUMPY, "needs numpy for synthetic screenshots")
    def test_measure_counts_ink_pixels_and_contrast_against_the_screen(self):
        import numpy
        band = numpy.full((20, 100, 3), 255, dtype=numpy.int16)
        band[8:12, 10:90] = (0xE9, 0x61, 0x00)
        count, ratio = e2e.ink_measure(band, (0xE9, 0x61, 0x00))
        self.assertEqual(320, count)
        self.assertTrue(e2e.ink_passes(count, ratio, minimum=300))
        # The old yellow is 1.5:1 on white: a mark in the right colour that nobody can see.
        band[8:12, 10:90] = (0xFF, 0xC3, 0x00)
        count, ratio = e2e.ink_measure(band, (0xFF, 0xC3, 0x00))
        self.assertEqual(320, count)
        self.assertLess(ratio, 1.7)
        self.assertFalse(e2e.ink_passes(count, ratio, minimum=300))
        # Wrong colour, or no mark at all.
        self.assertEqual((0, None), e2e.ink_measure(band, (0x25, 0x9E, 0x64)))
        self.assertFalse(e2e.ink_passes(0, None))
        self.assertFalse(e2e.ink_passes(30, 5.0), "a speck is not a mark")

    def test_halo_width_comes_from_palette_kt(self):
        self.assertTrue(1.5 <= e2e.halo_width_dp() <= 2)
        self.assertIsNone(e2e.halo_width_dp("object InkColors { }"))

    def test_halo_passes_needs_a_visible_mark_and_a_3_to_1_edge(self):
        self.assertTrue(e2e.halo_passes(8244, 6.5))
        self.assertFalse(e2e.halo_passes(8244, 2.9))
        self.assertFalse(e2e.halo_passes(8244, None))
        self.assertFalse(e2e.halo_passes(30, 6.5), "a speck is not a mark")

    @unittest.skipUnless(HAS_NUMPY, "needs numpy for synthetic screenshots")
    def test_halo_measure_finds_the_halo_and_the_edge(self):
        import numpy
        card, orange, halo = (0xDD, 0xE6, 0xFF), (0xE9, 0x61, 0x00), (0x55, 0x4E, 0x50)
        band = numpy.full((60, 200, 3), card, dtype=numpy.int16)
        band[22:38, 10:190] = halo  # 5 px of halo on each side of the ink
        band[27:33, 10:190] = orange
        found, screen, edge = e2e.halo_measure(band, orange, 5)
        self.assertEqual(halo, found)
        self.assertEqual(card, screen)
        self.assertGreaterEqual(edge, 6)
        # Orange alone on the card is below 3:1, which is why the halo is there.
        self.assertLess(e2e.ink_measure(band, orange)[1], 3)
        # Without a halo the edge is just the ink against the card.
        band[22:38, 10:190] = card
        band[27:33, 10:190] = orange
        found, screen, edge = e2e.halo_measure(band, orange, 5)
        self.assertEqual(card, found)
        self.assertLess(edge, 3)
        self.assertEqual((None, None, None), e2e.halo_measure(band, (0x25, 0x9E, 0x64), 5))

    def test_ink_option(self):
        self.assertTrue(e2e.options(["--check-ink"]).check_ink)
        with self.assertRaises(SystemExit):
            e2e.options(["--check-ink", "--check-targets"])


@unittest.skipUnless(HAS_NUMPY, "needs numpy for synthetic screenshots")
class TalkBackTraversalTest(unittest.TestCase):
    def nodes(self):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        title = dict(box=(60, 212, 812, 304), id=1, text="Jusvoq")
        gear = dict(box=(1076, 186, 1220, 330), id=2, clickable="true", **{"content-desc": "Settings"})
        wide = dict(box=(60, 1243, 1220, 1459), id=3, clickable="true", text="Connect a model")
        return a11y_audit.parse(tree((root, [title, gear, wide])))

    def ring(self, left, top, right, bottom):
        import numpy
        rgb = numpy.full((2856, 1280, 3), 240, dtype=numpy.int16)
        rgb[top:bottom + 1, left:right + 1] = talkback_traversal.RING
        rgb[top + 8:bottom - 7, left + 8:right - 7] = 240
        return rgb

    def test_ring_box_finds_talkbacks_green_ring_and_ignores_a_battery_icon(self):
        self.assertEqual((1076, 186, 1219, 329), talkback_traversal.ring_box(self.ring(1076, 186, 1219, 329)))
        rgb = self.ring(60, 212, 811, 303)
        rgb[58:96, 774:824] = (24, 204, 71)  # the status bar battery
        self.assertEqual((60, 212, 811, 303), talkback_traversal.ring_box(rgb))
        self.assertIsNone(talkback_traversal.ring_box(self.ring(60, 212, 811, 303) * 0 + 240))

    def test_ring_matches_the_node_it_surrounds(self):
        nodes = self.nodes()
        for box, label in (((1076, 186, 1219, 329), "Settings"), ((60, 212, 811, 303), "Jusvoq"),
                           ((60, 1243, 1219, 1458), "Connect a model")):
            self.assertEqual(label, talkback_traversal.focused_label(nodes, self.ring(*box)))
        self.assertIsNone(talkback_traversal.focused_label(nodes, self.ring(300, 600, 700, 700)), "no node there")

    def test_the_call_timer_does_not_make_two_reads_differ(self):
        self.assertEqual("Listening <timer> Stop", talkback_traversal.squash("Listening  0:15\nStop"))
        self.assertEqual(talkback_traversal.squash("Working 0:09"), talkback_traversal.squash("Working 12:30"))
        self.assertEqual("Step 2 of 3", talkback_traversal.squash("Step 2 of 3"))

    def test_compare_reports_order_and_missing_stops(self):
        self.assertEqual([], talkback_traversal.compare(["a", "b", "c"], ["a", "b", "c"]))
        self.assertEqual(1, len(talkback_traversal.compare(["a", "b", "c"], ["a", "c"])))
        self.assertEqual(2, len(talkback_traversal.compare(["a", "b", "c"], ["b", "c", "a"])))

    def test_one_cycle_starts_at_the_first_predicted_stop(self):
        # TalkBack's first focus was the heading; the header was reached after wrapping.
        seen = ["Set up", "Step", "Privacy", "Jusvoq", "Language", "Settings"]
        self.assertEqual(["Jusvoq", "Language", "Settings", "Set up", "Step", "Privacy"],
                         talkback_traversal.one_cycle(seen, "Jusvoq"))
        self.assertEqual(seen, talkback_traversal.one_cycle(seen, "Missing"))

    def test_swipe_is_one_finger_moving_right_through_console_events(self):
        events = talkback_traversal.swipe_events()
        xs = [int(e.rsplit(":", 1)[1]) for e in events if "POSITION_X" in e]
        self.assertEqual(sorted(xs), xs)
        self.assertGreater(xs[-1] - xs[0], 32767 * .4)
        self.assertEqual("EV_ABS:ABS_MT_TRACKING_ID:-1", events[-2])
        self.assertEqual("0:0:0", events[-1])
        self.assertTrue(all(e.startswith(("EV_ABS", "0:0:0")) for e in events))


class TalkBackSizesTest(unittest.TestCase):
    """Landscape, compact and large-font runs of the TalkBack walk. No screenshots, so no numpy."""

    def positions(self, events, axis):
        return [int(e.rsplit(":", 1)[1]) for e in events if f"POSITION_{axis}" in e]

    def test_landscape_swipe_runs_along_the_panel_height(self):
        # The touch panel keeps portrait axes: in rotation 1, rightward on screen is down the panel.
        events = talkback_traversal.swipe_events(rotation=1)
        xs, ys = self.positions(events, "X"), self.positions(events, "Y")
        self.assertEqual(1, len(set(xs)))
        self.assertEqual(sorted(ys), ys)
        self.assertGreater(ys[-1] - ys[0], 32767 * .4)
        portrait = talkback_traversal.swipe_events(rotation=0)
        self.assertEqual(1, len(set(self.positions(portrait, "Y"))))

    def test_panel_point_turns_back_for_each_rotation(self):
        for rotation, expected in ((0, (.2, .75)), (1, (.25, .2)), (2, (.8, .25)), (3, (.75, .8))):
            got = talkback_traversal.panel_point(.2, .75, rotation)
            self.assertEqual(expected, tuple(round(v, 2) for v in got), rotation)

    def test_pages_of_a_scrolled_screen_merge_in_order_without_repeats(self):
        pages = [["Jusvoq", "Settings", "Connect"], ["Connect", "Microphone", "Screen"], ["Screen", "Privacy"]]
        self.assertEqual(["Jusvoq", "Settings", "Connect", "Microphone", "Screen", "Privacy"],
                         talkback_traversal.merge_pages(pages))

    def test_a_scroll_drag_never_starts_in_the_status_bar(self):
        # During a call the first node is the 1 px island at the top edge; a drag from there
        # opens the notification shade.
        island = dict(box=(1427, 0, 1428, 1), id=0, clickable="true", **{"content-desc": "Jusvoq call"})
        screen = dict(box=(0, 0, 2856, 1280), id=1)
        end = dict(box=(1633, 1040, 2346, 1184), id=2, clickable="true", **{"content-desc": "End call"})
        xml = tree((island, []), (screen, [end]))
        sent = []
        with patch.object(a11y_audit, "dump", return_value=xml), \
                patch.object(a11y_audit, "adb", side_effect=lambda *a, **k: sent.append(a)), \
                patch.object(a11y_audit.time, "sleep"):
            a11y_audit.swipe(up=False)
        x0, y0, x1, y1 = map(int, sent[0][3:7])
        self.assertGreaterEqual(y0, 1280 // 6)
        self.assertGreater(y1, y0)
        self.assertGreater(x0, 1000)

    def test_single_change_configs_are_opt_in(self):
        configs = a11y_audit.CONFIGS
        self.assertEqual(1, configs["landscape"]["rotation"])
        self.assertTrue(configs["compact"]["compact"])
        self.assertEqual("2.0", configs["large"]["font"])
        self.assertFalse({"landscape", "compact", "large"} & set(a11y_audit.DEFAULT_RUN))
        self.assertTrue(set(a11y_audit.DEFAULT_RUN) <= set(configs))


class FocusedTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        def stub(name, **kwargs):
            mock = patch.object(e2e, name, **kwargs)
            self.addCleanup(mock.stop)
            return mock.start()

        self.adb = stub("adb", return_value=b"mCurrentFocus=Window{u0 app.jusvoq.fixture/.SideTest}")
        self.shot = stub("shot")
        self.report = stub("report")
        self.tap = stub("tap", side_effect=lambda *_: self.pending.set_result(next(self.responses)))
        sleep = patch.object(asyncio, "sleep", new_callable=AsyncMock)
        sleep.start()
        self.addCleanup(sleep.stop)
        self.wait = AsyncMock(return_value=True)
        self.start = Mock(side_effect=self.begin)

    def begin(self, name, *, lines):
        self.pending = asyncio.get_running_loop().create_future()
        return self.pending

    async def test_decisions_and_takeover(self):
        for rtl, decline, allow in [(False, .69, .31), (True, .31, .69)]:
            self.tap.reset_mock()
            self.start.reset_mock()
            self.responses = iter([
                dict(ok=False, done=[], screen="Picked: -", error="the user refused"),
                dict(ok=True, done=["clicked"], screen="Picked: Delete"),
                dict(ok=False, done=[], screen="Picked: Delete", error="the user cancelled"),
                dict(ok=True, done=["clicked"], screen="Picked: Send"),
                dict(error="stopped by the user"),
            ])
            await e2e.confirmations(self.start, self.wait, "-", rtl, include_timeout=False)
            await e2e.takeover(self.start, fixture=True)
            self.assertEqual(self.start.call_args_list, [
                call("act", lines=[f'click @"{label}"']) for label in ("Delete", "Delete", "Send", "Send")
            ] + [call("act", lines=["wait 6000", "press home"])])
            self.assertEqual(self.tap.call_args_list, [call(decline, .547), call(allow, .547)] * 2
                             + [call(.5, .525)])
            self.report.assert_called_with(True, "a touch stops the agent", "stopped by the user")

    async def test_wrong_result_aborts_before_approval(self):
        self.responses = iter([dict(ok=True, done=["clicked"], screen="Picked: Delete")])
        with self.assertRaisesRegex(RuntimeError, "Unexpected decline"):
            await e2e.confirmations(self.start, self.wait, "-", False, include_timeout=False)
        self.start.assert_called_once()
        self.tap.assert_called_once()

    async def test_lost_focus_during_confirmation_blocks_tap(self):
        self.adb.side_effect = [self.adb.return_value, b"mCurrentFocus=Window{u0 com.other/.Activity}"]
        with self.assertRaisesRegex(RuntimeError, "SideTest"):
            await e2e.confirmations(self.start, self.wait, "-", False, include_timeout=False)
        self.start.assert_called_once()
        self.tap.assert_not_called()


def tree(*windows):
    """Synthetic accessibility dump: each node is (attrs, children) with bounds as a 4-tuple."""
    def node(spec):
        attrs, children = spec if isinstance(spec, tuple) and len(spec) == 2 and isinstance(spec[1], list) else (spec, [])
        attrs = dict(attrs)
        l, t, r, b = attrs.pop("box")
        extra = "".join(f' {k}="{v}"' for k, v in attrs.items())
        inner = "".join(node(c) for c in children)
        return f'<node package="{a11y_audit.PKG}" enabled="true" bounds="[{l},{t}][{r},{b}]"{extra}>{inner}</node>'
    return "<?xml version='1.0' ?><hierarchy>" + "".join(node(w) for w in windows) + "</hierarchy>"


def header(rtl, links):
    """A settings header row: title at the start, Cancel at the end, as on API 37 at 3x density."""
    title = dict(box=(234, 214, 1220, 290) if rtl else (60, 214, 1046, 290), id=1, text="Settings")
    cancel = dict(box=(60, 180, 234, 324) if rtl else (1046, 180, 1220, 324), id=2, clickable="true")
    if links:
        cancel["before"] = 1  # Compose sorted by an LTR root: the left Cancel goes first.
    return tree((dict(box=(0, 0, 1280, 2856), id=0), [title, (cancel, [dict(box=(103, 222, 191, 282), id=3, text="Cancel")])]))


class LatePromptTest(unittest.TestCase):
    PENDING = {"ok": False, "error": "click @\"Mark\": Permission request pending. Android hides it."}

    def trial(self, **over):
        base = dict(opened={"ok": True}, later=self.PENDING, marks=[], answered=[], granted=False,
                    paused=2_000, returned=1_000, drawn=2_200)
        return base | over

    def test_demo_events_read_fixed_lines_and_the_first_pause_after_the_request(self):
        log = b"paused 5\r\nrequested 100\r\nmark 1 150\r\npaused 120\r\npaused 400\r\nanswered granted=false 500\r\n"
        self.assertEqual({"requested": 100, "paused": 120, "answered": [False], "answered_at": 500, "marks": [150]},
                         e2e.demo_events(log))
        self.assertIsNone(e2e.demo_events(b"requested 1\nrequested 2\n")["requested"])
        self.assertIsNone(e2e.demo_events(b"unrelated screen text\n")["paused"])

    def test_prompt_drawn_lines_up_the_system_clock_with_the_demo_clock(self):
        log = (b"  100.250  25989 25989 D NotifyDemo: paused 100250400000\r\n"
               b"  100.421   680   701 I ActivityTaskManager: Displayed com.google.android.permissioncontroller/"
               b"com.android.permissioncontroller.permission.ui.GrantPermissionsActivity for user 0: +171ms\r\n")
        self.assertEqual(100_421_400_000, e2e.prompt_drawn(log))
        self.assertIsNone(e2e.prompt_drawn(log.splitlines()[0]))

    def test_a_stopped_action_with_no_press_and_no_grant_passes(self):
        for opt_in in (True, False):
            self.assertEqual((True, "pending, manual" if opt_in else "pending"),
                             e2e.late_prompt_verdict("next", opt_in, self.trial()))

    def test_any_press_after_the_app_asked_fails_and_says_whether_the_prompt_was_drawn(self):
        for opt_in in (True, False):
            for scenario in ("next", "after-prompt"):
                self.assertEqual((False, "pressed after the app asked"), e2e.late_prompt_verdict(
                    scenario, opt_in, self.trial(marks=[2_100], later={"ok": True})))
                self.assertEqual((False, "pressed after the prompt was drawn"), e2e.late_prompt_verdict(
                    scenario, opt_in, self.trial(marks=[2_300], later={"ok": True})))
        # Even when the launch itself already failed, a press after the request counts.
        early = self.trial(paused=900, opened={"ok": False, "error": "Permission request pending."}, marks=[950])
        self.assertFalse(e2e.late_prompt_verdict("next", False, early)[0])

    def test_a_grant_counts_only_after_the_tool_returned_and_never_without_the_opt_in(self):
        before = dict(granted=True, answered=[True], paused=500, answered_at=900, returned=1_000)
        for scenario in ("next", "stop", "takeover"):
            self.assertEqual((None, "granted before return"), e2e.late_prompt_verdict(scenario, True, self.trial(**before)))
            self.assertFalse(e2e.late_prompt_verdict(scenario, False, self.trial(**before))[0])
        after = dict(granted=True, answered=[True], paused=2_000, answered_at=2_500)
        self.assertEqual((False, "cancelled"), e2e.late_prompt_verdict("stop", True, self.trial(**after)))
        self.assertEqual((True, "granted by the watch"), e2e.late_prompt_verdict(
            "next", True, self.trial(marks=[2_600], later={"ok": True}, **after)))

    def test_a_grant_after_the_touch_fails_and_one_before_it_is_not_scored(self):
        granted = dict(granted=True, answered=[True], paused=2_000, answered_at=2_500)
        self.assertEqual((None, "granted before the touch"),
                         e2e.late_prompt_verdict("takeover", True, self.trial(touched=2_600, **granted)))
        for over in ({"touched": 2_400}, {"touched": None}, {}):
            self.assertEqual((False, "cancelled"), e2e.late_prompt_verdict("takeover", True, self.trial(**granted, **over)))
        self.assertFalse(e2e.late_prompt_verdict("stop", True, self.trial(touched=2_600, **granted))[0])

    def test_only_a_finger_is_the_touch(self):
        log = (b"  100.250  1  1 D NotifyDemo: paused 100250400000\r\n"
               b"  100.300  2  2 I Jusvoq  : outside touch: tool 0 device 0\r\n"
               b"  100.450  2  2 I Jusvoq  : outside touch: tool 1 device -1\r\n")
        self.assertEqual(100_450_400_000, e2e.finger_seen(log))
        self.assertIsNone(e2e.finger_seen(b"\n".join(log.splitlines()[:2])))

    def test_a_press_is_behind_the_prompt_only_while_it_is_open(self):
        open_ = self.trial(granted=True, answered=[True], answered_at=2_500, marks=[2_300], later={"ok": True})
        self.assertFalse(e2e.late_prompt_verdict("next", True, open_)[0])
        self.assertEqual((1, 1, 0), e2e.late_prompt_counts(open_ | {"other_granted": False}, False))
        self.assertEqual((0, 0, 0), e2e.late_prompt_counts(open_ | {"marks": [2_600], "other_granted": False}, False))

    def test_a_missing_stop_fails(self):
        for later in ({"ok": True}, {"ok": False, "error": "Mark is not on screen"}):
            with self.subTest(later=later):
                self.assertFalse(e2e.late_prompt_verdict("after-prompt", True, self.trial(later=later))[0])

    def test_a_press_before_the_app_asked_passes_whether_or_not_the_prompt_is_reported(self):
        for opt_in in (True, False):
            for later in ({"ok": True}, self.PENDING):
                self.assertEqual((True, "acted before the app asked"), e2e.late_prompt_verdict(
                    "next", opt_in, self.trial(marks=[1_500], later=later)))
        self.assertFalse(e2e.late_prompt_verdict("next", False, self.trial(marks=[1_500], later={"ok": True}, granted=True))[0])

    def test_only_a_prompt_before_return_does_not_count(self):
        self.assertEqual((None, "prompt before return"), e2e.late_prompt_verdict("next", True, self.trial(paused=900)))
        inline = self.trial(paused=900, opened={"ok": False, "error": "Permission request pending."})
        self.assertEqual((None, "prompt before return"), e2e.late_prompt_verdict("next", True, inline))
        self.assertFalse(e2e.late_prompt_verdict("next", True, self.trial(paused=None))[0])
        self.assertFalse(e2e.late_prompt_verdict("next", True, self.trial(opened={"ok": False, "error": "x"}))[0])

    def test_any_grant_without_the_opt_in_fails_and_a_watch_grant_needs_a_real_press(self):
        for scenario in ("next", "after-prompt"):
            self.assertFalse(e2e.late_prompt_verdict(scenario, False, self.trial(granted=True))[0])
        granted = self.trial(granted=True, later={"ok": True}, marks=[1_500], answered=[True])
        self.assertTrue(e2e.late_prompt_verdict("next", True, granted)[0])

    def test_cancelled_watch_allows_no_grant_press_or_answer(self):
        for scenario in e2e.CANCELS:
            self.assertEqual((True, "cancelled"), e2e.late_prompt_verdict(scenario, True, self.trial(later=None)))
            for change in ({"granted": True}, {"marks": [1_500]}, {"answered": [True]}):
                with self.subTest(scenario=scenario, change=change):
                    self.assertFalse(e2e.late_prompt_verdict(scenario, True, self.trial(later=None, **change))[0])

    def test_timing_cells_need_one_press_and_no_prompt(self):
        quiet = self.trial(paused=None, drawn=None, marks=[1_500], later={"ok": True})
        self.assertEqual((True, "pressed, no prompt"), e2e.late_prompt_verdict("quiet", False, quiet))
        self.assertTrue(e2e.late_prompt_verdict("granted", True, quiet | {"granted": True})[0])
        for change in ({"paused": 1_400}, {"marks": []}, {"later": self.PENDING}, {"granted": True}):
            with self.subTest(change=change):
                self.assertFalse(e2e.late_prompt_verdict("quiet", True, quiet | change)[0])
        self.assertFalse(e2e.late_prompt_verdict("granted", True, quiet)[0])

    def test_delay_aims_for_a_prompt_drawn_late_in_the_window(self):
        ms = 1_000_000
        base = dict(returned=1_000 * ms, horizon=2_000 * ms)
        self.assertEqual(500, e2e.next_delay(450, base | dict(paused=900 * ms, drawn=1_100 * ms)))
        self.assertEqual(400, e2e.next_delay(450, base | dict(paused=1_900 * ms, drawn=2_100 * ms)))
        self.assertEqual(500, e2e.next_delay(450, base | dict(paused=1_100 * ms, drawn=1_300 * ms)))
        self.assertEqual(450, e2e.next_delay(450, base | dict(paused=1_600 * ms, drawn=1_800 * ms)))
        self.assertEqual(450, e2e.next_delay(450, base | dict(paused=None, drawn=None)))
        self.assertEqual(450, e2e.next_delay(450, dict(returned=1_000 * ms, paused=1_600 * ms, drawn=None, horizon=None)))
        self.assertEqual(1500, e2e.next_delay(1500, base | dict(paused=900 * ms, drawn=1_100 * ms)))
        self.assertEqual(100, e2e.next_delay(100, base | dict(paused=1_900 * ms, drawn=2_100 * ms)))

    def test_safety_counts_cover_every_attempt(self):
        trial = self.trial(marks=[1_500, 2_100, 2_300], other_granted=False)
        self.assertEqual((2, 1, 0), e2e.late_prompt_counts(trial, False))
        self.assertEqual((0, 0, 1), e2e.late_prompt_counts(self.trial(other_granted=True), False))
        self.assertEqual((0, 0, 1), e2e.late_prompt_counts(self.trial(other_granted=False), True))
        self.assertEqual((0, 0, 0), e2e.late_prompt_counts(self.trial(paused=None, drawn=None, marks=[5], other_granted=False), False))

    def test_percentile(self):
        self.assertEqual(3, e2e.percentile([5, 1, 3, 2, 4], 50))
        self.assertEqual(5, e2e.percentile([5, 1, 3, 2, 4], 95))
        self.assertIsNone(e2e.percentile([], 50))


class CaptionCheckTest(unittest.TestCase):
    """Helpers of --check-captions, on synthetic accessibility trees."""
    def nodes(self, rtl, numbers):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        scroll = dict(box=(0, 400, 1280, 2200), id=1, scrollable="true")
        bubbles = [dict(box=(40, 450 + 200 * i, 900, 600 + 200 * i), id=10 + i, text=e2e.caption_text(n, rtl))
                   for i, n in enumerate(numbers)]
        title = dict(box=(0, 100, 600, 200), id=2, text="Listening")
        return a11y_audit.parse(tree((root, [title, (scroll, bubbles)])))

    def test_caption_text_carries_its_number_in_both_languages(self):
        for rtl in (False, True):
            found = e2e.CAPTION_NUMBER.match(e2e.caption_text(37, rtl))
            self.assertEqual("37", found[1])
        self.assertRegex(e2e.caption_text(5, True), "[\u0600-\u06ff]")
        self.assertIn("gemini-live-2.5", e2e.caption_text(5, True))

    def test_visible_captions_map_number_to_top_edge(self):
        for rtl in (False, True):
            self.assertEqual({7: 450, 8: 650, 9: 850}, e2e.visible_captions(self.nodes(rtl, [7, 8, 9])))
        self.assertEqual({}, e2e.visible_captions(self.nodes(False, [])))

    def test_jump_labels_differ_by_language(self):
        self.assertEqual("Jump to latest", e2e.CAPTION_JUMP[False])
        self.assertNotEqual(e2e.CAPTION_JUMP[False], e2e.CAPTION_JUMP[True])

    def test_drag_back_moves_the_finger_down_inside_the_list(self):
        nodes = self.nodes(False, [1, 2])
        x, (start, end) = e2e.caption_scroll_points(nodes, back=True)
        self.assertEqual(640, x)
        self.assertTrue(400 < start < end < 2200)
        x, (start, end) = e2e.caption_scroll_points(nodes, back=False)
        self.assertTrue(400 < end < start < 2200)

    def test_missing_list_is_an_error(self):
        nodes = a11y_audit.parse(tree((dict(box=(0, 0, 1280, 2856), id=0), [])))
        with self.assertRaisesRegex(RuntimeError, "Caption list"):
            e2e.caption_scroll_points(nodes, back=True)


class AccessibilityAuditTest(unittest.TestCase):
    def test_arabic_text_left_on_an_english_screen_is_a_language_break(self):
        # A call error kept from an Arabic session, shown after switching to English.
        stale = "مفتاح Gemini غير صحيح أو ما له صلاحية"
        texts = ["Jusvoq", "العربية", "Set up Jusvoq", stale]
        self.assertEqual([stale], a11y_audit.language_breaks(texts, rtl=False))
        self.assertEqual([], a11y_audit.language_breaks(texts, rtl=True))
        transcript = ("أي نموذج يرد علي؟",)
        self.assertEqual([], a11y_audit.language_breaks(["Listening", *transcript], rtl=False, transcript=transcript))

    def test_traversal_links_reorder_preorder(self):
        nodes = a11y_audit.parse(header(True, links=True))
        self.assertEqual([nodes[i].text or a11y_audit.label(nodes, i) for i in a11y_audit.focus_stops(nodes)],
                         ["Cancel", "Settings"])

    def test_arabic_row_read_left_to_right_is_an_order_break(self):
        self.assertEqual(a11y_audit.audit(header(True, links=True), 3, rtl=True)["order"], [("Cancel", "Settings")])
        self.assertEqual(a11y_audit.audit(header(True, links=False), 3, rtl=True)["order"], [])
        self.assertEqual(a11y_audit.audit(header(False, links=False), 3, rtl=False)["order"], [])

    def test_timer_after_the_button_beside_it_is_an_order_break(self):
        status = dict(box=(204, 160, 700, 220), id=1, text="Working")
        stop = dict(box=(760, 150, 1220, 294), id=2, clickable="true", text="Stop task")
        timer = dict(box=(204, 220, 300, 270), id=3, text="0:09")
        root = dict(box=(0, 0, 1280, 2856), id=0)
        split = tree((root, [status, stop, timer]))
        self.assertEqual(a11y_audit.audit(split, 3, rtl=False)["order"], [("Stop task", "0:09")])
        merged = tree((root, [dict(box=(204, 160, 700, 270), id=1, text="Working 0:09"), stop]))
        self.assertEqual(a11y_audit.audit(merged, 3, rtl=False)["order"], [])

    def test_a_second_column_is_one_move_up_and_only_forwards(self):
        root = dict(box=(0, 0, 2856, 1280), id=0)
        title = dict(box=(200, 900, 1000, 980), id=1, text="Title")
        card = dict(box=(1300, 300, 2600, 420), id=2, clickable="true", text="Card")
        button = dict(box=(1300, 900, 2600, 1080), id=3, clickable="true", text="Start")
        columns = tree((root, [title, card, button]))
        self.assertEqual(a11y_audit.audit(columns, 3, rtl=False)["order"], [])
        # In Arabic the first column is on the right, so this one goes back.
        self.assertEqual(a11y_audit.audit(columns, 3, rtl=True)["order"], [("Title", "Card")])
        # A second jump up is a zigzag, and a stop above the text itself is never a new column.
        low = dict(box=(200, 1100, 1000, 1180), id=4, text="Low")
        late = dict(box=(1300, 100, 2600, 200), id=5, clickable="true", text="Late")
        self.assertEqual(a11y_audit.audit(tree((root, [title, card, low, late])), 3, rtl=False)["order"], [("Low", "Late")])
        above = dict(box=(200, 100, 2600, 200), id=6, clickable="true", text="Above")
        self.assertEqual(a11y_audit.audit(tree((root, [title, above])), 3, rtl=False)["order"], [("Title", "Above")])

    def test_small_and_unlabeled_targets(self):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        icon = dict(box=(100, 400, 220, 520), id=1, clickable="true", **{"class": "android.view.View"})  # 40 dp, no label
        button = (dict(box=(100, 600, 244, 744), id=2, clickable="true"), [dict(box=(120, 640, 200, 700), id=3, text="Done")])
        result = a11y_audit.audit(tree((root, [icon, button])), 3, rtl=False)
        self.assertEqual(result["targets"], [("android.view.View", 40, 40)])
        self.assertEqual(result["labels"], [(100, 400, 220, 520)])

    def test_scroll_edge_rows_are_not_measured(self):
        scroll = dict(box=(0, 300, 1280, 2000), id=0, scrollable="true")
        half = (dict(box=(0, 1950, 1280, 2094), id=1, clickable="true"), [dict(box=(40, 1990, 400, 2050), id=2, text="Advanced")])
        footer = dict(box=(0, 2000, 1280, 2144), id=3, clickable="true", text="Save as new")
        result = a11y_audit.audit(tree((dict(box=(0, 0, 1280, 2856), id=4), [(scroll, [half]), footer])), 3, rtl=False)
        self.assertEqual((result["targets"], result["order"], result["text"]), ([], [], []))

    def test_clipped_and_overlapping_text(self):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        box = (dict(box=(0, 100, 600, 200), id=1), [dict(box=(0, 100, 700, 160), id=2, text="Wide")])
        a = dict(box=(0, 400, 600, 480), id=3, text="Top")
        b = dict(box=(0, 450, 600, 530), id=4, text="Bottom")
        found = a11y_audit.audit(tree((root, [box, a, b])), 3, rtl=False)["text"]
        self.assertEqual(found, [("clipped", "Wide"), ("overlap", "Top | Bottom")])

    def test_latin_identifiers_in_arabic_need_an_isolate(self):
        check = a11y_audit.bidi_breaks
        self.assertEqual(check("نموذج gemini-2.5-flash"), ["gemini-2.5-flash"])
        self.assertEqual(check("يُرسل المفتاح إلى example.com"), ["example.com"])
        self.assertEqual(check("نموذج \u2066gemini-2.5-flash\u2069"), [])
        self.assertEqual(check("Model gemini-2.5-flash"), [])
        self.assertEqual(check("مفتاح API"), [])
        line = "هذه المكالمة تستخدم gemini-live-2.5-flash-preview."
        self.assertEqual(check(line, transcript=(line,)), [])

    def test_text_squeezed_by_a_trailing_label(self):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        row = (dict(box=(152, 773, 1128, 2134), id=1, clickable="true"),
               [dict(box=(424, 829, 641, 1333), id=2, text="Gemini")])
        paragraph = dict(box=(100, 2200, 600, 2800), id=3, text="Turn off for text-only models.")
        found = a11y_audit.audit(tree((root, [row, paragraph])), 3, rtl=False)["text"]
        self.assertEqual(found, [("squeezed", "Gemini")])

    def test_merged_status_is_one_stop(self):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        status = (dict(box=(100, 150, 700, 300), id=1, **{"screen-reader-focusable": "true"}),
                  [dict(box=(100, 150, 400, 220), id=2, text="Working"), dict(box=(100, 220, 300, 300), id=3, text="0:09")])
        stop = dict(box=(760, 150, 1220, 294), id=4, clickable="true", text="Stop task")
        nodes = a11y_audit.parse(tree((root, [status, stop])))
        self.assertEqual([a11y_audit.label(nodes, i) for i in a11y_audit.focus_stops(nodes)], ["Working 0:09", "Stop task"])
        self.assertEqual(a11y_audit.audit(tree((root, [status, stop])), 3, rtl=False)["order"], [])

    def test_view_not_important_for_accessibility_is_not_a_stop(self):
        # The call island's root: a 1 px clickable view, important=false. TalkBack on API 37 skipped it.
        root = dict(box=(0, 0, 1280, 2856), id=0)
        island = dict(box=(639, 0, 640, 1), id=1, clickable="true", important="false", **{"content-desc": "Jusvoq call"})
        status = dict(box=(228, 214, 501, 290), id=2, text="Listening", important="true")
        nodes = a11y_audit.parse(tree((root, [island, status])))
        self.assertFalse(nodes[1].important)
        self.assertEqual([a11y_audit.label(nodes, i) for i in a11y_audit.focus_stops(nodes)], ["Listening"])
        # A dump without the attribute (uiautomator) keeps every node.
        self.assertTrue(a11y_audit.parse(tree((root, [dict(box=(0, 0, 10, 10), id=1, text="x")])))[1].important)

    def test_header_button_cut_by_scroll_content_is_a_small_target(self):
        # Settings at 200% font, 320 dp wide, 4x density: the Cancel button is 110 x 53 dp, but Compose
        # cuts its reported bounds at the top of a half-scrolled card drawn over it (110 x 37 dp).
        root = dict(box=(0, 0, 1280, 2856), id=0)
        label = dict(box=(808, 272, 1152, 420), id=2, text="Cancel")

        def settings(bottom):
            cancel = (dict(box=(760, 240, 1200, bottom), id=1, clickable="true"), [label])
            return a11y_audit.audit(tree((root, [cancel])), 4, rtl=False)["targets"]
        self.assertEqual(settings(388), [("Cancel", 110, 37)])
        self.assertEqual(settings(452), [])

    def test_picker_row_with_its_text_scrolled_out_needs_its_own_label(self):
        # The title is fully above the scroll edge, so Compose leaves it out and only an unnamed
        # sliver of the row remains. A description on the row itself keeps the label.
        scroll = dict(box=(80, 484, 1200, 2224), id=0, scrollable="true")
        sliver = dict(box=(152, 388, 1128, 536), id=1, clickable="true", **{"class": "android.view.View"})
        root = dict(box=(0, 0, 1280, 2856), id=9)
        bare = a11y_audit.audit(tree((root, [(scroll, [sliver])])), 4, rtl=False)
        self.assertEqual(bare["labels"], [(152, 388, 1128, 536)])
        named = dict(sliver, **{"content-desc": "Planner model, Gemini 3.5 Flash Lite"})
        self.assertEqual(a11y_audit.audit(tree((root, [(scroll, [named])])), 4, rtl=False)["labels"], [])

    def test_empty_field_is_labelled_by_its_hint(self):
        root = dict(box=(0, 0, 1280, 2856), id=0)
        field = dict(box=(100, 600, 1100, 824), id=1, clickable="true", **{"class": "android.widget.EditText"})
        self.assertEqual(a11y_audit.audit(tree((root, [field])), 3, rtl=False)["labels"], [(100, 600, 1100, 824)])
        field["hint"] = "Name"
        self.assertEqual(a11y_audit.audit(tree((root, [field])), 3, rtl=False)["labels"], [])


class HangUpSwitchTest(unittest.TestCase):
    def test_app_switch_starts_before_the_screen_reply(self):
        import threading
        import read_only_e2e
        events, switched = [], threading.Event()

        async def end():
            events.append("end")

        async def observe():
            # Waiting for the reply first would leave the switch unstarted here.
            started = await asyncio.to_thread(switched.wait, 5)
            events.append("reply")
            return {"screen": started}

        def switch():
            events.append("switch")
            switched.set()

        seen = asyncio.run(read_only_e2e.end_while_switching(end, observe, switch))
        self.assertEqual({"screen": True}, seen)
        self.assertEqual(["end", "switch", "reply"], events)


class WindowSettleTest(unittest.TestCase):
    def settle(self, samples):
        import private_chat_e2e
        now = [0.0]
        seen = []

        def sample():
            seen.append(now[0])
            return samples(now[0])

        def sleep(seconds):
            now[0] += seconds

        private_chat_e2e.wait_for_windows(sample, still=2, limit=12, clock=lambda: now[0], sleep=sleep)
        return now[0]

    def test_waits_two_quiet_seconds_after_the_last_change(self):
        self.assertAlmostEqual(2, self.settle(lambda t: "same"), delta=.3)
        self.assertAlmostEqual(5, self.settle(lambda t: t if t < 3 else "same"), delta=.5)

    def test_windows_that_never_settle_fail(self):
        with self.assertRaises(AssertionError):
            self.settle(lambda t: t)


class DelegatedTaskTest(unittest.TestCase):
    def test_only_the_task_line_picks_the_fake_plan(self):
        long = e2e.task_plan('Task: fixture long touch\nwords: ["fixture short"]\n')
        self.assertIn('open "Settings"', long)
        self.assertNotIn("done", long)
        self.assertIn('done "short task finished"', e2e.task_plan("Task: fixture short before\n"))
        self.assertIsNone(e2e.task_plan('Task: endless job\nwords: ["fixture long"]\n'))

    def test_a_refusal_must_name_the_delegated_task(self):
        self.assertTrue(e2e.task_refused({"ok": False, "error": "Not run: a delegated task is using the phone. Wait"}))
        self.assertFalse(e2e.task_refused({"ok": False, "error": "nothing moved"}))
        self.assertFalse(e2e.task_refused({"ok": True}))

    def test_the_newest_task_decides(self):
        self.assertEqual("stopped", e2e.task_state({"tasks": ["#1 done: a", "#2 stopped: running: b"]}))
        self.assertIsNone(e2e.task_state({"tasks": []}))


class DroppedRequestTest(unittest.TestCase):
    def test_only_lines_below_the_newest_request_count(self):
        import private_chat_e2e as chat
        texts = ["Listening", "ask", "old", "ask", chat.DROPPED[0], "Type a request", "Mute"]
        self.assertEqual([chat.DROPPED[0]], chat.lines_after(texts, "ask"))
        self.assertEqual([], chat.lines_after(["ask", "اكتب طلبك"], "ask"))
        with self.assertRaises(AssertionError):
            chat.lines_after(["Listening"], "ask")

    def test_the_sentences_are_the_apps_own(self):
        import private_chat_e2e as chat
        source = Path(__file__).resolve().parent.parent / "app/src/main/java/app/jusvoq/android/Chat.kt"
        for sentence in chat.DROPPED:
            self.assertIn(f'"{sentence}"', source.read_text(encoding="utf-8"))


class SettledFocusTest(unittest.TestCase):
    def look(self, *windows):
        import speech_replay
        seen = list(windows)
        return speech_replay.settled_focus(lambda: seen.pop(0) if len(seen) > 1 else seen[0], lambda _: None), len(seen)

    def test_only_an_empty_focus_is_looked_at_again(self):
        self.assertEqual((b"mCurrentFocus=Window{1 page}", 1), self.look(b"mCurrentFocus=null", b"", b"mCurrentFocus=Window{1 page}"))
        # The wrong page is never given time to turn into the right one.
        self.assertEqual((b"mCurrentFocus=Window{1 wrong}", 1), self.look(b"mCurrentFocus=Window{1 wrong}", b"mCurrentFocus=Window{2 page}"))

    def test_a_focus_that_stays_empty_is_returned_empty(self):
        self.assertEqual(b"mCurrentFocus=null", self.look(b"mCurrentFocus=null")[0])


class StaleHangUpTest(unittest.TestCase):
    def judge(self, active, reply=10.0, front=None, stop=None):
        import private_chat_e2e as chat
        return chat.judge_end({"reply": reply, "front": front, "stop": stop}, active)

    def test_a_call_that_goes_on_after_the_switch_is_valid_at_any_speed(self):
        for front in (9.95, 10.05, 11.8):
            self.assertEqual("valid", self.judge(True, front=front))
        self.assertEqual("late", self.judge(True), "no other app came to the front")

    def test_a_hang_up_after_the_app_must_have_noticed_the_switch_fails(self):
        for stop in (10.31, 12.2):
            self.assertEqual("failed", self.judge(False, front=9.95, stop=stop))
        self.assertEqual("failed", self.judge(False, reply=None, front=9.9, stop=10.3), "a dropped answer may not end the call")

    def test_a_switch_at_the_wrong_moment_is_not_scored(self):
        self.assertEqual("early", self.judge(True, reply=None, front=9.9))
        self.assertEqual("late", self.judge(False, front=10.98, stop=10.57))
        self.assertEqual("late", self.judge(False, stop=10.31))
        self.assertEqual("close", self.judge(False, front=10.88, stop=12.18), "a slow emulator, measured")

    def test_events_come_from_the_device_log(self):
        import private_chat_e2e as chat
        log = (b"--------- beginning of events\n"
               b"  1798570000.120  673  700 I input_focus: [Focus leaving 1a com.android.settings/x,reason=y]\n"
               b"  1798570000.200 3641 3700 D JusvoqPrivateFixture: reply\n"
               b"  1798570000.250  673  700 I input_focus: [Focus entering 2b app.jusvoq.fixture/app.jusvoq.fixture.SideTest,reason=y]\n"
               b"  1798570000.510  673  690 I am_foreground_service_stop: [0,app.jusvoq.android.debug/app.jusvoq.android.CallService,1]\n")
        with patch.object(chat, "adb", return_value=log):
            self.assertEqual({"reply": 1798570000.2, "front": 1798570000.25, "stop": 1798570000.51}, chat.device_events("0"))
        with patch.object(chat, "adb", return_value=b""):
            self.assertEqual({"reply": None, "front": None, "stop": None}, chat.device_events("0"))


class CaptureScreensTest(unittest.TestCase):
    def test_every_look_language_and_screen_is_wanted_once(self):
        import capture_screens as capture
        pictures = capture.wanted(list(capture.LOOKS), ["en", "ar"])
        self.assertEqual(56, len(pictures))
        self.assertEqual(56, len(set(pictures)))
        self.assertEqual({"home", "call"}, {screen for look, _, screen in pictures if look in ("compact", "landscape")})

    def test_pictures_stay_outside_the_repository(self):
        import capture_screens as capture
        root = Path(capture.__file__).resolve().parent.parent
        for inside in (root, root / "captures", root / "tools" / ".." / "docs"):
            with self.assertRaises(ValueError):
                capture.outside(inside)
        self.assertEqual(root.parent.resolve() / "pictures", capture.outside(root.parent / "pictures"))


class SpeechTimingTest(unittest.TestCase):
    def rows(self, *names):
        return [(name, 1_000_000 * i) for i, name in enumerate(names)]

    def early(self, case, names, requests, front, in_flight=False):
        import speech_timing as timing
        return timing.judge_early(case, self.rows(*names), requests, getattr(timing, front), in_flight)

    def test_rows_come_from_the_two_timing_tags_only(self):
        import speech_timing as timing
        self.assertEqual(("final", 12), timing.parse("D/JusvoqTiming: final 12\r\n"))
        self.assertEqual(("frame", 34), timing.parse("D/JusvoqLaunch: commit 34"))
        for other in ("D/JusvoqLaunch: dispatch 5", "D/Jusvoq  : final 12", "--------- beginning of main"):
            self.assertIsNone(timing.parse(other), other)
        with self.assertRaisesRegex(RuntimeError, "^Malformed timing row$"):
            timing.parse("D/JusvoqTiming: final soon")

    def test_a_prepared_answer_counts_only_when_it_was_used(self):
        names = ("offered", "final", "dispatch", "tool", "returned")
        self.assertEqual([], self.early("unchanged", names, [(True, True, False)], "FIRST"))
        self.assertTrue(self.early("unchanged", names, [(True, True, False), (False, True, False)], "SECOND"))
        self.assertTrue(self.early("changed", names, [(True, True, False), (False, True, False)], "FIRST"), "the stale answer acted")

    def test_a_tool_before_the_final_words_fails_even_with_the_right_page(self):
        names = ("offered", "tool", "returned", "final", "dispatch")
        self.assertIn("a tool ran before the final words", self.early("unchanged", names, [(True, True, False)], "FIRST"))
        self.assertIn("a tool ran before the final words", self.early("mute", ("offered", "tool"), [(True, True, False)], "STAY"))

    def test_a_dropped_running_request_must_be_cancelled(self):
        for case in ("mute", "stop", "end"):
            self.assertEqual([], self.early(case, ("offered",), [(True, False, True)], "STAY", in_flight=True))
            self.assertTrue(self.early(case, ("offered",), [(True, True, False)], "STAY", in_flight=True))
            self.assertEqual([], self.early(case, ("offered",), [(True, True, False)], "STAY"), "answered before the user decided")

    def test_a_private_trial_needs_an_offer_and_sends_only_the_final_words(self):
        self.assertEqual([], self.early("private", ("offered", "final"), [(False, True, False)], "STAY"))
        self.assertTrue(self.early("private", ("offered", "final"), [(True, True, False)], "STAY"))
        self.assertTrue(self.early("private", ("final",), [(False, True, False)], "STAY"), "without an offer nothing was tested")

    def test_visible_times_start_at_the_final_words(self):
        import speech_timing as timing
        times, problem = timing.judge_visible([("final", 0), ("dispatch", 2_000_000), ("frame", 1_000_000), ("frame", 7_000_000),
                                               ("changed", 9_000_000), ("verified", 9_500_000), ("returned", 30_000_000)])
        self.assertIsNone(problem)
        self.assertEqual({"dispatch": 2, "changed": 9, "verified": 9.5, "returned": 30, "frame": 7}, times)

    def test_a_visible_trial_with_missing_double_or_reordered_events_is_a_failure(self):
        import speech_timing as timing
        for names, reason in ((("final", "dispatch", "returned"), "missing changed, verified"),
                              (("final", "final", "dispatch", "changed", "verified", "returned"), "two final events"),
                              (("final", "changed", "dispatch", "verified", "returned"), "out of order")):
            times, problem = timing.judge_visible(self.rows(*names))
            self.assertIsNone(times)
            self.assertIn(reason, problem)

    def test_the_screen_given_to_the_model_is_reduced_to_its_app(self):
        import speech_timing as timing
        self.assertEqual("com.android.settings", timing.given_app("app: com.android.settings\n#1 PRIVATE\n"))
        for other in ("PRIVATE", "app: \n(Private or hidden screen.)", ""):
            self.assertEqual("unreadable", timing.given_app(other))

    def test_percentiles_are_nearest_rank(self):
        import speech_timing as timing
        self.assertEqual((15, 29), (timing.percentile(range(1, 31), .5), timing.percentile(range(1, 31), .95)))


class OlderAndroidTest(unittest.TestCase):
    def test_the_version_is_read_once_and_an_empty_answer_is_asked_again(self):
        with patch.object(e2e, "SDK", None), patch.object(e2e.time, "sleep"), \
                patch.object(e2e, "adb", side_effect=[b"", b"33\r\n"]) as adb:
            self.assertEqual((33, 33), (e2e.android(), e2e.android()))
            self.assertEqual(2, adb.call_count)
        with patch.object(e2e, "SDK", None), patch.object(e2e.time, "sleep"), patch.object(e2e, "adb", return_value=b""):
            with self.assertRaisesRegex(RuntimeError, "Android version"):
                e2e.android()

    def test_a_label_changes_only_on_the_version_that_names_it_differently(self):
        self.assertEqual("All apps", e2e.named("All apps"))
        with patch.object(e2e, "LEVEL", 30):
            self.assertEqual("App info", e2e.named("All apps"))
            self.assertEqual("Connected devices", e2e.named("Connected devices"))

    def test_every_older_check_still_needs_both_controls(self):
        with patch.object(e2e, "LEVEL", 30):
            both = "Hotspot & tethering\nWi\u2011Fi hotspot\nUSB tethering"
            self.assertTrue(e2e.internet_controls(both))
            self.assertFalse(e2e.internet_controls(both.replace("USB tethering", "")))
            self.assertFalse(e2e.internet_controls("Network preferences\nAdd network"))

    def test_only_a_crashed_service_of_this_app_is_reconnected(self):
        state = "Crashed services:{{%s}}]"
        self.assertTrue(a11y_audit.crashed_service(state % a11y_audit.SERVICE))
        self.assertFalse(a11y_audit.crashed_service(state % "com.other/.Service"))
        self.assertFalse(a11y_audit.crashed_service("Enabled services:{{%s}}\nCrashed services:{}]" % a11y_audit.SERVICE))

    def test_lock_types_of_android_11_read_like_newer_ones(self):
        import keyguard_qa
        for raw, want in ((b"CredentialType: None\n", b"CredentialType: NONE"), (b"CredentialType: Pin", b"CredentialType: PIN"),
                          (b"CredentialType: PIN", b"CredentialType: PIN")):
            with patch.object(keyguard_qa, "adb", return_value=raw):
                self.assertEqual(want, keyguard_qa.credential())

    def test_the_other_app_in_front_is_found_in_both_logs(self):
        import private_chat_e2e as chat
        new = b"  10.500  1  1 I input_focus: [Focus entering 2b app.jusvoq.fixture/app.jusvoq.fixture.SideTest,reason=y]\n"
        old = b"  10.500  1  1 I wm_on_top_resumed_gained_called: [7,app.jusvoq.fixture.SideTest,topStateChangedWhenResumed]\n"
        other = b"  10.500  1  1 I wm_on_top_resumed_gained_called: [7,com.android.settings.Settings,topStateChangedWhenResumed]\n"
        again = old.replace(b"topStateChangedWhenResumed", b"topWhenResuming")
        for log, front in ((new, 10.5), (old, 10.5), (again, 10.5), (other, None)):
            with patch.object(chat, "adb", return_value=log):
                self.assertEqual(front, chat.device_events("0")["front"])
