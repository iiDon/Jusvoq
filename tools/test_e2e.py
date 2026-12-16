"""Offline checks for the inert confirmation fixture."""
import asyncio
import unittest
from pathlib import Path
from unittest.mock import AsyncMock, Mock, call, patch

import e2e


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
