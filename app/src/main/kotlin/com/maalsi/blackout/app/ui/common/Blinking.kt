package com.maalsi.blackout.app.ui.common

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha

/**
 * P4d — "waiting for the mesh" pulse. A shared, gentle opacity oscillation
 * (1 → 0.3, ~1.2 s cycle) used wherever something is queued and waiting for
 * a link to come back (transmission rows, message bubbles).
 *
 * Deliberately NOT a spinner (no work is in progress) and NOT a static icon
 * (which reads as "stuck/blocked"): the slow blink says "alive, waiting, and
 * it will retry on its own".
 */
@Composable
fun blinkAlpha(): Float {
    val transition = rememberInfiniteTransition(label = "blink")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 600, easing = LinearOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "blinkAlpha",
    )
    return alpha
}

/** Convenience modifier: apply the waiting pulse to any composable. */
@Composable
fun Modifier.blinking(): Modifier = this.alpha(blinkAlpha())