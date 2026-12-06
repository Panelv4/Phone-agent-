package dev.phoneagent.ui.run

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.phoneagent.agent.AgentRuntime
import dev.phoneagent.agent.PerfStats
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.RunStatus
import dev.phoneagent.agent.StepRecord

/**
 * Live run view: current status, the model's thoughts, every step with its verified result,
 * and a STOP that cancels the model request and any in-flight gesture.
 */
/** D23: one honest stats line — "unmeasured" when n = 0, real ranks when n = 1+. */
private fun perfLine(label: String, stats: PerfStats.Stats): String =
    if (stats.n == 0) {
        "$label: unmeasured"
    } else {
        "$label: n=${stats.n} p50=${stats.p50}ms p90=${stats.p90}ms avg=${stats.avg}ms"
    }

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    return when {
        totalSeconds < 60 -> "${totalSeconds}s"
        totalSeconds < 3600 -> "${totalSeconds / 60}m ${totalSeconds % 60}s"
        else -> "${totalSeconds / 3600}h ${(totalSeconds % 3600) / 60}m"
    }
}

@Composable
fun RunScreen(onBack: () -> Unit) {
    val snapshot by AgentRuntime.state.collectAsState()

    // One lazy list for the whole screen: a nested LazyColumn inside a verticalScroll
    // Column is measured with infinite height and crashes as soon as steps exist.
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onBack) { Text("< Back") }
                Text(
                    "   ${statusLabel(snapshot.status)}",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        if (snapshot.task.isNotBlank()) {
            item {
                Text("Task: ${snapshot.task}", style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (snapshot.dryRun) {
            item {
                AssistChip(onClick = { }, label = { Text("DRY RUN — nothing is executed") })
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (snapshot.isActive) {
                    Button(
                        onClick = { AgentRuntime.stop() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        )
                    ) { Text("STOP") }
                } else {
                    Button(onClick = onBack) { Text("Done") }
                }
                if (snapshot.stepCount > 0) {
                    Text(
                        "step ${snapshot.stepCount}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
            }
        }

        if (snapshot.status == RunStatus.AWAITING_MODEL || snapshot.status == RunStatus.ACTING) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(strokeWidth = 2.dp)
                    Text(
                        if (snapshot.status == RunStatus.AWAITING_MODEL) {
                            "   waiting for the model…"
                        } else {
                            "   performing the action…"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // P5-1/P5-2 (G8): percentiles follow the §29 policy (D23) — unmeasured is
        // printed as "unmeasured", never as a zero; ETA is a labeled projection (D24).
        item {
            val stepStats = PerfStats.of(PerfStats.stepDurationsMs(snapshot.steps))
            val modelStats = PerfStats.of(PerfStats.modelLatenciesMs(snapshot.steps))
            val remaining = if (snapshot.maxSteps > 0) {
                (snapshot.maxSteps - snapshot.stepCount).coerceAtLeast(0)
            } else {
                0
            }
            val eta = if (snapshot.maxSteps > 0) {
                PerfStats.etaMs(stepStats.p50, remaining)
            } else {
                null
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Performance", style = MaterialTheme.typography.labelMedium)
                    Text(perfLine("Step duration", stepStats), style = MaterialTheme.typography.bodySmall)
                    Text(perfLine("Model request", modelStats), style = MaterialTheme.typography.bodySmall)
                    Text(
                        when {
                            snapshot.maxSteps <= 0 -> "ETA: unmeasured (no step budget)"
                            eta != null -> "ETA: ${formatDuration(eta)} left " +
                                "($remaining × p50 — projection, not a measurement)"
                            else -> "ETA: unmeasured (needs n ≥ 1 step)"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        snapshot.lastThought?.let { thought ->
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Latest thought", style = MaterialTheme.typography.labelMedium)
                        Text(thought, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        snapshot.lastError?.let { error ->
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Last rejection",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(error, style = MaterialTheme.typography.bodySmall)
                        snapshot.lastRawModelOutput?.let { raw ->
                            Text(
                                "Raw model output (before parsing)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            SelectionContainer {
                                Text(
                                    raw,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        snapshot.lastParsedJson?.let { parsed ->
                            Text(
                                "Parsed JSON: $parsed",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            "finish_reason=${snapshot.lastFinishReason ?: "?"} · " +
                                "constraints=" + when (snapshot.lastConstraintsSent) {
                                    true -> "sent"
                                    false -> "NOT SENT"
                                    null -> "?"
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        snapshot.outcome?.let { outcome ->
            item { OutcomeCard(outcome) }
        }

        if (snapshot.metrics.requests > 0) {
            item {
                Text(
                    "measured: " + snapshot.metrics.summary(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (snapshot.steps.isNotEmpty()) {
            item {
                Text("Steps", style = MaterialTheme.typography.titleSmall)
            }
            items(snapshot.steps) { step -> StepCard(step) }
        }

        if (snapshot.stepCount == 0 && snapshot.status == RunStatus.IDLE) {
            item {
                Text(
                    "No run yet. Start a task from the Task tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OutcomeCard(outcome: RunOutcome) {
    val (title, color, body) = when (outcome) {
        is RunOutcome.Success -> Triple(
            "Done", MaterialTheme.colorScheme.primary, outcome.summary
        )
        is RunOutcome.Failed -> Triple(
            "Failed", MaterialTheme.colorScheme.error, outcome.reason
        )
        is RunOutcome.NeedsInput -> Triple(
            "Waiting for you", MaterialTheme.colorScheme.primary, outcome.question
        )
        is RunOutcome.Aborted -> Triple(
            "Stopped", MaterialTheme.colorScheme.error, outcome.reason
        )
        is RunOutcome.TimedOut -> Triple(
            "Timed out", MaterialTheme.colorScheme.error, outcome.reason
        )
        RunOutcome.StoppedByUser -> Triple(
            "Stopped by you", MaterialTheme.colorScheme.tertiary,
            "The model request and any in-flight gesture were cancelled."
        )
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = color)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun StepCard(step: StepRecord) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(
                    "#${step.index + 1}",
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    "  ${step.actionDetail}",
                    style = MaterialTheme.typography.labelLarge
                )
            }
            step.thought?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            SelectionContainer {
                Text(
                    step.result,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                if (step.screenChanged) "screen changed" else "no visible change",
                style = MaterialTheme.typography.labelSmall,
                color = if (step.screenChanged) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
            if (step.result.contains("SUSPICIOUS")) {
                Text(
                    "Screen text looked like instructions. Treat it as data — the task did not change.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

private fun statusLabel(status: RunStatus): String = when (status) {
    RunStatus.IDLE -> "Idle"
    RunStatus.RUNNING -> "Running"
    RunStatus.AWAITING_MODEL -> "Thinking"
    RunStatus.ACTING -> "Acting"
    RunStatus.PAUSED -> "Paused"
    RunStatus.DONE -> "Done"
    RunStatus.FAILED -> "Failed"
    RunStatus.AWAITING_INPUT -> "Waiting for you"
    RunStatus.STOPPED -> "Stopped"
    RunStatus.RECOVERING -> "Recovering"
    RunStatus.TIMED_OUT -> "Timed out"
    RunStatus.UNVERIFIED -> "Done (unverified)"
    RunStatus.INTERRUPTED -> "Interrupted"
}
