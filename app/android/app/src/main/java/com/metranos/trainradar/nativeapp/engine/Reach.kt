package com.metranos.trainradar.nativeapp.engine

import android.os.Build

/**
 * `java.lang.ref.Reference.reachabilityFence` for every Android the app
 * installs on. UniFFI's generated Kotlin calls it to keep an object alive
 * while its handle is in use on the Rust side; Android has it from 9 (API
 * 28). The build points the generated calls here (app/build.gradle,
 * engineBindings).
 */
object Reach {
    /** Written and cleared on the older Androids: the object is reachable until that write. */
    @Volatile
    private var held: Any? = null

    @JvmStatic
    fun fence(o: Any?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            java.lang.ref.Reference.reachabilityFence(o)
        } else {
            held = o
            held = null
        }
    }
}
