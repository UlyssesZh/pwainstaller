#!/usr/bin/env bash
set -euo pipefail

adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard

# The API 24 image's preinstalled Messenger can crash over unrelated test windows.
if [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == '24' ]] && \
	adb shell pm path com.google.android.apps.messaging | grep '^package:' > /dev/null; then
	adb shell pm disable-user --user 0 com.google.android.apps.messaging
fi

# URL handoff tests must reach the browser without stopping at Chrome's first-run UI.
if adb shell pm path com.android.chrome | grep '^package:' > /dev/null; then
	adb shell am set-debug-app --persistent com.android.chrome
	adb shell 'echo "chrome --disable-fre --no-first-run --no-default-browser-check" > /data/local/tmp/chrome-command-line'
	if [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 33 ]]; then
		# Chrome's notification primer can otherwise interrupt a later app's test.
		adb shell pm grant com.android.chrome android.permission.POST_NOTIFICATIONS
	fi
	# Include the initialized browser in the clean snapshot for URL-handoff tests.
	adb shell am start -W -a android.intent.action.VIEW -d about:blank -p com.android.chrome
fi

adb shell input keyevent KEYCODE_HOME
