#!/usr/bin/env python3
"""Uses the release build of MovieTogether as a host and as a viewer.

The other phone is played by this script, over the real room protocol. That covers what unit tests
can't: start-up of the shrunk build, permissions, streaming, chat, staying in step and reconnecting.
"""
import http.client
from rust_range_benchmark import stable_apk, compare_http, verify_reference_version
from reliability import assert_quit, capture_layout, cold_start_baseline, record, late_seek_step
import json
import os
import queue
import re
import subprocess
import sys
import threading
import time
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

from websockets.datastructures import Headers
from websockets.http11 import Response
from websockets.sync.client import connect
from websockets.sync.server import serve

from system_palette import inspect_palettes, control_pixels, parse_argb
from neutral_palette import neutral_frame, updater_hero_frame
from emulator import (CheckFailed, OUT, adb, alive, back, become_root, install, launch, ok, run, screenshot, sdk, see, shell, tap,
                      texts, wait_for)

PACKAGE = "com.movietogether.app"
TOKEN = "pretendhostroomkeypretendhostroomkey"
MOVIE = f"{OUT}/../movie.mp4"
SPEECH = f"{OUT}/../speech.wav"
FRACTIONAL = f"{OUT}/../fractional-movie.mp4"
LENGTH = 900_000


def number(clock):
    parts = [int(p) for p in clock.split(":")]
    return sum(p * 60 ** i for i, p in enumerate(reversed(parts)))


def scroll():
    shell("input swipe 540 1700 540 700 300")
    time.sleep(1)


def download(url, target):
    """GitHub's file server is sometimes too busy for a moment."""
    for pause in (5, 15, 30, 60, 0):
        try:
            urllib.request.urlretrieve(url, target)
            return
        except OSError as error:
            if not pause:
                raise
            print(f"  {error}, trying again")
            time.sleep(pause)


class Viewer:
    """A second phone watching the app's room."""

    def __init__(self, token):
        self.events, self.token = [], token
        self.socket = connect("ws://127.0.0.1:18787/ws", additional_headers={"Authorization": f"Bearer {token}"})
        threading.Thread(target=self.listen, daemon=True).start()
        threading.Thread(target=self.breathe, daemon=True).start()

    def breathe(self):
        """The app shows it is still there every 5 seconds; the host lets go of a viewer silent for 10."""
        while not self.last("closed"):
            try:
                self.send(type="here")
            except Exception:
                return
            time.sleep(5)

    def listen(self):
        try:
            for message in self.socket:
                self.events.append({**json.loads(message), "heard": time.time()})
        except Exception as error:
            self.events.append({"type": "closed", "why": str(error)})

    def send(self, **event):
        self.socket.send(json.dumps(event))

    def last(self, kind):
        found = [e for e in self.events if e["type"] == kind]
        return found[-1] if found else {}


viewer = None


def small_download():
    """An update is a small download: the speech library travels compressed."""
    size = os.path.getsize(sys.argv[1]) / 1e6
    with zipfile.ZipFile(sys.argv[1]) as apk:
        loose = [i.filename for i in apk.infolist()
                 if i.filename.startswith("lib/") and i.file_size > 100_000 and i.compress_type == zipfile.ZIP_STORED]
    if loose or size > 18:
        raise CheckFailed(f"the update is {size:.1f} MB; not compressed: {loose}")
    ok(f"the update is {size:.1f} MB")


def starts():
    """release build starts, a name with a space can be typed, and Back stays inside the app"""
    small_download()
    install(sys.argv[1], PACKAGE)
    adb("push", MOVIE, "/sdcard/Movies/pretend-movie.mp4")
    shell("content call --method scan_volume --uri content://media --arg external_primary", check=False)
    shell(f"am start -W -n {PACKAGE}/.MainActivity")
    time.sleep(4)
    alive(PACKAGE)
    screenshot("1-first-start")
    shell(f"am force-stop {PACKAGE}")
    # Android explains full screen once, over the app.
    shell("settings put secure immersive_mode_confirmations confirmed")
    for permission in ("POST_NOTIFICATIONS", "ACCESS_LOCAL_NETWORK"):
        shell(f"pm grant {PACKAGE} android.permission.{permission}", check=False)
    if sdk() >= 37 and "ACCESS_LOCAL_NETWORK: granted=true" not in shell(f"dumpsys package {PACKAGE}"):
        raise CheckFailed("local network permission is not requested by the app")
    cold_start_baseline(shell, PACKAGE, OUT)
    launch(PACKAGE, ".MainActivity")
    see("Create a room")
    tap("Your name", exact=False)
    shell("input keyevent KEYCODE_MOVE_END; input text '%sthe%sfirst'")
    see(" the first")
    back()
    capture_layout(adb, shell, PACKAGE, OUT, "2-home", ["Create a room", "Choose movie & host", "Join a room", "Home", "Settings", "Quit"], ("Home", "MovieTogether"))
    tap("Settings", last=True)
    see("Wait for slow viewers")
    # Prove the new full-row switch calls the existing stored setting twice.
    # This is a disposable CI emulator and the original value is restored.
    become_root()
    tap("Wait for slow viewers")
    wait_for("shared settings switch persists off", lambda:
        'name="waitForViewers" value="false"' in shell(f"cat /data/data/{PACKAGE}/shared_prefs/room_preferences.xml", check=False))
    tap("Wait for slow viewers")
    wait_for("shared settings switch restores on", lambda:
        'name="waitForViewers" value="true"' in shell(f"cat /data/data/{PACKAGE}/shared_prefs/room_preferences.xml", check=False))
    capture_layout(adb, shell, PACKAGE, OUT, "3-settings", ["Playback", "Continue where you left off", "Wait for slow viewers", "Subtitles", "Home", "Settings", "Quit"], ("Settings", "MovieTogether"))
    shell("cmd uimode night yes; settings put system font_scale 1.3")
    try:
        time.sleep(4)
        see("Wait for slow viewers")
        capture_layout(adb, shell, PACKAGE, OUT, "3-dark-large-settings", ["Playback", "Continue where you left off", "Wait for slow viewers", "Home", "Settings", "Quit"], ("Settings", "MovieTogether"))
        tap("Home", last=True)
        see("Create a room")
        capture_layout(adb, shell, PACKAGE, OUT, "3-dark-large-home", ["Home", "Settings", "Quit", "Create a room", "Choose movie & host"], ("Home", "MovieTogether"))
        tap("Settings", last=True)
        see("Wait for slow viewers")
    finally:
        shell("settings put system font_scale 1.0; cmd uimode night no")
        time.sleep(4)

    # These are the actual enabled settings switches, not a test-only color view.
    def capture_system_palette(name, expected):
        evidence = control_pixels(adb("exec-out", "screencap", binary=True), expected)
        see("Wait for slow viewers")
        capture_layout(adb, shell, PACKAGE, OUT, name, ["Playback", "Continue where you left off", "Wait for slow viewers", "Home", "Settings", "Quit"], ("Settings", "MovieTogether"))
        if name.endswith("-dark"):
            evidence["neutral"] = neutral_frame(adb("exec-out", "screencap", binary=True))
        return evidence
    inspect_palettes(shell, capture_system_palette)
    see("Wait for slow viewers")
    for _ in range(4):
        if "About & updates" in texts(): break
        scroll()
    see("About & updates")
    capture_layout(adb, shell, PACKAGE, OUT, "3-settings-lower", ["App information", "About & updates", "Home", "Settings", "Quit"], ("Settings", "MovieTogether"))
    tap("About & updates")
    time.sleep(3)
    # The settings scroll position can carry over when the update screen is
    # opened. Check actual shared updater content, not only a screenshot.
    shell("input swipe 540 500 540 1700 300")
    see("Installed", 30)
    # The throwaway release assembled for this smoke has exact manifest 1.0/10.
    see("1.0 (build 10)", 30)
    if "Experimental updates" not in texts():
        scroll()
    see("Experimental updates", 30)
    screenshot("4-updates")
    shell("cmd uimode night yes")
    try:
        time.sleep(4)
        shell("input swipe 540 500 540 1700 300")
        # A public metadata check may be offline/rate-limited. Verify the
        # real Idle or Available status surface with its actual primary action
        # rather than claiming the network fetch succeeded.
        wait_for("visible update status and primary action", lambda:
            "New update available" in texts() or "Check for updates" in texts(), timeout=45)
        available = "New update available" in texts()
        hero_label, cta_label = ("New update available","Download update") if available else ("Check for updates","Check for updates")
        see(cta_label, 30)
        capture_layout(adb, shell, PACKAGE, OUT, "4-dark-updates",
                       [hero_label, cta_label, "Installed"], ("About & updates", "MovieTogether"))
        role = "system_primary_dark" if sdk() >= 34 else "system_accent1_200"
        primary = parse_argb(shell(f"cmd overlay lookup android android:color/{role}"))
        evidence = updater_hero_frame(adb("exec-out", "screencap", binary=True),
                                      shell("cat /sdcard/reliability.xml"), PACKAGE, primary, hero_label, cta_label)
        evidence["phase"] = "available" if available else "idle"
        record(OUT, "4-dark-updates-neutral-hero", evidence)
        ok(f"Actual neutral updater hero and system primary CTA verified: {evidence}")
    finally:
        shell("cmd uimode night no")
        time.sleep(4)
    back()
    # "App information" may be clipped above the restored scroll position.
    # This real settings control and the next Back prove the navigation.
    for _ in range(4):
        if "Wait for slow viewers" in texts(): break
        shell("input swipe 540 550 540 1650 350")
    see("Wait for slow viewers", 30)
    back()
    see("Create a room")


def hosts():
    """a video from the phone opens a room"""
    global viewer
    shell(f"am force-stop {PACKAGE}")
    launch(PACKAGE, ".MainActivity")
    tap("Choose movie & host")
    time.sleep(3)
    screenshot("5-picker")
    tap("pretend-movie.mp4", timeout=40)
    see("Nobody has joined yet", 40)
    capture_layout(adb, shell, PACKAGE, OUT, "6-host", ["Nobody has joined yet", "Home", "Settings", "Quit"], ("Host watch party", "MovieTogether"))
    scroll()
    tap("Viewers on another network")
    scroll()
    link = wait_for("the room link", lambda: next((t for t in texts() if "/join/" in t), None))
    screenshot("7-host-other-network")
    tap("Viewers on another network")
    adb("forward", "tcp:18787", "tcp:8787")
    viewer = Viewer(re.search(r"/join/([\w-]+)", link).group(1))
    wait_for("the viewer got the room state", lambda: viewer.last("playback"))
    shell("input swipe 540 700 540 1700 300; input swipe 540 700 540 1700 300")
    see("1 viewer connected")


def streams(require_native=True):
    """the viewer can download any part of the video"""
    size = len(open(MOVIE, "rb").read())
    auth = {"Authorization": f"Bearer {viewer.token}"}
    def request(range_value=None, authorized=True):
        with_headers = dict(auth) if authorized else {}
        if range_value is not None:
            with_headers["Range"] = range_value
        c = http.client.HTTPConnection("127.0.0.1", 18787, timeout=20)
        try:
            c.request("GET", "/media", headers=with_headers)
            r = c.getresponse()
            return r.status, r.getheader("Content-Range"), r.getheader("Content-Type"), r.read()
        finally:
            c.close()

    with open(MOVIE, "rb") as source:
        for header, start, end in [(f"bytes={size - 10}-", size - 10, size - 1),
                                   ("bytes=-10", size - 10, size - 1),
                                   ("bytes=25-35", 25, 35),
                                   (f"bytes={size - 5}-{size + 50}", size - 5, size - 1)]:
            source.seek(start)
            want = source.read(end - start + 1)
            actual = request(header)
            if actual != (206, f"bytes {start}-{end}/{size}", "video/mp4", want):
                raise CheckFailed(f"incorrect Range response: {header}, {actual[:3]}")
    for header in (f"bytes={size}-", "bytes=3-2", "bytes=0-1,3-5", "bytes=0-9223372036854775808"):
        status, content_range, _, body = request(header)
        if (status, content_range, body) != (416, f"bytes */{size}", b""):
            raise CheckFailed(f"invalid Range response: {header}, {status}, {content_range}")
    if request("bytes=0-1", authorized=False)[0] != 401:
        raise CheckFailed("the video is served without an invitation")
    if require_native and "native range parser used" not in adb("logcat", "-d", "-s", "RustHttpRange:I", "*:S"):
        raise CheckFailed("release build did not execute the Rust native range parser")
    ok("exact range bytes, invalid ranges and authorization verified")
    with open(MOVIE, "rb") as source:
        sample = source.read(300_000)
    compare_http(shell, OUT, PACKAGE, 18787, "/media", auth, sample,
                 "candidate" if require_native else "stable")
    if require_native:
        ok("actual Rust JNI range parsing verified")


def stable_reference():
    """Install and actually start the published signed stable; run the same HTTP workload."""
    apk = stable_apk("MovieTogether", sys.argv[1], OUT)
    become_root()
    install(apk, PACKAGE)
    verify_reference_version(shell, PACKAGE, OUT)
    shell("settings put secure immersive_mode_confirmations confirmed")
    adb("push", MOVIE, "/sdcard/Movies/pretend-movie.mp4")
    shell("content call --method scan_volume --uri content://media --arg external_primary", check=False)
    for permission in ("POST_NOTIFICATIONS", "ACCESS_LOCAL_NETWORK"):
        shell(f"pm grant {PACKAGE} android.permission.{permission}", check=False)
    launch(PACKAGE, ".MainActivity")
    see("Create a room")
    hosts()
    streams(require_native=False)
    tap("Quit", last=True)
    wait_for("reference viewer disconnected", lambda: viewer.last("closed"))
    assert_quit(shell, PACKAGE, ("HostService",))
    ok("published signed stable started and served synthetic media")
    launch(PACKAGE, ".MainActivity")

def listens():
    """the host's phone writes subtitles from the movie's own sound, and the viewer gets them"""
    scroll()
    tap("Make subtitles from the sound")
    see("Which language is spoken?")
    see("40 MB")
    screenshot("7b-language")
    tap("Download and make")
    began = time.time()
    see("Subtitles made on this phone", 600)
    if "actual Rust integer PCM resampler used" not in adb("logcat", "-d", "-s", "SpeechPcm:I", "*:S"):
        raise CheckFailed("release subtitle recognition did not execute Rust PCM conversion")
    ok("actual Rust PCM conversion while recognizing speech verified")
    if "actual Rust subtitle segmentation used" not in adb("logcat", "-d", "-s", "SpeechPcm:I", "*:S"):
        raise CheckFailed("release subtitle recognition did not execute Rust subtitle segmentation")
    ok("actual Rust word-to-cue segmentation verified")
    print(f"  {time.time() - began:.0f} s for the download and 15 minutes of sound")
    cues = []
    for event in viewer.events:
        if event["type"] == "subtitles":
            cues = cues[:event["from"]] + event["cues"]
    print("  the viewer has:", cues)
    words = " ".join(c[2] for c in cues).lower()
    if sum(w in words for w in ("one", "zero", "eight", "three")) < 4:  # it mishears the middle
        raise CheckFailed("the spoken numbers are not in the subtitles")
    if not 20_000 <= cues[0][0] <= 21_500:
        raise CheckFailed(f"the first subtitle is not at the time the person starts speaking: {cues[0]}")
    ok("the words and their times are right, on the other phone too")
    shell("input swipe 540 700 540 1700 300")
    time.sleep(1)


def stays_connected():
    """playback and chat keep reaching the viewer"""
    tap("Play all")
    wait_for("the viewer hears play", lambda: viewer.last("playback").get("playing"))
    time.sleep(8)
    positions = [e["positionMs"] for e in viewer.events if e["type"] == "playback"]
    if len(positions) < 6 or positions[-1] < 5_000 or viewer.last("closed"):
        raise CheckFailed(f"the viewer lost the room: {positions} {viewer.last('closed')}")
    ok(f"{len(positions)} position updates, up to {positions[-1]} ms")
    screenshot("8-host-playing")
    viewer.send(type="ping", at=5)
    wait_for("the host answers the delay question", lambda: viewer.last("pong").get("at") == 5)
    viewer.send(type="chat", name="Sam", text="hello from Sam")
    wait_for("Sam's own message is marked as Sam's", lambda: viewer.last("chat").get("mine") is True)
    tap("Open room chat")
    see("hello from Sam")
    tap("Message")
    shell("input text 'hello%sback'")
    back()
    tap("Send message")
    wait_for("the host's answer reached Sam", lambda: viewer.last("chat").get("text") == "hello back"
             and viewer.last("chat").get("mine") is False)
    screenshot("9-chat")
    back()
    viewer.send(type="playback_control", name="Sam", playing=False)
    see("Paused by Sam #1")
    if viewer.last("closed"):
        raise CheckFailed("the viewer was dropped")


def near_the_end():
    """The host positions the real player 8–30 s before its end."""
    # A paused player makes the exact ten-second UI corrections deterministic.
    if viewer.last("playback")["playing"]:
        tap("Pause all")
        wait_for("the host paused", lambda: not viewer.last("playback")["playing"])

    def place():
        return viewer.last("playback")["positionMs"]

    # The accessible slider bounds include touch padding; a drag need only reach
    # the final 90 s, then real transport buttons make the precise correction.
    for _ in range(5):
        shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", timeout=60)
        bar = next(n for n in ET.fromstring(shell("cat /sdcard/ui.xml")).iter("node")
                   if n.get("class") == "android.widget.SeekBar")
        left, top, right, bottom = (int(n) for n in re.findall(r"\d+", bar.get("bounds")))
        y = (top + bottom) // 2
        shell(f"input swipe {(left + right) // 2} {y} {right - 24} {y} 600")
        until = time.time() + 5
        while place() < LENGTH - 90_000 and time.time() < until:
            time.sleep(0.3)
        print(f"  dragged {left}-{right} at {y}: {place()} ms")
        if place() >= LENGTH - 90_000:
            break
    else:
        raise CheckFailed(f"could not drag the movie near its end: {viewer.last('playback')}")

    for _ in range(9):
        before = place()
        direction = late_seek_step(before, LENGTH)
        if direction == 0:
            return
        tap("Forward 10 seconds" if direction > 0 else "Back 10 seconds")
        wait_for("ten-second correction reached the viewer",
                 lambda: not viewer.last("playback")["playing"] and
                 8_000 <= (place() - before) * direction <= 12_000, 20, 0.3)
        print(f"  corrected {before} to {place()} ms")
    if late_seek_step(place(), LENGTH) != 0:
        raise CheckFailed(f"could not position the movie 8–30 seconds before its end: {viewer.last('playback')}")



def ends_once():
    """a viewer who runs out of video near the end doesn't start the finished movie again; a person does"""
    for lead in (0.5, 0.1):
        near_the_end()
        if not viewer.last("playback")["playing"]:
            tap("Play all")
        wait_for("playing", lambda: viewer.last("playback")["playing"])
        time.sleep(1.5)  # An update from while it plays.
        now = viewer.last("playback")
        end = now["heard"] + (LENGTH - now["positionMs"]) / 1000
        time.sleep(max(0, end - lead - time.time()))
        seen = len(viewer.events)
        viewer.send(type="stall", name="Sam", stalled=True)
        time.sleep(1)
        viewer.send(type="stall", name="Sam", stalled=False)
        wait_for("the movie has ended", lambda: viewer.last("playback").get("change") == "finished", 25, 0.3)
        time.sleep(5)
        after = [(e["change"], e["playing"], e["positionMs"]) for e in viewer.events[seen:] if e["type"] == "playback"]
        print("  the room said:", after)
        if any(place < LENGTH - 60_000 for _, _, place in after) or viewer.last("playback")["playing"]:
            raise CheckFailed("the finished movie started again by itself")
        see("The movie has ended")
        tap("Play all")
        wait_for("Play starts it from the beginning", lambda: viewer.last("playback")["playing"]
                 and viewer.last("playback")["positionMs"] < 60_000)
    tap("Pause all")
    see("Paused by")


def waits():
    """the room pauses for a viewer who runs out of video and goes on by itself"""
    tap("Play all")
    wait_for("playing", lambda: viewer.last("playback").get("playing"))
    viewer.send(type="stall", name="Sam", stalled=True)
    see("Waiting for Sam to catch up")
    screenshot("10-waiting")
    viewer.send(type="stall", name="Sam", stalled=False)
    wait_for("the room went on", lambda: viewer.last("playback").get("playing"))
    tap("Full screen")
    time.sleep(2)
    try:
        tap("Got it", timeout=3)
    except CheckFailed:
        pass  # Not shown.
    screenshot("11-full-screen")
    back()
    see("Pause all")
    scroll()
    scroll()
    tap("End room")
    see("Create a room")
    wait_for("the viewer was told", lambda: viewer.last("closed"))


class Host:
    """A pretend host phone. The app joins its room."""
    position, playing, revision, since = 0.0, False, 1, time.time()
    sockets, heard, hold, media = [], queue.Queue(), 0.0, 0
    heard_all = []

    def now(self):
        return self.position + (time.time() - self.since if self.playing else 0)

    def set(self, playing, position=None):
        self.position, self.since, self.playing = self.now() if position is None else position, time.time(), playing
        self.tell()

    def tell(self):
        self.revision += 1
        for s in list(self.sockets):
            try:
                s.send(json.dumps({"type": "playback", "positionMs": int(self.now() * 1000), "playing": self.playing,
                                   "revision": self.revision, "changedBy": "", "change": ""}))
            except Exception:
                self.sockets.remove(s)

    def say(self, **event):
        for s in list(self.sockets):
            s.send(json.dumps(event))

    def clock(self):
        while True:
            time.sleep(1)
            if self.playing:
                self.tell()

    def request(self, connection, request):
        if request.headers.get("Authorization") != f"Bearer {TOKEN}":
            return Response(401, "Unauthorized", Headers(), b"")
        if request.path != "/media":
            return None
        time.sleep(self.hold)
        self.media += 1
        data = open(MOVIE, "rb").read()
        start = int(re.match(r"bytes=(\d+)-", request.headers.get("Range", "bytes=0-")).group(1))
        return Response(206, "Partial Content", Headers({
            "Content-Type": "video/mp4", "Accept-Ranges": "bytes", "Content-Length": str(len(data) - start),
            "Content-Range": f"bytes {start}-{len(data) - 1}/{len(data)}", "Connection": "close",
        }), data[start:])

    def room(self, socket):
        self.sockets.append(socket)
        self.tell()
        for message in socket:
            event = json.loads(message)
            self.heard_all.append(event)
            if event["type"] == "ping":
                socket.send(json.dumps({"type": "pong", "at": event["at"]}))

    def heard_event(self, **wanted):
        return any(all(e.get(k) == v for k, v in wanted.items()) for e in self.heard_all)


host = Host()


def shown_seconds():
    clocks = [t for t in texts() if re.fullmatch(r"(\d+:)?\d+:\d\d", t)]
    return number(clocks[0]) if clocks else None


def in_step(what, tolerance=2.5):
    samples = []
    def probe():
        before = host.now()
        shown = shown_seconds()
        after = host.now()
        samples.append({"host_before_s": before, "viewer_s": shown, "host_after_s": after})
        return shown is not None and before - tolerance <= shown <= after + tolerance
    wait_for(what, probe, 40)
    record(OUT, "sync-" + re.sub(r"[^a-z0-9]+", "-", what.lower()), {"samples": samples, "tolerance_s": tolerance})


def joins():
    """as a viewer, the app follows the host's place, jumps and pauses"""
    threading.Thread(target=serve(host.room, "0.0.0.0", 8787, process_request=host.request).serve_forever,
                     daemon=True).start()
    threading.Thread(target=host.clock, daemon=True).start()
    host.set(True, 200)
    shell(f"am start -W -a android.intent.action.VIEW -d 'movietogether://join?host=10.0.2.2&port=8787&key={TOKEN}' {PACKAGE}")
    see("Playing together", 40)
    host.say(type="subtitles", **{"from": 0, "cues": [[0, 890_000, "Said on the other phone"]]})
    see("Said on the other phone")
    tap("Hide subtitles")
    see("Show subtitles")
    if any("Said on" in t for t in texts()):
        raise CheckFailed("subtitles stay on screen after hiding them")
    tap("Show subtitles")
    in_step("the viewer joined at the host's place")
    screenshot("12-viewer")
    host.set(True, 60)
    time.sleep(3)
    in_step("the viewer followed a jump back")
    if not host.heard_event(type="ping"):
        raise CheckFailed("the app never measured the delay")
    host.set(False)
    see("Play all")
    in_step("paused at the same place", 1.5)
    tap("Play all")
    wait_for("the host was asked to play", lambda: host.heard_event(type="playback_control", playing=True))
    host.set(True)
    see("Pause all")


def survives():
    """a viewer reports running out of video, and comes back after the connection drops"""
    host.hold = 6
    host.set(True, 500)
    wait_for("the app said it ran out of video", lambda: host.heard_event(type="stall", stalled=True))
    host.hold = 0
    wait_for("and that it caught up", lambda: host.heard_all[-1].get("type") != "stall" or
             host.heard_all[-1].get("stalled") is False, 40)
    count = len(host.sockets)
    host.sockets[-1].close(1011, "pretend outage")
    wait_for("the app joined again by itself", lambda: len(host.sockets) > count or
             (host.sockets and host.sockets[-1].protocol.state.name == "OPEN"), 40)
    in_step("and is in step again")
    shell("cmd uimode night yes")
    time.sleep(3)
    screenshot("13-dark")
    shell("cmd uimode night no")
    time.sleep(2)
    tap("Leave room", timeout=30)
    see("Rejoin last room")


def fractional_listens():
    """A second synthetic movie actually exercises 44.1 kHz PCM on the host."""
    adb("push", FRACTIONAL, "/sdcard/Movies/fractional-movie.mp4")
    shell("content call --method scan_volume --uri content://media --arg external_primary", check=False)
    tap("Choose movie & host")
    time.sleep(3)
    tap("fractional-movie.mp4", timeout=40)
    see("Nobody has joined yet", 40)
    scroll()
    tap("Make subtitles from the sound")
    see("Which language is spoken?")
    see("Ready")
    tap("Make subtitles")
    see("Subtitles made on this phone", 120)
    if "actual Rust fractional PCM resampler used" not in adb("logcat", "-d", "-s", "SpeechPcm:I", "*:S"):
        raise CheckFailed("44.1 kHz release recognition did not execute Rust fractional PCM")
    ok("actual Rust fractional PCM conversion while recognizing 44.1 kHz speech verified")
    if "actual Rust direct PCM buffer used" not in adb("logcat", "-d", "-s", "SpeechPcm:I", "*:S"):
        raise CheckFailed("real decoder direct PCM path not exercised")
    ok("actual Rust direct PCM decoder buffer verified")
    screenshot("14-fractional-subtitles")
    scroll()
    scroll()
    tap("End room")
    see("Create a room")


def quits():
    """Quit from a new live hosted room closes the viewer and service, without force-stopping."""
    hosts()
    tap("Play all")
    wait_for("the fresh room is playing", lambda: viewer.last("playback").get("playing"))
    tap("Quit", last=True)
    wait_for("the viewer was told the room closed", lambda: viewer.last("closed"))
    assert_quit(shell, PACKAGE, ("HostService",))
    markers = adb("logcat", "-d", "-s", "RoomNative:I", "*:S")
    for marker in ("Rust host revision reducer used", "Rust adaptive viewer reducer used",
                   "Rust host stall policy used", "Rust latency window used"):
        if marker not in markers:
            raise CheckFailed(f"Actual signed room state path not exercised: {marker}")
        ok(marker)


if __name__ == "__main__":
    # A person reading numbers: "one zero zero zero one, nine oh two one oh, zero one eight zero three".
    download("https://raw.githubusercontent.com/alphacep/vosk-api/master/python/example/test.wav", SPEECH)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24:duration=900",
                    "-i", SPEECH, "-af", "adelay=20000:all=1,apad", "-t", "900", "-ac", "2", "-ar", "48000", "-c:v", "libx264", "-preset", "ultrafast",
                    "-g", "48", "-b:v", "300k", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "48k",
                    "-movflags", "+faststart", MOVIE], check=True)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=15",
                    "-i", SPEECH, "-af", "adelay=3000:all=1,apad", "-t", "14", "-ac", "2", "-ar", "44100",
                    "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "aac", FRACTIONAL], check=True)
    run(PACKAGE, [stable_reference, starts, joins, survives, hosts, streams, listens, stays_connected, ends_once, waits, fractional_listens], final_check=quits)
