#!/usr/bin/env bash
# Emulator check for long-press in the note editor (1080x2400 screen, a note open with the lines "milk", "eggs", "bread and butter"
# at y 490, 560, 630 and "call the plumber" at y 800). Black-box: it types after each press and reads the note's text back.
#   a long press past the end of a line puts the caret there (typing adds to the line);
#   a long press on a word selects that word (typing replaces it).
# Run against a throwaway note on a demo server, never a real one. Usage: EMU_ADB="adb -s emulator-5554" scripts/check-long-press.sh
set -eu
here=$(dirname "$0")
ADB=${EMU_ADB:-adb}
text() { $ADB shell uiautomator dump /sdcard/ui.xml >/dev/null; $ADB exec-out cat /sdcard/ui.xml | grep -o 'text="[^"]*"' | sed 's/&#10;/\n/g'; }
press() { $ADB shell input swipe "$1" "$2" "$1" "$2" 900; sleep 1.5; }
tap() { $ADB shell input tap "$1" "$2"; sleep 1; }
fail() { echo "FAIL: $1"; exit 1; }

tap 700 1100                                  # empty space below the text: drop any selection
press 800 630                                 # far right of "bread and butter"
$ADB shell input text Z; sleep 1
text | grep -q 'bread and butter.*Z' || fail "a long press past the end of a line should put the caret there"
echo "ok - long press past the end of a line places the caret"

tap 700 1100
press 150 800                                 # on the word "the" in "call the plumber"
$ADB shell input text Y; sleep 1
text | grep -q 'call Y plumber' || fail "a long press on a word should select it"
echo "ok - long press on a word selects the word"
echo "all checks passed"
