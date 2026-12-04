# Only for CI's shrunk debug build (-Pshrink=true): the instrumented test's
# libraries (Espresso, androidx.test) run inside the app and use its copies
# of these libraries, so they can't be removed there as they are in the
# release build. The app's own code, Capacitor, Cordova and the plugins are
# shrunk and renamed exactly as in the release.
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
-keep class androidx.** { *; }
-keep class com.google.common.** { *; }
-keep class com.google.errorprone.** { *; }
-keep class javax.inject.** { *; }
-keep class org.intellij.** { *; }
-keep class org.jetbrains.** { *; }
-dontwarn **
