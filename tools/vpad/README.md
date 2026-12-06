# vpad: virtual hardware gamepads

`vpad.py` plugs virtual controllers into an Android emulator or device through the kernel's uinput. Each pad is a real evdev device. Android gives it a real device id, `SOURCE_GAMEPAD | SOURCE_JOYSTICK` and a key layout, and apps get the same `KeyEvent`s and `MotionEvent`s that a USB or Bluetooth controller sends. `PadDevices.isPad` returns true for it.

## Backends

| Backend | When | How |
| --- | --- | --- |
| `json` | Android 12+ (`/system/bin/uinput` exists), used by default there | `adb shell uinput -` reads JSON on stdin as the shell user |
| `native` | older Android, used by default there | `vpad_uinput` (built from `vpad_uinput.c`) on `/dev/uinput`, through `su 0` when the shell user can't open it |

Each pad is one `adb shell` process. Closing it removes the device, so a disconnect is a real unplug, even while buttons are held. `build.sh` builds the helper (arm64, x86_64) and `vpad_probe.dex` into `build/`. It needs the NDK and a JDK, and `vpad.py` runs it on first use.

`vpad_probe.dex` runs on the device with `app_process`. It prints each `InputDevice` with its sources, `isVirtual`, `hasKeys` and joystick axes, as the InputManager reports them. Run `vpad.py probe` to see the output.

## Profiles

| Profile | Id | What it covers |
| --- | --- | --- |
| `xbox` | 045e:0b13, Bluetooth | right stick on Z/RZ, analog-only triggers on BRAKE/GAS, Guide |
| `dualsense` | 054c:0ce6, USB | hid-playstation layout: right stick on RX/RY, each trigger sends ABS_Z/ABS_RZ and BTN_TL2/BTN_TR2 |
| `noguide` | 2dc8:3106 | no BTN_MODE, so `hasKeys(KEYCODE_BUTTON_MODE)` is false; digital triggers |
| `rxry` | 0810:0001 | generic HID pad, right stick on RX/RY, digital triggers |
| `dpad_keys` | 0583:2061 | d-pad as KEY_UP/DOWN/LEFT/RIGHT (DPAD_* keycodes), no hat, left stick only |

## Usage

Take the emulator lock around each run:

```sh
L=$PL_EMU_LOCK   # path to your emulator lock script
$L emulator-5554 me -- tools/vpad/vpad.py -s emulator-5554 verify                       # all profiles
$L emulator-5556 me -- tools/vpad/vpad.py -s emulator-5556 verify noguide --app com.phonelauncher --screenshots /tmp/shots
$L emulator-5554 me -- tools/vpad/vpad.py -s emulator-5554 run tools/vpad/examples/two-pads-hotplug.vpad
echo "connect noguide; controller com.phonelauncher; chord select start 400; disconnect" | tools/vpad/vpad.py -s emulator-5554 run
tools/vpad/vpad.py -s emulator-5554 run          # interactive prompt
tools/vpad/vpad.py profiles
```

`verify` connects each profile and then runs these checks:

1. The pad has a real device id, is not virtual, and has both sources.
2. The vendor and product ids match the profile.
3. `KEYCODE_BUTTON_MODE` is present exactly when the profile has a Guide button.
4. The pad reports its joystick axes.
5. LB/RB, the d-pad, the sticks and the triggers send events that `getevent` reads on the device node.
6. With `--app`, the launcher's Controller screen lists the pad.
7. After the unplug, the pad is gone from the InputManager and from the screen.

Session commands go one per line, or several on a line split by `;`:

```
connect <profile> [name]      add a pad and make it current (2+ pads at once are fine)
disconnect [n|all]            unplug the current pad, pad n, or all
pad <n>  /  @n <command>      switch the current pad / target pad n for one command
press <btn> [ms]   down <btn>   up <btn>   chord <btn1> <btn2> [ms]
stick <left|right> <x> <y>    -1..1, positive y is down
trigger <left|right> <0..1>   hat <x> <y>   sleep <ms>
probe   list   controller <package>   ui <text>   shell <cmd>   screenshot <file.png>
```

Buttons: `a b x y lb rb lt rt select start mode l3 r3 up down left right` (also `guide`, `home`, `back`, `menu`, `cross`, `circle`, `square`, `triangle`, `l1`, `r1`, `l2`, `r2`).

Warning: apps that ignore a pad key get a fallback key from `Generic.kcm`. A becomes DPAD_CENTER, B becomes BACK, X becomes DEL and Y becomes SPACE. Start becomes DPAD_CENTER, Select becomes MENU and Mode becomes HOME. These keys act on whatever app is in front. For that reason, `verify` sends only LB/RB, triggers, sticks and d-pad input. Have the app under test in front before you send other buttons.
