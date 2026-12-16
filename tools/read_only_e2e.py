"""Run on a disposable English Pixel emulator. Select preview or restrict to Settings first.

    python tools/read_only_e2e.py preview
    python tools/read_only_e2e.py private

Uses the local Live fixture and the inert SideTest app described in tools/e2e.py.
Never prints screen text or records microphone data.
"""
import argparse
import asyncio
import json

from e2e import adb, start_call
from websockets.asyncio.server import serve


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


async def exercise(ws, private):
    setup = json.loads(await ws.recv())["setup"]
    tools = setup["tools"][0]["functionDeclarations"]
    assert {tool["name"] for tool in tools} == {"screen", "end_call"}
    assert "priorConversation" not in str(setup)
    assert "app.jusvoq.fixture" not in str(setup)
    await ws.send('{"setupComplete":{}}')
    sequence = 0

    async def ask(tool_name, **args):
        nonlocal sequence
        sequence += 1
        call = dict(id=str(sequence), name=tool_name, args=args)
        await ws.send(json.dumps({"toolCall": {"functionCalls": [call]}}))
        async for raw in ws:
            message = json.loads(raw)
            assert "video" not in message.get("realtimeInput", {}), "unexpected screen image"
            if "toolResponse" in message:
                reply = message["toolResponse"]["functionResponses"][0]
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

    await asyncio.sleep(1)
    await open_settings()
    for name, args in [
        ("act", {"lines": ["press home"]}),
        ("settings", {"target": "battery"}),
        ("find", {"target": "Battery"}),
        ("find_contact", {"name": "Fixture"}),
        ("task", {"op": "delegate", "text": "Go home"}),
        ("remember", {"text": "fixture"}),
        ("forget", {"text": "fixture"}),
        ("draw", {"lines": ["circle 500 500"]}),
    ]:
        result = await ask(name, **args)
        assert result.get("ok") is False and not result.get("screen"), name
    assert "Network & internet" in (await ask("screen")).get("screen", "")
    component = "app.jusvoq.fixture/app.jusvoq.fixture.SideTest"
    adb("shell", "am", "start", "-W", "-n", component)
    await asyncio.sleep(1)
    focus = adb("shell", "dumpsys", "window").split(b"mCurrentFocus=")[-1][:180]
    assert b"app.jusvoq.fixture" in focus
    foreign = await ask("screen")
    if private:
        assert foreign.get("screen") == "Screen unavailable", "foreign content exposed"
        await open_settings()
        adb("shell", "cmd", "statusbar", "expand-notifications")
        try:
            await asyncio.sleep(1)
            hidden = await ask("screen")
            assert hidden.get("screen") == "Screen unavailable", "notification shade exposed"
        finally:
            adb("shell", "cmd", "statusbar", "collapse")
    else:
        assert "Stores" in foreign.get("screen", ""), "preview did not refresh"
    await ws.send('{"toolCall":{"functionCalls":[{"id":"end","name":"end_call","args":{}}]}}')
    await ws.wait_closed()


async def main(mode):
    if adb("shell", "getprop", "ro.hardware").strip() != b"ranchu":
        raise RuntimeError("Use a disposable emulator")
    if not adb("shell", "pm", "path", "app.jusvoq.fixture").strip():
        raise RuntimeError("Install SideTest first")
    before = memory_state()
    finished = asyncio.get_running_loop().create_future()

    async def run(ws):
        try:
            await exercise(ws, mode == "private")
        except Exception as exc:
            finished.set_exception(exc)
        else:
            finished.set_result(None)

    async with serve(run, "127.0.0.1", 28765, max_size=None):
        try:
            adb("reverse", "tcp:8765", "tcp:28765")
            adb("shell", "am", "start", "-W", "-n",
                "app.jusvoq.android.debug/app.jusvoq.android.MainActivity",
                "--es", "ws", "ws://127.0.0.1:8765")
            await asyncio.sleep(3)
            start_call()
            await asyncio.wait_for(finished, 40)
        finally:
            adb("reverse", "--remove", "tcp:8765")
    assert memory_state() == before, "encrypted session storage changed"
    print(mode, "passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["preview", "private"])
    asyncio.run(main(parser.parse_args().mode))
