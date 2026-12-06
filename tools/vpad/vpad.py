#!/usr/bin/env python3
"""Virtual hardware gamepads for Android emulators and devices, through the kernel's uinput.

Every pad is a real evdev device, so InputManager reports it with a real device id, SOURCE_GAMEPAD and
SOURCE_JOYSTICK, and key and motion events reach apps exactly like a USB or Bluetooth controller's.

  vpad.py -s emulator-5554 run script.vpad     scripted session (see README.md for commands)
  vpad.py -s emulator-5554 run                 interactive session
  vpad.py -s emulator-5554 verify [profile...] [--app com.phonelauncher]
  vpad.py -s emulator-5554 probe               every input device as the InputManager sees it
  vpad.py profiles
"""

import argparse
import json
import os
import re
import shlex
import signal
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
BUILD = os.path.join(HERE, "build")
REMOTE_DIR = "/data/local/tmp"
REMOTE_HELPER = REMOTE_DIR + "/vpad_uinput"
REMOTE_PROBE = REMOTE_DIR + "/vpad_probe.dex"

EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
BUS_USB, BUS_BLUETOOTH = 3, 5

BTN_SOUTH, BTN_EAST, BTN_NORTH, BTN_WEST = 0x130, 0x131, 0x133, 0x134
BTN_TL, BTN_TR, BTN_TL2, BTN_TR2 = 0x136, 0x137, 0x138, 0x139
BTN_SELECT, BTN_START, BTN_MODE, BTN_THUMBL, BTN_THUMBR = 0x13A, 0x13B, 0x13C, 0x13D, 0x13E
KEY_UP, KEY_LEFT, KEY_RIGHT, KEY_DOWN = 103, 105, 106, 108
ABS_X, ABS_Y, ABS_Z, ABS_RX, ABS_RY, ABS_RZ = 0, 1, 2, 3, 4, 5
ABS_GAS, ABS_BRAKE, ABS_HAT0X, ABS_HAT0Y = 9, 10, 0x10, 0x11

ALIASES = {
    "a": "a", "south": "a", "cross": "a",
    "b": "b", "east": "b", "circle": "b",
    "x": "x", "west": "x", "square": "x",
    "y": "y", "north": "y", "triangle": "y",
    "lb": "lb", "l1": "lb", "rb": "rb", "r1": "rb",
    "lt": "lt", "l2": "lt", "rt": "rt", "r2": "rt",
    "select": "select", "back": "select", "view": "select", "share": "select",
    "start": "start", "menu": "start", "options": "start",
    "mode": "mode", "guide": "mode", "home": "mode", "ps": "mode", "xbox": "mode",
    "l3": "l3", "thumbl": "l3", "r3": "r3", "thumbr": "r3",
    "up": "up", "down": "down", "left": "left", "right": "right",
}
DPAD = {"up": (0, -1), "down": (0, 1), "left": (-1, 0), "right": (1, 0)}


def _buttons(x, y, mode=True):
    b = {"a": BTN_SOUTH, "b": BTN_EAST, "x": x, "y": y, "lb": BTN_TL, "rb": BTN_TR,
         "select": BTN_SELECT, "start": BTN_START, "l3": BTN_THUMBL, "r3": BTN_THUMBR}
    if mode:
        b["mode"] = BTN_MODE
    return b


# Each profile mirrors what the Linux driver of that controller reports, so Android picks the same key layout
# and axis mapping it would for the real pad. "triggers" maps a side to (analog axis or None, digital key or None).
PROFILES = {
    "xbox": {
        "name": "Xbox Wireless Controller", "vid": 0x045E, "pid": 0x0B13, "bus": BUS_BLUETOOTH,
        "info": "Xbox Series X over Bluetooth: right stick on Z/RZ, analog-only triggers on BRAKE/GAS, Guide",
        "buttons": _buttons(BTN_NORTH, BTN_WEST),
        "abs": {ABS_X: (0, 65535, 255, 4095), ABS_Y: (0, 65535, 255, 4095), ABS_Z: (0, 65535, 255, 4095),
                ABS_RZ: (0, 65535, 255, 4095), ABS_BRAKE: (0, 1023, 3, 63), ABS_GAS: (0, 1023, 3, 63),
                ABS_HAT0X: (-1, 1, 0, 0), ABS_HAT0Y: (-1, 1, 0, 0)},
        "sticks": {"left": (ABS_X, ABS_Y), "right": (ABS_Z, ABS_RZ)},
        "triggers": {"left": (ABS_BRAKE, None), "right": (ABS_GAS, None)},
        "dpad": "hat",
    },
    "dualsense": {
        "name": "Sony Interactive Entertainment DualSense Wireless Controller", "vid": 0x054C, "pid": 0x0CE6,
        "bus": BUS_USB,
        "info": "DualSense (hid-playstation): right stick on RX/RY, triggers send ABS_Z/ABS_RZ and BTN_TL2/BTN_TR2",
        "buttons": dict(_buttons(BTN_WEST, BTN_NORTH), lt=BTN_TL2, rt=BTN_TR2),
        "abs": {ABS_X: (0, 255, 0, 0), ABS_Y: (0, 255, 0, 0), ABS_RX: (0, 255, 0, 0), ABS_RY: (0, 255, 0, 0),
                ABS_Z: (0, 255, 0, 0), ABS_RZ: (0, 255, 0, 0), ABS_HAT0X: (-1, 1, 0, 0), ABS_HAT0Y: (-1, 1, 0, 0)},
        "sticks": {"left": (ABS_X, ABS_Y), "right": (ABS_RX, ABS_RY)},
        "triggers": {"left": (ABS_Z, BTN_TL2), "right": (ABS_RZ, BTN_TR2)},
        "dpad": "hat",
    },
    "noguide": {
        "name": "8BitDo Retro Pad", "vid": 0x2DC8, "pid": 0x3106, "bus": BUS_USB,
        "info": "Retro pad without BTN_MODE (no Guide: Select+Start opens the panel), digital triggers",
        "buttons": dict(_buttons(BTN_NORTH, BTN_WEST, mode=False), lt=BTN_TL2, rt=BTN_TR2),
        "abs": {ABS_X: (-32768, 32767, 16, 128), ABS_Y: (-32768, 32767, 16, 128),
                ABS_Z: (-32768, 32767, 16, 128), ABS_RZ: (-32768, 32767, 16, 128),
                ABS_HAT0X: (-1, 1, 0, 0), ABS_HAT0Y: (-1, 1, 0, 0)},
        "sticks": {"left": (ABS_X, ABS_Y), "right": (ABS_Z, ABS_RZ)},
        "triggers": {"left": (None, BTN_TL2), "right": (None, BTN_TR2)},
        "dpad": "hat",
    },
    "rxry": {
        "name": "USB Gamepad", "vid": 0x0810, "pid": 0x0001, "bus": BUS_USB,
        "info": "Generic HID pad: right stick on RX/RY, digital triggers",
        "buttons": dict(_buttons(BTN_NORTH, BTN_WEST), lt=BTN_TL2, rt=BTN_TR2),
        "abs": {ABS_X: (0, 255, 0, 15), ABS_Y: (0, 255, 0, 15), ABS_RX: (0, 255, 0, 15), ABS_RY: (0, 255, 0, 15),
                ABS_HAT0X: (-1, 1, 0, 0), ABS_HAT0Y: (-1, 1, 0, 0)},
        "sticks": {"left": (ABS_X, ABS_Y), "right": (ABS_RX, ABS_RY)},
        "triggers": {"left": (None, BTN_TL2), "right": (None, BTN_TR2)},
        "dpad": "hat",
    },
    "dpad_keys": {
        "name": "Retro D-pad Controller", "vid": 0x0583, "pid": 0x2061, "bus": BUS_USB,
        "info": "D-pad as KEY_UP/DOWN/LEFT/RIGHT (no hat), left stick only, digital triggers",
        "buttons": dict(_buttons(BTN_NORTH, BTN_WEST), lt=BTN_TL2, rt=BTN_TR2,
                        up=KEY_UP, down=KEY_DOWN, left=KEY_LEFT, right=KEY_RIGHT),
        "abs": {ABS_X: (-32768, 32767, 16, 128), ABS_Y: (-32768, 32767, 16, 128)},
        "sticks": {"left": (ABS_X, ABS_Y)},
        "triggers": {"left": (None, BTN_TL2), "right": (None, BTN_TR2)},
        "dpad": "keys",
    },
}


class VpadError(Exception):
    pass


class Device:
    """One adb-reachable Android device."""

    def __init__(self, serial):
        self.serial = serial
        self._prepared = set()
        self._props = {}

    def adb(self, *args, check=True, timeout=60, binary=False):
        cmd = ["adb"] + (["-s", self.serial] if self.serial else []) + list(args)
        r = subprocess.run(cmd, stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout)
        if check and r.returncode != 0:
            raise VpadError("%s failed: %s" % (" ".join(cmd), (r.stderr or r.stdout).decode(errors="replace").strip()))
        return r.stdout if binary else r.stdout.decode(errors="replace")

    def shell(self, cmd, **kw):
        return self.adb("shell", cmd, **kw)

    def popen(self, cmd, tty=False):
        base = ["adb"] + (["-s", self.serial] if self.serial else [])
        return subprocess.Popen(base + ["shell"] + (["-tt"] if tty else []) + [cmd], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, bufsize=0)

    def prop(self, name):
        if name not in self._props:
            self._props[name] = self.shell("getprop " + name).strip()
        return self._props[name]

    @property
    def sdk(self):
        return int(self.prop("ro.build.version.sdk") or 0)

    def has_uinput_cmd(self):
        return self.shell("[ -x /system/bin/uinput ] && echo yes", check=False).strip() == "yes"

    def shell_can_write_uinput(self):
        return self.shell("[ -w /dev/uinput ] && echo yes", check=False).strip() == "yes"

    def push_built(self, local, remote, mode="644"):
        if remote in self._prepared:
            return
        if not os.path.exists(local):
            subprocess.run([os.path.join(HERE, "build.sh")], check=True, stdout=subprocess.DEVNULL)
        self.adb("push", local, remote)
        self.shell("chmod %s %s" % (mode, remote))
        self._prepared.add(remote)

    def probe(self):
        self.push_built(os.path.join(BUILD, "vpad_probe.dex"), REMOTE_PROBE)
        out = self.shell("CLASSPATH=%s app_process / Probe" % REMOTE_PROBE)
        devices = []
        for line in out.splitlines():
            line = line.strip()
            if line.startswith("{"):
                devices.append(json.loads(line))
        if not devices:
            raise VpadError("probe printed nothing:\n" + out)
        return devices


class Pad:
    """A connected virtual pad. The uinput device lives as long as its adb shell process."""

    def __init__(self, device, profile, name, backend):
        if profile not in PROFILES:
            raise VpadError("unknown profile %r (have: %s)" % (profile, ", ".join(PROFILES)))
        self.device = device
        self.profile = profile
        self.spec = PROFILES[profile]
        self.name = name or self.spec["name"]
        self.backend = backend
        self.proc = None
        self.info = None
        self.hat = [0, 0]
        self.held = set()
        self._out = []

    def connect(self, timeout=10):
        before = {d["id"] for d in self.device.probe()}
        if self.backend == "json":
            self.proc = self.device.popen("uinput -")
            self._send_json(self._register_json())
        else:
            abi = self.device.prop("ro.product.cpu.abi")
            local = os.path.join(BUILD, "vpad_uinput-" + ("x86_64" if abi.startswith("x86") else "arm64-v8a"))
            self.device.push_built(local, REMOTE_HELPER, "755")
            su = "" if self.device.shell_can_write_uinput() else "su 0 "
            self.proc = self.device.popen(su + REMOTE_HELPER)
            threading.Thread(target=self._drain, daemon=True).start()
            self._send_line("name " + self.name)
            self._send_line("id %d %d %d 1" % (self.spec["bus"], self.spec["vid"], self.spec["pid"]))
            for code in self._keys():
                self._send_line("key %d" % code)
            for code, (lo, hi, fuzz, flat) in sorted(self.spec["abs"].items()):
                self._send_line("abs %d %d %d %d %d" % (code, lo, hi, fuzz, flat))
            self._send_line("create")
        if self.backend == "json":
            threading.Thread(target=self._drain, daemon=True).start()
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.proc.poll() is not None:
                raise VpadError("uinput process exited: " + self.output())
            for d in self.device.probe():
                if d["id"] not in before and d["name"] == self.name:
                    self.info = d
                    self.center()
                    return d
            time.sleep(0.3)
        self.disconnect()
        raise VpadError("%s never showed up in InputManager. Output: %s" % (self.name, self.output()))

    def disconnect(self, timeout=5):
        if not self.proc:
            return
        try:
            if self.backend == "native":
                self._send_line("quit")
            self.proc.stdin.close()
        except OSError:
            pass
        try:
            self.proc.wait(timeout)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait()
        self.proc = None

    def output(self):
        return "".join(self._out).strip()

    def _drain(self):
        proc = self.proc
        for chunk in iter(lambda: proc.stdout.readline(), b""):
            self._out.append(chunk.decode(errors="replace"))

    def _keys(self):
        return sorted(set(self.spec["buttons"].values()))

    def _register_json(self):
        abs_info = [{"code": c, "info": {"value": 0, "minimum": lo, "maximum": hi, "fuzz": fz, "flat": fl,
                                         "resolution": 0}}
                    for c, (lo, hi, fz, fl) in sorted(self.spec["abs"].items())]
        return {"id": 1, "command": "register", "name": self.name, "vid": self.spec["vid"], "pid": self.spec["pid"],
                "bus": "bluetooth" if self.spec["bus"] == BUS_BLUETOOTH else "usb",
                "configuration": [
                    {"type": "UI_SET_EVBIT", "data": [EV_KEY, EV_ABS]},
                    {"type": "UI_SET_KEYBIT", "data": self._keys()},
                    {"type": "UI_SET_ABSBIT", "data": sorted(self.spec["abs"])},
                ],
                "abs_info": abs_info}

    def _send_json(self, obj):
        self._write((json.dumps(obj, separators=(",", ":")) + "\n").encode())

    def _send_line(self, line):
        self._write((line + "\n").encode())

    def _write(self, data):
        if not self.proc or self.proc.poll() is not None:
            raise VpadError("%s is not connected" % self.name)
        self.proc.stdin.write(data)
        self.proc.stdin.flush()

    def emit(self, events):
        """events: list of (type, code, value); one SYN_REPORT follows."""
        if not events:
            return
        if self.backend == "json":
            flat = []
            for e in events:
                flat.extend(e)
            self._send_json({"id": 1, "command": "inject", "events": flat + [EV_SYN, 0, 0]})
        else:
            self._send_line("ev " + " ".join("%d %d %d" % e for e in events))

    def _scale(self, code, v):
        lo, hi = self.spec["abs"][code][:2]
        v = max(-1.0, min(1.0, v))
        return int(round(lo + (v + 1) / 2 * (hi - lo)))

    def center(self):
        ev = []
        for x, y in self.spec["sticks"].values():
            ev += [(EV_ABS, x, self._scale(x, 0)), (EV_ABS, y, self._scale(y, 0))]
        for axis, _ in self.spec["triggers"].values():
            if axis is not None:
                ev.append((EV_ABS, axis, self.spec["abs"][axis][0]))
        self.emit(ev)

    def button(self, name, down):
        b = ALIASES.get(name.lower())
        if b is None:
            raise VpadError("unknown button %r" % name)
        if b in DPAD and self.spec["dpad"] == "hat":
            dx, dy = DPAD[b]
            if dx:
                self.hat[0] = dx if down else (0 if self.hat[0] == dx else self.hat[0])
            if dy:
                self.hat[1] = dy if down else (0 if self.hat[1] == dy else self.hat[1])
            self.emit([(EV_ABS, ABS_HAT0X, self.hat[0]), (EV_ABS, ABS_HAT0Y, self.hat[1])])
            return
        if b in ("lt", "rt"):
            self.trigger("left" if b == "lt" else "right", 1.0 if down else 0.0)
            return
        code = self.spec["buttons"].get(b)
        if code is None:
            raise VpadError("%s has no %s button" % (self.profile, b))
        (self.held.add if down else self.held.discard)(b)
        self.emit([(EV_KEY, code, 1 if down else 0)])

    def trigger(self, side, value):
        if side not in self.spec["triggers"]:
            raise VpadError("trigger side is left or right")
        axis, key = self.spec["triggers"][side]
        value = max(0.0, min(1.0, value))
        ev = []
        if axis is not None:
            lo, hi = self.spec["abs"][axis][:2]
            ev.append((EV_ABS, axis, int(round(lo + value * (hi - lo)))))
            if key is not None:
                ev.append((EV_KEY, key, 1 if value > 0 else 0))
        elif key is not None:
            ev.append((EV_KEY, key, 1 if value >= 0.5 else 0))
        self.emit(ev)

    def stick(self, side, x, y):
        if side not in self.spec["sticks"]:
            raise VpadError("%s has no %s stick" % (self.profile, side))
        cx, cy = self.spec["sticks"][side]
        self.emit([(EV_ABS, cx, self._scale(cx, x)), (EV_ABS, cy, self._scale(cy, y))])

    def set_hat(self, x, y):
        if self.spec["dpad"] != "hat":
            ev = []
            for b, (dx, dy) in DPAD.items():
                on = (dx and dx == x) or (dy and dy == y)
                ev.append((EV_KEY, self.spec["buttons"][b], 1 if on else 0))
            self.emit(ev)
            return
        self.hat = [x, y]
        self.emit([(EV_ABS, ABS_HAT0X, x), (EV_ABS, ABS_HAT0Y, y)])


def pick_backend(device, wanted):
    if wanted != "auto":
        return wanted
    return "json" if device.has_uinput_cmd() else "native"


class Session:
    HELP = """commands (one per line, or several split by ';'; '#' starts a comment):
  connect <profile> [name...]   add a pad and make it current (profiles: %s)
  disconnect [n|all]            unplug the current pad, pad n, or all pads
  pad <n>                       make pad n current; '@n <command>' targets pad n for one command
  press <btn> [ms]              press and release (default 100 ms)
  down <btn> / up <btn>         hold / release
  chord <btn1> <btn2> [ms]      hold both, then release (default 300 ms)
  stick <left|right> <x> <y>    -1..1, y down is positive
  trigger <left|right> <0..1>
  hat <x> <y>                   -1, 0 or 1
  sleep <ms>
  probe                         show the session's pads as InputManager reports them
  shell <command...>            run the rest of the line as an adb shell command
  controller <package>          open that launcher's Controller screen
  ui <text>                     print whether the screen shows a node with exactly this text
  screenshot <file.png>
  list / help / quit
buttons: a b x y lb rb lt rt select start mode(guide) l3 r3 up down left right""" % ", ".join(PROFILES)

    def __init__(self, device, backend):
        self.device = device
        self.backend = backend
        self.pads = {}
        self.current = None
        self.next_index = 1

    def pad(self, index=None):
        i = index if index is not None else self.current
        if i not in self.pads:
            raise VpadError("no pad %s connected" % (i if i is not None else ""))
        return self.pads[i]

    def close(self):
        for i in list(self.pads):
            self._disconnect(i)

    def _disconnect(self, i):
        p = self.pads.pop(i)
        p.disconnect()
        print("pad %d: disconnected %s" % (i, p.name))
        if self.current == i:
            self.current = max(self.pads) if self.pads else None

    def run_line(self, line):
        raw = line.strip()
        if raw.startswith("shell "):
            sys.stdout.write(self.device.shell(raw[6:], check=False))
            return True
        line = line.split("#", 1)[0]
        for part in line.split(";"):
            args = shlex.split(part)
            if args:
                if not self.execute(args):
                    return False
        return True

    def execute(self, args):
        target = None
        if args[0].startswith("@"):
            target = int(args[0][1:])
            args = args[1:]
        cmd, rest = args[0].lower(), args[1:]
        if cmd in ("quit", "exit"):
            return False
        if cmd == "help":
            print(self.HELP)
        elif cmd == "connect":
            profile = rest[0]
            name = " ".join(rest[1:]) or None
            if name is None and any(p.name == PROFILES.get(profile, {}).get("name") for p in self.pads.values()):
                name = "%s %d" % (PROFILES[profile]["name"], self.next_index)
            p = Pad(self.device, profile, name, self.backend)
            info = p.connect()
            i = self.next_index
            self.next_index += 1
            self.pads[i] = p
            self.current = i
            print("pad %d: connected %s as device %d (%s backend)" % (i, p.name, info["id"], self.backend))
        elif cmd == "disconnect":
            if rest and rest[0] == "all":
                for i in list(self.pads):
                    self._disconnect(i)
            else:
                self.pad(int(rest[0]) if rest else target)
                self._disconnect(int(rest[0]) if rest else (target if target is not None else self.current))
        elif cmd == "pad":
            self.pad(int(rest[0]))
            self.current = int(rest[0])
        elif cmd == "list":
            for i, p in sorted(self.pads.items()):
                print("%s pad %d: %s (%s) device %d" % ("*" if i == self.current else " ", i, p.name, p.profile,
                                                        p.info["id"]))
        elif cmd == "press":
            p = self.pad(target)
            p.button(rest[0], True)
            time.sleep(int(rest[1]) / 1000 if len(rest) > 1 else 0.1)
            p.button(rest[0], False)
        elif cmd == "down":
            self.pad(target).button(rest[0], True)
        elif cmd == "up":
            self.pad(target).button(rest[0], False)
        elif cmd == "chord":
            p = self.pad(target)
            p.button(rest[0], True)
            p.button(rest[1], True)
            time.sleep(int(rest[2]) / 1000 if len(rest) > 2 else 0.3)
            p.button(rest[1], False)
            p.button(rest[0], False)
        elif cmd == "stick":
            self.pad(target).stick(rest[0], float(rest[1]), float(rest[2]))
        elif cmd == "trigger":
            self.pad(target).trigger(rest[0], float(rest[1]))
        elif cmd == "hat":
            self.pad(target).set_hat(int(rest[0]), int(rest[1]))
        elif cmd in ("sleep", "wait"):
            time.sleep(int(rest[0]) / 1000)
        elif cmd == "probe":
            ids = {p.info["id"]: i for i, p in self.pads.items()}
            for d in self.device.probe():
                if d["id"] in ids:
                    print("pad %d: %s" % (ids[d["id"]], json.dumps(d)))
        elif cmd == "controller":
            if not open_controller_screen(self.device, rest[0]):
                raise VpadError("no Controller button in " + rest[0])
            print("Controller screen open in " + rest[0])
        elif cmd == "ui":
            text = " ".join(rest)
            print("ui %s %r" % ("shows" if text in ui_texts(self.device) else "lacks", text))
        elif cmd == "screenshot":
            with open(rest[0], "wb") as f:
                f.write(self.device.adb("exec-out", "screencap", "-p", binary=True))
            print("saved " + rest[0])
        else:
            raise VpadError("unknown command %r (try help)" % cmd)
        return True


def cmd_run(device, backend, args):
    s = Session(device, backend)
    interactive = args.script in (None, "-") and sys.stdin.isatty()
    src = open(args.script) if args.script not in (None, "-") else sys.stdin
    try:
        if interactive:
            print("vpad on %s (%s backend). Type help." % (device.serial or "default device", backend))
        while True:
            if interactive:
                sys.stdout.write("vpad> ")
                sys.stdout.flush()
            line = src.readline()
            if not line:
                break
            try:
                if not s.run_line(line):
                    break
            except (VpadError, IndexError, ValueError) as e:
                if not interactive:
                    raise
                print("error: %s" % e)
    finally:
        s.close()


def dumpsys_block(device, name):
    """The Event Hub and Input Reader lines dumpsys input prints for one device."""
    out = device.shell("dumpsys input")
    lines = out.splitlines()
    keep = []
    for i, line in enumerate(lines):
        stripped = line.strip()
        if re.match(r"^(-?\d+|Device -?\d+): " + re.escape(name) + r"$", stripped):
            keep.append(stripped)
            indent = len(line) - len(line.lstrip())
            for nxt in lines[i + 1:]:
                if nxt.strip() and len(nxt) - len(nxt.lstrip()) <= indent:
                    break
                s = nxt.strip()
                if s.split(":")[0] in ("Classes", "Path", "KeyLayoutFile", "Sources", "Identifier", "IsExternal",
                                       "Generation", "KeyboardType"):
                    keep.append("  " + s)
    return keep


def ui_nodes(device):
    xml = device.shell("uiautomator dump /data/local/tmp/vpad_ui.xml >/dev/null && cat /data/local/tmp/vpad_ui.xml",
                       check=False)
    start = xml.find("<?xml")
    if start < 0:
        return []
    try:
        return list(ET.fromstring(xml[start:]).iter("node"))
    except ET.ParseError:
        return []


def ui_texts(device):
    return [n.get("text") or n.get("content-desc") or "" for n in ui_nodes(device)]


def tap_node(device, label):
    for n in ui_nodes(device):
        if label in (n.get("content-desc"), n.get("text")):
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            device.shell("input tap %d %d" % ((x1 + x2) // 2, (y1 + y2) // 2))
            return True
    return False


def open_controller_screen(device, package):
    device.shell("am force-stop " + package, check=False)
    out = device.shell("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + package, check=False)
    activity = next((l.strip() for l in reversed(out.splitlines()) if l.strip().startswith(package + "/")), None)
    if activity:
        device.shell("am start -W -n " + activity, check=False)
    else:
        device.shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % package, check=False)
    for _ in range(30):
        time.sleep(1)
        if tap_node(device, "Controller"):
            time.sleep(1.5)
            return True
        # A fresh install opens on the first-run steps: skip sign-in, then finish.
        tap_node(device, "Not now") or tap_node(device, "Start")
    return False


def wait_text(device, text, present, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if (text in ui_texts(device)) == present:
            return True
        time.sleep(0.5)
    return False


# Only inputs with no system fallback key: A, B, X, Y, Start, Select, Mode and the thumb buttons fall back to
# DPAD_CENTER, BACK, DEL, SPACE, MENU or HOME in Generic.kcm and would act on whatever app is in front.
TEST_SEQUENCE = [("button", "lb"), ("button", "rb"), ("dpad", "up"), ("dpad", "right"),
                 ("stick", "left"), ("stick", "right"), ("trigger", "left"), ("trigger", "right")]


def verify_profile(device, backend, profile, package, shots):
    spec = PROFILES[profile]
    checks = []

    def check(label, ok, detail=""):
        checks.append(ok)
        print("  [%s] %s%s" % ("ok" if ok else "FAIL", label, (": " + detail) if detail else ""))

    print("== %s (%s, %s backend)" % (profile, spec["info"], backend))
    pad = Pad(device, profile, None, backend)
    info = pad.connect()
    try:
        for line in dumpsys_block(device, pad.name):
            print("  dumpsys | " + line)
        check("real InputDevice id", info["id"] > 0 and not info["virtual"], "id %d, virtual %s" % (info["id"], info["virtual"]))
        check("SOURCE_GAMEPAD + SOURCE_JOYSTICK", info["gamepad"] and info["joystick"], "sources 0x%08x" % (info["sources"] & 0xFFFFFFFF))
        check("PadDevices.isPad", info["isPad"])
        check("vendor/product", (info["vendor"], info["product"]) == (spec["vid"], spec["pid"]),
              "%04x:%04x" % (info["vendor"], info["product"]))
        has_mode = "KEYCODE_BUTTON_MODE" in info["keys"]
        check("hasKeys(KEYCODE_BUTTON_MODE) == %s" % ("mode" in spec["buttons"]), has_mode == ("mode" in spec["buttons"]))
        check("hasKeys A/B/X/Y/START/SELECT", all("KEYCODE_BUTTON_" + k in info["keys"] for k in ("A", "B", "X", "Y", "START", "SELECT")))
        if spec["dpad"] == "keys":
            check("hasKeys DPAD_UP/DOWN/LEFT/RIGHT", all("KEYCODE_DPAD_" + k in info["keys"] for k in ("UP", "DOWN", "LEFT", "RIGHT")))
        print("  keys: " + " ".join(k.replace("KEYCODE_", "") for k in info["keys"]))
        print("  axes: " + " ".join(sorted(a.replace("AXIS_", "") for a in info["axes"])))
        sticks = len(spec["sticks"]) * 2
        check("joystick axes reported", len(info["axes"]) >= sticks, "%d axes" % len(info["axes"]))

        node = next((l.split(":", 1)[1].strip() for l in dumpsys_block(device, pad.name) if l.strip().startswith("Path:")), None)
        if node:
            # A pty keeps getevent line-buffered; on a pipe it holds output until it exits, and the kill loses it.
            watch = device.popen("getevent -l " + node, tty=True)
            got = []
            threading.Thread(target=lambda: got.extend(iter(watch.stdout.readline, b"")), daemon=True).start()
            time.sleep(0.8)
            for kind, what in TEST_SEQUENCE:
                if kind == "button" and (what not in spec["buttons"]):
                    continue
                if kind == "stick" and what not in spec["sticks"]:
                    continue
                if kind in ("button", "dpad"):
                    pad.button(what, True)
                    time.sleep(0.05)
                    pad.button(what, False)
                elif kind == "stick":
                    pad.stick(what, 0.7, -0.7)
                    time.sleep(0.05)
                    pad.stick(what, 0, 0)
                else:
                    pad.trigger(what, 1.0)
                    time.sleep(0.05)
                    pad.trigger(what, 0)
                time.sleep(0.05)
            time.sleep(0.8)
            watch.kill()
            text = b"".join(got).decode(errors="replace")
            keys = len(re.findall(r"EV_KEY\s+\S+\s+DOWN", text))
            absn = len(re.findall(r"EV_ABS", text))
            check("kernel events on %s" % node, keys > 0 and absn > 0, "%d key downs, %d abs events" % (keys, absn))
        else:
            check("device node in dumpsys", False)

        if package:
            if not open_controller_screen(device, package):
                check("open Controller screen", False, "no Controller button found")
            else:
                shown = wait_text(device, pad.name, True)
                check("Controller screen lists %r" % pad.name, shown)
                if shots:
                    pad.button("lb", True)
                    pad.stick("left", 0.8, 0)
                    time.sleep(0.4)
                    path = os.path.join(shots, "%s-%s-connected.png" % (device.serial, profile))
                    with open(path, "wb") as f:
                        f.write(device.adb("exec-out", "screencap", "-p", binary=True))
                    pad.button("lb", False)
                    pad.stick("left", 0, 0)
                    print("  screenshot " + path)
    finally:
        pad.disconnect()
    time.sleep(0.5)
    gone = all(d["name"] != pad.name for d in device.probe())
    check("removed from InputManager after disconnect", gone)
    if package:
        check("Controller screen drops it", wait_text(device, pad.name, False))
    return all(checks)


def cmd_verify(device, backend, args):
    profiles = args.profiles or list(PROFILES)
    unknown = [p for p in profiles if p not in PROFILES]
    if unknown:
        raise VpadError("unknown profile %s (have: %s)" % (", ".join(unknown), ", ".join(PROFILES)))
    if args.screenshots:
        os.makedirs(args.screenshots, exist_ok=True)
    print("device %s, API %d, %s backend" % (device.serial or "default", device.sdk, backend))
    failed = [p for p in profiles if not verify_profile(device, backend, p, args.app, args.screenshots)]
    print("PASS" if not failed else "FAIL: " + ", ".join(failed))
    return 0 if not failed else 1


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-s", "--serial", default=os.environ.get("ANDROID_SERIAL"))
    ap.add_argument("--backend", choices=["auto", "json", "native"], default="auto",
                    help="json: /system/bin/uinput (Android 12+); native: the bundled helper on /dev/uinput, "
                         "through su 0 when shell can't open it")
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run", help="scripted or interactive session")
    r.add_argument("script", nargs="?", help="file of commands, '-' or nothing for stdin")
    v = sub.add_parser("verify", help="connect each profile, check it the way an app does, disconnect")
    v.add_argument("profiles", nargs="*", metavar="profile", help="default: all (%s)" % ", ".join(PROFILES))
    v.add_argument("--app", metavar="PACKAGE", help="also open this launcher's Controller screen and look for the pad")
    v.add_argument("--screenshots", metavar="DIR", help="with --app, save a screenshot per profile here")
    sub.add_parser("probe", help="list input devices as InputManager reports them")
    sub.add_parser("profiles", help="list controller profiles")
    args = ap.parse_args()
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))

    if args.cmd == "profiles":
        for k, p in PROFILES.items():
            print("%-10s %04x:%04x  %-62s %s" % (k, p["vid"], p["pid"], p["name"], p["info"]))
        return 0
    device = Device(args.serial)
    try:
        if args.cmd == "probe":
            for d in device.probe():
                print(json.dumps(d))
            return 0
        backend = pick_backend(device, args.backend)
        if args.cmd == "run":
            cmd_run(device, backend, args)
            return 0
        return cmd_verify(device, backend, args)
    except VpadError as e:
        print("vpad: %s" % e, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
