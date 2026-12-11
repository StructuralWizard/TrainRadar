#!/usr/bin/env bash
# Run the native screens' tests (package nativeapp) on the connected
# emulator, with the app and its test APK already installed, and fail when
# any test fails. Used by .github/workflows/android.yml for the runs Gradle
# doesn't drive: a 360 dp wide screen, and Android 8.
#   tools/ci/instrument-native.sh "<what this run is>" <output file>
set -euo pipefail
what="$1"
out="$2"
adb="${ANDROID_HOME:?}/platform-tools/adb"
"$adb" shell am instrument -w \
  -e package com.metranos.trainradar.nativeapp \
  com.metranos.trainradar.test/androidx.test.runner.AndroidJUnitRunner | tee "$out"
# `am instrument` exits 0 whatever the tests did: read its report.
if grep -q '^OK (' "$out" && ! grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$out"; then
  echo "native screens, $what: $(grep '^OK (' "$out")" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
else
  echo "::error::the native screens' tests failed ($what)"
  "$adb" logcat -d > logcat.txt || true
  grep -iE "AndroidRuntime|FATAL|TestRunner" logcat.txt | tail -n 200 || true
  exit 1
fi
