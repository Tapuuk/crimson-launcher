#!/usr/bin/env python3
"""Live checks of the launcher's controller UI with real uinput pads from vpad.py.

  e2e_launcher.py -s emulator-5562                      all checks, each under the emulator lock
  e2e_launcher.py -s emulator-5556 --checks 3,6 --out /tmp/e2e
  e2e_launcher.py -s emulator-5562 --no-lock            run in this process, no lock

Checks:
  1  hotplug: xbox, dualsense, noguide and rxry show under Connected; unplugging one with LB and a stick held
     drops it and the Test line goes back to the hint
  2  Left dead zone slider: hat right steps it 5 %, hat left steps it back
  3  remap capture: a full left stick doesn't pick D-pad right, hat down picks D-pad down, B leaves the picker
     with focus back on the row, Why? is hidden while it waits
  4  Reset to defaults asks first; B dismisses the dialog and nothing changes
  5  Invert Y toggled and B pressed right after still saves
  6  PadKeyboard on Browse search: DualSense LT (BTN_TL2 + ABS_Z) flips to Symbols once, B closes the keyboard
     without going back, X with the keyboard closed doesn't delete, A on Enter closes it for good
  7  RB and LB inside a WhySheet leave the sheet open and the instance page on its tab

Each check takes the lock script in $EMU_LOCK for its own run only. The controller settings file is saved before
the run and put back after it, with the app stopped.
"""

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import vpad  # noqa: E402

# An emulator lock script that takes <serial> <owner> -- <command>; without one, commands run unlocked.
LOCK = os.environ.get("EMU_LOCK")
SETTINGS = "files/controls/settings.json"
CHECKS = {
    1: "hardware detection and hotplug clear",
    2: "deadzone slider D-pad stepping",
    3: "remap capture: stick drift, hat, B, Info hidden",
    4: "reset asks for confirmation",
    5: "Invert Y saved on immediate Back",
    6: "PadKeyboard B / Enter / X / DualSense LT",
    7: "L1/R1 inside WhySheet",
}
HINT = "Press a button or move a stick"
WAITING = "Press a button on the controller"
CAPTURE = "Press a button to remap"


class Fail(Exception):
    pass


def expect(ok, msg):
    if not ok:
        raise Fail(msg)


class Ui:
    def __init__(self, dev, app, out, tag):
        self.dev = dev
        self.app = app
        self.out = out
        self.tag = tag
        self.log = []
        self.notes = []

    def say(self, msg):
        line = "    " + msg
        print(line, flush=True)
        self.log.append(msg)

    def note(self, msg):
        """A problem worth reporting that doesn't fail the check."""
        self.say("NOTE: " + msg)
        self.notes.append(msg)

    def nodes(self):
        return vpad.ui_nodes(self.dev)

    @staticmethod
    def label(n):
        return n.get("text") or n.get("content-desc") or ""

    def texts(self, ns=None):
        return [n.get("text") for n in (ns if ns is not None else self.nodes()) if n.get("text")]

    def labels(self, ns=None):
        return [self.label(n) for n in (ns if ns is not None else self.nodes()) if self.label(n)]

    def focus_labels(self, ns=None):
        ns = ns if ns is not None else self.nodes()
        out = []
        for f in (n for n in ns if n.get("focused") == "true"):
            out += [self.label(k) for k in f.iter("node") if self.label(k)]
            out += [self.label(n) for n in ns if n.get("bounds") == f.get("bounds") and self.label(n)]
        return out

    def focused(self, ns=None):
        ns = ns if ns is not None else self.nodes()
        return next((n for n in ns if n.get("focused") == "true"), None)

    def wait(self, pred, timeout=6.0, every=0.4):
        deadline = time.time() + timeout
        ns = []
        while True:
            ns = self.nodes()
            if pred(ns):
                return ns
            if time.time() > deadline:
                return None
            time.sleep(every)

    def tap(self, label):
        return vpad.tap_node(self.dev, label)

    def evidence(self, name):
        if not self.out:
            return
        base = os.path.join(self.out, "%s-%s" % (self.tag, name))
        with open(base + ".png", "wb") as f:
            f.write(self.dev.adb("exec-out", "screencap", "-p", binary=True))
        xml = self.dev.shell("uiautomator dump /data/local/tmp/vpad_ui.xml >/dev/null && cat /data/local/tmp/vpad_ui.xml",
                             check=False)
        with open(base + ".xml", "w") as f:
            f.write(xml[xml.find("<?xml"):] if "<?xml" in xml else xml)
        self.say("evidence %s.png/.xml" % base)

    def settings(self):
        raw = self.dev.shell("run-as %s cat %s 2>/dev/null" % (self.app, SETTINGS), check=False)
        try:
            return json.loads(raw).get("pad", {})
        except ValueError:
            return {}

    def wait_setting(self, key, want, default, timeout=5.0):
        deadline = time.time() + timeout
        got = None
        while time.time() < deadline:
            got = self.settings().get(key, default)
            if (abs(got - want) < 1e-3) if isinstance(want, float) else got == want:
                return True, got
            time.sleep(0.4)
        return False, got

    def popup_open(self):
        """The PadKeyboard is a Popup: a sub-window of the activity that uiautomator dump leaves out."""
        out = self.dev.shell("dumpsys window windows", check=False)
        for block in re.split(r"\n\s*Window #\d+ ", out):
            if re.search(r"mParentWindow=Window\{\S+ u0 %s/" % re.escape(self.app), block) and \
                    "mHasSurface=true" in block and "mViewVisibility=0x0" in block:
                return True
        return False

    def wait_popup(self, want, timeout=4.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.popup_open() == want:
                return True
            time.sleep(0.3)
        return self.popup_open() == want


def press(pad, button, hold=0.1, settle=0.4):
    pad.button(button, True)
    time.sleep(hold)
    pad.button(button, False)
    time.sleep(settle)


def connect(ui, profile, name=None):
    p = vpad.Pad(ui.dev, profile, name, vpad.pick_backend(ui.dev, "auto"))
    info = p.connect()
    ui.say("connected %s (%s) as device %d, %s backend" % (p.name, profile, info["id"], p.backend))
    return p


def launch_home(ui):
    ui.dev.shell("am force-stop " + ui.app, check=False)
    out = ui.dev.shell("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + ui.app, check=False)
    act = next((l.strip() for l in reversed(out.splitlines()) if l.strip().startswith(ui.app + "/")), None)
    if act:
        ui.dev.shell("am start -W -n " + act, check=False)
    else:
        ui.dev.shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % ui.app, check=False)
    deadline = time.time() + 30
    while time.time() < deadline:
        ns = ui.nodes()
        labels = ui.labels(ns)
        if "Add instance" in labels:
            return ns
        if "Not now" in labels:
            ui.say("first-run screen: Not now")
            ui.tap("Not now")
        elif "Start" in labels:
            ui.say("first-run screen: Start")
            ui.tap("Start")
        time.sleep(1)
    raise Fail("Home never showed (no 'Add instance')")


def open_controller(ui):
    expect(vpad.open_controller_screen(ui.dev, ui.app), "no Controller button on Home")
    expect(ui.wait(lambda ns: "Controller" in ui.texts(ns) and "Add instance" not in ui.labels(ns), 8) is not None,
           "Controller screen did not open")


def focus_to(ui, pad, label, direction="down", max_presses=20, batch=1):
    pressed = 0
    while True:
        if label in ui.focus_labels():
            return pressed
        if pressed >= max_presses:
            raise Fail("focus never reached %r after %d hat %s presses (focus on %r)"
                       % (label, pressed, direction, ui.focus_labels()[:3]))
        for _ in range(batch):
            press(pad, direction, settle=0.12)
            pressed += 1
        time.sleep(0.3)


def test_line(ns, ui):
    """The text under the Test box title: the held buttons, or the hint."""
    texts = ui.texts(ns)
    return texts[texts.index("Test") + 1] if "Test" in texts and texts.index("Test") + 1 < len(texts) else None


def check_1(ui):
    keeper = connect(ui, "dpad_keys")
    try:
        open_controller(ui)
        expect(ui.wait(lambda ns: keeper.name in ui.texts(ns)) is not None, "keeper pad not listed")
        for profile in ("xbox", "dualsense", "noguide", "rxry"):
            p = connect(ui, profile)
            try:
                ns = ui.wait(lambda ns: p.name in ui.texts(ns))
                expect(ns is not None, "%s not listed under Connected controllers" % p.name)
                ui.say("%s listed under Connected controllers" % p.name)
                p.button("lb", True)
                p.stick("left", 0.8, 0.3)
                ns = ui.wait(lambda ns: test_line(ns, ui) == "LB", 4)
                expect(ns is not None, "Test line never showed LB while %s held it (shows %r)"
                       % (profile, test_line(ui.nodes(), ui)))
                ui.say("Test line shows 'LB' with LB and left stick held")
            finally:
                p.disconnect()
            ui.say("unplugged %s while holding LB + stick" % profile)
            ns = ui.wait(lambda ns: p.name not in ui.texts(ns) and test_line(ns, ui) == HINT, 6)
            if ns is None:
                ns = ui.nodes()
                ui.evidence("c1-%s-stuck" % profile)
                raise Fail("after unplugging %s: listed=%s, Test line=%r" % (profile, p.name in ui.texts(ns), test_line(ns, ui)))
            ui.say("%s gone, Test line back to %r" % (profile, HINT))
    finally:
        keeper.disconnect()
    expect(ui.wait(lambda ns: "No controller connected" in ui.texts(ns)) is not None,
           "'No controller connected' missing after the last pad left")
    ui.say("last pad unplugged: 'No controller connected'")


def check_2(ui):
    pad = connect(ui, "xbox")
    try:
        open_controller(ui)
        before = ui.settings().get("leftDeadzone", 1.0)
        n = focus_to(ui, pad, "Left stick dead zone", max_presses=12)
        ui.say("hat down x%d: focus on Left stick dead zone slider, value %d%%" % (n, round(before * 100)))
        press(pad, "right")
        ok, got = ui.wait_setting("leftDeadzone", round(before + 0.05, 2), 1.0)
        ui.evidence("c2-after-right")
        expect(ok, "hat right: leftDeadzone %s, wanted %s" % (got, before + 0.05))
        expect("Left stick dead zone" in ui.focus_labels(), "hat right moved focus off the slider")
        ui.say("hat right once: %d%% -> %d%% (saved leftDeadzone=%s), focus stays on the slider"
               % (round(before * 100), round(got * 100), got))
        press(pad, "left")
        ok, got2 = ui.wait_setting("leftDeadzone", before, 1.0)
        expect(ok, "hat left: leftDeadzone %s, wanted %s" % (got2, before))
        ui.say("hat left once: back to %d%%" % round(got2 * 100))
    finally:
        pad.disconnect()


def check_3(ui):
    pad = connect(ui, "xbox")
    try:
        open_controller(ui)
        before = ui.settings()
        n = focus_to(ui, pad, CAPTURE, max_presses=15)
        ui.say("hat down x%d: focus on %r (World buttons)" % (n, CAPTURE))
        press(pad, "a", settle=0.25)
        pad.stick("left", 1.0, 0.0)
        time.sleep(0.6)
        pad.stick("left", 0.0, 0.0)
        ns = ui.nodes()
        texts = ui.texts(ns)
        ui.say("A, then left stick full right 0.6 s: waiting=%s, D-pad right picked=%s, Why? shown=%s"
               % (WAITING in texts, "D-pad right" in texts and "Controller" not in texts, "Why?" in ui.labels(ns)))
        expect(WAITING in texts, "capture is not waiting after the stick push (texts %r)" % texts[:6])
        expect("Controller" in texts, "the stick push opened a picker (title not Controller)")
        expect("Why?" not in ui.labels(ns), "Why? button shown while capture waits")
        press(pad, "down")
        ns = ui.wait(lambda ns: "D-pad down" in ui.texts(ns) and "Controller" not in ui.texts(ns), 4)
        if ns is None:
            ui.evidence("c3-no-picker")
            raise Fail("hat down did not open the D-pad down picker")
        ui.say("hat down: picker for 'D-pad down' open (%s)" % ", ".join(ui.texts(ns)[1:4]))
        press(pad, "b")
        ns = ui.wait(lambda ns: "Controller" in ui.texts(ns) and "Add instance" not in ui.labels(ns), 4)
        expect(ns is not None, "B in the picker did not return to the Controller list")
        expect(WAITING not in ui.texts(ns), "capture still waiting after the picker closed")
        ui.say("B: back on the Controller list")
        ns = ui.wait(lambda ns: "D-pad down" in ui.focus_labels(ns), 3)
        if ns is None:
            ui.evidence("c3-focus-after-b")
            ui.note("after B in a picker opened by capture, focus lands on %r, not the D-pad down row"
                    % ui.focus_labels()[:2])
        else:
            ui.say("focus back on the D-pad down row")
        way = "down" if "Back" in ui.focus_labels() else "up"
        n = focus_to(ui, pad, CAPTURE, direction=way, max_presses=30)
        ui.say("hat %s x%d: focus on %r again" % (way, n, CAPTURE))
        press(pad, "a", settle=0.25)
        ns = ui.nodes()
        expect(WAITING in ui.texts(ns), "capture did not start the second time")
        expect("Why?" not in ui.labels(ns), "Why? button shown while capture waits (second start)")
        ui.say("A: waiting again, Why? hidden")
        press(pad, "b")
        ns = ui.wait(lambda ns: "B" in ui.texts(ns) and "Controller" not in ui.texts(ns), 4)
        expect(ns is not None, "B while waiting did not pick B")
        expect("Add instance" not in ui.labels(ns), "B while waiting navigated back to Home")
        ui.say("B while waiting: capture took B and opened its picker, no Back navigation")
        press(pad, "b")
        ns = ui.wait(lambda ns: "Controller" in ui.texts(ns) and "Why?" in ui.labels(ns), 4)
        expect(ns is not None, "B did not close the B picker back to the Controller list")
        ui.say("B: back on the list, Why? shown again")
        after = ui.settings()
        expect(after == before, "capture changed the saved settings: %s -> %s" % (before, after))
    finally:
        pad.disconnect()


def check_4(ui):
    pad = connect(ui, "xbox")
    try:
        open_controller(ui)
        before = ui.settings()
        n = focus_to(ui, pad, "Reset to defaults", max_presses=90, batch=6)
        ui.say("hat down x%d: focus on Reset to defaults" % n)
        press(pad, "a")
        ns = ui.wait(lambda ns: "Cancel" in ui.labels(ns) and ui.labels(ns).count("Reset to defaults") >= 2, 4)
        if ns is None:
            ui.evidence("c4-no-dialog")
            raise Fail("A on Reset did not open a confirmation dialog")
        ui.say("A: dialog with %r" % [l for l in ui.labels(ns)])
        ui.evidence("c4-dialog")
        press(pad, "b")
        ns = ui.wait(lambda ns: "Cancel" not in ui.labels(ns) and "Controller" in ui.texts(ns), 4)
        expect(ns is not None, "B did not dismiss the dialog back to the Controller screen")
        expect(ui.settings() == before, "settings changed although the reset was dismissed")
        ui.say("B: dialog closed, still on Controller, settings unchanged")
    finally:
        pad.disconnect()


def check_5(ui):
    pad = connect(ui, "xbox")
    try:
        open_controller(ui)
        before = ui.settings().get("invertY", False)
        n = focus_to(ui, pad, "Invert Y", max_presses=8)
        ui.say("hat down x%d: focus on Invert Y (saved %s)" % (n, before))
        press(pad, "a", settle=0.03)
        press(pad, "b", settle=0.0)
        ns = ui.wait(lambda ns: "Add instance" in ui.labels(ns), 5)
        expect(ns is not None, "B right after A did not close the Controller screen")
        ui.say("A then B 30 ms later: Controller screen closed")
        ok, got = ui.wait_setting("invertY", not before, False)
        expect(ok, "invertY on disk is %s, wanted %s" % (got, not before))
        ui.say("settings.json invertY=%s" % got)
        open_controller(ui)
        focus_to(ui, pad, "Invert Y", max_presses=8)
        on = ui.focused().get("checked") == "true"
        expect(on == (not before), "after a cold restart the Invert Y switch shows %s" % on)
        ui.say("app restarted and reopened: Invert Y switch shows %s" % on)
        press(pad, "a")
        ok, got = ui.wait_setting("invertY", before, False)
        expect(ok, "toggling back left invertY=%s" % got)
        expect((ui.focused().get("checked") == "true") == before, "switch did not go back")
        ui.say("A: toggled back to %s" % got)
    finally:
        pad.disconnect()


def field(ui, ns=None):
    ns = ns if ns is not None else ui.nodes()
    return next((n for n in ns if n.get("class") == "android.widget.EditText"), None)


def field_text(ui):
    f = field(ui)
    return None if f is None else (f.get("text") or "")


def check_6(ui):
    pad = connect(ui, "dualsense")
    try:
        launch_home(ui)
        expect(ui.tap("Add instance"), "no Add instance button")
        expect(ui.wait(lambda ns: "Modrinth" in ui.labels(ns), 5) is not None, "Add instance menu has no Modrinth")
        ui.tap("Modrinth")
        expect(ui.wait(lambda ns: field(ui, ns) is not None and "Modrinth" in ui.texts(ns), 8) is not None,
               "Browse search field did not show")
        ui.say("Browse (Modrinth) open with its search field")
        for _ in range(6):
            f = ui.focused()
            if f is not None and f.get("class") == "android.widget.EditText":
                break
            press(pad, "down", settle=0.3)
        f = ui.focused()
        expect(f is not None and f.get("class") == "android.widget.EditText", "hat down never focused the search field")
        start = field_text(ui)
        ui.say("search field focused (text %r), keyboard open=%s" % (start, ui.popup_open()))
        expect(not ui.popup_open(), "keyboard already open")
        press(pad, "a")
        expect(ui.wait_popup(True), "A on the field did not open PadKeyboard")
        ui.say("A: PadKeyboard open")
        press(pad, "a")
        t1 = field_text(ui)
        ui.say("A on the first key: field %r" % t1)
        expect(t1 is not None and len(t1) == len(start) + 1 and t1[-1].lower() == "q", "A did not type q (field %r)" % t1)
        pad.trigger("left", 1.0)
        time.sleep(0.15)
        pad.trigger("left", 0.0)
        time.sleep(1.2)
        expect(ui.popup_open(), "LT closed the keyboard")
        ui.evidence("c6-after-lt")
        press(pad, "a")
        t2 = field_text(ui)
        ui.say("LT (BTN_TL2 + ABS_Z), 1.2 s, then A: field %r" % t2)
        expect(t2 is not None and len(t2) == len(t1) + 1, "A after LT typed nothing (field %r)" % t2)
        expect(t2[-1] == "!", "after one LT pull A typed %r, not '!' from the Symbols page" % t2[-1])
        pad.trigger("left", 1.0)
        time.sleep(0.15)
        pad.trigger("left", 0.0)
        time.sleep(0.8)
        press(pad, "a")
        t3 = field_text(ui)
        ui.say("LT again, then A: field %r" % t3)
        expect(t3 is not None and len(t3) == len(t2) + 1 and t3[-1].lower() == "q", "second LT did not go back to letters (field %r)" % t3)
        press(pad, "b")
        expect(ui.wait_popup(False), "B did not close PadKeyboard")
        ns = ui.nodes()
        expect("Modrinth" in ui.texts(ns) and field(ui, ns) is not None, "B also navigated Back off Browse")
        expect(field_text(ui) == t3, "B changed the field")
        ui.say("B: PadKeyboard closed, still on Browse, field %r" % t3)
        press(pad, "x", settle=0.8)
        t4 = field_text(ui)
        expect(not ui.popup_open(), "X opened the keyboard")
        expect(t4 == t3, "X with the keyboard closed changed the field %r -> %r" % (t3, t4))
        ui.say("X with the keyboard closed: field still %r" % t4)
        press(pad, "a")
        expect(ui.wait_popup(True), "A did not reopen PadKeyboard")
        press(pad, "left")
        ui.evidence("c6-on-enter")
        press(pad, "a", settle=0.6)
        expect(not ui.popup_open(), "A on Enter did not close PadKeyboard")
        time.sleep(2.0)
        expect(not ui.popup_open(), "PadKeyboard reopened after Enter")
        ns = ui.nodes()
        expect("Modrinth" in ui.texts(ns), "Enter left Browse")
        ui.say("A, hat left (q wraps to Enter), A: PadKeyboard closed and still closed 2 s later, focus on %r"
               % ui.focus_labels(ns)[:2])
    finally:
        pad.disconnect()


def selected_tab(ui, ns):
    for s in (n for n in ns if n.get("selected") == "true"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", s.get("bounds")))
        for n in ns:
            if n.get("text") and n.get("bounds"):
                a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
                if x1 <= a and c <= x2 and y1 <= b and d <= y2:
                    return n.get("text")
    return None


def check_7(ui):
    pad = connect(ui, "xbox")
    try:
        ns = launch_home(ui)
        more = next((ui.label(n) for n in ns if ui.label(n).startswith("More for ")), None)
        if more:
            ui.tap(more)
            expect(ui.wait(lambda ns: "Edit" in ui.labels(ns), 4) is not None, "instance menu has no Edit")
            ui.tap("Edit")
            ns = ui.wait(lambda ns: selected_tab(ui, ns) is not None and "Settings" in ui.texts(ns), 6)
            expect(ns is not None, "instance page tabs not found")
            ui.say("instance page (%s) on tab %r" % (more[9:], selected_tab(ui, ns)))
            press(pad, "rb")
            ns = ui.wait(lambda ns: selected_tab(ui, ns) == "Settings" and "Why?" in ui.labels(ns), 5)
            expect(ns is not None, "RB did not move to the Settings tab (on %r)" % selected_tab(ui, ui.nodes()))
            ui.say("RB on the page: tab Settings (RB switches tabs outside sheets)")
            tab = "Settings"
        else:
            ui.say("no instance on Home: using the Controller screen's Why? sheet")
            open_controller(ui)
            tab = None
        ui.tap("Why?")
        ns = ui.wait(lambda ns: "Close sheet" in ui.labels(ns), 5)
        expect(ns is not None, "Why? sheet did not open")
        title = next((t for t in ui.texts(ns)), "")
        ui.say("Why? sheet open: %r" % title)
        for b in ("rb", "rb", "lb"):
            press(pad, b, settle=0.8)
            ns = ui.nodes()
            expect("Close sheet" in ui.labels(ns) and title in ui.texts(ns), "%s closed or changed the sheet" % b.upper())
        ui.say("RB, RB, LB inside the sheet: sheet stays open with the same title")
        ui.evidence("c7-sheet-after-rb")
        press(pad, "b", settle=0.8)
        ns = ui.wait(lambda ns: "Close sheet" not in ui.labels(ns), 4)
        expect(ns is not None, "B did not close the sheet")
        if tab:
            got = selected_tab(ui, ns)
            expect(got == tab, "background tab changed to %r while the sheet was open" % got)
            ui.say("B: sheet closed, page still on tab %r" % got)
        else:
            expect("Controller" in ui.texts(ns), "background left the Controller screen")
            ui.say("B: sheet closed, still on Controller")
    finally:
        pad.disconnect()


def logcat_since(dev, stamp, pids):
    out = dev.shell("logcat -d -v threadtime -T '%s'" % stamp, check=False, timeout=60)
    return [l for l in out.splitlines()
            if any(re.match(r"\S+ \S+\s+%s\s" % p, l) for p in pids) or "AndroidRuntime" in l]


def app_pids(dev, app):
    out = dev.shell("pidof %s" % app, check=False).split()
    return [p for p in out if p.isdigit()]


def worker(args):
    dev = vpad.Device(args.serial)
    ui = Ui(dev, args.app, args.out, "%s-c%d" % (args.serial, args.worker))
    stamp = dev.shell("date +'%m-%d %H:%M:%S.000'").strip()
    ok, err = True, ""
    try:
        globals()["check_%d" % args.worker](ui)
    except Fail as e:
        ok, err = False, str(e)
    except vpad.VpadError as e:
        ok, err = False, "vpad: %s" % e
    lines = logcat_since(dev, stamp, app_pids(dev, args.app))
    crashes = [l for l in lines if "AndroidRuntime" in l and "Process: %s," % args.app in l]
    if args.out:
        with open(os.path.join(args.out, "%s-logcat.txt" % ui.tag), "w") as f:
            f.write("\n".join(lines) + "\n")
    if crashes:
        ok, err = False, (err + "; " if err else "") + "crash in logcat: " + crashes[0]
    if not ok:
        try:
            ui.evidence("fail")
        except Exception as e:  # evidence is best effort
            ui.say("no evidence: %s" % e)
    print("RESULT " + json.dumps({"check": args.worker, "ok": ok, "error": err, "notes": ui.notes, "steps": ui.log}), flush=True)
    return 0 if ok else 1


def save_settings(dev, app):
    present = dev.shell("run-as %s ls %s 2>/dev/null" % (app, SETTINGS), check=False).strip() == SETTINGS
    data = dev.shell("run-as %s cat %s" % (app, SETTINGS), check=False) if present else None
    return data


def restore_settings(dev, app, data):
    dev.shell("am force-stop " + app, check=False)
    if data is None:
        dev.shell("run-as %s sh -c 'rm -f %s; rmdir %s 2>/dev/null'" % (app, SETTINGS, os.path.dirname(SETTINGS)), check=False)
    else:
        b64 = base64.b64encode(data.encode()).decode()
        dev.shell("run-as %s sh -c 'echo %s | base64 -d > %s'" % (app, b64, SETTINGS), check=False)
    now = dev.shell("run-as %s cat %s 2>/dev/null" % (app, SETTINGS), check=False)
    return (data is None and not now.strip()) or now == data


def locked(args, cmd):
    if args.no_lock or not LOCK:
        return cmd
    return [LOCK, args.serial, args.owner, "--"] + cmd


def run_locked(args, cmd, timeout):
    return subprocess.run(locked(args, cmd), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, timeout=timeout, text=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-s", "--serial", default=os.environ.get("ANDROID_SERIAL"), required=os.environ.get("ANDROID_SERIAL") is None)
    ap.add_argument("--app", default="com.crimsonlauncher")
    ap.add_argument("--checks", default=",".join(str(c) for c in CHECKS), help="comma list, default all")
    ap.add_argument("--out", help="screenshots, ui dumps and logcat go here")
    ap.add_argument("--owner", default="vpad-e2e", help="name shown to other lock waiters")
    ap.add_argument("--no-lock", action="store_true", help="don't take the emulator lock")
    ap.add_argument("--worker", type=int, help=argparse.SUPPRESS)
    args = ap.parse_args()
    if args.out:
        os.makedirs(args.out, exist_ok=True)
    if args.worker:
        return worker(args)

    me = os.path.abspath(__file__)
    dev = vpad.Device(args.serial)
    print("device %s, API %d, app %s, demo-mode %s" % (
        args.serial, dev.sdk, args.app,
        dev.shell("run-as %s ls files/demo-mode 2>/dev/null" % args.app, check=False).strip() == "files/demo-mode"), flush=True)
    keep = os.path.join(args.out or tempfile.gettempdir(), "%s-controls-settings.json" % args.serial)
    r = run_locked(args, [sys.executable, "-c",
                          "import sys; sys.path.insert(0, %r); import e2e_launcher as e, vpad; "
                          "d = e.save_settings(vpad.Device(%r), %r); "
                          "print('NONE' if d is None else 'DATA' + d, end='')" % (HERE, args.serial, args.app)], 120)
    saved = r.stdout[r.stdout.find("NONE"):] if "NONE" in r.stdout else r.stdout[r.stdout.find("DATA") + 4:]
    saved = None if saved.startswith("NONE") else saved
    with open(keep, "w") as f:
        f.write("" if saved is None else saved)
    print("controller settings %s (copy in %s)" % ("absent" if saved is None else "saved", keep), flush=True)

    results = {}
    try:
        for c in [int(x) for x in args.checks.split(",") if x.strip()]:
            print("== check %d: %s" % (c, CHECKS[c]), flush=True)
            cmd = [sys.executable, me, "-s", args.serial, "--app", args.app, "--worker", str(c), "--no-lock"]
            if args.out:
                cmd += ["--out", args.out]
            try:
                r = run_locked(args, cmd, 600)
                out = r.stdout
            except subprocess.TimeoutExpired as e:
                out = (e.stdout or b"").decode() if isinstance(e.stdout, bytes) else (e.stdout or "")
                out += "\nRESULT " + json.dumps({"check": c, "ok": False, "error": "timed out", "steps": []})
            res = None
            for line in out.splitlines():
                if line.startswith("RESULT "):
                    res = json.loads(line[7:])
                elif line.strip():
                    print(line, flush=True)
            res = res or {"check": c, "ok": False, "error": "no result: " + out[-400:], "steps": []}
            results[c] = res
            print("  %s%s" % ("PASS" if res["ok"] else "FAIL", "" if res["ok"] else ": " + res["error"]), flush=True)
    finally:
        r = run_locked(args, [sys.executable, "-c",
                              "import sys; sys.path.insert(0, %r); import e2e_launcher as e, vpad; "
                              "data = open(%r).read() if %r else None; "
                              "print(e.restore_settings(vpad.Device(%r), %r, data))"
                              % (HERE, keep, saved is not None, args.serial, args.app)], 120)
        print("controller settings restored: %s" % r.stdout.strip().splitlines()[-1:], flush=True)
        if not args.out:
            os.remove(keep)

    print("\n%s (API %d)" % (args.serial, dev.sdk))
    for c, res in sorted(results.items()):
        print("  %d  %-48s %s" % (c, CHECKS[c], "PASS" if res["ok"] else "FAIL: " + res["error"]))
        for n in res.get("notes", []):
            print("     note: " + n)
    return 0 if results and all(r["ok"] for r in results.values()) else 1


if __name__ == "__main__":
    sys.exit(main())
