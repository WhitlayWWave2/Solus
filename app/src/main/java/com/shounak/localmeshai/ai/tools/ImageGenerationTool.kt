package com.shounak.localmeshai.ai.tools

import android.content.Context
import com.shounak.localmeshai.ai.SharedRequestCoordinator
import com.shounak.localmeshai.ai.image.ImageEngineKind
import com.shounak.localmeshai.ai.image.ImageModelSelection
import com.shounak.localmeshai.ai.image.OnnxImageGenerator
import com.shounak.localmeshai.ai.image.SelectedImageModel
import com.shounak.localmeshai.ai.image.StableDiffusionEngine
import com.shounak.localmeshai.ai.image.bonsai.BonsaiImageGenerator
import com.shounak.localmeshai.models.state.T2iRamGate
import com.shounak.localmeshai.utils.DeviceUtils
import com.shounak.localmeshai.utils.ModelRuntimeCoordinator
import com.shounak.localmeshai.utils.ModelRuntimeOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Lets any chat model ask for an image. The image is produced by the image model the user last used (or the first
 * installed one) and returned as a media result, which ChatViewModel attaches to the assistant message.
 *
 * Wrapped in [BoundedSkillTool] with [TIMEOUT_MILLIS]; cancellation reaches the active engine through [SkillCancellation].
 */
class ImageGenerationTool(context: Context) : ChatTool {
    private val appContext = context.applicationContext
    override val name: String = NAME
    override fun getToolDescriptionJsonString(): String = schemaJson()

    override fun execute(paramsJsonString: String): String {
        val installed = ImageModelSelection.installed(SharedRequestCoordinator.imageModelCandidates())
        val model = ImageModelSelection.resolveSelected(appContext, installed) ?: return NO_MODEL_MESSAGE
        val limits = ImageEngineLimits.of(model)
        val request = when (val parsed = ImageRequestParser.parse(paramsJsonString, limits)) {
            is ImageRequestParser.Result.Invalid -> return "Error: ${parsed.message}"
            is ImageRequestParser.Result.Ok -> parsed.request
        }
        ImageMemoryPolicy.refusal(
            totalRamGiB = DeviceUtils.getTotalRamGB(appContext),
            chatLoaded = ModelRuntimeCoordinator.isActive(ModelRuntimeOwner.Chat),
            enforceRamFloor = model.engine != ImageEngineKind.StableDiffusion
        )?.let { return "Error: $it" }
        // Registered on the skill thread (before runBlocking), where SkillCancellation is bound.
        SkillCancellation.register { cancelEngine(model) }
        return try {
            runBlocking(Dispatchers.IO) { generate(model, request) }
        } catch (_: CancellationException) {
            "Error: cancelled"
        } catch (failure: Exception) {
            "Error: Image generation failed: ${failure.message?.take(180) ?: "unknown error"}"
        }
    }

    private fun cancelEngine(model: SelectedImageModel) {
        when (model.engine) {
            ImageEngineKind.StableDiffusion -> StableDiffusionEngine.getInstance(appContext).cancelGeneration()
            ImageEngineKind.OnnxT2i -> OnnxImageGenerator.getInstance(appContext).cancelActive()
            ImageEngineKind.Bonsai -> BonsaiImageGenerator.getInstance(appContext).cancelActive()
        }
    }

    private suspend fun generate(model: SelectedImageModel, request: ImageRequest): String {
        val outputDir = File(appContext.cacheDir, "generated_images").apply { mkdirs() }
        fun savePng(bytes: ByteArray): String = File(outputDir, "generated_${UUID.randomUUID()}.png")
            .also { it.writeBytes(bytes) }.absolutePath
        return when (model.engine) {
            ImageEngineKind.StableDiffusion -> {
                val sd = requireNotNull(model.sd)
                val engine = StableDiffusionEngine.getInstance(appContext)
                try {
                    val result = engine.generate(
                        modelId = sd.id,
                        modelName = sd.name,
                        modelPath = sd.modelFile.absolutePath,
                        prompt = request.prompt,
                        negativePrompt = request.negativePrompt,
                        width = request.width,
                        height = request.height,
                        steps = request.steps ?: sd.defaults.steps,
                        cfgScale = sd.defaults.cfgScale,
                        sampleMethod = sd.defaults.sampler,
                        seed = -1L,
                        vaeTiling = true,
                        savePng = { bytes, _ -> savePng(bytes) }
                    )
                    resultJson(result.imagePath, model.name, result.width, result.height, result.steps, result.seed, result.elapsedMs)
                } finally {
                    // The chat model reloads lazily on its next turn; do not keep diffusion weights resident meanwhile.
                    engine.unload()
                }
            }
            ImageEngineKind.OnnxT2i -> {
                val onnx = requireNotNull(model.onnx)
                val result = OnnxImageGenerator.getInstance(appContext).generate(
                    model = onnx,
                    prompt = request.prompt,
                    seed = OnnxImageGenerator.nextRandomSeed(),
                    releaseAfterGeneration = true,
                    savePng = { bytes, _ -> savePng(bytes) }
                )
                resultJson(result.imagePath, model.name, result.width, result.height, null, result.seed, result.elapsedMs)
            }
            ImageEngineKind.Bonsai -> {
                val bonsai = requireNotNull(model.bonsai)
                val (ramOk, ramMessage) = DeviceUtils.checkBonsaiAvailableRam(appContext, request.width)
                if (!ramOk) return "Error: $ramMessage"
                val result = BonsaiImageGenerator.getInstance(appContext).generate(
                    model = bonsai,
                    prompt = request.prompt,
                    seed = OnnxImageGenerator.nextRandomSeed(),
                    size = request.width,
                    steps = request.steps ?: ImageEngineLimits.BONSAI_DEFAULT_STEPS,
                    outputDir = File(appContext.cacheDir, "bonsai_out").apply { mkdirs() }
                )
                resultJson(result.imageFile.absolutePath, model.name, result.width, result.height, request.steps
                    ?: ImageEngineLimits.BONSAI_DEFAULT_STEPS, result.seed, result.elapsedMs)
            }
        }
    }

    private fun resultJson(path: String, modelName: String, width: Int, height: Int, steps: Int?, seed: Long, elapsedMs: Long): String {
        val label = if (steps != null) "${width}x${height}, $steps steps" else "${width}x${height}"
        return JSONObject()
            .put("solus_skill_media", MEDIA_KIND)
            .put("message", "Image generated ($label) and shown to the user.")
            .put("image_path", path)
            .put("model", modelName)
            .put("width", width)
            .put("height", height)
            .put("seed", seed)
            .put("generation_ms", elapsedMs)
            .apply { steps?.let { put("steps", it) } }
            .toString()
    }

    companion object {
        const val NAME = "generate_image"
        const val MEDIA_KIND = "generated_image"
        /** Image generation can take minutes on a phone; the outer deadline is generous on purpose. */
        const val TIMEOUT_MILLIS = 10 * 60 * 1000L
        const val MAX_PROMPT_CHARS = 1000
        const val NO_MODEL_MESSAGE = "No image model is installed. Install one from Model Manager → Image."
        const val DESCRIPTION = "Generate an image with the image model installed on this device and show it to the user in the chat. " +
            "Use it only when the user asks for a picture, illustration or image. " +
            "Write the prompt as a concise English visual description (subject, style, lighting, composition) even when the conversation is in another language, because image models understand English best. " +
            "Generation runs on-device and can take a minute or more."

        fun schemaJson(): String = JSONObject()
            .put("name", NAME)
            .put("description", DESCRIPTION)
            .put("parameters", JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()
                    .put("prompt", JSONObject().put("type", "string").put("description",
                        "Concise English visual prompt: subject, style, lighting and composition. Up to $MAX_PROMPT_CHARS characters."))
                    .put("negative_prompt", JSONObject().put("type", "string").put("description",
                        "Optional things to avoid. Used only by engines that support it."))
                    .put("size", JSONObject().put("type", "string").put("description",
                        "Output size as WIDTHxHEIGHT. Default 512x512. Use a size the installed model supports, typically 256x256, 384x384 or 512x512.")
                        .put("default", "512x512"))
                    .put("steps", JSONObject().put("type", "integer").put("description",
                        "Optional number of diffusion steps. Clamped to the installed model's allowed range.")))
                .put("required", JSONArray().put("prompt"))
                .put("additionalProperties", false))
            .toString()
    }
}

/** Parameters after validation. [steps] is null when the engine has no step count. */
internal data class ImageRequest(
    val prompt: String,
    val negativePrompt: String,
    val width: Int,
    val height: Int,
    val steps: Int?
)

/** What one engine accepts. Sizes are "WIDTHxHEIGHT" labels. */
internal data class ImageEngineLimits(
    val sizes: List<String>,
    val defaultSize: String,
    val steps: IntRange?,
    val defaultSteps: Int,
    val supportsNegativePrompt: Boolean
) {
    companion object {
        const val BONSAI_DEFAULT_STEPS = 4
        private val BONSAI_STEPS = 1..8
        private val STABLE_DIFFUSION_SIZES = listOf("256x256", "384x384", "512x512")

        fun of(model: SelectedImageModel): ImageEngineLimits = when (model.engine) {
            ImageEngineKind.StableDiffusion -> {
                val defaults = requireNotNull(model.sd).defaults
                ImageEngineLimits(
                    sizes = STABLE_DIFFUSION_SIZES,
                    defaultSize = "512x512",
                    steps = defaults.minSteps..defaults.maxSteps,
                    defaultSteps = defaults.steps,
                    supportsNegativePrompt = true
                )
            }
            ImageEngineKind.OnnxT2i -> {
                // The exported graph has a fixed output size and no step input.
                val graph = requireNotNull(model.onnx).graphSpec
                val label = "${graph.imageWidth}x${graph.imageHeight}"
                ImageEngineLimits(listOf(label), label, steps = null, defaultSteps = 1, supportsNegativePrompt = false)
            }
            ImageEngineKind.Bonsai -> {
                val ready = requireNotNull(model.bonsai).readySizes
                val sizes = buildList {
                    if (256 in ready) add("256x256")
                    if (512 in ready) add("512x512")
                }
                ImageEngineLimits(
                    sizes = sizes,
                    defaultSize = if ("512x512" in sizes) "512x512" else sizes.first(),
                    steps = BONSAI_STEPS,
                    defaultSteps = BONSAI_DEFAULT_STEPS,
                    supportsNegativePrompt = false
                )
            }
        }
    }
}

/** Validates tool arguments. Steps are clamped to the engine range; unsupported sizes are rejected with the list. */
internal object ImageRequestParser {
    sealed interface Result {
        data class Ok(val request: ImageRequest) : Result
        data class Invalid(val message: String) : Result
    }

    private val sizePattern = Regex("""^\s*(\d{2,4})\s*[xX×*]\s*(\d{2,4})\s*$""")

    fun parse(paramsJson: String, limits: ImageEngineLimits): Result {
        val args = try { JSONObject(paramsJson) } catch (_: JSONException) { return Result.Invalid("Invalid JSON arguments") }
        val prompt = (args.opt("prompt") as? String)?.trim() ?: return Result.Invalid("prompt must be a string")
        if (prompt.isBlank()) return Result.Invalid("prompt cannot be blank")
        if (prompt.length > ImageGenerationTool.MAX_PROMPT_CHARS) {
            return Result.Invalid("prompt exceeds ${ImageGenerationTool.MAX_PROMPT_CHARS} characters")
        }
        val negative = when (val raw = args.opt("negative_prompt")) {
            null, JSONObject.NULL -> ""
            is String -> raw.trim().take(ImageGenerationTool.MAX_PROMPT_CHARS)
            else -> return Result.Invalid("negative_prompt must be a string")
        }
        val size = when (val raw = args.opt("size")) {
            null, JSONObject.NULL -> limits.defaultSize
            is String -> sizePattern.matchEntire(raw)
                ?.let { "${it.groupValues[1].toInt()}x${it.groupValues[2].toInt()}" }
                ?: return Result.Invalid("size must look like 512x512")
            else -> return Result.Invalid("size must be a string")
        }
        if (size !in limits.sizes) {
            return Result.Invalid("size $size is not supported by the installed image model. Supported sizes: ${limits.sizes.joinToString()}")
        }
        val steps = limits.steps?.let { range ->
            val requested = when (val raw = args.opt("steps")) {
                null, JSONObject.NULL -> limits.defaultSteps
                is Number -> raw.toDouble().takeIf { it.isFinite() }?.roundToInt()
                    ?: return Result.Invalid("steps must be a whole number")
                is String -> raw.trim().toIntOrNull() ?: return Result.Invalid("steps must be a whole number")
                else -> return Result.Invalid("steps must be a whole number")
            }
            requested.coerceIn(range.first, range.last)
        }
        val (width, height) = size.split('x').map { it.toInt() }
        return Result.Ok(ImageRequest(prompt, negative, width, height, steps))
    }
}

/**
 * Memory guard for a chat-initiated image. The chat model cannot be released while its own reply is running, so on
 * devices where the image engine needs the chat model's memory the request is refused with a clear message.
 */
internal object ImageMemoryPolicy {
    const val LOW_RAM_MESSAGE = "Image generation on this device needs at least 8 GB of RAM."
    const val CHAT_BUSY_MESSAGE = "There is not enough memory to run the image model while the chat model is loaded, and the chat model cannot be unloaded in the middle of a reply. " +
        "Ask for the image in a new message with the image model selected in the chat composer instead."

    fun refusal(totalRamGiB: Double, chatLoaded: Boolean, enforceRamFloor: Boolean): String? = when {
        enforceRamFloor && totalRamGiB < T2iRamGate.MIN_TOTAL_RAM_GIB -> LOW_RAM_MESSAGE
        chatLoaded && totalRamGiB <= T2iRamGate.AUTO_UNLOAD_CHAT_MAX_RAM_GIB -> CHAT_BUSY_MESSAGE
        else -> null
    }
}
