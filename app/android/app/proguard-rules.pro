# Code shrinking for the release build (R8; app/build.gradle). Keep what is
# found by name at run time; R8 removes and renames the rest.

# Stack traces readable in Play Console (it maps names back with the
# mapping file uploaded with the bundle).
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Our own classes: the plugin, widgets, workers and activities, loaded by
# name from the manifest, Capacitor and WorkManager. Small; kept whole.
-keep class com.metranos.trainradar.** { *; }

# Capacitor: the bridge, and plugins found by their annotation and called
# by method name from JavaScript.
-keep class com.getcapacitor.** { *; }
-keep @com.getcapacitor.annotation.CapacitorPlugin class * { *; }
-keep class * extends com.getcapacitor.Plugin { *; }
-keep class com.capacitorjs.** { *; }

# Cordova (cordova-plugin-purchase through Capacitor's Cordova bridge):
# plugins created from config.xml by class name.
-keep class org.apache.cordova.** { *; }
-keep class * extends org.apache.cordova.CordovaPlugin { *; }
-keep class cc.fovea.** { *; }

# Google Play Billing (the purchase plugin) and its AIDL interface.
-keep class com.android.billingclient.** { *; }
-keep class com.android.vending.billing.** { *; }

# WebView bridges.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# WorkManager creates workers by class name, with this constructor.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

-dontwarn org.apache.cordova.**
-dontwarn com.getcapacitor.**

# The engine's bindings (UniFFI, docs/plan-native-android.md) call it through
# JNA, which finds its classes, structures and callbacks by name.
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn java.awt.**
