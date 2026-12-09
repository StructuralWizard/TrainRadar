package com.metranos.trainradar.nativeapp.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * The motion tokens (docs/design/brand/PROMPT_BRAND_MOTION.md, "Motion
 * tokens"). Screens take their specs from here, never their own numbers.
 *
 * With "Remove animations" on (ANIMATOR_DURATION_SCALE = 0) every spec
 * becomes a fade of at most [REDUCED_MS], staggers and pops go, and [loops]
 * is false so nothing repeats: callers check it before starting [ping].
 */
class Motion(val reduced: Boolean) {
    /** Whether looping animations (the ping) may run. */
    val loops: Boolean get() = !reduced

    /** Press states, chip toggles, the Trains/Buses switch. */
    fun <T> quick(): FiniteAnimationSpec<T> =
        if (reduced) fade() else tween(QUICK_MS, easing = FastOutSlowInEasing)

    /** Search expanding, fades, rows coming in. */
    fun <T> base(): FiniteAnimationSpec<T> =
        if (reduced) fade() else tween(BASE_MS, easing = Emphasized)

    /** Every bottom sheet: More, the train sheet, station boards. */
    fun <T> sheet(): FiniteAnimationSpec<T> =
        if (reduced) fade() else spring(dampingRatio = SHEET_DAMPING, stiffness = SHEET_STIFFNESS)

    /** How long item [index] of a list waits before coming in: 30 ms apart, the first 8 only. */
    fun staggerDelayMs(index: Int): Int =
        if (reduced) 0 else index.coerceIn(0, STAGGER_ITEMS) * STAGGER_MS

    /** Scale for Radi appearing, the favourite star, Pro unlocked: 0.6 → 1.08 → 1. */
    fun pop(): FiniteAnimationSpec<Float> =
        if (reduced) snap()
        else keyframes {
            durationMillis = POP_MS
            POP_FROM at 0 using Emphasized
            POP_PEAK at POP_PEAK_AT using FastOutSlowInEasing
            1f at POP_MS
        }

    /**
     * One ping ring, 0 → 1: scale it to `progress * PING_SCALE` and fade it to
     * `1 - progress`. Loading, the selected live train, refresh. Only while [loops].
     */
    fun ping(): InfiniteRepeatableSpec<Float> =
        infiniteRepeatable(tween(PING_MS, easing = LinearEasing), RepeatMode.Restart)

    private fun <T> fade(): FiniteAnimationSpec<T> = tween(REDUCED_MS, easing = LinearEasing)

    companion object {
        const val QUICK_MS = 120
        const val BASE_MS = 220
        const val STAGGER_MS = 30
        const val STAGGER_ITEMS = 8
        const val POP_MS = 420
        const val POP_PEAK_AT = 260
        const val POP_FROM = 0.6f
        const val POP_PEAK = 1.08f
        const val PING_MS = 1200
        const val PING_SCALE = 1.8f
        const val SHEET_DAMPING = 0.82f
        const val SHEET_STIFFNESS = 380f
        /** The longest anything takes with "Remove animations" on. */
        const val REDUCED_MS = 80

        /** Emphasized decelerate. */
        val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

        /** From Settings.Global.ANIMATOR_DURATION_SCALE: 0 means "Remove animations". */
        fun fromScale(scale: Float) = Motion(reduced = scale == 0f)

        fun animatorScale(context: Context): Float =
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }
}

/** The screen's motion; [ProvideMotion] sets it from the system setting. */
val LocalMotion = staticCompositionLocalOf { Motion(reduced = false) }

/** The current [Motion], following "Remove animations" as it changes. */
@Composable
fun rememberMotion(): Motion {
    val context = LocalContext.current
    var motion by remember { mutableStateOf(Motion.fromScale(Motion.animatorScale(context))) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                motion = Motion.fromScale(Motion.animatorScale(context))
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        context.contentResolver.registerContentObserver(uri, false, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return motion
}

/** Gives [content] the motion that follows "Remove animations". */
@Composable
fun ProvideMotion(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMotion provides rememberMotion(), content = content)
}
