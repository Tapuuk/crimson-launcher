#!/usr/bin/env python3
"""In-game controller checks with real uinput pads (vpad.py) against a running Minecraft world.

Launches an installed instance straight into a saved world (Join on launch, set for the run and put back after),
then drives the Controller panel, the side menu, the controller keyboard and the game with real kernel gamepads.

  e2e_ingame.py -s emulator-5554                       every check, then stop the game
  e2e_ingame.py -s emulator-5554 --only 1,3 --keep     some checks, leave the game running
  e2e_ingame.py -s emulator-5554 --attach --only 7     use the game that is already running

Signals come from the device only: uiautomator for the panel, side menu and keyboard, the game's logs/latest.log
for chat and pausing, logcat for PlControls and crashes, and screencap frames for "the view moved" and the pause
menu's buttons. Take the emulator lock around a run (see README.md).
"""

import argparse
import gzip
import os
import re
import struct
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import vpad  # noqa: E402

PKG = "com.crimsonlauncher"
GAME_PROC = PKG + ":game"
GAME_ACTIVITY = "engine.game.GameActivity"
PAUSE_LINE = "Saving and pausing game..."


class CheckFailed(Exception):
    pass


class Nbt:
    """Just enough of Minecraft's NBT to rewrite a few level.dat fields. Values keep their tag type."""

    @staticmethod
    def read(data):
        pos = [0]

        def take(n):
            v = data[pos[0]:pos[0] + n]
            pos[0] += n
            return v

        def num(fmt):
            return struct.unpack(">" + fmt, take(struct.calcsize(fmt)))[0]

        def string():
            return take(num("H")).decode("utf-8", "surrogatepass")

        def payload(t):
            if t in Nbt.NUM:
                return num(Nbt.NUM[t])
            if t == 7:
                return take(num("i"))
            if t == 8:
                return string()
            if t == 9:
                et, n = num("b"), num("i")
                return (et, [payload(et) for _ in range(n)])
            if t == 10:
                out = []
                while True:
                    ct = num("b")
                    if ct == 0:
                        return out
                    out.append([ct, string(), payload(ct)])
            if t in (11, 12):
                n = num("i")
                return [num("i" if t == 11 else "q") for _ in range(n)]
            raise ValueError("NBT tag %d" % t)

        t = num("b")
        name = string()
        return [t, name, payload(t)]

    NUM = {1: "b", 2: "h", 3: "i", 4: "q", 5: "f", 6: "d"}

    @staticmethod
    def write(tag):
        out = []

        def string(s):
            b = s.encode("utf-8", "surrogatepass")
            out.append(struct.pack(">H", len(b)) + b)

        def payload(t, v):
            if t in Nbt.NUM:
                out.append(struct.pack(">" + Nbt.NUM[t], v))
            elif t == 7:
                out.append(struct.pack(">i", len(v)) + v)
            elif t == 8:
                string(v)
            elif t == 9:
                out.append(struct.pack(">bi", v[0], len(v[1])))
                for e in v[1]:
                    payload(v[0], e)
            elif t == 10:
                for ct, name, cv in v:
                    out.append(struct.pack(">b", ct))
                    string(name)
                    payload(ct, cv)
                out.append(b"\x00")
            else:
                out.append(struct.pack(">i", len(v)) + b"".join(struct.pack(">i" if t == 11 else ">q", e) for e in v))

        out.append(struct.pack(">b", tag[0]))
        string(tag[1])
        payload(tag[0], tag[2])
        return b"".join(out)

    @staticmethod
    def put(compound, name, t, value):
        for e in compound:
            if e[1] == name:
                e[0], e[2] = t, value
                return
        compound.append([t, name, value])

    @staticmethod
    def get(compound, name):
        return next((e[2] for e in compound if e[1] == name), None)


class Game:
    def __init__(self, dev, name, world, out):
        self.dev = dev
        self.name = name
        self.world = world
        self.out = out
        self.iid = None
        self.saved_join = None
        self.marks = 0
        self.run_id = int(time.time())

    # ---- device helpers

    def sh(self, cmd, **kw):
        return self.dev.shell(cmd, check=kw.pop("check", False), **kw)

    def run_as(self, cmd, **kw):
        return self.sh("run-as %s %s" % (PKG, cmd), **kw)

    def sql(self, query):
        return self.run_as("sqlite3 databases/launcher.db \"%s\"" % query.replace('"', '\\"')).strip()

    def game_dir(self):
        return "files/game/instances/" + self.iid

    def latest_log(self):
        return self.run_as("cat %s/logs/latest.log" % self.game_dir())

    def pid(self):
        return self.sh("pidof " + GAME_PROC).strip()

    def top(self):
        out = self.sh("dumpsys activity activities | grep topResumedActivity")
        return out.strip()

    def alive(self):
        return bool(self.pid()) and GAME_ACTIVITY in self.top()

    def mark(self, label):
        self.marks += 1
        tag = "e2e-%d-%d-%s" % (self.run_id, self.marks, label)
        self.sh("log -t VpadE2E " + tag)
        return tag

    def logcat_since(self, tag):
        out = self.sh("logcat -d -v brief -b main,crash,system", timeout=120)
        i = out.rfind(tag)
        return out[i:] if i >= 0 else out

    def crashes_since(self, tag):
        lines = self.logcat_since(tag).splitlines()
        bad = [l for l in lines if "FATAL EXCEPTION" in l or ("AndroidRuntime" in l and "E/" in l)
               or "Fatal signal" in l or ("ANR in " + PKG) in l]
        return bad

    def plcontrols_since(self, tag):
        return [l for l in self.logcat_since(tag).splitlines() if "PlControls" in l]

    def shot(self, name):
        path = os.path.join(self.out, "%s-%s.png" % (self.dev.serial, name))
        with open(path, "wb") as f:
            f.write(self.dev.adb("exec-out", "screencap", "-p", binary=True))
        return path

    # ---- UI state

    def ui(self):
        nodes = vpad.ui_nodes(self.dev)
        return nodes, {(n.get("text") or "") for n in nodes} | {(n.get("content-desc") or "") for n in nodes}

    def state(self):
        nodes, texts = self.ui()
        side = "Performance monitor" in texts
        return {
            "side": side,
            "panel": "Controller" in texts and not side,
            "keyboard": "Backspace" in texts,
            "symbols": "abc" in texts and "#" in texts and "&123" not in texts,
            "letters": "&123" in texts and "q" in texts,
            "texts": texts,
            "nodes": nodes,
        }

    def wait_state(self, key, want, timeout=6.0):
        end = time.time() + timeout
        s = self.state()
        while s[key] != want and time.time() < end:
            time.sleep(0.25)
            s = self.state()
        return s[key] == want

    def tap_text(self, text):
        return vpad.tap_node(self.dev, text)

    # ---- frames

    def frame(self):
        """Raw RGBA screen: (width, height, bytes)."""
        raw = self.dev.adb("exec-out", "screencap", binary=True, timeout=60)
        w = int.from_bytes(raw[0:4], "little")
        h = int.from_bytes(raw[4:8], "little")
        head = len(raw) - w * h * 4
        return w, h, raw[head:]

    @staticmethod
    def diff(a, b, step=7):
        """Share of sampled pixels that changed by more than a small amount between two frames."""
        w, h, pa = a
        _, _, pb = b
        # Skip the edges, where the touch hint and the hotbar sit.
        changed = total = 0
        for y in range(h // 8, h * 7 // 8, step * 3):
            row = y * w * 4
            for x in range(w // 8, w * 7 // 8, step * 3):
                i = row + x * 4
                total += 1
                if abs(pa[i] - pb[i]) + abs(pa[i + 1] - pb[i + 1]) + abs(pa[i + 2] - pb[i + 2]) > 60:
                    changed += 1
        return changed / max(total, 1)

    def settle(self, timeout=10.0):
        """Waits until two frames in a row match. The emulator's game draws a few seconds behind its input, so a
        look or a walk keeps changing the view for a while after the pad lets go. Returns (settled, last frame)."""
        end = time.time() + timeout
        prev = self.frame()
        while time.time() < end:
            cur = self.frame()
            if self.diff(prev, cur) < 0.05:
                return True, cur
            prev = cur
        return False, prev

    def moved_from(self, base, timeout=8.0):
        """Polls until the view differs from [base]; the game shows a pad move a second or two late. Returns
        (moved, biggest share changed, the settled frame after it)."""
        end = time.time() + timeout
        most = 0.0
        while time.time() < end:
            most = max(most, self.diff(base, self.frame()))
            if most > 0.2:
                break
        _, last = self.settle()
        return most > 0.2, max(most, self.diff(base, last)), last

    @staticmethod
    def menu_buttons(frame):
        """Minecraft menu buttons: a pure black frame around a gray face, as in MenuButtons.kt."""
        w, h, px = frame
        tb = bytes.maketrans(bytes(range(256)), bytes(1 if v <= 10 else 0 for v in range(256)))
        masks = []
        for y in range(h):
            row = px[y * w * 4:(y + 1) * w * 4]
            r = int.from_bytes(row[0::4].translate(tb), "big")
            g = int.from_bytes(row[1::4].translate(tb), "big")
            b = int.from_bytes(row[2::4].translate(tb), "big")
            masks.append((r & g & b).to_bytes(w, "big"))
        # Found from the face: a run of non-black pixels with black at both ends, repeated at the same columns for
        # many rows, with a black row above and below. Unlike tracing the outline, this holds on a night sky, where
        # the blurred world behind the menu is as black as the outline.
        min_w = w * 3 // 100
        face = re.compile(rb"(?<=\x01)\x00{%d,}(?=\x01)" % min_w)
        open_runs = {}
        blocks = []
        for y in range(h):
            seen = set()
            for m in face.finditer(masks[y]):
                key = (m.start() // 3, m.end() // 3)
                hit = next((k for k in ((key[0] + i, key[1] + j) for i in (-1, 0, 1) for j in (-1, 0, 1)) if k in open_runs), None)
                if hit is not None:
                    start, x0, x1 = open_runs.pop(hit)
                    open_runs[key] = (start, x0, x1)
                else:
                    open_runs[key] = (y, m.start(), m.end() - 1)
                seen.add(key)
            for k in [k for k in open_runs if k not in seen]:
                start, x0, x1 = open_runs.pop(k)
                blocks.append((x0, start, x1, y - 1))
        found = []
        for x0, y0, x1, y1 in blocks:
            width, height = x1 - x0 + 1, y1 - y0 + 1
            if height < 10 or width < height * 3 or width > height * 14 or y0 < 1 or y1 + 1 >= h:
                continue
            above = masks[y0 - 1][x0:x1 + 1].count(1)
            below = masks[y1 + 1][x0:x1 + 1].count(1)
            if above * 10 >= width * 9 and below * 10 >= width * 9:
                found.append((x0, y0, x1, y1))
        return found

    def pause_menu(self):
        n = len(self.menu_buttons(self.frame()))
        return n >= 4, n

    def pause_lines(self):
        return self.latest_log().count(PAUSE_LINE)

    def chat_lines(self):
        return [l for l in self.latest_log().splitlines() if "[CHAT] <" in l]

    # ---- launch and stop

    def find_instance(self):
        rows = self.sql("select id, settingsJson from instances where name='%s' and installed=1" % self.name)
        if not rows:
            raise CheckFailed("no installed instance named %r" % self.name)
        self.iid, settings = rows.splitlines()[0].split("|", 1)
        # A run left with --keep has not put Join on launch back yet; its marker holds the value from before it.
        marker = self.sh("cat %s 2>/dev/null" % self.join_marker()).strip()
        if marker:
            self.saved_join = marker
        else:
            self.saved_join = re.search(r'"joinOnLaunch":(null|\{[^}]*\})', settings).group(1)
            self.sh("echo '%s' > %s" % (self.saved_join, self.join_marker()))
        if self.world not in self.run_as("ls %s/saves" % self.game_dir()):
            raise CheckFailed("instance %s has no world %r" % (self.iid, self.world))

    def calm_world(self):
        """Peaceful, midday, no daylight or weather cycle: night hides camera moves from the frame checks and
        mobs kill the player mid-check. Rewrites the world's level.dat while the game is stopped."""
        path = "%s/saves/%s/level.dat" % (self.game_dir(), self.world)
        raw = self.dev.adb("exec-out", "run-as", PKG, "cat", path, binary=True)
        root = Nbt.read(gzip.decompress(raw))
        data = Nbt.get(root[2], "Data")
        Nbt.put(data, "Difficulty", 1, 0)
        Nbt.put(data, "DayTime", 4, 6000)
        Nbt.put(data, "raining", 1, 0)
        Nbt.put(data, "thundering", 1, 0)
        Nbt.put(data, "clearWeatherTime", 3, 1000000)
        rules = Nbt.get(data, "GameRules")
        if rules is None:
            rules = []
            Nbt.put(data, "GameRules", 10, rules)
        Nbt.put(rules, "doDaylightCycle", 8, "false")
        Nbt.put(rules, "doWeatherCycle", 8, "false")
        Nbt.put(rules, "doMobSpawning", 8, "false")
        player = Nbt.get(data, "Player")
        if player is not None and (Nbt.get(player, "Health") or 0) <= 0:
            Nbt.put(player, "Health", 5, 20.0)
            Nbt.put(player, "DeathTime", 2, 0)
        local = os.path.join(self.out, "level.dat")
        with open(local, "wb") as f:
            f.write(gzip.compress(Nbt.write(root)))
        tmp = "/data/local/tmp/vpad-e2e-level.dat"
        self.dev.adb("push", local, tmp)
        self.sh("chmod 644 " + tmp)
        self.run_as("cp %s '%s'" % (tmp, path))
        self.sh("rm -f " + tmp)
        os.remove(local)

    def launch(self, calm=True):
        self.find_instance()
        self.sh("am force-stop " + PKG)
        if calm:
            self.calm_world()
        self.sql("update instances set settingsJson=json_set(settingsJson,'$.joinOnLaunch',"
                 "json('{\"type\":\"world\",\"folder\":\"%s\"}')) where id='%s'" % (self.world, self.iid))
        self.run_as("rm -f %s/logs/latest.log" % self.game_dir())
        self.sh("am start -W -n %s/.app.MainActivity" % PKG)
        for _ in range(30):
            time.sleep(1)
            if self.tap_text("Play " + self.name):
                break
        else:
            raise CheckFailed("no Play button for %r on Home" % self.name)
        end = time.time() + 300
        while time.time() < end:
            if "joined the game" in self.latest_log():
                break
            time.sleep(3)
        else:
            raise CheckFailed("the world never loaded")
        time.sleep(8)
        if not self.alive():
            raise CheckFailed("the game is not in front: " + self.top())

    def attach(self):
        self.find_instance()
        if not self.alive():
            raise CheckFailed("no running game in front: " + self.top())

    def stop(self):
        """Quits to the launcher through the game's own Save and Quit, then puts Join on launch back."""
        if self.alive():
            self.sh("input keyevent KEYCODE_ESCAPE")
            time.sleep(1.5)
            # Back to the world when Escape closed a screen instead of opening the menu.
            if not self.pause_menu()[0]:
                self.sh("input keyevent KEYCODE_ESCAPE")
                time.sleep(1.5)
            buttons = self.menu_buttons(self.frame())
            if buttons:
                x0, y0, x1, y1 = max(buttons, key=lambda b: b[1])
                self.sh("input tap %d %d" % ((x0 + x1) // 2, (y0 + y1) // 2))
                end = time.time() + 30
                while time.time() < end and "Stopping server" not in self.latest_log():
                    time.sleep(1)
                time.sleep(3)
        self.sh("am force-stop " + PKG)
        if self.iid and self.saved_join is not None:
            self.sql("update instances set settingsJson=json_set(settingsJson,'$.joinOnLaunch',json('%s')) where id='%s'"
                     % (self.saved_join, self.iid))
            self.sh("rm -f " + self.join_marker())
            print("  put joinOnLaunch back to %s" % self.saved_join)

    def join_marker(self):
        return "/data/local/tmp/vpad-e2e-join-%s" % self.iid


class Pads:
    """The run's vpad session; every pad is unplugged on close."""

    def __init__(self, dev):
        self.session = vpad.Session(dev, vpad.pick_backend(dev, "auto"))

    def __call__(self, line):
        self.session.run_line(line)

    def pad(self, i=None):
        return self.session.pad(i)

    def close(self):
        self.session.close()


def hat_press(pads, x, y, target=""):
    pads("%shat %d %d; sleep 120; %shat 0 0; sleep 200" % (target, x, y, target))


class Runner:
    def __init__(self, game, pads):
        self.g = game
        self.p = pads
        self.results = []

    def expect(self, ok, what, evidence):
        line = "    [%s] %s: %s" % ("ok" if ok else "FAIL", what, evidence)
        print(line)
        self.current.append((ok, what, evidence))
        return ok

    def run(self, n, title, fn):
        print("== %d. %s" % (n, title))
        self.current = []
        tag = self.g.mark("check%d" % n)
        try:
            fn()
        except Exception as e:  # noqa: BLE001
            traceback.print_exc()
            self.expect(False, "ran to the end", "%s: %s" % (type(e).__name__, e))
        finally:
            try:
                self.p("disconnect all")
            except Exception:  # noqa: BLE001
                pass
        time.sleep(1)
        crashes = self.g.crashes_since(tag)
        self.expect(not crashes, "no crash", "%d crash lines%s" % (len(crashes), (": " + crashes[0]) if crashes else ""))
        self.expect(self.g.alive(), "game alive and in front", "pid %s" % (self.g.pid() or "none"))
        ok = all(c[0] for c in self.current)
        self.results.append((n, title, ok, list(self.current)))
        self.g.shot("check%d-end" % n)
        self.recover()
        return ok

    def recover(self):
        """Leaves the world in play: no panel, side menu, keyboard or pause menu."""
        for _ in range(4):
            s = self.g.state()
            if s["panel"] or s["side"] or s["keyboard"]:
                self.g.sh("input keyevent KEYCODE_BACK")
                time.sleep(1)
                continue
            break
        # Escape closes a game screen such as chat, or opens the pause menu over the world; a second one closes that.
        self.g.sh("input keyevent KEYCODE_ESCAPE")
        time.sleep(1.5)
        if self.g.pause_menu()[0]:
            self.g.sh("input keyevent KEYCODE_ESCAPE")
            time.sleep(1.5)

    # ---- checks

    def check1(self):
        g, p = self.g, self.p
        pauses = g.pause_lines()
        p("connect xbox")
        time.sleep(1)
        p("chord select start")
        self.expect(g.wait_state("panel", True), "xbox Select+Start opens the panel", "uiautomator shows Controller")
        g.shot("check1-xbox-chord-open")
        p("chord select start")
        self.expect(g.wait_state("panel", False), "xbox Select+Start closes the panel", "Controller gone")
        p("press mode")
        self.expect(g.wait_state("panel", True), "Guide opens the panel", "uiautomator shows Controller")
        p("press b")
        self.expect(g.wait_state("panel", False), "B closes the panel", "Controller gone")
        p("disconnect")
        p("connect noguide")
        time.sleep(1)
        p("chord select start")
        self.expect(g.wait_state("panel", True), "noguide Select+Start opens the panel", "uiautomator shows Controller")
        g.shot("check1-noguide-chord-open")
        p("chord select start")
        self.expect(g.wait_state("panel", False), "noguide Select+Start closes the panel", "Controller gone")
        time.sleep(1.5)
        paused, n = g.pause_menu()
        self.expect(not paused and g.pause_lines() == pauses, "no chord Start reached the game",
                    "%d menu buttons on screen, pause lines %d -> %d" % (n, pauses, g.pause_lines()))

    def focus_controller_row(self, target=""):
        """D-pad down through the side menu until the Controller row holds focus. Returns the rows it passed."""
        path = []
        for _ in range(20):
            nodes, _ = self.g.ui()
            focused = [n for n in nodes if n.get("focused") == "true"]
            texts = [k.get("text") for f in focused for k in f.iter("node") if k.get("text")]
            path.append(texts[0] if texts else "?")
            if "Controller" in texts:
                return path
            hat_press(self.p, 0, 1, target)
        return None

    def check2(self):
        g, p = self.g, self.p
        p("connect xbox")
        time.sleep(1)
        g.sh("input keyevent KEYCODE_BACK KEYCODE_BACK")
        self.expect(g.wait_state("side", True), "Back Back opens the side menu", "Performance monitor shown")
        g.shot("check2-side-menu")
        path = self.focus_controller_row()
        self.expect(path is not None, "hat D-pad down moves focus to the Controller row",
                    "focus went %s" % (" > ".join(path) if path else "nowhere near Controller"))
        p("press a")
        self.expect(g.wait_state("panel", True), "A on the Controller row opens the panel", "Controller panel shown")
        g.shot("check2-row-open")
        p("press b")
        self.expect(g.wait_state("panel", False) and not g.state()["side"], "B closes the panel", "panel and side menu gone")
        p("disconnect")

        p("connect noguide")
        time.sleep(1)
        pauses = g.pause_lines()
        g.sh("input keyevent KEYCODE_BACK KEYCODE_BACK")
        self.expect(g.wait_state("side", True), "side menu open again", "Performance monitor shown")
        p("press start; sleep 300")
        g.shot("check2-start-in-side-menu")
        p("press b")
        closed = g.wait_state("side", False)
        if not closed:
            g.sh("input keyevent KEYCODE_BACK")
            closed = g.wait_state("side", False)
        self.expect(closed, "side menu closes", "Performance monitor gone")
        time.sleep(1.5)
        paused, n = g.pause_menu()
        g.shot("check2-after-close")
        self.expect(not paused and g.pause_lines() == pauses, "Start in the side menu did not pause the game",
                    "%d menu buttons on screen, pause lines %d -> %d" % (n, pauses, g.pause_lines()))

    def open_chat(self):
        hat_press(self.p, 1, 0)
        return self.g.wait_state("keyboard", True, 8)

    def check3(self):
        g, p = self.g, self.p
        p("connect xbox")
        time.sleep(1)
        chats = len(g.chat_lines())
        self.expect(self.open_chat(), "D-pad Right opens the controller keyboard for chat", "Backspace key shown")
        p("press a; sleep 300")
        g.shot("check3-typed")
        p("chord select start")
        self.expect(g.wait_state("panel", True), "Select+Start over the keyboard opens the panel", "Controller shown")
        g.shot("check3-panel-over-keyboard")
        time.sleep(1)
        sent = g.chat_lines()[chats:]
        self.expect(not sent, "the half-typed message was not sent", "new [CHAT] lines: %s" % (sent or "none"))
        p("press b")
        self.expect(g.wait_state("panel", False), "B closes the panel", "Controller gone")
        time.sleep(0.5)
        s = g.state()
        g.shot("check3-after-panel")
        # Opening the panel closes the controller keyboard (GameControls.openPanel); the game's chat line stays open.
        print("    after the panel: controller keyboard %s" % ("open" if s["keyboard"] else "closed, chat line left open"))
        if not s["keyboard"]:
            p("press r3")
            self.expect(g.wait_state("keyboard", True), "R3 brings the controller keyboard back over the chat",
                        "Backspace shown")
        p("press b")
        self.expect(g.wait_state("keyboard", False), "B closes the controller keyboard", "Backspace gone")
        p("press b; sleep 1000")
        # The chat closed when a D-pad Right opens a fresh keyboard on letters.
        reopened = self.open_chat()
        self.expect(reopened, "second B closed the chat", "D-pad Right opens chat again: %s" % reopened)
        p("press b; sleep 300; press b; sleep 1000")
        sent = g.chat_lines()[chats:]
        self.expect(not sent, "nothing sent after closing", "new [CHAT] lines: %s" % (sent or "none"))

    def check4(self):
        g, p = self.g, self.p
        p("connect dualsense")
        time.sleep(1)
        self.expect(self.open_chat(), "dualsense D-pad Right opens the keyboard", "Backspace key shown")
        self.expect(g.state()["letters"], "keyboard starts on letters", "&123 and q shown")
        # A real trigger travels: BTN_TL2 goes down with the first ABS_Z step, then the axis keeps rising.
        p("trigger left 0.2; sleep 40; trigger left 0.6; sleep 40; trigger left 1.0; sleep 400")
        s = g.state()
        g.shot("check4-lt-held")
        self.expect(s["symbols"], "LT pull shows the symbols page", "abc, # shown: %s" % s["symbols"])
        p("trigger left 0.5; sleep 40; trigger left 0; sleep 500")
        s = g.state()
        self.expect(s["symbols"], "symbols page stays after LT release (no double toggle)",
                    "abc shown %s, &123 shown %s" % ("abc" in s["texts"], "&123" in s["texts"]))
        p("press b")
        self.expect(g.wait_state("keyboard", False), "B closes the keyboard", "Backspace gone")

    def check5(self):
        g, p = self.g, self.p
        tag = g.mark("rxry")
        p("connect rxry")
        time.sleep(1.5)
        ok, b = g.settle()
        self.expect(ok, "no spin or stuck input at rest", "view still after connecting: %s" % ok)
        p("stick right 0.8 0; sleep 1000; stick right 0 0")
        turned, moved, c = g.moved_from(b)
        g.shot("check5-after-look")
        self.expect(turned, "right stick on RX/RY turns the camera", "%.0f%% of the view changed" % (moved * 100))
        ok, d = g.settle()
        self.expect(ok and g.diff(c, d) < 0.05, "camera stops after the stick centers", "view settled: %s" % ok)
        p("press lt; sleep 200; press rt; sleep 400")
        ok, _ = g.settle()
        self.expect(ok, "digital triggers release cleanly", "view settled after LT/RT: %s" % ok)
        lines = g.plcontrols_since(tag)
        print("    PlControls lines: %d%s" % (len(lines), (" | " + lines[-1]) if lines else ""))

    def check6(self):
        g, p = self.g, self.p
        p("connect xbox")
        time.sleep(1)
        p("stick left 0 -1; trigger right 1.0; sleep 1500")
        g.shot("check6-holding")
        p("disconnect")
        time.sleep(1.5)
        gone = all(d["name"] != vpad.PROFILES["xbox"]["name"] for d in g.dev.probe())
        self.expect(gone, "pad unplugged mid-hold", "gone from InputManager: %s" % gone)
        ok, b = g.settle()
        self.expect(ok, "walk and attack stop after the unplug", "view settled: %s" % ok)
        p("connect xbox")
        time.sleep(1)
        p("stick right 0.8 0; sleep 1000; stick right 0 0")
        turned, moved, _ = g.moved_from(b)
        self.expect(turned, "a new pad drives the game after the unplug", "%.0f%% changed on right stick" % (moved * 100))

        pauses = g.pause_lines()
        p("stick left 0 -1; trigger right 1.0; sleep 800")
        g.sh("cmd statusbar expand-notifications")
        time.sleep(0.3)
        g.shot("check6-shade")
        g.sh("cmd statusbar collapse")
        time.sleep(1)
        p("stick left 0 0; trigger right 0; sleep 300")
        g.shot("check6-after-shade")
        paused, n = g.pause_menu()
        print("    after the shade: pause menu %s (%d buttons), pause lines %d -> %d"
              % (paused, n, pauses, g.pause_lines()))
        if paused:
            p("press start; sleep 800")
        ok, e = g.settle()
        self.expect(ok, "nothing stuck after the focus loss", "view settled: %s" % ok)
        p("stick right -0.8 0; sleep 1000; stick right 0 0")
        turned, moved, _ = g.moved_from(e)
        self.expect(turned, "game responds to the pad after the shade", "%.0f%% changed on right stick" % (moved * 100))

    def toggle_invert(self):
        """Scrolls the panel to Invert Y and taps it. Returns the switch's state before the tap, or None."""
        for _ in range(8):
            nodes, _ = self.g.ui()
            label = next((n for n in nodes if n.get("text") == "Invert Y"), None)
            if label is not None:
                lb = list(map(int, re.findall(r"\d+", label.get("bounds"))))
                row = next((n for n in nodes if n.get("checkable") == "true" and self._contains(n.get("bounds"), lb)), None)
                before = row is not None and row.get("checked") == "true"
                self.g.sh("input tap %d %d" % ((lb[0] + lb[2]) // 2, (lb[1] + lb[3]) // 2))
                return before
            box = next((n.get("bounds") for n in nodes if n.get("scrollable") == "true"), None)
            if box is None:
                return None
            x0, y0, x1, y1 = map(int, re.findall(r"\d+", box))
            x = x0 + (x1 - x0) // 12
            self.g.sh("input swipe %d %d %d %d 400" % (x, y1 - (y1 - y0) // 6, x, y0 + (y1 - y0) // 6))
            time.sleep(0.8)
        return None

    @staticmethod
    def _contains(bounds, inner):
        o = list(map(int, re.findall(r"\d+", bounds or "")))
        return len(o) == 4 and o[0] <= inner[0] and o[1] <= inner[1] and o[2] >= inner[2] and o[3] >= inner[3]

    def wait_log(self, tag, needle, timeout=6):
        end = time.time() + timeout
        while time.time() < end:
            hit = [l for l in self.g.plcontrols_since(tag) if needle in l]
            if hit:
                return hit[-1]
            time.sleep(0.5)
        return None

    def settings_file(self):
        return self.g.run_as("cat files/controls/settings.json")

    def check7(self):
        g, p = self.g, self.p
        p("connect xbox")
        time.sleep(1)
        if '"invertY": true' in self.settings_file():
            print("    Invert Y was on from an earlier run, turning it off first")
            tag = g.mark("invert-reset")
            p("press mode")
            g.wait_state("panel", True)
            self.toggle_invert()
            p("press b")
            g.wait_state("panel", False)
            self.wait_log(tag, "invertY=false")
        tag = g.mark("invert-on")
        p("press mode")
        self.expect(g.wait_state("panel", True), "Guide opens the panel", "Controller shown")
        before = self.toggle_invert()
        p("press mode")
        self.expect(before is False, "Invert Y switch was off and got tapped", "switch before tap: %s" % before)
        closed = g.wait_state("panel", False)
        line = self.wait_log(tag, "invertY=true")
        self.expect(closed, "Guide right after the toggle closes the panel", "Controller gone")
        self.expect(line is not None, "game picked up invertY=true", (line or "no PlControls line").strip())
        saved = '"invertY": true' in self.settings_file()
        self.expect(saved, "invertY=true saved in controls/settings.json", "saved %s" % saved)

        tag = g.mark("invert-off")
        p("press mode")
        g.wait_state("panel", True)
        before = self.toggle_invert()
        p("press mode")
        g.wait_state("panel", False)
        line = self.wait_log(tag, "invertY=false")
        self.expect(before is True and line is not None and '"invertY": false' in self.settings_file(),
                    "Invert Y put back to false", (line or "no PlControls line").strip())

    def check8(self):
        g, p = self.g, self.p
        p("connect xbox")
        p("connect noguide")
        time.sleep(1)
        ids = [p.pad(i).info["id"] for i in sorted(p.session.pads)]
        _, a = g.settle()
        end = time.time() + 1.2
        p("@%d stick right 0.8 0" % min(p.session.pads))
        while time.time() < end:
            p("stick right 0 0; stick left 0 0; sleep 60")
        p("@%d stick right 0 0" % min(p.session.pads))
        turned, moved, b = g.moved_from(a)
        g.shot("check8-two-pads")
        self.expect(turned, "pad 1's stick turns the camera while pad 2 sends neutral",
                    "devices %s, %.0f%% of the view changed" % (ids, moved * 100))
        p("stick right -0.8 0; sleep 1000; stick right 0 0")
        turned, moved, _ = g.moved_from(b)
        self.expect(turned, "pad 2 drives the game too", "%.0f%% changed" % (moved * 100))
        p("@%d stick left 0 -1; sleep 500" % min(p.session.pads))
        p("disconnect all")
        time.sleep(1)
        names = {d["name"] for d in g.dev.probe()}
        left = [n for n in names if n.startswith(("Xbox Wireless", "8BitDo"))]
        self.expect(not left, "both pads unplugged", "left: %s" % (left or "none"))
        ok, _ = g.settle()
        self.expect(ok, "nothing stuck after both unplug (pad 1 was walking)", "view settled: %s" % ok)


CHECKS = [
    (1, "Select+Start chord on xbox and noguide, Guide toggle", "check1"),
    (2, "Side menu D-pad navigation; Start in the side menu stays out of the game", "check2"),
    (3, "Select+Start while the controller keyboard is open", "check3"),
    (4, "DualSense LT (BTN_TL2 + ABS_Z) on the controller keyboard", "check4"),
    (5, "RX/RY pad", "check5"),
    (6, "Unplug mid-hold, focus loss", "check6"),
    (7, "Invert Y toggled and Guide pressed at once", "check7"),
    (8, "Two pads", "check8"),
]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-s", "--serial", default=os.environ.get("ANDROID_SERIAL"))
    ap.add_argument("--instance", default="Vanilla 1.21.4 live")
    ap.add_argument("--world", default="New World", help="folder under saves/")
    ap.add_argument("--only", help="comma-separated check numbers")
    ap.add_argument("--attach", action="store_true", help="use the game already running")
    ap.add_argument("--keep", action="store_true", help="leave the game running at the end")
    ap.add_argument("--no-calm", action="store_true", help="leave level.dat as it is (default: peaceful, midday)")
    ap.add_argument("--out", default=os.path.join(os.getcwd(), "vpad-e2e-shots"), help="screenshot folder")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    only = {int(x) for x in args.only.split(",")} if args.only else None

    dev = vpad.Device(args.serial)
    game = Game(dev, args.instance, args.world, args.out)
    pads = None
    runner = None
    try:
        start = game.mark("run")
        if args.attach:
            game.attach()
        else:
            print("launching %r into %r on %s" % (args.instance, args.world, dev.serial))
            game.launch(calm=not args.no_calm)
        pads = Pads(dev)
        runner = Runner(game, pads)
        runner.recover()
        for n, title, fn in CHECKS:
            if only is None or n in only:
                runner.run(n, title, getattr(runner, fn))
        crashes = game.crashes_since(start)
        print("crash lines in the whole run: %d" % len(crashes))
    finally:
        if pads:
            pads.close()
        if not args.keep:
            game.stop()
    print("\nRESULTS (%s)" % dev.serial)
    failed = 0
    for n, title, ok, checks in (runner.results if runner else []):
        print("%s  %d. %s" % ("PASS" if ok else "FAIL", n, title))
        for c_ok, what, ev in checks:
            if not c_ok:
                print("        FAIL %s: %s" % (what, ev))
        failed += not ok
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
