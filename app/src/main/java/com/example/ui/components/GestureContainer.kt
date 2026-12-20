package com.example.ui.components

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import com.example.model.AnimationLevel
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Coordinates pointer and scroll ownership between Home background gestures and interactive
 * Home content (app tiles, folders, widgets, clock, page indicator, scrollable grids, pagers).
 *
 * Execution order guarantee for every touch DOWN:
 * 1. [PointerEventPass.Initial] runs top-down: parent [launcherHomeGestures] calls
 *    [resetForNewGesture] first, then any interactive descendant with [markHomeInteractiveChild]
 *    calls [onInteractiveChildDown].
 * 2. [PointerEventPass.Main] runs bottom-up: interactive descendants handle taps/long-presses/
 *    scrolls first (and any scrollable child reports scroll consumption via [nestedScrollConnection]),
 *    and then parent [launcherHomeGestures] evaluates only unconsumed background space gestures.
 */
@Stable
class HomeGestureCoordinator {
    @Volatile
    var startedOnInteractiveChild: Boolean = false
        private set

    @Volatile
    var blockSwipesInCurrentGesture: Boolean = false
        private set

    @Volatile
    var childScrolledInCurrentGesture: Boolean = false
        private set

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset {
            if (source == NestedScrollSource.UserInput &&
                (abs(consumed.x) > 0.5f || abs(consumed.y) > 0.5f)
            ) {
                childScrolledInCurrentGesture = true
            }
            return Offset.Zero
        }
    }

    internal fun resetForNewGesture() {
        startedOnInteractiveChild = false
        blockSwipesInCurrentGesture = false
        childScrolledInCurrentGesture = false
    }

    internal fun onInteractiveChildDown(blockSwipes: Boolean) {
        startedOnInteractiveChild = true
        if (blockSwipes) {
            blockSwipesInCurrentGesture = true
        }
    }

    internal fun markChildScrolled() {
        childScrolledInCurrentGesture = true
    }
}

val LocalHomeGestureCoordinator = compositionLocalOf<HomeGestureCoordinator?> { null }

@Composable
fun ProvideHomeGestureCoordinator(
    coordinator: HomeGestureCoordinator = remember { HomeGestureCoordinator() },
    content: @Composable (HomeGestureCoordinator) -> Unit
) {
    CompositionLocalProvider(LocalHomeGestureCoordinator provides coordinator) {
        content(coordinator)
    }
}

/**
 * Marks an interactive Home surface (app tile, folder tile, clock, page indicator, widget card)
 * so Home background gestures (long-press customize, double-tap, and optionally vertical swipes)
 * never conflict with it.
 *
 * This modifier NEVER consumes pointer events, preserving 100% of child click, long-press,
 * drag, scroll, and native [android.appwidget.AppWidgetHostView] interactions.
 */
@Composable
fun Modifier.markHomeInteractiveChild(
    blockSwipes: Boolean = false
): Modifier {
    val coordinator = LocalHomeGestureCoordinator.current ?: return this
    return this.pointerInput(coordinator, blockSwipes) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                    coordinator.onInteractiveChildDown(blockSwipes = blockSwipes)
                }
            }
        }
    }
}

/**
 * Attaches conflict-free Home screen background gestures:
 * - Vertical swipe up / swipe down (vertical dominance required, aborted if a child scrolls,
 *   consumes pointer events, or blocks swipes such as widgets).
 * - Long-press on empty Home space only (never fires when long-pressing an app, folder, or widget).
 * - Optional double-tap on empty Home space only (never fires when double-tapping an app icon;
 *   when [onDoubleTapHome] is null, zero double-tap tracking occurs).
 * - Guarantees at-most-once execution per recognized gesture.
 * - Completely inactive when [enabled] is false (e.g. Home Edit Mode).
 */
@Composable
fun Modifier.launcherHomeGestures(
    swipeThresholdPx: Float,
    onSwipeUp: () -> Unit,
    onSwipeDown: () -> Unit,
    onLongPressHome: () -> Unit,
    onDoubleTapHome: (() -> Unit)? = null,
    enabled: Boolean = true,
    coordinator: HomeGestureCoordinator? = LocalHomeGestureCoordinator.current
): Modifier {
    if (!enabled) return this

    val latestOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val latestOnSwipeDown by rememberUpdatedState(onSwipeDown)
    val latestOnLongPressHome by rememberUpdatedState(onLongPressHome)
    val latestOnDoubleTapHome by rememberUpdatedState(onDoubleTapHome)

    return this.pointerInput(swipeThresholdPx, coordinator) {
        var lastEmptyTapUpTimeMs = 0L
        var lastEmptyTapPosition = Offset.Zero

        awaitEachGesture {
            // Wait for the primary pointer DOWN on Initial pass so we reset coordinator BEFORE
            // any descendant runs its Initial/Main pass.
            var downId = -1L
            while (downId == -1L) {
                val initialEvent = awaitPointerEvent(PointerEventPass.Initial)
                val firstDown = initialEvent.changes.firstOrNull { it.changedToDownIgnoreConsumed() }
                if (firstDown != null) {
                    coordinator?.resetForNewGesture()
                    downId = firstDown.id.value
                }
            }

            // Now inspect the same DOWN on Main pass (AFTER interactive descendants have marked
            // coordinator and/or consumed the event).
            val mainDownEvent = awaitPointerEvent(PointerEventPass.Main)
            val downChange = mainDownEvent.changes.firstOrNull { it.id.value == downId }
                ?: return@awaitEachGesture

            val touchSlop = viewConfiguration.touchSlop
            val doubleTapSlop = touchSlop * 3f
            val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
            val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis

            val startedOnChild = (coordinator?.startedOnInteractiveChild == true) || downChange.isConsumed
            val swipesBlocked = (coordinator?.blockSwipesInCurrentGesture == true) || downChange.isConsumed
            val downPos = downChange.position
            val downTimeMs = downChange.uptimeMillis

            if (startedOnChild) {
                // Any tap on an interactive child invalidates a pending empty-space double-tap.
                lastEmptyTapUpTimeMs = 0L
            }

            var gestureHandled = false
            var swipeAborted = swipesBlocked
            var movedPastSlop = false
            var childConsumedAny = downChange.isConsumed
            var lastUpTimeMs = downTimeMs
            var lastUpPosition = downPos
            var pointerReleasedNormally = false
            var currentPos = downPos

            while (true) {
                val elapsedMs = (lastUpTimeMs - downTimeMs).coerceAtLeast(0L)
                val canStillLongPress = !startedOnChild &&
                    !gestureHandled &&
                    !movedPastSlop &&
                    !childConsumedAny &&
                    coordinator?.childScrolledInCurrentGesture != true

                val remainingLongPressMs = (longPressTimeoutMs - elapsedMs).coerceAtLeast(1L)

                val event = if (canStillLongPress) {
                    withTimeoutOrNull(remainingLongPressMs) {
                        awaitPointerEvent(PointerEventPass.Main)
                    }
                } else {
                    awaitPointerEvent(PointerEventPass.Main)
                }

                if (event == null) {
                    // Long-press timeout elapsed while finger remained stationary on empty Home space
                    if (!startedOnChild &&
                        !gestureHandled &&
                        !movedPastSlop &&
                        !childConsumedAny &&
                        coordinator?.childScrolledInCurrentGesture != true
                    ) {
                        gestureHandled = true
                        swipeAborted = true
                        lastEmptyTapUpTimeMs = 0L
                        latestOnLongPressHome()
                    }
                    // Drain until all pointers are released
                    while (true) {
                        val drainEvent = awaitPointerEvent(PointerEventPass.Main)
                        if (drainEvent.changes.none { it.pressed }) break
                    }
                    break
                }

                val tracked = event.changes.firstOrNull { it.id.value == downId }
                val activePointerCount = event.changes.count { it.pressed }

                // Multi-touch cancels single-finger Home gestures
                if (activePointerCount > 1) {
                    swipeAborted = true
                    childConsumedAny = true
                    lastEmptyTapUpTimeMs = 0L
                }

                if (tracked != null) {
                    if (tracked.isConsumed ||
                        coordinator?.childScrolledInCurrentGesture == true ||
                        coordinator?.blockSwipesInCurrentGesture == true
                    ) {
                        childConsumedAny = true
                        swipeAborted = true
                    }

                    currentPos = tracked.position
                    lastUpTimeMs = tracked.uptimeMillis
                    lastUpPosition = tracked.position

                    val dx = currentPos.x - downPos.x
                    val dy = currentPos.y - downPos.y
                    val dist = hypot(dx, dy)
                    if (dist > touchSlop) {
                        movedPastSlop = true
                    }

                    // Clearly dominant horizontal drag (or actual HorizontalPager scroll via childScrolled/isConsumed)
                    // aborts vertical Home swipes, while tiny early thumb roll does not prematurely kill a vertical flick.
                    if (!swipeAborted &&
                        abs(dx) > swipeThresholdPx * 0.6f &&
                        abs(dx) > abs(dy) * 1.25f
                    ) {
                        swipeAborted = true
                    }

                    if (!gestureHandled &&
                        !swipeAborted &&
                        !tracked.isConsumed &&
                        abs(dy) >= swipeThresholdPx &&
                        abs(dy) > abs(dx) * 1.5f
                    ) {
                        gestureHandled = true
                        lastEmptyTapUpTimeMs = 0L
                        tracked.consume()
                        if (dy < 0f) {
                            latestOnSwipeUp()
                        } else {
                            latestOnSwipeDown()
                        }
                    }

                    if (tracked.changedToUpIgnoreConsumed() || !tracked.pressed) {
                        pointerReleasedNormally = tracked.changedToUpIgnoreConsumed()
                        // Drain any remaining pointers if multi-touch occurred
                        if (event.changes.none { it.pressed }) {
                            break
                        }
                    }
                } else if (event.changes.none { it.pressed }) {
                    break
                }
            }

            // Evaluate empty-space double-tap only when registered, unconsumed, on empty space,
            // and neither swipe nor long-press fired.
            val doubleTapCallback = latestOnDoubleTapHome
            if (doubleTapCallback != null &&
                pointerReleasedNormally &&
                !gestureHandled &&
                !startedOnChild &&
                !movedPastSlop &&
                !childConsumedAny &&
                coordinator?.childScrolledInCurrentGesture != true
            ) {
                val sincePrevMs = lastUpTimeMs - lastEmptyTapUpTimeMs
                val distFromPrev = hypot(
                    lastUpPosition.x - lastEmptyTapPosition.x,
                    lastUpPosition.y - lastEmptyTapPosition.y
                )
                if (lastEmptyTapUpTimeMs > 0L &&
                    sincePrevMs in 0L..doubleTapTimeoutMs &&
                    distFromPrev <= doubleTapSlop
                ) {
                    lastEmptyTapUpTimeMs = 0L
                    doubleTapCallback()
                } else {
                    lastEmptyTapUpTimeMs = lastUpTimeMs
                    lastEmptyTapPosition = lastUpPosition
                }
            } else if (movedPastSlop || gestureHandled || startedOnChild || childConsumedAny) {
                lastEmptyTapUpTimeMs = 0L
            }
        }
    }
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
