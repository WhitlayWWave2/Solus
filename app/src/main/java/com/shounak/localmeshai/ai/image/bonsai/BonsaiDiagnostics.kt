package com.shounak.localmeshai.ai.image.bonsai

import android.content.Context
import android.os.Build
import com.shounak.localmeshai.BuildConfig
import com.shounak.localmeshai.utils.DeviceUtils
import java.io.File
import java.util.Locale

/** Where a Bonsai run was when it stopped. The tag is also written to the native breadcrumb before each step. */
enum class BonsaiStage(val label: String, val tag: String) {
    Routing("model selection", "route"),
    FileCheck("file check", "files"),
    Memory("memory check", "mem"),
    Tokenizer("tokenizer", "tok"),
    TextEncoderLoad("text encoder (loading)", "te_load"),
    TextEncoder("text encoder", "te_run"),
    DitLoad("DiT (loading)", "dit_load"),
    Dit("DiT denoising", "dit"),
    VaeLoad("VAE decode (loading)", "vae_load"),
    Vae("VAE decode", "vae_run"),
    Save("saving the image", "save")
}

/** A Bonsai failure that names the stage it happened in; [expected] failures are not filed as crashes. */
class BonsaiStageException(
    val stage: BonsaiStage,
    val detail: String,
    cause: Throwable,
    val expected: Boolean
) : Exception("$HEADLINE${stage.label} — ${BonsaiDiagnostics.describe(cause)}", cause) {
    companion object {
        const val HEADLINE = "Bonsai failed at: "
    }
}

/** Builds the text the user can copy into an issue. It never contains prompts or personal data. */
object BonsaiDiagnostics {
    private const val PREFS = "solus_bonsai_diagnostics"
    private const val KEY_LAST = "last_report"

    @Volatile private var lastInMemory: String? = null

    fun describe(t: Throwable): String {
        val text = t.message?.trim().orEmpty()
        return if (text.isNotEmpty() && !text.equals("unknown error", ignoreCase = true)) text
        else "${t.javaClass.name} (no message)"
    }

    fun isBonsaiFailure(message: String?): Boolean = message?.startsWith(BonsaiStageException.HEADLINE) == true

    fun lastReport(context: Context): String? =
        lastInMemory ?: runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null) }.getOrNull()

    fun store(context: Context, report: String) {
        lastInMemory = report
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, report).apply() }
    }

    fun build(
        context: Context,
        model: InstalledBonsaiModel,
        size: Int,
        steps: Int,
        threads: Int,
        stage: BonsaiStage,
        stageDetail: String,
        error: Throwable
    ): String {
        val appDir = context.applicationInfo?.dataDir.orEmpty()
        fun scrub(s: String) = if (appDir.isNotEmpty()) s.replace(appDir, "<app>") else s
        val chain = generateSequence(error) { it.cause }.take(6).joinToString("\n") { c ->
            "  - ${c.javaClass.name}: ${scrub(c.message.orEmpty())}"
        }
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE
        val files = runCatching {
            model.modelsDir.listFiles().orEmpty().sortedBy { it.name }.joinToString("\n") { f -> "  - ${f.name}: ${f.length()} bytes" }
        }.getOrDefault("  (could not list files)")
        return buildString {
            appendLine("Solus Bonsai diagnostics")
            appendLine("App: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), $soc")
            appendLine(String.format(Locale.US, "RAM: %.1f GiB total, %d MiB available", DeviceUtils.getTotalRamGB(context), DeviceUtils.getAvailableRamMb(context)))
            appendLine("Model: ${model.id} (${model.name}), detected family: Bonsai (LiteRT)")
            appendLine("Backend: LiteRT CompiledModel, CPU (XNNPACK), $threads threads; image ${size}x$size, $steps steps")
            appendLine("Failed stage: ${stage.label}${if (stageDetail.isNotEmpty()) " ($stageDetail)" else ""}")
            appendLine("Exception chain:")
            appendLine(chain)
            appendLine("Model files (${scrub(model.modelsDir.path)}):")
            append(scrub(files))
        }
    }
}
