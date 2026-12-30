"""Secure lock screen helpers for the disposable QA emulator.

A throwaway PIN is set for one run and always removed again. Nothing here reads
or prints screen text.
"""
import contextlib
import time

from e2e import adb, on_qa_avd, qa_avd

PIN = "7391"  # Throwaway QA PIN. It never outlives secure_lock().


def credential():
    # Android 11 writes "None" and "Pin".
    return adb("shell", "dumpsys lock_settings | grep CredentialType", timeout=3).strip().replace(b"None", b"NONE").replace(b"Pin", b"PIN")


def require_nonsecure():
    if adb("shell", "getprop", "ro.hardware").strip() != b"ranchu" or not on_qa_avd():
        raise RuntimeError(f"Select the disposable {qa_avd()} emulator")
    # API 37 no longer includes secure=false in the window policy dump.
    user = adb("shell", "am", "get-current-user", timeout=3).strip()
    if user != b"0" or credential() != b"CredentialType: NONE":
        raise RuntimeError("A verified nonsecure QA lock is required")


def wait_for_power(state):
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        power = adb("shell", "dumpsys", "power", timeout=3)
        if any(line.strip() == b"mWakefulness=" + state for line in power.splitlines()):
            return
        time.sleep(.2)
    raise AssertionError("expected QA power state unavailable")


def keyguard_showing():
    return b"isKeyguardShowing=true" in adb("shell", "dumpsys", "window", timeout=4)


def focus():
    return adb("shell", "dumpsys", "window", timeout=4).split(b"mCurrentFocus=")[-1].splitlines()[0]


@contextlib.contextmanager
def secure_lock():
    """Set the throwaway PIN for the block, then remove it and leave the screen awake."""
    require_nonsecure()
    adb("shell", "locksettings", "set-pin", PIN, timeout=5)
    try:
        if credential() != b"CredentialType: PIN":
            raise RuntimeError("Could not set the QA PIN")
        yield
    finally:
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=3)
        if keyguard_showing():
            unlock()
        adb("shell", "locksettings", "clear", "--old", PIN, timeout=5)
        require_nonsecure()


def lock():
    """Sleep and wake, leaving the secure keyguard in front of the selected app."""
    adb("shell", "input", "keyevent", "KEYCODE_SLEEP", timeout=3)
    wait_for_power(b"Asleep")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=3)
    wait_for_power(b"Awake")
    for _ in range(25):
        if keyguard_showing() and b"com.android.settings/" not in focus():
            time.sleep(.7)  # Let keyguard window events settle.
            return
        time.sleep(.2)
    raise AssertionError("secure keyguard is not in front")


def enter_pin(pause):
    adb("shell", "wm", "dismiss-keyguard", timeout=3)
    time.sleep(pause)
    adb("shell", "input", "text", PIN, timeout=3)
    adb("shell", "input", "keyevent", "KEYCODE_ENTER", timeout=3)


def unlock():
    # The bouncer sometimes drops the first PIN on the emulator, so try again.
    for _ in range(3):
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=3)
        enter_pin(1.5)
        for _ in range(15):
            if not keyguard_showing():
                time.sleep(.7)
                return
            time.sleep(.2)
    raise AssertionError("secure keyguard did not unlock")


def lock_and_unlock():
    """A fast secure lock and PIN unlock, inside the chat fixture's request window."""
    adb("shell", "input", "keyevent", "KEYCODE_SLEEP", timeout=3)
    for _ in range(20):
        if keyguard_showing():
            break
        time.sleep(.1)
    else:
        raise AssertionError("secure keyguard did not engage")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=3)
    wait_for_power(b"Awake")
    enter_pin(.8)
    for _ in range(20):
        if not keyguard_showing() and b"com.android.settings/" in focus():
            return
        time.sleep(.15)
    unlock()  # Slower, but a timed-out first attempt is checked as well.
