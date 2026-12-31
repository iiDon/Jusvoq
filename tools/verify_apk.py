"""Inspect compiled Android release policy using the SDK's aapt2. No signing keys required."""
import argparse
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree as ET


PACKAGE = "app.jusvoq.android"
PERMISSIONS = {
    "android.permission.INTERNET", "com.android.alarm.permission.SET_ALARM",
    "android.permission.RECORD_AUDIO", "android.permission.MODIFY_AUDIO_SETTINGS",
    "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
    "android.permission.POST_NOTIFICATIONS", "android.permission.ACCESS_NOTIFICATION_POLICY",
    "android.permission.READ_CONTACTS",
    PACKAGE + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}
# Any app can open the assistant screen. It starts a session only while Jusvoq is the default assistant.
EXPORTS = {
    ("activity", PACKAGE + ".MainActivity", None),
    ("activity", PACKAGE + ".AssistActivity", None),
    ("service", PACKAGE + ".SessionTile", "android.permission.BIND_QUICK_SETTINGS_TILE"),
    ("receiver", "androidx.profileinstaller.ProfileInstallReceiver", "android.permission.DUMP"),
}
DOMAINS = {"root", "file", "database", "sharedpref", "external",
           "device_root", "device_file", "device_database", "device_sharedpref"}


def require(value, message):
    if not value:
        raise ValueError(message)


def xml_tree(output):
    """aapt2 prints elements by indentation and attributes under their owning node."""
    root = ET.Element("document")
    stack = [(-1, root)]
    for line in output.splitlines():
        element = re.match(r"^( *)E: (\S+)", line)
        if element:
            depth = len(element[1])
            while stack[-1][0] >= depth:
                stack.pop()
            stack.append((depth, ET.SubElement(stack[-1][1], element[2])))
        elif line.lstrip().startswith("A: "):
            attr = re.match(r'\s*A: (?:http://schemas.android.com/apk/res/android:)?([\w.-]+)(?:\(0x\w+\))?=(.*)', line)
            require(attr, "Unrecognized compiled attribute")
            stack[-1][1].set(attr[1], attr[2].split(" (Raw:", 1)[0].strip('"'))
    require(len(root) == 1, "Expected one compiled XML root")
    return root[0]


def check_manifest(manifest):
    require(manifest.tag == "manifest" and manifest.get("package") == PACKAGE, "Unexpected application ID")
    permissions = {e.get("name") for e in manifest if e.tag.startswith("uses-permission")}
    require(permissions == PERMISSIONS, f"Permission changes: {permissions ^ PERMISSIONS}")
    require(len(manifest.findall("application")) == 1, "Invalid application count")
    app = manifest.find("application")
    for flag in ("debuggable", "testOnly"):
        require(app.get(flag, "false") == "false", f"Unexpected {flag}")
    for flag in ("allowBackup", "usesCleartextTraffic"):
        require(app.get(flag) == "false", f"Must disable {flag}")
    require("networkSecurityConfig" not in app.attrib, "Review custom network policy")
    exports = set()
    for node in app:
        if node.tag not in {"activity", "activity-alias", "service", "receiver", "provider"}:
            continue
        require(node.get("exported") in ("true", "false"), "Missing explicit export policy")
        if node.get("exported") == "true":
            exports.add((node.tag, node.get("name"), node.get("permission")))
    require(exports == EXPORTS, f"Unexpected exported component or changed permission: {exports ^ EXPORTS}")
    return app


def check_exclusions(section):
    require(section is not None, "Missing backup section")
    excluded = {node.get("domain") for node in section.findall("exclude") if node.get("path") == "."}
    require(excluded == DOMAINS and not section.findall("include"),
            f"Review {section.tag} backup exclusions: {DOMAINS ^ excluded}")


def resource_path(resources, reference):
    # Release builds shorten paths. Resolve the ID referenced by the compiled manifest.
    require(re.fullmatch(r"@0x[\da-fA-F]+", reference or ""), "Missing compiled backup reference")
    # Additional resource configurations need separate inspection before acceptance.
    pattern = rf"(?m)^ +resource {reference[1:]} xml/\S+\s+\(\) \(file\) (\S+)[^\n]*\n(?! +\()"
    match = re.search(pattern, resources)
    require(match, "Cannot resolve backup XML")
    return match[1]


def inspect(apk, aapt2):
    def dump(kind, *args):
        return subprocess.check_output([aapt2, "dump", kind, apk, *args], encoding="utf-8")

    def read(path):
        return xml_tree(dump("xmltree", "--file", path))

    app = check_manifest(read("AndroidManifest.xml"))
    resources = dump("resources")
    legacy = read(resource_path(resources, app.get("fullBackupContent")))
    require(legacy.tag == "full-backup-content", "Wrong legacy backup format")
    check_exclusions(legacy)
    modern = read(resource_path(resources, app.get("dataExtractionRules")))
    require(modern.tag == "data-extraction-rules", "Wrong backup format")
    for name in ("cloud-backup", "device-transfer"):
        check_exclusions(modern.find(name))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt2", default="aapt2")
    options = parser.parse_args()
    inspect(options.apk, options.aapt2)
    print("Release manifest and backup policy verified")
