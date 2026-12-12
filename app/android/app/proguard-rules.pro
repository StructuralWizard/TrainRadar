# Code shrinking for the release build (R8; app/build.gradle). Keep what is
# found by name at run time; R8 removes and renames the rest.

# Stack traces readable in Play Console (it maps names back with the
# mapping file uploaded with the bundle).
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Our own classes: widgets, workers and activities, loaded by name from the
# manifest and WorkManager. Kept whole.
-keep class com.metranos.trainradar.** { *; }

# Google Play Billing (GooglePlayStore.kt) and its AIDL interface.
-keep class com.android.billingclient.** { *; }
-keep class com.android.vending.billing.** { *; }

# WorkManager creates workers by class name, with this constructor.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# The engine's bindings (UniFFI, docs/plan-native-android.md) call it through
# JNA, which finds its classes, structures and callbacks by name.
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn java.awt.**
