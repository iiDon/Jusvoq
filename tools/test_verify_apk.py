import unittest
from xml.etree import ElementTree as ET

import verify_apk as policy


class ReleasePolicyTest(unittest.TestCase):
    def setUp(self):
        self.manifest = ET.Element("manifest", package=policy.PACKAGE)
        for name in policy.PERMISSIONS:
            ET.SubElement(self.manifest, "uses-permission", name=name)
        self.app = ET.SubElement(self.manifest, "application", allowBackup="false", usesCleartextTraffic="false")
        ET.SubElement(self.app, "activity", name="app.jusvoq.android.MainActivity", exported="true")
        ET.SubElement(self.app, "activity", name="app.jusvoq.android.AssistActivity", exported="true")
        self.start = ET.SubElement(self.app, "activity", name="app.jusvoq.android.StartActivity", exported="false")
        self.tile = ET.SubElement(self.app, "service", name="app.jusvoq.android.SessionTile", exported="true",
                                  permission="android.permission.BIND_QUICK_SETTINGS_TILE")
        self.receiver = ET.SubElement(self.app, "receiver", exported="true", permission="android.permission.DUMP",
                                      name="androidx.profileinstaller.ProfileInstallReceiver")
        policy.check_manifest(self.manifest)

    def test_unsafe_flags(self):
        for flag in ("debuggable", "testOnly", "allowBackup", "usesCleartextTraffic"):
            with self.subTest(flag=flag):
                self.app.set(flag, "true")
                self.assertRaises(ValueError, policy.check_manifest, self.manifest)
                self.app.set(flag, "false")

    def test_unexpected_permission(self):
        ET.SubElement(self.manifest, "uses-permission-sdk-23", name="android.permission.CAMERA")
        self.assertRaises(ValueError, policy.check_manifest, self.manifest)

    def test_unprotected_receiver(self):
        self.receiver.attrib.pop("permission")
        self.assertRaises(ValueError, policy.check_manifest, self.manifest)

    def test_unprotected_tile(self):
        self.tile.attrib.pop("permission")
        self.assertRaises(ValueError, policy.check_manifest, self.manifest)

    def test_start_screen_stays_private(self):
        self.start.set("exported", "true")
        self.assertRaises(ValueError, policy.check_manifest, self.manifest)

    def test_extra_export(self):
        ET.SubElement(self.app, "activity-alias", name="Alias", exported="true")
        self.assertRaises(ValueError, policy.check_manifest, self.manifest)

    def test_each_storage_domain_requires_full_exclusion(self):
        root = ET.Element("device-transfer")
        for name in policy.DOMAINS:
            ET.SubElement(root, "exclude", domain=name, path=".")
        policy.check_exclusions(root)
        for node in root:
            node.set("path", "partial")
            self.assertRaises(ValueError, policy.check_exclusions, root)
            node.set("path", ".")

    def test_compiled_resource_and_alias_path(self):
        tree = policy.xml_tree('E: application (line=3)\n'
                               '  A: http://schemas.android.com/apk/res/android:fullBackupContent(0x01)=@0x72\n'
                               '  E: service (line=4)\n    A: name="test" (Raw: "test")\n')
        self.assertEqual("test", tree.find("service").get("name"))
        resources = "    resource 0x72 xml/backup_rules\n      () (file) res/x.xml type=XML\n"
        self.assertEqual("res/x.xml", policy.resource_path(resources, tree.get("fullBackupContent")))
        self.assertRaises(ValueError, policy.resource_path, resources, "@0x71")
        self.assertRaises(ValueError, policy.resource_path,
                          resources + "      (v33) (file) res/y.xml type=XML\n", "@0x72")
