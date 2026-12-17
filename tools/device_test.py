#!/usr/bin/env python3
"""End-to-end test of Metro Keyboard on a device/emulator through adb.

Opens the settings screen's test field, then taps keys and flows words exactly like a finger
would (adb input tap / input motionevent), and checks the text the app received.

usage: python3 tools/device_test.py [-s emulator-5584] [--shots DIR] [--only NAME]
Needs a debug build installed and selected as the input method.
"""
import argparse
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = os.path.expanduser("~/Android/Sdk/platform-tools/adb")
PKG = "com.metrokeyboard"


class Device:
    def __init__(self, serial, shots):
        self.serial = serial
        self.shots = shots
        self.keys = {}
        self.layout = None

    def adb(self, *args, check=True):
        r = subprocess.run([ADB, "-s", self.serial, *args], capture_output=True, text=True)
        if check and r.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)} failed: {r.stderr}")
        return r.stdout

    def sh(self, cmd):
        return self.adb("shell", cmd)

    # ---------------------------------------------------------------- app
    def open_field(self):
        self.sh("logcat -c")
        # a fresh activity (empty field) without killing the keyboard process
        self.sh(f"am start -W -f 0x10008000 -n {PKG}/.ui.SettingsActivity")
        time.sleep(1.0)
        node = self.find_field()
        x1, y1, x2, y2 = node
        self.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
        self.wait_layout()
        self.wait_shown()

    def wait_shown(self, timeout=8.0):
        """taps sent while the keyboard window is still sliding in would land on the app below"""
        end = time.time() + timeout
        while time.time() < end:
            out = self.sh("dumpsys input_method")
            if "mInputShown=true" in out:
                win = self.sh("dumpsys window InputMethod")
                if "isVisible=true" in win or "mViewVisibility=0x0" in win:
                    time.sleep(0.9)
                    return
            time.sleep(0.3)
        raise RuntimeError("keyboard never became visible")

    def find_field(self):
        for _ in range(10):
            self.sh("uiautomator dump /sdcard/ui.xml")
            xml = self.adb("exec-out", "cat", "/sdcard/ui.xml")
            try:
                root = ET.fromstring(xml)
            except ET.ParseError:
                time.sleep(0.5)
                continue
            for n in root.iter("node"):
                if n.get("content-desc") == "test field" or (n.get("class") == "android.widget.EditText"):
                    b = list(map(int, re.findall(r"\d+", n.get("bounds"))))
                    return b
            time.sleep(0.5)
        raise RuntimeError("test field not found")

    def text(self):
        for _ in range(5):
            self.sh("uiautomator dump /sdcard/ui.xml")
            xml = self.adb("exec-out", "cat", "/sdcard/ui.xml")
            try:
                root = ET.fromstring(xml)
            except ET.ParseError:
                time.sleep(0.3)
                continue
            for n in root.iter("node"):
                if n.get("class") == "android.widget.EditText":
                    t = n.get("text") or ""
                    hint = n.get("hint") or ""
                    return "" if t == hint else t
        return None

    def wait_layout(self, want=None, timeout=6.0):
        end = time.time() + timeout
        while time.time() < end:
            log = self.adb("logcat", "-d", "-v", "raw", "-s", "MetroGeom:D")
            blocks = log.split("layout=")
            if len(blocks) > 1:
                last = blocks[-1]
                lines = last.strip().splitlines()
                layout_id = lines[0].split()[0]
                if want is None or layout_id == want:
                    keys = {}
                    for ln in lines[1:]:
                        parts = ln.split("\t")
                        if len(parts) == 4:
                            typ, label, x, y = parts
                            name = label if typ == "CHAR" else typ
                            keys.setdefault(name, (int(x), int(y)))
                            keys.setdefault(typ + ":" + label, (int(x), int(y)))
                    self.keys = keys
                    self.layout = layout_id
                    return keys
            time.sleep(0.3)
        raise RuntimeError(f"no keyboard layout {want or ''} published")

    # ---------------------------------------------------------------- input
    def tap(self, name, hold_ms=None):
        x, y = self.keys[name]
        if hold_ms:
            self.sh(f"input swipe {x} {y} {x} {y} {hold_ms}")
        else:
            self.sh(f"input tap {x} {y}")

    def taps(self, names):
        """many taps in one shell call (faster, realistic rhythm)"""
        cmds = []
        for n in names:
            x, y = self.keys[n]
            cmds.append(f"input tap {x} {y}")
        self.sh("; ".join(cmds))

    def type(self, s):
        names = []
        for c in s:
            if c == " ":
                names.append("SPACE")
            elif c == "\b":
                names.append("BACKSPACE")
            elif c == "\n":
                names.append("ENTER")
            else:
                names.append(c)
        self.taps(names)

    def flow(self, word, jitter=0):
        """slide through the word's keys with intermediate points"""
        pts = []
        prev = None
        for c in word:
            if c == prev:
                continue
            prev = c
            pts.append(self.keys[c])
        if len(pts) == 1:
            pts.append((pts[0][0] + 60, pts[0][1]))
        cmds = [f"input motionevent DOWN {pts[0][0]} {pts[0][1]}"]
        for a, b in zip(pts, pts[1:]):
            for i in (1, 2, 3):
                t = i / 3
                cmds.append(f"input motionevent MOVE {int(a[0] + (b[0] - a[0]) * t)} {int(a[1] + (b[1] - a[1]) * t)}")
        cmds.append(f"input motionevent UP {pts[-1][0]} {pts[-1][1]}")
        self.sh("; ".join(cmds))
        time.sleep(0.4)

    def shot(self, name):
        if not self.shots:
            return
        os.makedirs(self.shots, exist_ok=True)
        data = subprocess.run([ADB, "-s", self.serial, "exec-out", "screencap", "-p"], capture_output=True).stdout
        with open(os.path.join(self.shots, name + ".png"), "wb") as f:
            f.write(data)

    def set_pref(self, key, value):
        """edit the keyboard's shared prefs through run-as (debug builds only)"""
        path = f"shared_prefs/metro_keyboard.xml"
        cur = self.adb("shell", f"run-as {PKG} cat {path}", check=False)
        if "<map" not in cur:
            cur = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n</map>\n"
        cur = re.sub(rf'\s*<(string|boolean) name="{key}"[^>]*?(/>|>.*?</string>)', "", cur, flags=re.S)
        if isinstance(value, bool):
            entry = f'    <boolean name="{key}" value="{str(value).lower()}" />'
        else:
            entry = f'    <string name="{key}">{value}</string>'
        cur = cur.replace("</map>", entry + "\n</map>")
        self.sh(f"am force-stop {PKG}")
        tmp = "/data/local/tmp/mk_prefs.xml"
        p = subprocess.run([ADB, "-s", self.serial, "shell", f"cat > {tmp}"], input=cur, text=True, capture_output=True)
        self.sh(f"run-as {PKG} mkdir -p shared_prefs")
        self.sh(f"run-as {PKG} cp {tmp} {path}")
        # killing our package makes Android fall back to another keyboard: select ours again
        self.sh(f"ime enable {PKG}/.ime.MetroIME")
        self.sh(f"ime set {PKG}/.ime.MetroIME")


# -------------------------------------------------------------------- scenarios

def scenario(fn):
    SCENARIOS.append(fn)
    return fn


SCENARIOS = []


@scenario
def tap_typing_autocap_and_correction(d):
    d.open_field()
    d.shot("01_keyboard_dark")
    d.type("hello world. teh cat ")
    return "Hello world. The cat "


@scenario
def backspace_reverts_correction(d):
    d.open_field()
    d.type("so teh \b")
    return "So teh "


@scenario
def double_space_period(d):
    d.open_field()
    d.type("ok  then")
    return "Ok. Then"


@scenario
def word_flow_sentence(d):
    d.open_field()
    d.flow("hello")
    d.flow("world")
    d.shot("02_after_flow")
    d.type(".")
    return "Hello world."


@scenario
def word_flow_long_words(d):
    d.open_field()
    for w in ["keyboard", "something", "beautiful"]:
        d.flow(w)
    return "Keyboard something beautiful"


@scenario
def shift_and_caps_lock(d):
    d.open_field()
    d.type("a")
    d.taps(["SHIFT", "b", "c"])
    d.taps(["SHIFT", "SHIFT"])
    d.type("de")
    return "ABcDE"


@scenario
def symbols_page(d):
    d.open_field()
    d.type("a")
    d.tap("SYMBOLS")
    d.wait_layout("sym0")
    d.shot("03_symbols")
    d.taps(["1", "2", "@", "#"])
    d.tap("SYMBOL_PAGE")
    d.wait_layout("sym1")
    d.shot("04_symbols_page2")
    d.taps(["€", "π"])
    d.tap("ALPHA")
    d.wait_layout("en")
    d.type("b")
    return "A12@#€πb"


@scenario
def long_press_accents(d):
    d.open_field()
    x, y = d.keys["e"]
    # hold e, slide to the second accent cell (é), release
    d.sh(f"input motionevent DOWN {x} {y}; sleep 0.8")
    d.shot("05_accent_popup")
    unit = abs(d.keys["w"][0] - d.keys["q"][0])
    # cells: e è é ê ... -> two cells to the right is é
    d.sh(f"input motionevent MOVE {x + 2 * unit} {y}; input motionevent UP {x + 2 * unit} {y}")
    d.type("t")
    return "Ét"


@scenario
def suggestion_strip_pick(d):
    d.open_field()
    d.type("keyb")
    d.shot("06_suggestions")
    # pick "Keyboard" from the strip via uiautomator
    d.sh("uiautomator dump /sdcard/ui.xml")
    return None  # visual check only


@scenario
def enter_and_newline(d):
    d.open_field()
    d.type("one\ntwo")
    return "One\nTwo"


@scenario
def emoji_panel(d):
    d.open_field()
    d.type("hi")
    d.tap("EMOJI")
    time.sleep(0.8)
    d.shot("07_emoji")
    return None


@scenario
def turkish_layout(d):
    d.set_pref("languages", "tr,en")
    d.set_pref("current_lang", "tr")
    d.open_field()
    d.wait_layout("tr")
    d.shot("08_turkish")
    d.type("gunaydin nasilsin ")
    d.flow("merhaba")
    d.flow("dünya")
    out = d.text()
    d.set_pref("languages", "en")
    d.set_pref("current_lang", "en")
    return ("Günaydın nasılsın merhaba dünya", out)


@scenario
def turkish_tinyfix(d):
    """tinyfix: a name's apostrophe at space, then the sentence pass at the full stop (de/da)"""
    d.set_pref("languages", "tr,en")
    d.set_pref("current_lang", "tr")
    d.open_field()
    d.wait_layout("tr")
    time.sleep(3.0)   # tinyfix loads on the engine worker after the dictionary
    d.type("yarın ankaraya gideceğim. bende geldim.")
    time.sleep(2.5)   # the sentence pass runs on the worker
    d.shot("11_tinyfix")
    out = d.text()
    d.set_pref("languages", "en")
    d.set_pref("current_lang", "en")
    return ("Yarın Ankara'ya gideceğim. Ben de geldim.", out)


@scenario
def turkish_pause_pass_undo(d):
    """tinyfix: a typing pause checks the sentence; backspace right after undoes it"""
    d.set_pref("languages", "tr,en")
    d.set_pref("current_lang", "tr")
    d.open_field()
    d.wait_layout("tr")
    time.sleep(3.0)
    d.type("bende geldim ")
    time.sleep(2.5)   # ~1 s pause, then the pass on the worker
    fixed = d.text()
    d.type("\b")
    time.sleep(0.8)
    out = d.text()
    d.set_pref("languages", "en")
    d.set_pref("current_lang", "en")
    return ("Ben de geldim |Bende geldim ", f"{fixed}|{out}")


@scenario
def light_theme(d):
    d.set_pref("theme", "light")
    d.open_field()
    d.shot("09_light")
    d.type("fine ")
    time.sleep(0.5)
    out = d.text()
    d.set_pref("theme", "dark")
    return ("Fine ", out)


@scenario
def system_spell_checker(d):
    d.sh("settings put secure spell_checker_enabled 1")
    d.sh(f"settings put secure selected_spell_checker {PKG}/.spell.MetroSpellChecker")
    d.open_field()
    # typed straight into the app (not through the keyboard) so nothing gets autocorrected
    d.sh("input text 'This%sis%sa%stset%sof%sthe%sspel%schecker%s'")
    time.sleep(2.5)
    d.shot("10_spell_checker")
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("-s", default="emulator-5584")
    ap.add_argument("--shots", default=None)
    ap.add_argument("--only", default=None)
    a = ap.parse_args()
    d = Device(a.s, a.shots)
    # start from a keyboard that has learned nothing
    d.sh(f"run-as {PKG} sh -c 'rm -f files/history_*.txt'")
    d.sh(f"am force-stop {PKG}")
    d.sh(f"ime enable {PKG}/.ime.MetroIME")
    d.sh(f"ime set {PKG}/.ime.MetroIME")
    failed = 0
    for fn in SCENARIOS:
        if a.only and a.only not in fn.__name__:
            continue
        try:
            want = fn(d)
            got = None
            if isinstance(want, tuple):
                want, got = want
            elif want is not None:
                time.sleep(0.5)
                got = d.text()
            if want is None:
                print(f"[shot] {fn.__name__}")
            elif got == want:
                print(f"[ ok ] {fn.__name__}: {got!r}")
            else:
                failed += 1
                print(f"[FAIL] {fn.__name__}: got {got!r}, want {want!r}")
        except Exception as e:  # keep going
            failed += 1
            print(f"[ERR ] {fn.__name__}: {e}")
    print("failed:", failed)
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
