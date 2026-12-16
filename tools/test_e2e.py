"""Offline checks for the inert confirmation fixture."""
import unittest
from pathlib import Path

import e2e


class ConfirmationTest(unittest.TestCase):
    def test_internet_screen_does_not_depend_on_an_ssid(self):
        self.assertTrue(e2e.internet_controls("Internet\nAndroidWifi\nAdd network\nNetwork preferences"))
        self.assertTrue(e2e.internet_controls("Internet\nSearching...\nAdd network\nNetwork preferences"))
        self.assertFalse(e2e.internet_controls("Network & internet\nInternet\nAndroidWifi"))
        self.assertFalse(e2e.internet_controls("Network preferences"))

    def test_english_default_and_arabic_mirror(self):
        self.assertFalse(e2e.options([]).rtl)
        args = e2e.options(["shots", "--rtl"])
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
