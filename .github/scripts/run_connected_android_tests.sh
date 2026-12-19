#!/usr/bin/env bash
set +e
./gradlew --no-daemon --stacktrace :app:connectedDebugAndroidTest > "$RUNNER_TEMP/connected-android-tests.log" 2>&1
gradle_status=$?
cat "$RUNNER_TEMP/connected-android-tests.log"
exit "$gradle_status"
