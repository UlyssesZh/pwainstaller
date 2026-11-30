#!/usr/bin/env bash
set -euo pipefail

adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard

# URL handoff tests must reach the browser without stopping at Chrome's first-run UI.
if adb shell pm path com.android.chrome | grep '^package:' > /dev/null; then
	adb shell am set-debug-app --persistent com.android.chrome
	adb shell 'echo "chrome --disable-fre --no-first-run --no-default-browser-check" > /data/local/tmp/chrome-command-line'
fi

adb shell input keyevent KEYCODE_HOME
