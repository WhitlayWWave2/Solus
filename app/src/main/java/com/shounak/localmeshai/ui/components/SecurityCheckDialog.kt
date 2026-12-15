package com.shounak.localmeshai.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.shounak.localmeshai.models.ModelInfo
import com.shounak.localmeshai.models.ModelStatus
import com.shounak.localmeshai.security.Finding
import com.shounak.localmeshai.security.ModelSecurityPrecheck
import com.shounak.localmeshai.security.SecurityReport
import com.shounak.localmeshai.security.Verdict
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException

/** Pending pre-download check. Compose state drives [SecurityGateHost]. */
class SecurityGate {
    internal var pendingModel by mutableStateOf<ModelInfo?>(null)
    internal var pendingApproved by mutableStateOf<(() -> Unit)?>(null)
    /** Null while the check is running. */
    internal var report by mutableStateOf<SecurityReport?>(null)

    /** Runs [onApproved] directly for resumes (paused or partially downloaded); otherwise asks first. */
    fun request(model: ModelInfo, onApproved: () -> Unit) {
        if (model.status == ModelStatus.Paused || model.downloadedBytes > 0L) {
            onApproved()
            return
        }
        report = null
        pendingApproved = onApproved
        pendingModel = model
    }

    internal fun dismiss() {
        pendingModel = null
        pendingApproved = null
        report = null
    }
}

val LocalSecurityGate = staticCompositionLocalOf<SecurityGate?> { null }

@Composable
fun SecurityGateHost(hazeState: HazeState, huggingFaceToken: String, content: @Composable () -> Unit) {
    val gate = remember { SecurityGate() }
    val model = gate.pendingModel

    LaunchedEffect(model) {
        val target = model ?: return@LaunchedEffect
        gate.report = runCatching { ModelSecurityPrecheck.run(target, huggingFaceToken) }
            .getOrElse { error ->
                if (error is CancellationException) throw error
                ModelSecurityPrecheck.unavailableReport()
            }
    }

    CompositionLocalProvider(LocalSecurityGate provides gate) {
        content()
    }

    if (model != null) {
        val current = gate.report
        val blocked = current?.verdict == Verdict.Block
        GlassContentDialog(
            onDismissRequest = { gate.dismiss() },
            hazeState = hazeState,
            title = { Text("Security check") },
            text = { SecurityCheckBody(current) },
            confirmButton = {
                GlassActionButton(
                    onClick = {
                        val approved = gate.pendingApproved
                        gate.dismiss()
                        approved?.invoke()
                    },
                    hazeState = hazeState,
                    enabled = current != null,
                ) {
                    Text(
                        text = if (blocked) "Download anyway" else "Download",
                        color = if (blocked) MaterialTheme.colorScheme.error else Color.Unspecified,
                    )
                }
            },
            dismissButton = {
                GlassActionButton(onClick = { gate.dismiss() }, hazeState = hazeState) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SecurityCheckBody(report: SecurityReport?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (report == null) {
            Text("Checking files before download…")
        } else {
            Text(
                text = verdictLine(report.verdict),
                style = MaterialTheme.typography.titleSmall,
                color = if (report.verdict == Verdict.Block) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            report.findings
                .sortedByDescending { it.severity.ordinal }
                .forEach { finding ->
                    Text(text = findingLine(finding), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
        }
    }
}

private fun verdictLine(verdict: Verdict): String = when (verdict) {
    Verdict.Safe -> "No known risks found by these checks"
    Verdict.Review -> "Review before downloading"
    Verdict.Block -> "Blocked: this download looks unsafe"
}

private fun findingLine(finding: Finding): String =
    "• " + finding.message + (finding.file?.let { " ($it)" } ?: "")
