@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.shounak.localmeshai.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shounak.localmeshai.advisor.DeviceProfile
import com.shounak.localmeshai.advisor.FitLevel
import com.shounak.localmeshai.advisor.ModelFit
import com.shounak.localmeshai.advisor.ModelFitScorer
import com.shounak.localmeshai.advisor.ModelStyle
import com.shounak.localmeshai.advisor.UseCase
import com.shounak.localmeshai.models.ModelInfo
import com.shounak.localmeshai.models.ModelStatus
import com.shounak.localmeshai.utils.GlassDispersionCard
import com.shounak.localmeshai.utils.ModelMemoryAssessment
import dev.chrisbanes.haze.HazeState
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val UNAVAILABLE_STATUSES = setOf(ModelStatus.ComingSoon, ModelStatus.Blocked, ModelStatus.NeedsConversion)

/** Production RAM estimate for the advisor: the same math as Solus' load guard (advice only). */
private val advisorEstimate: (ModelInfo, Int) -> Double? = { model, contextTokens ->
    ModelMemoryAssessment.estimate(model, contextTokens)?.requiredGiB
}

/** Fit of one model on this device, using the production RAM estimate. */
internal fun assessModelFit(model: ModelInfo, device: DeviceProfile): ModelFit =
    ModelFitScorer.assess(model, device, advisorEstimate)

@Composable
internal fun ModelAdvisorCard(
    hazeState: HazeState,
    device: DeviceProfile?,
    models: List<ModelInfo>,
    onRemeasure: () -> Unit,
    modifier: Modifier = Modifier
) {
    var useCase by rememberSaveable { mutableStateOf(UseCase.Chat) }
    // Selected style names (List<String> so it survives rememberSaveable); multi-select filter.
    var styleFilterNames by rememberSaveable { mutableStateOf(listOf<String>()) }
    val styleFilter: Set<ModelStyle> = styleFilterNames
        .mapNotNull { name -> ModelStyle.entries.firstOrNull { it.name == name } }
        .toSet()
    var preferredStyle by rememberSaveable { mutableStateOf<ModelStyle?>(null) }
    // Only models the user can actually get; keyed on ids+status so recomposition doesn't re-rank.
    val candidates = models.filter { it.status !in UNAVAILABLE_STATUSES }
    val candidatesKey = candidates.map { it.id to it.status }
    val topPicks = produceState(emptyList<ModelFit>(), device, candidatesKey, useCase, styleFilter, preferredStyle) {
        val prefer = preferredStyle
        val filter = styleFilter
        value = device?.let { profile ->
            withContext(Dispatchers.IO) {
                ModelFitScorer.rank(
                    candidates,
                    useCase,
                    profile,
                    advisorEstimate,
                    preferredStyle = prefer,
                    styleFilter = filter
                )
                    .filter { it.level != FitLevel.DoesNotFit && it.level != FitLevel.Unknown }
                    .take(3)
            }
        }.orEmpty()
    }.value
    val deviceLine = device?.let {
        String.format(
            Locale.US,
            "%.1f GB RAM · %s · %d cores (%d big) · %.0f GB/s%s",
            it.totalRamGiB,
            it.socName,
            it.cpuCores,
            it.bigCores,
            it.bandwidthGBs,
            if (it.bandwidthMeasured) "" else " (est.)"
        )
    }

    GlassDispersionCard(
        hazeState = hazeState,
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        blurRadius = 26.dp,
        tintColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        borderAlpha = 0.40f,
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Model Advisor",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                deviceLine ?: "Measuring this phone…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                UseCase.entries.forEach { option ->
                    FilterChip(
                        selected = useCase == option,
                        onClick = { useCase = option },
                        label = { Text(option.label) }
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModelStyle.entries.forEach { style ->
                    val selected = style in styleFilter
                    FilterChip(
                        selected = selected,
                        onClick = {
                            styleFilterNames = if (selected) {
                                styleFilterNames - style.name
                            } else {
                                styleFilterNames + style.name
                            }
                        },
                        label = { Text(style.label) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                TextButton(onClick = {
                    val cycle: List<ModelStyle?> = listOf(null) + ModelStyle.entries
                    preferredStyle = cycle[(cycle.indexOf(preferredStyle) + 1) % cycle.size]
                }) {
                    Text("Preferred style: ${preferredStyle?.label ?: "Any"}")
                }
            }
            if (device != null) {
                if (topPicks.isEmpty()) {
                    Text(
                        "No downloaded or catalog model fits this use case yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    topPicks.forEach { fit ->
                        val speed = fit.tokensPerSec?.let { String.format(Locale.US, "≈%.0f tok/s", it) }
                        val styleText = fit.styles.sortedBy { it.ordinal }.joinToString(", ") { it.label }
                        val line = listOfNotNull(
                            fit.model.name,
                            fit.level.label,
                            speed,
                            styleText.ifEmpty { null }
                        ).joinToString(" — ")
                        Text(
                            line,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onRemeasure, enabled = device != null) {
                    Text("Re-measure")
                }
            }
        }
    }
}

/** Shows why a model got its fit level. Advice only: the load guard still applies. */
@Composable
internal fun FitDetailsDialog(
    hazeState: HazeState,
    fit: ModelFit,
    onDismiss: () -> Unit
) {
    GlassContentDialog(
        onDismissRequest = onDismiss,
        hazeState = hazeState,
        title = {
            Text(
                fit.model.name,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    fit.level.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                fit.reasons.forEach { reason ->
                    Text(
                        "• $reason",
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    "Advice only — Solus still checks memory before loading.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            GlassActionButton(onClick = onDismiss, hazeState = hazeState) {
                Text("Close")
            }
        }
    )
}
