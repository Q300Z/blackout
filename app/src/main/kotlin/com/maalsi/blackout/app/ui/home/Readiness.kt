package com.maalsi.blackout.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.maalsi.blackout.app.data.ProgressKeys
import com.maalsi.blackout.app.data.progressDataStore
import com.maalsi.blackout.data.ContentRepository
import kotlinx.coroutines.flow.first

/**
 * Snapshot of the three "be prepared" progressions, read from the local
 * ProgressStore (DataStore Preferences): emergency kit checklist, reflex quiz
 * best score, guide sections opened. Pure data — no Android dependencies —
 * so the Home readiness card stays trivially testable.
 */
data class Readiness(
    val kitPacked: Int,
    val kitTotal: Int,
    val quizBest: Int?,
    val quizAttempts: Int,
    val quizTotal: Int,
    val guidesRead: Int,
    val guidesTotal: Int,
) {
    val kitDone: Boolean get() = kitTotal > 0 && kitPacked >= kitTotal
    /** Quiz counts as completed once the best score is perfect. */
    val quizDone: Boolean get() = quizBest != null && quizBest >= quizTotal
    val guidesDone: Boolean get() = guidesTotal > 0 && guidesRead >= guidesTotal

    /** Global progression: mean of the three per-step fractions. */
    val overall: Float
        get() {
            fun frac(done: Int, total: Int) = if (total <= 0) 0f else done.toFloat() / total
            return (frac(kitPacked, kitTotal) +
                frac(quizBest ?: 0, quizTotal) +
                frac(guidesRead, guidesTotal)) / 3f
        }

    /** Nudge shown under the progress bar; changes with the progression. */
    fun encouragement(): String = when {
        !kitDone -> "Start by packing your kit."
        !quizDone -> "Nice! Now take the reflex quiz."
        !guidesDone -> "Great reflexes. Now read the guides."
        else -> "You're prepared. Stay safe!"
    }

    companion object {
        fun empty(): Readiness = Readiness(
            kitPacked = 0,
            kitTotal = ContentRepository.kitItems.size,
            quizBest = null,
            quizAttempts = 0,
            quizTotal = ContentRepository.quizQuestions.size,
            guidesRead = 0,
            guidesTotal = ContentRepository.sections.size,
        )

        fun of(prefs: Preferences): Readiness {
            val checked = prefs[ProgressKeys.KIT_CHECKED] ?: emptySet()
            val read = prefs[ProgressKeys.READ_SECTIONS] ?: emptySet()
            return Readiness(
                kitPacked = ContentRepository.kitItems.count { it.id in checked },
                kitTotal = ContentRepository.kitItems.size,
                quizBest = prefs[ProgressKeys.QUIZ_BEST],
                quizAttempts = prefs[ProgressKeys.QUIZ_ATTEMPTS] ?: 0,
                quizTotal = ContentRepository.quizQuestions.size,
                guidesRead = ContentRepository.sections.count { it.id.toString() in read },
                guidesTotal = ContentRepository.sections.size,
            )
        }
    }
}

/**
 * [Readiness] as observed state, mirroring the ActiveAlerts helper pattern:
 * read once when entering composition and re-read on every RESUME, so the
 * Home counters are always fresh when the user comes back from the kit,
 * quiz or guide screens.
 */
@Composable
fun rememberReadiness(trigger: Any? = Unit): Readiness {
    val context = LocalContext.current
    var readiness by remember { mutableStateOf(Readiness.empty()) }
    LaunchedEffect(trigger) {
        readiness = Readiness.of(context.progressDataStore.data.first())
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            readiness = Readiness.of(context.progressDataStore.data.first())
        }
    }
    return readiness
}