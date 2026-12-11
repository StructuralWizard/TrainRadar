package com.metranos.trainradar.nativeapp.start

/**
 * The native app's own files in the APK: the build's addresses (js/config.js),
 * the country picker's places (areas.json), the bundled reference data
 * (data/) and, in test builds, the bundled feeds (rt/, uk/rt/). Gradle's
 * `nativeAssets` task copies them from the built web bundle (app/www), so
 * they do not depend on the WebView app's copy in assets/public/
 * (docs/plan-native-android.md, "Removing the WebView app's code", step 1).
 */
object AppAssets {
    const val ROOT = "native/"
}
