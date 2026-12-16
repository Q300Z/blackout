package com.maalsi.blackout.app.ui.quiz

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.ProgressKeys
import com.maalsi.blackout.app.data.progressDataStore
import com.maalsi.blackout.app.data.saveQuizResult
import kotlinx.coroutines.flow.map
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.QuizQuestion

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuizScreen(navController: NavHostController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val questions = ContentRepository.quizQuestions
    var index by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var score by rememberSaveable { mutableIntStateOf(0) }
    var finished by rememberSaveable { mutableStateOf(false) }

    val best by context.progressDataStore.data
        .map { it[ProgressKeys.QUIZ_BEST] }
        .collectAsState(initial = null as Int?)
    val attempts by context.progressDataStore.data
        .map { it[ProgressKeys.QUIZ_ATTEMPTS] }
        .collectAsState(initial = null as Int?)

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (finished) "Reflex quiz — result" else "Reflex quiz  ${index + 1}/${questions.size}",
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    titleContentColor = BlackoutColors.Text,
                ),
            )
        },
    ) { innerPadding ->
        ScreenBackground {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!finished) {
                    val question = questions[index]
                    QuestionCard(question, selected, confirmed) { choice ->
                        if (!confirmed) selected = choice
                    }
                    if (confirmed) {
                        ExplanationCard(question)
                        OrangeButton(
                            text = if (index == questions.lastIndex) "See result" else "Next question →",
                            onClick = {
                                if (index == questions.lastIndex) {
                                    finished = true
                                    saveQuizResult(context, scope, score, questions.size)
                                } else {
                                    index += 1
                                    selected = -1
                                    confirmed = false
                                }
                            },
                        )
                    } else {
                        OrangeButton(
                            text = "Validate",
                            enabled = selected >= 0,
                            onClick = {
                                confirmed = true
                                if (selected == questions[index].correctIndex) score += 1
                            },
                        )
                    }
                    Text(
                        text = "No score shown during the quiz · no timer. Knowledge only.",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextDisabled,
                    )
                } else {
                    ResultCard(score, questions.size, best, attempts) {
                        index = 0
                        selected = -1
                        confirmed = false
                        score = 0
                        finished = false
                    }
                }
                SpacerHeight(24.dp)
            }
        }
    }
}

@Composable
private fun QuestionCard(
    question: QuizQuestion,
    selected: Int,
    confirmed: Boolean,
    onSelect: (Int) -> Unit,
) {
    MaalsiCard {
        Text(
            text = question.prompt,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        SpacerHeight(12.dp)
        question.options.forEachIndexed { i, option ->
            val isSelected = i == selected
            val isCorrect = confirmed && i == question.correctIndex
            val border = when {
                isCorrect -> BorderStroke(2.dp, BlackoutColors.Success)
                isSelected && confirmed -> BorderStroke(2.dp, BlackoutColors.Primary)
                isSelected -> BorderStroke(2.dp, BlackoutColors.Primary)
                else -> BorderStroke(1.dp, BlackoutColors.Border)
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { onSelect(i) },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                color = if (isSelected || isCorrect) BlackoutColors.SurfaceRaised else BlackoutColors.Surface,
                border = border,
            ) {
                Row(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = when {
                            isCorrect -> "✓  "
                            isSelected -> "●  "
                            else -> "○  "
                        },
                        color = when {
                            isCorrect -> BlackoutColors.Success
                            isSelected -> BlackoutColors.Primary
                            else -> BlackoutColors.TextDisabled
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = option,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExplanationCard(question: QuizQuestion) {
    MaalsiCard(withBorder = false) {
        Text(
            text = question.explanation,
            style = MaterialTheme.typography.bodyMedium,
            color = BlackoutColors.TextMuted,
        )
    }
}

@Composable
private fun ResultCard(
    score: Int,
    total: Int,
    best: Int?,
    attempts: Int?,
    onRestart: () -> Unit,
) {
    MaalsiCard {
        Text(
            text = "You got $score / $total",
            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
            color = BlackoutColors.Primary,
        )
        SpacerHeight(8.dp)
        Text(
            text = when {
                score == total -> "Perfect. These reflexes are yours now."
                score >= total - 1 -> "Almost perfect. Review the section that tripped you up."
                else -> "No problem — that is why the kit and the card exist. Reread the guide, then retake."
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        SpacerHeight(12.dp)
        Text(
            text = buildString {
                attempts?.let { append("Attempts: $it") }
                best?.let { append(" · Best score: $it/$total") }
            },
            style = MaterialTheme.typography.labelMedium,
            color = BlackoutColors.TextMuted,
        )
    }
    OrangeButton(text = "Retake the quiz", onClick = onRestart)
}