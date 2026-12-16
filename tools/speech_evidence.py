"""Validate a bounded synthetic replay without printing device logs."""
import re
import subprocess


def read_samples(adb, pid):
    try:
        result = subprocess.run(
            [adb, "logcat", "--pid=" + pid, "-d", "-v", "epoch", "-s", "Jusvoq:D"],
            capture_output=True, timeout=8,
        )
    except subprocess.TimeoutExpired:
        raise RuntimeError("Speech evidence read timed out") from None
    if result.returncode:
        raise RuntimeError(f"Speech evidence read failed (exit {result.returncode})")
    # Timestamps distinguish equal millisecond readings when logcat drops an older row.
    samples = []
    for line in result.stdout.splitlines():
        if b"Speech final to first tool:" not in line:
            continue
        match = re.fullmatch(
            rb"\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+D\s+Jusvoq\s*:\s*"
            rb"Speech final to first tool: (\d+)ms, prepared=(true|false)", line)
        if not match or match[2] != pid.encode():
            raise RuntimeError("Malformed or unrelated speech evidence")
        samples.append((match[1], int(match[3]), match[4] == b"true"))
    return samples


def verify_change(previous, current, *, final):
    expected = len(previous) + int(final)
    if len(current) != expected:
        reason = "missing" if len(current) < expected else "extra"
        raise RuntimeError(f"{reason} speech evidence (expected {expected}, observed {len(current)})")
    if current[:len(previous)] != previous:
        raise RuntimeError("reordered or replaced speech evidence")
