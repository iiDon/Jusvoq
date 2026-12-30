"""Run on a disposable English Pixel emulator. Select preview or restrict to Settings first.

    python tools/read_only_e2e.py preview
    python tools/read_only_e2e.py private
    python tools/read_only_e2e.py keyboard
    python tools/read_only_e2e.py split
    python tools/read_only_e2e.py keyguard

For keyboard, restrict the session to Jusvoq fixture and enable the software
keyboard on the dedicated Jusvoq_QA emulator. No typing is required. For split,
restrict to Android Settings on Jusvoq_QA and install the matching SideTest build.
For keyguard, restrict to Android Settings. A throwaway PIN is set and always removed.
Set JUSVOQ_QA_AVD to use another disposable AVD name.

Uses the local Live fixture and the inert SideTest app described in tools/e2e.py.
Never prints screen text or records microphone data.
"""
import argparse
import asyncio
import contextlib
import json

import keyguard_qa
from e2e import adb, on_qa_avd, qa_avd, start_call


def memory_state():
    """Compare encrypted files without copying their contents or printing identifiers."""
    result = adb("shell", "run-as", "app.jusvoq.android.debug", "find",
                 "no_backup/sessions", "-type", "f", "-exec", "sha256sum", "{}", r"\;")
    if b"No such file or directory" in result:
        return []
    rows = result.splitlines()
    if any(len(line.split()[0]) != 64 for line in rows):
        raise RuntimeError("Could not verify session storage")
    return sorted(rows)


EDITOR = "app.jusvoq.fixture/app.jusvoq.fixture.KeyboardTest"


async def expect_keyboard(shown):
    for _ in range(20):
        state = adb("shell", "dumpsys", "input_method", timeout=3)
        marker = b"mInputShown=true" if shown else b"mInputShown=false"
        if marker in state:
            await asyncio.sleep(.5)
            assert marker in adb("shell", "dumpsys", "input_method", timeout=3)
            focus = adb("shell", "dumpsys", "window").split(b"mCurrentFocus=")[-1][:180]
            assert b"app.jusvoq.fixture/" in focus and b"KeyboardTest" in focus, "editor lost focus"
            return
        await asyncio.sleep(.2)
    raise AssertionError("unexpected keyboard state")


async def keyboard_boundary(ask):
    adb("shell", "am", "force-stop", "app.jusvoq.fixture")
    adb("shell", "am", "start", "-W", "-n", EDITOR)
    await expect_keyboard(True)
    assert (await ask("screen")).get("screen") == "Screen unavailable"
    assert (await ask("act", lines=["press back"])).get("ok") is False
    await expect_keyboard(True)
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    await expect_keyboard(False)
    assert "Keyboard fixture marker" in (await ask("screen")).get("screen", "")


def selected_split():
    tasks = adb("shell", "dumpsys", "activity", "activities", timeout=4).splitlines()
    visible = [line for line in tasks if b"* Task{" in line and b"visible=true " in line
               and b"mode=multi-window " in line]
    focus = adb("shell", "dumpsys", "window", timeout=3).split(b"mCurrentFocus=")[-1][:180]
    return (b"com.android.settings/" in focus
            and any(b":com.android.settings.root " in line for line in visible)
            and any(b":app.jusvoq.fixture " in line for line in visible))


async def split_boundary(ask, open_settings):
    adb("shell", "am", "force-stop", "com.android.settings")
    adb("shell", "am", "force-stop", "app.jusvoq.fixture")
    try:
        adb("shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest",
            "--ez", "split", "true")
        for _ in range(15):
            if selected_split():
                break
            await asyncio.sleep(.3)
        await asyncio.sleep(.7)
        assert selected_split(), "both windows must be visible with Settings focused"
        assert (await ask("screen")).get("screen") == "Screen unavailable"
        assert (await ask("act", lines=["press home"])).get("ok") is False
        assert selected_split(), "unexpected navigation"
    finally:
        adb("shell", "am", "force-stop", "app.jusvoq.fixture")
    await open_settings()


async def end_while_switching(end, observe, switch):
    """The app hangs up 400 ms after end_call, and a cold emulator needs longer than that to change
    apps after the screen reply. So the switch starts with the end request, not after the reply."""
    await end()
    switching = asyncio.create_task(asyncio.to_thread(switch))
    try:
        return await observe()
    finally:
        await switching


async def exercise(ws, mode, resumed=False):
    setup = json.loads(await ws.recv())["setup"]
    tools = setup["tools"][0]["functionDeclarations"]
    assert {tool["name"] for tool in tools} == {"screen", "end_call"}
    assert "priorConversation" not in str(setup)
    assert "app.jusvoq.fixture" not in str(setup)
    assert "Stores" not in str(setup) and "Network & internet" not in str(setup)
    if resumed:
        assert setup["sessionResumption"].get("handle") == "private-resume"
    await ws.send('{"setupComplete":{}}')
    sequence = 0
    withdrawn = []

    def check_withdrawal(receipt):
        assert receipt["id"] == "pending" and receipt["name"] == "end_call"
        assert receipt["response"]["ok"] is False and set(receipt["response"]) == {"ok", "error"}

    async def ask(tool_name, **args):
        nonlocal sequence
        sequence += 1
        call = dict(id=("resumed-" if resumed else "") + str(sequence), name=tool_name, args=args)
        await ws.send(json.dumps({"toolCall": {"functionCalls": [call]}}))
        async for raw in ws:
            message = json.loads(raw)
            assert "video" not in message.get("realtimeInput", {}), "unexpected screen image"
            assert "[result of screen]" not in message.get("realtimeInput", {}).get("text", "")
            if "toolResponse" in message:
                reply = message["toolResponse"]["functionResponses"][0]
                if reply["id"] == "pending" and not withdrawn:
                    # The app noticed the other window before it answered, so the hang-up ends first.
                    check_withdrawal(reply)
                    withdrawn.append(reply)
                    continue
                assert reply["id"] == call["id"]
                return reply["response"]
        raise RuntimeError("Lost the test call")

    async def open_settings():
        # A previous suite may have left a subpage at the top of the Settings task.
        adb("shell", "am", "force-stop", "com.android.settings")
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS")
        for _ in range(10):
            await asyncio.sleep(.45)
            snapshot = (await ask("screen")).get("screen", "")
            if "Network & internet" in snapshot:
                return
            assert "Stores" not in snapshot, "stale fixture content"
        raise AssertionError("Settings text unavailable")

    async def hang_up():
        from private_chat_e2e import wait_for_windows  # It imports this file.
        await asyncio.to_thread(wait_for_windows)  # A window that just changed cancels the hang-up, by design.
        await ws.send('{"toolCall":{"functionCalls":[{"id":"end","name":"end_call","args":{}}]}}')
        # Keep reading: an unread socket also stops answering pings, and the app then reconnects.
        from websockets.exceptions import ConnectionClosed
        with contextlib.suppress(ConnectionClosed):  # The app hangs up without a close frame.
            async for raw in ws:
                receipts = json.loads(raw).get("toolResponse", {}).get("functionResponses", [])
                assert not receipts, f"hang-up withdrawn: {receipts[0]['response'].get('error')}"

    async def switch_during_hang_up():
        end = '{"toolCall":{"functionCalls":[{"id":"pending","name":"end_call","args":{}}]}}'
        seen = await end_while_switching(lambda: ws.send(end), lambda: ask("screen"), lambda: adb(
            "shell", "am", "start", "-W", "-n", "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"))
        # A later request on the same socket confirms that the end request was processed.
        # Android 11 can change apps before the reply. Then nothing of either app may be in it.
        screen = seen.get("screen", "")
        assert "Network & internet" in screen or screen == "Screen unavailable"
        assert "Stores" not in screen, "foreign content exposed"
        await asyncio.sleep(1)
        focus = adb("shell", "dumpsys", "window").split(b"mCurrentFocus=")[-1][:180]
        assert b"app.jusvoq.fixture" in focus
        async def withdrawal():
            while not withdrawn:
                message = json.loads(await ws.recv())
                assert "video" not in message.get("realtimeInput", {})
                assert "[result of screen]" not in message.get("realtimeInput", {}).get("text", "")
                if "toolResponse" in message:
                    receipt, = message["toolResponse"]["functionResponses"]
                    check_withdrawal(receipt)
                    return
        await asyncio.wait_for(withdrawal(), 5)
        assert (await ask("screen")).get("screen") == "Screen unavailable"
        await open_settings()

    if mode == "keyguard":
        await asyncio.sleep(1)
        await open_settings()
        await asyncio.to_thread(keyguard_qa.lock)  # Keep answering socket pings.
        # The secure keyguard hides Settings: no text, no picture and no action.
        assert (await ask("screen")).get("screen") == "Screen unavailable"
        assert (await ask("act", lines=["press home"])).get("ok") is False
        assert keyguard_qa.keyguard_showing(), "unexpected unlock"
        await asyncio.to_thread(keyguard_qa.unlock)
        await open_settings()
        await hang_up()
        return
    if mode in ("keyboard", "split"):
        await asyncio.sleep(1)
        if mode == "keyboard":
            await keyboard_boundary(ask)
        else:
            await split_boundary(ask, open_settings)
        await hang_up()
        return
    if resumed:
        # A reconnect must not turn the foreign activity into an allowed screen.
        assert b"app.jusvoq.fixture" in adb("shell", "dumpsys", "window").split(b"mCurrentFocus=")[-1][:180]
        assert (await ask("screen")).get("screen") == "Screen unavailable"
        assert (await ask("act", lines=["press home"])).get("ok") is False
        await open_settings()
        await switch_during_hang_up()
        await hang_up()
        return

    await asyncio.sleep(1)
    await open_settings()
    for name, args in [
        ("act", {"lines": ["press home"]}),
        ("settings", {"target": "battery"}),
        ("find", {"target": "Battery"}),
        ("find_contact", {"name": "Fixture"}),
        ("task", {"op": "stop"}),
        ("task", {"op": "delegate", "text": "Go home"}),
        ("remember", {"text": "fixture"}),
        ("forget", {"text": "fixture"}),
        ("draw", {"lines": ["circle 500 500"]}),
    ]:
        result = await ask(name, **args)
        assert result.get("ok") is False and not result.get("screen"), name
    # A mixed batch must neither expose a partial observation nor hang up.
    pending = {"mixed-screen": "screen", "mixed-end": "end_call"}
    await ws.send(json.dumps({"toolCall": {"functionCalls": [
        {"id": key, "name": name, "args": {}} for key, name in pending.items()
    ]}}))
    while pending:
        message = json.loads(await asyncio.wait_for(ws.recv(), 5))
        assert "video" not in message.get("realtimeInput", {})
        for receipt in message.get("toolResponse", {}).get("functionResponses", []):
            assert pending.pop(receipt["id"]) == receipt["name"]
            assert receipt["response"].get("ok") is False and "screen" not in receipt["response"]
    assert "Network & internet" in (await ask("screen")).get("screen", "")
    component = "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"
    adb("shell", "am", "start", "-W", "-n", component)
    await asyncio.sleep(1)
    focus = adb("shell", "dumpsys", "window").split(b"mCurrentFocus=")[-1][:180]
    assert b"app.jusvoq.fixture" in focus
    foreign = await ask("screen")
    if mode == "private":
        assert foreign.get("screen") == "Screen unavailable", "foreign content exposed"
        await open_settings()
        adb("shell", "cmd", "statusbar", "expand-notifications")
        try:
            await asyncio.sleep(1)
            hidden = await ask("screen")
            assert hidden.get("screen") == "Screen unavailable", "notification shade exposed"
        finally:
            adb("shell", "cmd", "statusbar", "collapse")
        await open_settings()
        adb("shell", "am", "start", "-W", "-n", component)
        await asyncio.sleep(1)
        await ws.send(json.dumps({"sessionResumptionUpdate": {"newHandle": "private-resume", "resumable": True}}))
        await ws.send(json.dumps({"goAway": {"timeLeft": "1s"}}))
        await ws.wait_closed()
        return
    else:
        assert "Stores" in foreign.get("screen", ""), "preview did not refresh"
    await hang_up()


async def main(mode):
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    if adb("shell", "getprop", "ro.hardware").strip() != b"ranchu":
        raise RuntimeError("Use a disposable emulator")
    if mode in ("keyboard", "split", "keyguard") and not on_qa_avd():
        raise RuntimeError(f"Select the disposable {qa_avd()} emulator")
    if not adb("shell", "pm", "path", "app.jusvoq.fixture").strip():
        raise RuntimeError("Install SideTest first")
    before = memory_state()
    finished = asyncio.get_running_loop().create_future()
    connections = 0

    async def run(ws):
        nonlocal connections
        connections += 1
        resumed = connections == 2
        try:
            if connections > (2 if mode == "private" else 1):
                raise RuntimeError("Unexpected reconnect")
            await exercise(ws, mode, resumed)
        except Exception as exc:
            if not finished.done():
                finished.set_exception(exc)
        else:
            if not finished.done() and (mode != "private" or resumed):
                finished.set_result(None)

    lock = keyguard_qa.secure_lock() if mode == "keyguard" else contextlib.nullcontext()
    # A sleeping emulator may miss the fixture's keepalive pings, which is not under test.
    pings = None if mode == "keyguard" else 20
    from websockets.asyncio.server import serve  # Not needed by the offline tests.
    async with serve(run, "127.0.0.1", 28765, max_size=None, ping_interval=pings):
        try:
            adb("reverse", "tcp:8765", "tcp:28765")
            adb("shell", "am", "start", "-W", "-n",
                "app.jusvoq.android.debug/app.jusvoq.android.MainActivity",
                "--es", "ws", "ws://127.0.0.1:8765")
            with lock:
                await asyncio.sleep(3)
                start_call()
                # Locking and entering the PIN adds about 15 seconds.
                await asyncio.wait_for(finished, 70 if mode in ("keyguard", "private") else 40)
        finally:
            adb("reverse", "--remove", "tcp:8765")
    assert memory_state() == before, "encrypted session storage changed"
    print(mode, "passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["preview", "private", "keyboard", "split", "keyguard"])
    asyncio.run(main(parser.parse_args().mode))
