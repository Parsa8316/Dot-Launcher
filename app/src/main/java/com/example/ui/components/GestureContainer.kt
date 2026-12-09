package com.example.ui.components

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import com.example.model.AnimationLevel

/**
 * Attaches lightweight home-screen vertical swipe gestures (configurable swipe up & swipe down),
 * optional double-tap on empty Home space, and long-press customization menu detection.
 *
 * When [onDoubleTapHome] is null, double-tap detection is not registered so single-tap and
 * long-press gestures incur zero additional disambiguation delay.
 */
fun Modifier.launcherHomeGestures(
    swipeThresholdPx: Float,
    onSwipeUp: () -> Unit,
    onSwipeDown: () -> Unit,
    onLongPressHome: () -> Unit,
    onDoubleTapHome: (() -> Unit)? = null
): Modifier = this
    .pointerInput(onLongPressHome, onDoubleTapHome) {
        detectTapGestures(
            onDoubleTap = onDoubleTapHome?.let { callback -> { callback() } },
            onLongPress = { onLongPressHome() }
        )
    }
    .pointerInput(swipeThresholdPx, onSwipeUp, onSwipeDown) {
        var totalDragY = 0f
        var triggered = false
        detectVerticalDragGestures(
            onDragStart = {
                totalDragY = 0f
                triggered = false
            },
            onDragEnd = {
                totalDragY = 0f
                triggered = false
            },
            onDragCancel = {
                totalDragY = 0f
                triggered = false
            },
            onVerticalDrag = { _, dragAmount ->
                if (triggered) return@detectVerticalDragGestures
                totalDragY += dragAmount
                if (totalDragY <= -swipeThresholdPx) {
                    triggered = true
                    onSwipeUp()
                } else if (totalDragY >= swipeThresholdPx) {
                    triggered = true
                    onSwipeDown()
                }
            }
        )
    }

/**
 * Computes effective transition duration respecting both user launcher settings and
 * Android's system-wide ANIMATOR_DURATION_SCALE accessibility/developer setting.
 */
fun resolveEffectiveAnimationMs(
    context: Context,
    level: AnimationLevel,
    baseMs: Int = 180
): Int {
    if (level == AnimationLevel.OFF) return 0
    val systemScale = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
    }.getOrDefault(1f)
    if (systemScale <= 0f) return 0
    val multiplier = when (level) {
        AnimationLevel.STANDARD -> 1f
        AnimationLevel.REDUCED -> 0.5f
        AnimationLevel.OFF -> 0f
    }
    return (baseMs * multiplier * systemScale).toInt().coerceIn(0, 350)
}
